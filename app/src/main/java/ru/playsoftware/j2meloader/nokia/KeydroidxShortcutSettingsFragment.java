package ru.playsoftware.j2meloader.nokia;
import io.github.cctyl.nokia.common.ui.KeydroidxFontManager;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.sqlite.SQLiteCantOpenDatabaseException;
import android.database.sqlite.SQLiteException;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.sqlite.db.SupportSQLiteProgram;
import androidx.sqlite.db.SupportSQLiteQuery;

import io.github.cctyl.nokia.common.log.KeydroidxLog;
import io.github.cctyl.nokia.common.ui.focus.KeydroidxFocusHost;
import io.github.cctyl.nokia.common.util.KeydroidxDimens;
import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.reactivex.Single;
import io.reactivex.schedulers.Schedulers;
import ru.playsoftware.j2meloader.R;
import ru.playsoftware.j2meloader.applist.AppItem;
import ru.playsoftware.j2meloader.appsdb.AppDatabase;
import ru.playsoftware.j2meloader.appsdb.AppItemDao;
import ru.playsoftware.j2meloader.config.Config;
import ru.playsoftware.j2meloader.nokia.iconpack.KeydroidxIconResolver;
import ru.playsoftware.j2meloader.util.FileUtils;

/**
 * 快捷栏应用选择界面。展示所有可选应用（安卓 + J2ME），多选后保存。
 * 支持方向键导航，SELECT 切换选中状态，左软键保存，右软键返回。
 */
public class KeydroidxShortcutSettingsFragment extends KeydroidxListPageFragment {
	private static final String TAG = "ShortcutSettings";

	/**
	 * 缓存的应用上下文：异步加载在 IO 线程执行，页面退出后 requireActivity() 会抛
	 * IllegalStateException("not attached")，IO 路径一律使用该上下文。
	 */
	private Context appContext;

	@Override
	public void onAttach(@NonNull Context context) {
		super.onAttach(context);
		appContext = context.getApplicationContext();
	}

	private LinearLayout appListLayout;
	private final List<KeydroidxAppItem> allApps = new ArrayList<>();
	// 已选应用：key("type:appKey") -> ShortcutApp。以已保存列表为基准做增删，
	// 避免"取消一个"时基于 allApps 重建导致未匹配项（J2ME / 已卸载应用）被静默丢弃。
	private final Map<String, ShortcutApp> selectedMap = new LinkedHashMap<>();
	private KeydroidxSettingsStorage settingsStorage;
	private TextView tvSelectedCount;
	/** J2ME 应用列表是否读取失败（工作目录不可写等原因）。true 时列表顶部给一行灰色提示。 */
	private volatile boolean j2meLoadFailed;

	@Override
	protected int getLayoutRes() {
		return R.layout.fragment_keydroidx_shortcut_settings;
	}

	@Override
	protected void onPageCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
		settingsStorage = new KeydroidxSettingsStorage(requireContext());
		appListLayout = view.findViewById(R.id.appListLayout);
		listScroll = view.findViewById(R.id.appScroll);
		tvSelectedCount = view.findViewById(R.id.tvSelectedCount);
		constrainScrollHeight(view, listScroll);

		// 加载已选中的应用（以已保存列表为基准，避免构建列表不完整时丢失）
		// 安卓应用统一以"包名"作为 key（而非 pkg/className），因为默认快捷栏生成
		// 短信/拨号等 action_ 应用时解析出的 Activity，与设置页 queryIntentActivities
		// 遍历出的 LAUNCHER Activity 常常不一致（如短信：默认 LaunchConversationActivity，
		// 列表 ConversationListActivity）。若用完整 className 作 key，取消勾选会误判"未选中"
		// 反而把应用重新加回，表现为"设置页显示未勾选但桌面仍展示"。统一包名即可消歧。
		List<ShortcutApp> current = settingsStorage.getShortcutApps();
		for (ShortcutApp app : current) {
			String key = app.type == ShortcutApp.TYPE_ANDROID
					? makeKey(ShortcutApp.TYPE_ANDROID, pkgOfAppKey(app.appKey))
					: makeKey(app.type, app.appKey);
			selectedMap.put(key, app);
		}
		KeydroidxLog.i(TAG, "已加载 " + selectedMap.size() + " 个已选应用");

		// 异步加载应用列表
		loadAppsAsync();

		KeydroidxLog.i(TAG, "快捷栏设置初始化完成");
	}

	// ---- 异步加载应用 ----

	private void loadAppsAsync() {
		Single.fromCallable(() -> {
					List<KeydroidxAppItem> result = new ArrayList<>();
					loadAndroidApps(result);
					loadJ2meApps(result);
					return result;
				})
				.subscribeOn(Schedulers.io())
				.observeOn(io.reactivex.android.schedulers.AndroidSchedulers.mainThread())
				.subscribe(
						apps -> {
							if (!isAdded()) return; // 结果返回前页面已退出，丢弃，避免 buildAppList() 里 requireContext() 崩溃
							allApps.clear();
							allApps.addAll(apps);
							buildAppList();
							KeydroidxLog.i(TAG, "应用列表加载完成：共 " + apps.size() + " 个（安卓 + J2ME）");
						},
						error -> {
							KeydroidxLog.w(TAG, "加载应用列表失败", error);
							if (!isAdded()) return; // 同上：detach 后 buildAppList/requireActivity 会再次抛异常
							// 降级：至少加载安卓应用
							allApps.clear();
							loadAndroidApps(allApps);
							buildAppList();
						}
				);
	}

	/** 加载安卓可启动应用 */
	private void loadAndroidApps(List<KeydroidxAppItem> out) {
		PackageManager pm = appContext.getPackageManager();
		Intent main = new Intent(Intent.ACTION_MAIN, null);
		main.addCategory(Intent.CATEGORY_LAUNCHER);
		// flags=0：只枚举已安装且已启用的可启动组件，不混入停用组件/卸载残留包
		List<ResolveInfo> list = pm.queryIntentActivities(main, 0);
		String selfPkg = appContext.getPackageName();
		// 同包多 launcher 入口（如系统相机/短信注册了多个 Activity）按包名去重，只保留第一个，
		// 避免同一个应用在快捷栏列表里出现多项、被重复加入快捷栏
		Set<String> seenPkgs = new HashSet<>();

		for (ResolveInfo ri : list) {
			ActivityInfo ai = ri.activityInfo;
			if (ai == null) continue;
			boolean appEnabled = ai.applicationInfo == null || ai.applicationInfo.enabled;
			boolean compEnabled = ai.enabled && appEnabled;
			KeydroidxLog.d(TAG, "枚举入口: " + ai.packageName + "/" + ai.name
					+ " enabled=" + compEnabled
					+ " (componentEnabled=" + ai.enabled
					+ ", appEnabled=" + appEnabled + ")");
			if (ai.packageName.equals(selfPkg)) continue;
			if (!seenPkgs.add(ai.packageName)) {
				KeydroidxLog.d(TAG, "同包多入口去重: " + ai.packageName + "/" + ai.name
						+ " (首个入口已选中)");
				continue;
			}
			KeydroidxLog.d(TAG, "选中入口: " + ai.packageName + "/" + ai.name
					+ " enabled=" + compEnabled);

			CharSequence labelCs = ri.loadLabel(pm);
			String label = (labelCs != null && labelCs.length() > 0) ? labelCs.toString() : ai.name;
			Drawable icon = ri.loadIcon(pm);
			Intent launch = new Intent(Intent.ACTION_MAIN);
			launch.addCategory(Intent.CATEGORY_LAUNCHER);
			launch.setClassName(ai.packageName, ai.name);
			launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);

			String appKey = ai.packageName + "/" + ai.name;
			KeydroidxAppItem item = new KeydroidxAppItem(KeydroidxAppItem.TYPE_APP, label, icon, launch);
			// 覆盖 label 用于 key 映射
			out.add(item);
		}

		KeydroidxLog.i(TAG, "加载安卓应用: " + out.size() + " 个");
	}

	/**
	 * 加载 J2ME 已安装的应用。
	 * <p>
	 * 失败一律在本方法内降级处理（列表少 J2ME 项 + 顶部提示一行），绝不向上抛异常，
	 * 以保证安卓应用列表始终可用。
	 */
	private void loadJ2meApps(List<KeydroidxAppItem> out) {
		String emulatorDir = Config.getEmulatorDir();
		File dir = new File(emulatorDir);
		File dbFile = new File(dir, "J2ME-apps.db");

		// 与 AppRepository.ensureReady() 同一套判定：存储权限按设计是首次使用相关功能时才申请，
		// 此时工作目录不可写，SQLite 连 WAL/journal 都建不出来（SQLITE_CANTOPEN），先跳过、别去开库。
		// 这里刻意不复用 FileUtils.initWorkDir()：它会顺带补建 shaders/ 与 .nomedia，
		// 对「只是读一下应用列表」的调用方副作用过大。
		if ((!dir.isDirectory() && !dir.mkdirs()) || !dir.canWrite()) {
			j2meLoadFailed = true;
			KeydroidxLog.w(TAG, "工作目录暂不可写，跳过 J2ME 应用加载: " + buildDiagInfo(dir, dbFile));
			return;
		}

		if (!dbFile.exists()) {
			KeydroidxLog.i(TAG, "J2ME 数据库不存在，跳过 JAR 应用加载");
			return;
		}

		AppDatabase db = null;
		try {
			db = AppDatabase.open(appContext, emulatorDir);
			AppItemDao dao = db.appItemDao();
			List<AppItem> j2meApps = dao.getAllSingle(new SimpleSortQuery()).blockingGet();

			for (AppItem app : j2meApps) {
				String label = app.getTitle();
				Drawable icon = null;
				String iconPath = app.getImagePathExt();
				if (iconPath != null) {
					try {
						icon = Drawable.createFromPath(iconPath);
					} catch (Exception e) {
						KeydroidxLog.w(TAG, "加载 J2ME 图标失败: " + iconPath);
					}
				}
				// 使用 pathExt 作为唯一标识
				String appKey = app.getPathExt();
				KeydroidxAppItem item = new KeydroidxAppItem(KeydroidxAppItem.TYPE_BOX, label, icon, null);
				// 劫持 launchIntent 的 component 来存储 J2ME 信息（临时代码结构）
				// 用一个特殊 Intent 来携带 J2ME 数据
				Intent placeholder = new Intent();
				placeholder.setClassName(appContext.getPackageName(),
						"j2me:" + label + ":" + app.getPathExt());
				item.launchIntent = placeholder;
				out.add(item);
			}

			KeydroidxLog.i(TAG, "加载 J2ME 应用: " + j2meApps.size() + " 个");
		} catch (Exception e) {
			j2meLoadFailed = true;
			if (isEnvironmentFailure(e, dir)) {
				// 外部存储不可写/权限不足导致打不开库：预期内的环境问题 → w（不落盘、不触发自动上报）
				KeydroidxLog.w(TAG, "加载 J2ME 应用失败（工作目录不可用）: " + buildDiagInfo(dir, dbFile), e);
			} else {
				KeydroidxLog.e(TAG, "加载 J2ME 应用失败", e);
			}
		} finally {
			// 任何路径（含上面各分支抛异常）都必须释放 Room 实例，否则连接池泄漏
			if (db != null) {
				try {
					db.close();
				} catch (Exception e) {
					KeydroidxLog.w(TAG, "关闭 J2ME 数据库失败", e);
				}
			}
		}
	}

	/**
	 * 是否属于「环境类」失败——外部存储不可写 / 无存储权限导致 SQLite 打不开库。
	 * 这类问题与代码无关且预期内，按日志规范记 w；其余（schema 不符、数据损坏等）属程序缺陷，记 e。
	 */
	private static boolean isEnvironmentFailure(Exception e, File dir) {
		if (e instanceof SQLiteCantOpenDatabaseException) {
			return true;
		}
		// 目录不可写时，任何 SQLite 异常都可归因为环境问题（只读外部存储、权限不足等）
		return e instanceof SQLiteException && !dir.canWrite();
	}

	/**
	 * 失败路径专用：拼一行环境诊断信息，便于下次同类自动上报直接判定根因。
	 * 全部为 stat 级调用（无额外 I/O），只在失败时执行一次。
	 */
	private String buildDiagInfo(File dir, File dbFile) {
		String writePerm;
		Context ctx = getContext();
		if (ctx == null) {
			writePerm = "未知(页面已销毁)";
		} else {
			writePerm = ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE)
					== PackageManager.PERMISSION_GRANTED ? "已授予" : "未授予";
		}
		return "sdk=" + Build.VERSION.SDK_INT
				+ " legacyStorage=" + FileUtils.isExternalStorageLegacy()
				+ " writePerm=" + writePerm
				+ " dir=" + dir.getAbsolutePath()
				+ "[isDir=" + dir.isDirectory() + ",canWrite=" + dir.canWrite() + "]"
				+ " dbFile=J2ME-apps.db[exists=" + dbFile.exists()
				+ ",canRead=" + dbFile.canRead()
				+ ",canWrite=" + dbFile.canWrite()
				+ ",len=" + dbFile.length() + "]";
	}

	/** Simple SupportSQLiteQuery for "SELECT * FROM apps ORDER BY title" */
	private static class SimpleSortQuery implements SupportSQLiteQuery {
		@Override
		public String getSql() {
			return "SELECT * FROM apps ORDER BY title ASC";
		}

		@Override
		public void bindTo(SupportSQLiteProgram statement) {}

		@Override
		public int getArgCount() { return 0; }
	}

	// ---- 构建应用列表 UI ----

	private void buildAppList() {
		if (appListLayout == null) return;
		appListLayout.removeAllViews();

		// J2ME 列表读取失败（工作目录不可写/权限不足等）时给一行灰色说明。
		// 该行不写入 itemViews，因此不参与方向键导航、也不会被勾选，安卓应用照常可选。
		if (j2meLoadFailed) {
			TextView hint = new TextView(requireContext());
			hint.setText("J2ME 应用读取失败");
			hint.setTextColor(0xFFAAAAAA);
			KeydroidxFontManager.textSize(hint, 12);
			hint.setGravity(Gravity.CENTER);
			hint.setPadding(0, KeydroidxDimens.dp(getResources(), 6), 0, KeydroidxDimens.dp(getResources(), 6));
			// 含文字的行禁止写死行高（大字号/点阵字体行盒会放大），统一 WRAP_CONTENT
			hint.setLayoutParams(new LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
			appListLayout.addView(hint);
		}

		if (allApps.isEmpty()) {
			TextView empty = new TextView(requireContext());
			empty.setText("未找到可添加的应用");
			empty.setTextColor(0xFFAAAAAA);
			KeydroidxFontManager.textSize(empty, 12);
			empty.setGravity(Gravity.CENTER);
			empty.setPadding(0, KeydroidxDimens.dp(getResources(), 20), 0, 0);
			appListLayout.addView(empty);
			itemViews = new View[0];
			updateCountText();
			return;
		}

		itemViews = new View[allApps.size()];
		for (int i = 0; i < allApps.size(); i++) {
			KeydroidxAppItem app = allApps.get(i);
			String key = makeKeyForItem(app);

			LinearLayout row = new LinearLayout(requireContext());
			row.setOrientation(LinearLayout.HORIZONTAL);
			row.setGravity(Gravity.CENTER_VERTICAL);
			// 高度 WRAP_CONTENT + minHeight：大字号/点阵字体行盒放大后固定行高会裁掉文字
			row.setLayoutParams(new LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
			row.setMinimumHeight(KeydroidxDimens.dp(getResources(), 38));
			row.setPadding(KeydroidxDimens.dp(getResources(), 8), KeydroidxDimens.dp(getResources(), 3), KeydroidxDimens.dp(getResources(), 8), KeydroidxDimens.dp(getResources(), 3));
			row.setClickable(true);


			// 图标：优先图标包解析结果（单应用覆盖 → 全局图标包；未命中用应用原图标）
			Drawable listIcon = app.icon;
			if (app.launchIntent != null && app.launchIntent.getComponent() != null
					&& !key.startsWith(ShortcutApp.TYPE_J2ME + ":")) {
				try {
					Drawable packIcon = KeydroidxIconResolver.resolvePackIcon(requireContext(),
							app.launchIntent.getComponent().getPackageName(),
							app.launchIntent.getComponent(), app.label);
					if (packIcon != null) listIcon = packIcon;
				} catch (Exception ignored) {
					KeydroidxLog.w(TAG, "解析图标包图标失败: " + ignored.getMessage());
				}
			}
			// 选中/未选中标记。
			// 与「快捷开关」设置页保持一致：复选框统一放在行首，且用 WRAP_CONTENT 自适应宽度
			// ——原先固定在右侧并 setWidth(24dp)，14 号字的 "[✓]" 宽于 24dp 被截断显示不全。
			TextView tvCheck = new TextView(requireContext());
			tvCheck.setLayoutParams(new LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
			KeydroidxFontManager.textSize(tvCheck, 12);
			applyCheckState(tvCheck, key);
			tvCheck.setTag("check_" + i);
			row.addView(tvCheck);

			ImageView iv = new ImageView(requireContext());
			iv.setLayoutParams(new LinearLayout.LayoutParams(KeydroidxDimens.dp(getResources(), 24), KeydroidxDimens.dp(getResources(), 24)));
			if (listIcon != null) {
				iv.setImageDrawable(listIcon);
			} else {
				try {
					iv.setImageDrawable(ContextCompat.getDrawable(requireContext(), R.mipmap.ic_launcher));
				} catch (Exception ignored) {
					KeydroidxLog.w(TAG, "setImageDrawable failed: " + ignored.getMessage());
				}
			}
			row.addView(iv);

			// 间距
			View space = new View(requireContext());
			space.setLayoutParams(new LinearLayout.LayoutParams(KeydroidxDimens.dp(getResources(), 8), 1));
			row.addView(space);

			// 应用名
			TextView tv = new TextView(requireContext());
			tv.setLayoutParams(new LinearLayout.LayoutParams(
					0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
			tv.setText(app.label);
			tv.setTextColor(0xFFFFFFFF);
			KeydroidxFontManager.textSize(tv, 12);
			tv.setSingleLine(true);
			tv.setEllipsize(TextUtils.TruncateAt.END);
			row.addView(tv);

			row.setTag(key);
			final int index = i;
			row.setOnClickListener(v -> {
				setFocusIndex(index);
				toggleSelection(index);
			});

			appListLayout.addView(row);
			itemViews[i] = row;
		}

		updateCountText();
		setFocusIndex(0);
	}

	/**
	 * 刷新单个复选框的显示（勾选态 / 未勾选态）。
	 * 构建列表与切换选中都走这里，保证两处样式不会各写一份而失同步。
	 * 文案末尾的空格用于与后面的应用图标留出间隔（与「快捷开关」页一致）。
	 */
	private void applyCheckState(TextView check, String key) {
		if (check == null) return;
		boolean selected = selectedMap.containsKey(key);
		check.setText(selected ? "[✓] " : "[ ] ");
		check.setTextColor(selected ? 0xFF00FF66 : 0xFF888888);
	}

	private String makeKeyForItem(KeydroidxAppItem app) {
		if (app.launchIntent != null && app.launchIntent.getComponent() != null) {
			String cls = app.launchIntent.getComponent().getClassName();
			if (cls != null && cls.startsWith("j2me:")) {
				// 与 ShortcutApp.appKey(pathExt) 保持一致：1:pathExt，
				// 避免与已保存 key(1:pathExt) 不一致导致已选 J2ME 应用丢失
				String[] parts = cls.split(":", 3);
				return ShortcutApp.TYPE_J2ME + ":" + (parts.length > 2 ? parts[2] : cls);
			}
		// 安卓应用只用"包名"作为 key，忽略 Activity className。
		// 默认快捷栏生成短信/拨号等 action_ 应用时解析出的 Activity，
		// 与设置页 queryIntentActivities 遍历出的 LAUNCHER Activity 常常不一致
		// （如短信：默认 LaunchConversationActivity，列表 ConversationListActivity）。
		// 若用完整 className 作 key，取消勾选会误判"未选中"反而把应用重新加回，
		// 表现为"设置页显示未勾选但桌面仍展示"。统一包名即可消歧。
		return ShortcutApp.TYPE_ANDROID + ":"
				+ app.launchIntent.getComponent().getPackageName();
	}
		return "unknown:" + app.label;
	}

	private static String makeKey(int type, String appKey) {
		return type + ":" + appKey;
	}

	/** 从已保存的 appKey(pkg/className) 中取包名，用于与设置页列表按包名匹配 */
	private static String pkgOfAppKey(String appKey) {
		if (appKey == null) return "";
		int slash = appKey.indexOf('/');
		return slash > 0 ? appKey.substring(0, slash) : appKey;
	}

	private void toggleSelection(int index) {
		if (index < 0 || index >= allApps.size()) return;
		KeydroidxAppItem app = allApps.get(index);
		String key = makeKeyForItem(app);

		if (selectedMap.containsKey(key)) {
			selectedMap.remove(key);
			KeydroidxLog.d(TAG, "取消选中: " + app.label);
		} else {
			ShortcutApp sa = buildShortcutApp(app);
			if (sa == null) {
				KeydroidxLog.w(TAG, "无法构造快捷项，忽略: " + app.label);
				return;
			}
			selectedMap.put(key, sa);
			KeydroidxLog.d(TAG, "选中: " + app.label);
		}

		// 刷新当前行的勾选标记
		if (itemViews != null && index < itemViews.length && itemViews[index] != null) {
			View row = itemViews[index];
			TextView check = row.findViewWithTag("check_" + index);
			if (check != null) {
				applyCheckState(check, key);
			}
		}
		updateCountText();
		// 即时持久化，无需再按保存
		persistSelection();
	}

	private void updateCountText() {
		if (tvSelectedCount != null) {
			tvSelectedCount.setText("已选 " + selectedMap.size() + " / " + allApps.size() + " 项");
		}
	}

	// ---- 保存选择 ----

	/** 仅持久化，不退出页面 */
	private void persistSelection() {
		// 直接基于已选 Map 写回，仅增删用户实际操作的项；
		// 不再遍历 allApps 重建，避免 key 不匹配 / 列表未加载完整的项被静默丢弃
		List<ShortcutApp> result = new ArrayList<>(selectedMap.values());
		settingsStorage.setShortcutApps(result);
		KeydroidxLog.i(TAG, "即时保存 " + result.size() + " 个快捷栏应用");
	}

	/** 根据列表项构造可持久化的 ShortcutApp；无法构造时返回 null */
	private ShortcutApp buildShortcutApp(KeydroidxAppItem app) {
		if (app.launchIntent == null || app.launchIntent.getComponent() == null) {
			return null;
		}
		String cls = app.launchIntent.getComponent().getClassName();
		if (cls != null && cls.startsWith("j2me:")) {
			String[] parts = cls.split(":", 3);
			String j2meLabel = parts.length > 1 ? parts[1] : app.label;
			String j2mePath = parts.length > 2 ? parts[2] : "";
			String iconPathStr = null;
			String imgPath = Config.getAppDir() + new File(j2mePath).getName() + "/icon.png";
			if (new File(imgPath).exists()) {
				iconPathStr = imgPath;
			}
			return new ShortcutApp(ShortcutApp.TYPE_J2ME, j2meLabel, j2mePath, iconPathStr);
		} else {
			Intent launch = new Intent(Intent.ACTION_MAIN);
			launch.addCategory(Intent.CATEGORY_LAUNCHER);
			launch.setClassName(
					app.launchIntent.getComponent().getPackageName(),
					app.launchIntent.getComponent().getClassName());
			launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
			String appKey = app.launchIntent.getComponent().getPackageName()
					+ "/" + app.launchIntent.getComponent().getClassName();
			return new ShortcutApp(ShortcutApp.TYPE_ANDROID, app.label, appKey, launch);
		}
	}

	/** 保存并返回上一级（左软键行为） */
	private void saveAndExit() {
		persistSelection();
		((KeydroidxDesktopActivity) requireActivity()).exitCurrent();
	}

	// ---- KeydroidxFocusHost ----

	@Override
	public boolean onSelect() {
		if (focusIndex >= 0 && focusIndex < allApps.size()) {
			toggleSelection(focusIndex);
		}
		return true;
	}

	@Override
	public boolean onSoftLeft() {
		return false;
	}

	@Override
	public boolean onSoftRight() {
		KeydroidxLog.i(TAG, "右软键：不保存返回");
		((KeydroidxDesktopActivity) requireActivity()).exitCurrent();
		return true;
	}

	@Override
	public boolean onBack() {
		((KeydroidxDesktopActivity) requireActivity()).exitCurrent();
		return true;
	}

	// ---- KeydroidxPage 接口（底部菜单栏声明，由 host.refreshPageBar() 装配） ----

	@Override
	public String getPageTitle() {
		return "快捷栏设置";
	}

	@Override
	public String getSoftLeftText() {
		return null;
	}

	@Override
	public String getSoftRightText() {
		return "返回";
	}

	// ---- 焦点管理 ----



}
