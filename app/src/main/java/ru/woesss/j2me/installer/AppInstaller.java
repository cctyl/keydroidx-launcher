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
import com.android.dx.rop.cst.CstType;
import com.android.dx.rop.type.Type;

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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.jar.JarFile;

import io.reactivex.Single;
import io.reactivex.SingleEmitter;
import ru.playsoftware.j2meloader.applist.AppItem;
import ru.playsoftware.j2meloader.appsdb.AppRepository;
import ru.playsoftware.j2meloader.config.Config;
import ru.playsoftware.j2meloader.util.ConverterException;
import ru.playsoftware.j2meloader.util.DexNames;
import ru.playsoftware.j2meloader.util.FileUtils;
import ru.playsoftware.j2meloader.util.ZipUtils;
import ru.woesss.j2me.jar.Descriptor;

public class AppInstaller {
	/** 日志来源标识：类简名，长度须 ≤23 字符（AGENTS.md 统一日志规范，禁止 getSimpleName 取 tag）。 */
	private static final String TAG = "AppInstaller";
	/** 分批转换的工作目录名（位于安装缓存目录下，转换结束即删，不会随 tmpDir 搬进应用目录）。 */
	private static final String DEX_WORK_DIR_NAME = "dex-work";
	/** 批次目录名前缀：workDir/batch1、workDir/batch2…… */
	private static final String BATCH_DIR_PREFIX = "batch";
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

	/** Install app */
	void install(SingleEmitter<Integer> emitter) throws ConverterException, IOException {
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
			return;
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
				return;
			}
		}
		try {
			convertDex();
		} catch (ConverterException e) {
			throw e;
		} catch (Throwable e) {
			throw new ConverterException("Dexing error", e);
		}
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

	/**
	 * 把 JAR 内全部 .class 转成 dex，产物写进 tmpDir：
	 * 先逐条目流式解压到缓存目录下的批次子目录（不整包读入内存），再按累计体积分批、
	 * 每批独立调用一次 dx。dx 的内存峰值只与单批大小相关，因此 1MB 级 JAR 也不会把堆撑爆。
	 * <p>
	 * 只有一批时产物仍是单个 converted.dex（与改造前完全一致）；多批时依次为
	 * converted.dex、converted2.dex、converted3.dex……，主 dex 恒为 converted.dex。
	 */
	private void convertDex() throws ConverterException {
		File workDir = new File(cacheDir, DEX_WORK_DIR_NAME);
		// 上一次失败可能留下解压残留：先清掉，避免与新一批混在一起
		FileUtils.deleteDirectory(workDir);
		if (!workDir.mkdirs() && !workDir.isDirectory()) {
			throw new ConverterException("Can't create directory: '" + workDir + "'");
		}
		deleteStaleDexOutputs();
		try {
			File[] batches = extractClassBatches(workDir);
			KeydroidxLog.d(TAG, "dx 分批转换开始：JAR=" + srcJar.getName() + "，共 " + batches.length
					+ " 批，单批上限 " + Config.DEX_BATCH_MAX_BYTES + " 字节");
			for (int i = 0; i < batches.length; i++) {
				int index = i + 1;
				File output = new File(tmpDir, DexNames.fileName(index));
				long batchSize = sizeOfDirectory(batches[i]);
				try {
					Main.main(new String[]{"--no-optimize", "--core-library",
							"--output=" + output.getAbsolutePath(),
							batches[i].getAbsolutePath()});
				} catch (Throwable e) {
					throw new ConverterException("Dexing error (batch " + index + "/"
							+ batches.length + ")", e);
				}
				KeydroidxLog.d(TAG, "第 " + index + "/" + batches.length + " 批转换完成：输入 "
						+ batchSize + " 字节 -> " + output.getName() + "（" + output.length() + " 字节）");
				// 本批已落盘：删掉本批 class 文件并清空 dx 的静态驻留表，让下一批从干净的堆开始
				FileUtils.deleteDirectory(batches[i]);
				System.gc();
				Type.clearInternTable();
				CstType.clearInternTable();
			}
		} finally {
			FileUtils.deleteDirectory(workDir);
		}
	}

	/**
	 * 解压 JAR 内全部 .class 并按体积分批。
	 *
	 * <p>按 zip 条目顺序逐个流式解压到 {@code workDir/batchN/}（保持包路径），累计到
	 * {@link Config#DEX_BATCH_MAX_BYTES} 就换下一个批次目录；单个 class 超过阈值时它自己独占一批
	 * （文件不可切分）。这样每批能单独喂给 dx，dx 的内存峰值只与单批体积相关，与 JAR 总量解耦。
	 *
	 * @return 按批次顺序排列的批次目录（至少一个）
	 */
	private File[] extractClassBatches(File workDir) throws ConverterException {
		List<File> batches = new ArrayList<>();
		File batchDir = null;
		long batchBytes = 0;
		int classCount = 0;
		int batchClasses = 0;
		ZipFile zip = new ZipFile(srcJar);
		try {
			for (FileHeader header : zip.getFileHeaders()) {
				if (header.isDirectory()) {
					continue;
				}
				String entryName = header.getFileName();
				if (entryName == null || !entryName.endsWith(".class")) {
					continue;
				}
				String relativePath = toSafeRelativePath(entryName);
				if (relativePath == null) {
					KeydroidxLog.w(TAG, "跳过可疑的 JAR 条目: " + entryName);
					continue;
				}
				long size = header.getUncompressedSize();
				if (size < 0) {
					size = 0;
				}
				// 本批装不下这个文件了：先收尾本批（保留已写入的 class），下一个文件开新批
				if (batchDir != null && batchBytes > 0
						&& batchBytes + size > Config.DEX_BATCH_MAX_BYTES) {
					KeydroidxLog.d(TAG, "第 " + batches.size() + " 批打包完成：" + batchClasses
							+ " 个 class，" + batchBytes + " 字节");
					batchDir = null;
				}
				if (batchDir == null) {
					batchDir = new File(workDir, BATCH_DIR_PREFIX + (batches.size() + 1));
					if (!batchDir.mkdirs() && !batchDir.isDirectory()) {
						throw new ConverterException("Can't create directory: '" + batchDir + "'");
					}
					batches.add(batchDir);
					batchBytes = 0;
					batchClasses = 0;
				}
				File output = new File(batchDir, relativePath);
				extractEntry(zip, header, output);
				batchBytes += output.length();
				batchClasses++;
				classCount++;
			}
		} catch (IOException e) {
			throw new ConverterException("Can't extract classes from jar", e);
		}
		if (classCount == 0) {
			throw new ConverterException("JAR 内没有任何 .class 文件: " + srcJar);
		}
		KeydroidxLog.d(TAG, "第 " + batches.size() + " 批打包完成：" + batchClasses
				+ " 个 class，" + batchBytes + " 字节（累计" + classCount + " 个 class）");
		return batches.toArray(new File[0]);
	}

	/** 把 JAR 内单个条目流式拷贝成文件（8KB 缓冲，不整包读入内存）。 */
	private static void extractEntry(ZipFile zip, FileHeader header, File output) throws IOException {
		File parent = output.getParentFile();
		if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
			throw new IOException("Can't create directory: '" + parent + "'");
		}
		try (InputStream input = zip.getInputStream(header);
			 OutputStream out = new FileOutputStream(output)) {
			byte[] buffer = new byte[8192];
			int length;
			while ((length = input.read(buffer)) != -1) {
				out.write(buffer, 0, length);
			}
		}
	}

	/** 归一化 JAR 条目名并拒绝越界路径，防止带 ../ 的条目写到工作目录之外。 */
	private static String toSafeRelativePath(String entryName) {
		String path = entryName.replace('\\', '/');
		while (path.startsWith("/")) {
			path = path.substring(1);
		}
		if (path.isEmpty() || path.equals("..") || path.startsWith("../") || path.contains("/../")) {
			return null;
		}
		return path;
	}

	/**
	 * 清掉 tmpDir 里上一次（失败/中断的）安装遗留的 converted*.dex，
	 * 否则旧的多批产物会被一起 rename 进应用目录，形成多余的 dex。
	 */
	private void deleteStaleDexOutputs() {
		File[] files = tmpDir.listFiles();
		if (files == null) {
			return;
		}
		for (File file : files) {
			if (DexNames.indexOf(file.getName()) > 0) {
				if (!file.delete()) {
					KeydroidxLog.w(TAG, "删除残留 dex 失败: " + file);
				}
			}
		}
	}

	private static long sizeOfDirectory(File dir) {
		long total = 0;
		File[] files = dir.listFiles();
		if (files == null) {
			return 0;
		}
		for (File file : files) {
			total += file.isDirectory() ? sizeOfDirectory(file) : file.length();
		}
		return total;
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
