/*
 *  Copyright 2020-2022 Yury Kharchenko
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package ru.woesss.j2me.installer;

import android.app.Application;
import android.net.Uri;

import com.android.dx.command.dexer.Main;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.io.inputstream.ZipInputStream;
import net.lingala.zip4j.model.FileHeader;

import io.github.cctyl.nokia.common.log.KeydroidxLog;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.Arrays;
import java.util.List;
import java.util.jar.JarFile;

import io.reactivex.Single;
import io.reactivex.SingleEmitter;
import ru.playsoftware.j2meloader.applist.AppItem;
import ru.playsoftware.j2meloader.appsdb.AppRepository;
import ru.playsoftware.j2meloader.config.Config;
import ru.playsoftware.j2meloader.util.ConverterException;
import ru.playsoftware.j2meloader.util.FileUtils;
import ru.playsoftware.j2meloader.util.ZipUtils;
import ru.woesss.j2me.jar.Descriptor;

public class AppInstaller {
	/** 日志来源标识：类简名，长度须 ≤23 字符（AGENTS.md 统一日志规范，禁止 getSimpleName 取 tag）。 */
	private static final String TAG = "AppInstaller";
	static final int STATUS_OLDEST = -1;
	static final int STATUS_EQUAL = 0;
	static final int STATUS_NEWEST = 1;
	static final int STATUS_NEW = 2;
	static final int STATUS_UNMATCHED = 3;
	static final int STATUS_NEED_JAD = 4;
	static final int STATUS_SUCCESS = 5;

	private final int id;
	private final Application context;
	private final AppRepository appRepository;
	private final File cacheDir;

	private Uri uri;
	private Descriptor manifest;
	private Descriptor newDesc;
	private String appDirName;
	private File targetDir;
	private File srcJar;
	private File tmpDir;
	private AppItem currentApp;
	private File srcFile;

	AppInstaller(String path, Uri uri, Application context, AppRepository appRepository) {
		id = -1;
		this.appRepository = appRepository;
		if (path != null) srcFile = new File(path);
		this.uri = uri;
		this.context = context;
		this.cacheDir = new File(context.getCacheDir(), "installer");
	}

	public AppInstaller(int id, Application context, AppRepository appRepository) {
		this.id = id;
		this.context = context;
		this.appRepository = appRepository;
		this.cacheDir = new File(context.getCacheDir(), "installer");
	}

	Descriptor getNewDescriptor() {
		return newDesc;
	}

	String getCurrentVersion() {
		return currentApp.getVersion();
	}

	Descriptor getManifest() {
		return manifest;
	}

	/** Load and check app info from source */
	void loadInfo(SingleEmitter<Integer> emitter) throws IOException, ConverterException {
		if (emitter.isDisposed()) {
			// 用户已取消：直接放弃，避免白跑下载/解析重活（取消后异常投递由全局兜底消化）
			KeydroidxLog.i(TAG, "loadInfo 已取消（emitter disposed），跳过");
			return;
		}
		if (id != -1) {
			currentApp = appRepository.get(id);
			if (currentApp == null) {
				// 工作目录/清单数据库未就绪，或该记录已被删除：继续下去会空指针，提前失败让 UI 提示
				KeydroidxLog.w(TAG, "重装失败：查不到已安装记录（存储未就绪或记录已删除）id=" + id);
				throw new ConverterException("应用记录不存在或存储未就绪");
			}
			srcJar = new File(currentApp.getPathExt(), Config.MIDLET_RES_FILE);
			newDesc = new Descriptor(new File(currentApp.getPathExt(), Config.MIDLET_MANIFEST_FILE), false);
			appDirName = currentApp.getPath();
			targetDir = new File(Config.getAppDir(), appDirName);
			emitter.onSuccess(STATUS_EQUAL);
			return;
		}
		boolean isLocal;
		boolean isContentUri = uri.getScheme().equals("content");
		if ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) {
			downloadJad();
			isLocal = false;
		} else {
			srcFile = FileUtils.getFileForUri(context, uri);
			isLocal = true;
		}

		String name = srcFile.getName();

		if (name.toLowerCase().endsWith(".jad")) {
			newDesc = new Descriptor(srcFile, true);
			String url = newDesc.getJarUrl();
			if (url == null) {
				throw new ConverterException("Jad not have " + Descriptor.MIDLET_JAR_URL);
			}
			Uri uri = Uri.parse(url);
			String scheme = uri.getScheme();
			String host = uri.getHost();
			if (isLocal && scheme == null && host == null) {
				if (isContentUri && !FileUtils.isExternalStorageLegacy()) {
					emitter.onSuccess(STATUS_NEED_JAD);
					return;
				} else if (!checkJarFile(srcFile)) {
					emitter.onSuccess(STATUS_UNMATCHED);
					return;
				}
			}
		} else if (name.toLowerCase().endsWith(".kjx")) {
			// Load kjx file
			parseKjx();
			newDesc = new Descriptor(srcFile, true);
		} else {
			srcJar = srcFile;
			newDesc = loadManifest(srcFile);
		}
		int result = checkDescriptor();
		emitter.onSuccess(result);
	}

	Single<Integer> updateInfo(Uri jarUri) {
		return Single.create(emitter -> {
			if (emitter.isDisposed()) {
				KeydroidxLog.i(TAG, "updateInfo 已取消（emitter disposed），跳过");
				return;
			}
			srcJar = FileUtils.getFileForUri(context, jarUri);
			manifest = loadManifest(srcJar);
			if (!manifest.equals(newDesc)) {
				emitter.onSuccess(STATUS_UNMATCHED);
				return;
			}
			int result = checkDescriptor();
			emitter.onSuccess(result);
		});
	}

	private void parseKjx() throws ConverterException {
		if (!cacheDir.exists() && !cacheDir.mkdirs()) {
			throw new ConverterException("Can't create cache dir");
		}
		try (DataInputStream dis = new DataInputStream(new FileInputStream(srcFile))) {
			byte[] magic = new byte[3];
			dis.readFully(magic, 0, 3);
			if (!Arrays.equals(magic, "KJX".getBytes())) {
				throw new ConverterException("Magic KJX does not match: " + new String(magic));
			}

			/*byte startJadPos = */dis.readByte();
			byte lenKjxFileName = dis.readByte();
			dis.skipBytes(lenKjxFileName);
			int lenJadFileContent = dis.readUnsignedShort();
			byte lenJadFileName = dis.readByte();
			byte[] jadFileName = new byte[lenJadFileName];
			dis.readFully(jadFileName, 0, lenJadFileName);
			String strJadFileName = new String(jadFileName);

			int bufSize = 2048;
			byte[] buf = new byte[bufSize];

			File jadFile = new File(cacheDir, strJadFileName);
			try (FileOutputStream fos = new FileOutputStream(jadFile)) {
				int restSize = lenJadFileContent;
				while (restSize > 0) {
					int readSize = dis.read(buf, 0, Math.min(restSize, bufSize));
					fos.write(buf, 0, readSize);
					restSize -= readSize;
				}
			}

			File jarFile = new File(cacheDir, strJadFileName.substring(0, strJadFileName.length() - 4) + ".jar");
			try (FileOutputStream fos = new FileOutputStream(jarFile)) {
				int length;
				while ((length = dis.read(buf)) > 0) {
					fos.write(buf, 0, length);
				}
			}

			srcFile = jadFile;
			srcJar = jarFile;
		} catch (FileNotFoundException e) {
			e.printStackTrace();
		} catch (IOException e) {
			e.printStackTrace();
		}
	}

	private void downloadJad() throws ConverterException {
		if (!cacheDir.exists() && !cacheDir.mkdirs()) {
			throw new ConverterException("Can't create cache dir");
		}
		srcFile = new File(cacheDir, "tmp.jad");
		String url = uri.toString();
		KeydroidxLog.d(TAG, "Downloading " + url);
		Exception exception;
		HttpURLConnection connection = null;
		try {
			connection = (HttpURLConnection) new URL(url).openConnection();
			connection.setInstanceFollowRedirects(true);
			connection.setReadTimeout(3 * 60 * 1000);
			connection.setConnectTimeout(15000);
			int code = connection.getResponseCode();
			if (code == HttpURLConnection.HTTP_MOVED_PERM
					|| code == HttpURLConnection.HTTP_MOVED_TEMP) {
				String urlStr = connection.getHeaderField("Location");
				connection.disconnect();
				connection = (HttpURLConnection) new URL(urlStr).openConnection();
				connection.setInstanceFollowRedirects(true);
				connection.setReadTimeout(3 * 60 * 1000);
				connection.setConnectTimeout(15000);
			}
			try (InputStream inputStream = connection.getInputStream();
				 OutputStream outputStream = new FileOutputStream(srcFile)) {
				byte[] buffer = new byte[2048];
				int length;
				while ((length = inputStream.read(buffer)) > 0) {
					outputStream.write(buffer, 0, length);
				}
			}
			connection.disconnect();
			KeydroidxLog.d(TAG, "Download complete");
			return;
		} catch (MalformedURLException e) {
			KeydroidxLog.w(TAG, "download jad failed: bad url failed: " + e.getMessage());
			exception = e;
		} catch (FileNotFoundException e) {
			KeydroidxLog.w(TAG, "download jad failed: not found failed: " + e.getMessage());
			exception = e;
		} catch (IOException e) {
			KeydroidxLog.w(TAG, "download jad failed: io failed: " + e.getMessage());
			exception = e;
		} finally {
			if (connection != null) {
				connection.disconnect();
			}
		}
		deleteTemp();
		throw new ConverterException("Can't download jad", exception);
	}

	/**
	 * 上游遗留的完整安装路径：prepareInstall + 进程内 dx + finalizeInstall。
	 * 仅供上游 {@link InstallerDialog} 使用；诺基亚弹窗 {@link KeydroidxInstallerDialog}
	 * 走新路径：主进程 prepare → :convert 子进程纯 dx（见静态 {@link #convertDexOnly}）→ 主进程 finalize。
	 */
	void install(SingleEmitter<Integer> emitter) throws ConverterException, IOException {
		if (!prepareInstall(emitter)) {
			return;
		}
		runDexInProcess();
		finalizeInstall(emitter);
	}

	/**
	 * 第一段：dx 之前的全部准备——存储门禁、cacheDir、tmpDir、JAR 下载与 JAD 校验。
	 * 这些轻量步骤必须留在主进程执行（:convert 子进程无 DB、无网络上下文）；
	 * 完成后 srcJar 与 dex 输出路径均为文件系统绝对路径，可安全传给转换进程
	 * （content:// 等 URI 必须已由 {@link FileUtils#getFileForUri} 落盘为文件）。
	 *
	 * @return false 表示本次安装已提前结束：用户取消（emitter 未消费，由 dispose 语义收尾）
	 *         或 JAR 与 JAD 不匹配（emitter 已回 {@link #STATUS_UNMATCHED}）。调用方直接返回。
	 */
	boolean prepareInstall(SingleEmitter<Integer> emitter) throws ConverterException, IOException {
		// 前置校验：清单数据库不可用时绝不能开装——DEX 转换与文件拷贝是不可回滚的重活，
		// 装完却登记不上，会导致「界面显示安装成功、百宝箱里却看不到应用」的假成功 + 磁盘残留。
		if (appRepository == null || !appRepository.isReady()) {
			KeydroidxLog.w(TAG, "存储/清单数据库未就绪，拒绝安装以免产生假成功: "
					+ (appRepository == null ? "repository=null" : "not ready"));
			throw new ConverterException("存储不可用，无法安装");
		}
		if (!cacheDir.exists() && !cacheDir.mkdirs()) {
			throw new ConverterException("Can't create cache dir");
		}
		if (emitter.isDisposed()) {
			// 用户已取消：进入 dex 转换这类不可中断的重活前放弃，
			// 避免取消后仍跑满整个转换（中断产生的异常由全局 Rx 兜底消化）
			KeydroidxLog.i(TAG, "install 已取消（emitter disposed），跳过");
			return false;
		}
		tmpDir = new File(targetDir.getParent(), ".tmp");
		if (!tmpDir.isDirectory() && !tmpDir.mkdirs())
			throw new ConverterException("Can't create directory: '" + targetDir + "'");
		if (srcJar == null) {
			srcJar = new File(cacheDir, "tmp.jar");
			downloadJar();
			manifest = loadManifest(srcJar);
			if (!manifest.equals(newDesc)) {
				emitter.onSuccess(STATUS_UNMATCHED);
				return false;
			}
		}
		return true;
	}

	/** 第二段：进程内 dx 转换（仅上游 InstallerDialog 遗留路径使用；新路径走 :convert 进程）。 */
	private void runDexInProcess() throws ConverterException {
		try {
			Main.main(buildDexArgs(tmpDir + Config.MIDLET_DEX_FILE, srcJar.getAbsolutePath()));
		} catch (Throwable e) {
			throw new ConverterException("Dexing error", e);
		}
	}

	/**
	 * 纯 dx 转换：供 :convert 子进程（ConversionService）静态调用。
	 * 与实例无关、不接触主进程任何状态（DB/UI/临时目录），因此声明为 public——
	 * ConversionService 位于 ru.playsoftware.j2meloader.installer.convert 包，无法访问包私有成员。
	 *
	 * @param jarPath       源 JAR 绝对路径（必须已是文件系统路径，content:// 需主进程先落盘）
	 * @param dexOutputPath 输出 dex 绝对路径（含文件名，如 .../.tmp/converted.dex）
	 * @throws Throwable dx 的各类失败（OOM / 格式错误 / IO），由调用方分类为 RESULT_* 码
	 */
	public static void convertDexOnly(String jarPath, String dexOutputPath) throws Throwable {
		Main.main(buildDexArgs(dexOutputPath, jarPath));
	}

	/**
	 * 构造 dx 参数（两条路径共用，保证行为一致）。
	 *
	 * <p><b>低内存设备实测数据</b>（UNNO F3：412MB RAM / `dalvik.vm.heapsize=128m`）：
	 * 只带 {@code --no-optimize --core-library} 时，500KB 的 UC 浏览器 JAR 在 155s 后
	 * `GC_BEFORE_OOM` 失败；加上 {@code --positions=none --no-locals} 后同一 JAR
	 * <b>138s 转换成功</b>（峰值 RSS 152MB → 137MB）。
	 *
	 * <p><b>真正的起作用者是 {@code --positions=none --no-locals}</b>：position 表按指令条数、
	 * local 表按局部变量数生成，超大方法（本 JAR 最大 class 114KB）在 IR 阶段会随之膨胀出
	 * 大量对象，是 128MB 堆被顶爆的主要成分。
	 *
	 * <p><b>分档策略（调试能力的取舍）</b>：省略调试信息会让 {@code :midlet} 进程崩溃上报的
	 * 堆栈缺少行号，降低用户反馈的定位能力。因此只在「堆上限 ≤160MB」的低内存设备上省略；
	 * 256m/512m 堆的设备保留 {@code --positions=lines}（dexlib 默认值，此处显式声明以固定意图）
	 * 与 local 表，调试信息完整。
	 *
	 * <p><b>{@code --num-threads=1} 与分档无关，只是显式固定</b>：dexlib 的
	 * {@code Main.Arguments.numThreads} 默认值本就是 1（`Main.java:968`，不是 CPU 核数），
	 * 实测高内存设备（OnePlus 3 / 8 核 / 512MB 堆）转换时线程仅有
	 * `pool-1-thread-1`（任务）、`pool-2-thread-1`（dx 翻译池）、`pool-3-thread-1`（落盘），
	 * 不存在 thread-2/3/…。两档设备都传它，只为防止上游改默认值后行为回归。
	 */
	private static String[] buildDexArgs(String dexOutputPath, String jarPath) {
		// Runtime.maxMemory() 即 Dalvik/ART 给本进程的堆上限（largeHeap 进程 = heapsize）
		long maxMemory = Runtime.getRuntime().maxMemory();
		boolean lowMemoryDevice = maxMemory <= LOW_MEMORY_HEAP_LIMIT;
		if (lowMemoryDevice) {
			KeydroidxLog.i(TAG, "dx 参数：低内存模式（堆上限 " + (maxMemory / (1024 * 1024))
					+ "MB），省略 position/local 调试信息以压缩转换峰值");
			return new String[]{"--no-optimize", "--core-library",
					"--num-threads=1", "--positions=none", "--no-locals",
					"--output=" + dexOutputPath, jarPath};
		}
		KeydroidxLog.i(TAG, "dx 参数：标准模式（堆上限 " + (maxMemory / (1024 * 1024))
				+ "MB），保留 position/local 调试信息供崩溃栈定位");
		return new String[]{"--no-optimize", "--core-library",
				"--num-threads=1", "--positions=lines",
				"--output=" + dexOutputPath, jarPath};
	}

	/**
	 * 堆上限不超过该值（字节）视为低内存设备：省略 dex 调试信息以压缩 dx 内存峰值。
	 * 128m 堆的机器落在此区间；256m/512m 堆的设备保留行号（调试能力优先）。
	 */
	private static final long LOW_MEMORY_HEAP_LIMIT = 160L * 1024 * 1024;

	/** 输出 dex 的绝对路径（含文件名），供主进程在 bindService 前算好传给转换进程。 */
	String getTmpDexOutputPath() {
		return tmpDir == null ? null : tmpDir.getAbsolutePath() + Config.MIDLET_DEX_FILE;
	}

	/** 第三段：dx 成功后的全部落盘与登记逻辑（manifest 合并、图标解压、renameTo、DB 登记）。 */
	void finalizeInstall(SingleEmitter<Integer> emitter) throws ConverterException, IOException {
		if (manifest != null) {
			manifest.merge(newDesc);
			newDesc = manifest;
		}
		File resJar = new File(tmpDir, Config.MIDLET_RES_FILE);
		FileUtils.copyFileUsingChannel(srcJar, resJar);
		String icon = newDesc.getIcon();
		File iconFile = new File(tmpDir, Config.MIDLET_ICON_FILE);
		if (icon != null) {
			try {
				ZipUtils.unzipEntry(resJar, icon, iconFile);
			} catch (IOException e) {
				KeydroidxLog.w(TAG, "Can't unzip icon: " + icon, e);
				icon = null;
				//noinspection ResultOfMethodCallIgnored
				iconFile.delete();
			}
		}
		newDesc.writeTo(new File(tmpDir, Config.MIDLET_MANIFEST_FILE));
		FileUtils.deleteDirectory(targetDir);
		if (!tmpDir.renameTo(targetDir)) {
			throw new ConverterException("Can't move '" + tmpDir + "' to '" + targetDir + "'");
		}
		String name = newDesc.getName();
		String vendor = newDesc.getVendor();
		AppItem app = new AppItem(appDirName, name, vendor, newDesc.getVersion());
		if (icon != null) {
			app.setImagePathExt(Config.MIDLET_ICON_FILE);
		}
		if (currentApp != null) {
			app.setId(currentApp.getId());
			app.setTitle(currentApp.getTitle());
			String path = currentApp.getPath();
			if (!path.equals(appDirName)) {
				File rms = new File(Config.getDataDir(), path);
				if (rms.exists()) {
					File newRms = new File(Config.getDataDir(), appDirName);
					FileUtils.deleteDirectory(newRms);
					rms.renameTo(newRms);
				}
				File config = new File(Config.getConfigsDir(), path);
				if (config.exists()) {
					File newConfig = new File(Config.getConfigsDir(), appDirName);
					FileUtils.deleteDirectory(newConfig);
					config.renameTo(newConfig);
				}
				File appDir = new File(Config.getAppDir(), path);
				FileUtils.deleteDirectory(appDir);
			}
		}
		currentApp = app;
		appRepository.insert(app);
		clearCache();
		deleteTemp();
		emitter.onSuccess(STATUS_SUCCESS);
	}

	private Descriptor loadManifest(File jar) throws IOException {
		ZipFile zip = new ZipFile(jar);
		FileHeader manifest = zip.getFileHeader(JarFile.MANIFEST_NAME);
		if (manifest == null) throw new IOException("JAR not have " + JarFile.MANIFEST_NAME);
		try (ZipInputStream is = zip.getInputStream(manifest)) {
			ByteArrayOutputStream baos = new ByteArrayOutputStream(20480);
			byte[] buf = new byte[4096];
			int read;
			while ((read = is.read(buf)) != -1) {
				baos.write(buf, 0, read);
			}
			return new Descriptor(baos.toString(), false);
		}
	}

	/** return true if JAR exists and matches JAD **/
	private boolean checkJarFile(File jad) throws IOException, ConverterException {
		File dir = jad.getParentFile();
		String jarUrl = newDesc.getJarUrl();
		File jar = new File(dir, jarUrl);
		if (!jar.exists()) {
			String name = jad.getName();
			jar = new File(dir, name.substring(0, name.length() - 4) + ".jar");
			if (!jar.exists()) {
				throw new ConverterException("Jar-file not found for url: " + jarUrl);
			}
		}
		srcJar = jar;
		manifest = loadManifest(jar);
		return manifest.equals(newDesc);
	}

	private int checkDescriptor() {
		// Remove invalid characters from app path
		String name = newDesc.getName();
		String vendor = newDesc.getVendor();
		currentApp = appRepository.get(name, vendor);
		if (currentApp == null) {
			generatePathName(name.replaceAll(FileUtils.ILLEGAL_FILENAME_CHARS, "").trim());
			return STATUS_NEW;
		}
		appDirName = currentApp.getPath();
		targetDir = new File(Config.getAppDir(), appDirName);
		return newDesc.compareVersion(currentApp.getVersion());
	}

	private void generatePathName(String name) {
		String appsDir = Config.getAppDir();
		File dir = new File(appsDir, name);
		for (int i = 1; dir.exists(); i++) {
			dir = new File(appsDir, name + "_" + i);
		}
		appDirName = dir.getName();
		targetDir = dir;
	}

	private void downloadJar() throws ConverterException {
		Uri jarUri = Uri.parse(newDesc.getJarUrl());
		if (jarUri.getScheme() == null) {
			String schemeOfJadSource = this.uri.getScheme();
			if ("http".equals(schemeOfJadSource) || "https".equals(schemeOfJadSource)) {
				List<String> pathSegments = uri.getPathSegments();
				StringBuilder path = new StringBuilder(pathSegments.get(0));
				for (int i = 1; i < pathSegments.size() - 1; i++) {
					path.append('/').append(pathSegments.get(i));
				}
				path.append('/').append(jarUri.getPath());
				jarUri = uri.buildUpon().path(path.toString()).build();
			} else {
				jarUri = jarUri.buildUpon().scheme("http").build();
			}
		}
		String url = jarUri.toString();
		KeydroidxLog.d(TAG, "Downloading " + url);
		Exception exception;
		HttpURLConnection connection = null;
		try {
			connection = (HttpURLConnection) new URL(url).openConnection();
			connection.setInstanceFollowRedirects(true);
			connection.setReadTimeout(3 * 60 * 1000);
			connection.setConnectTimeout(15000);
			int code = connection.getResponseCode();
			if (code == HttpURLConnection.HTTP_MOVED_PERM
					|| code == HttpURLConnection.HTTP_MOVED_TEMP) {
				String urlStr = connection.getHeaderField("Location");
				connection.disconnect();
				connection = (HttpURLConnection) new URL(urlStr).openConnection();
				connection.setInstanceFollowRedirects(true);
				connection.setReadTimeout(3 * 60 * 1000);
				connection.setConnectTimeout(15000);
			}
			try (InputStream inputStream = connection.getInputStream();
				 OutputStream outputStream = new FileOutputStream(srcJar)) {
				byte[] buffer = new byte[2048];
				int length;
				while ((length = inputStream.read(buffer)) > 0) {
					outputStream.write(buffer, 0, length);
				}
			}
			connection.disconnect();
			KeydroidxLog.d(TAG, "Download complete");
			return;
		} catch (MalformedURLException e) {
			KeydroidxLog.w(TAG, "download jar failed: bad url failed: " + e.getMessage());
			exception = e;
		} catch (FileNotFoundException e) {
			KeydroidxLog.w(TAG, "download jar failed: not found failed: " + e.getMessage());
			exception = e;
		} catch (IOException e) {
			KeydroidxLog.w(TAG, "download jar failed: io failed: " + e.getMessage());
			exception = e;
		} finally {
			if (connection != null) {
				connection.disconnect();
			}
		}
		deleteTemp();
		throw new ConverterException("Can't download jar", exception);
	}

	void deleteTemp() {
		if (tmpDir != null) {
			FileUtils.deleteDirectory(tmpDir);
		}
	}

	public String getJar() {
		return srcJar == null ? null : srcJar.getAbsolutePath();
	}

	void clearCache() {
		FileUtils.deleteDirectory(cacheDir);
	}

	String getIconPath() {
		return targetDir.getAbsolutePath() + Config.MIDLET_ICON_FILE;
	}

	public AppItem getExistsApp() {
		return currentApp;
	}
}
