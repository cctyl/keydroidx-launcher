package ru.playsoftware.j2meloader.nokia;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.preference.PreferenceManager;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import io.github.cctyl.nokia.common.log.KeydroidxLog;
import ru.playsoftware.j2meloader.settings.KeyMapperActivity;
import ru.playsoftware.j2meloader.util.Constants;
import io.github.cctyl.nokia.common.model.KeydroidxKeyAction;
import io.github.cctyl.nokia.common.ui.KeydroidxFontManager;
import io.github.cctyl.nokia.common.ui.KeydroidxIcons;
import io.github.cctyl.nokia.common.ui.KeydroidxTextInputFragment;
import io.github.cctyl.nokia.common.ui.KeydroidxTheme;
import io.github.cctyl.nokia.common.ui.focus.KeydroidxFocusHost;
import io.github.cctyl.nokia.common.ui.page.KeydroidxPage;
import io.github.cctyl.nokia.common.ui.page.KeydroidxPageHost;
import io.github.cctyl.nokia.common.util.KeydroidxDimens;

import ru.playsoftware.j2meloader.R;
import ru.playsoftware.j2meloader.config.Config;
import ru.playsoftware.j2meloader.config.Profile;
import ru.playsoftware.j2meloader.config.ProfileModel;
import ru.playsoftware.j2meloader.config.ProfilesManager;
import ru.playsoftware.j2meloader.config.ShaderInfo;
import ru.playsoftware.j2meloader.util.FileUtils;
import ru.playsoftware.j2meloader.util.MidletStateStore;

/**
 * JAR 设置（按键机版）—— 同时承载「全局设置」与「单个 JAR 应用设置」两种形态。
 * <p>
 * 两种形态的界面结构完全一致，差别只在「改哪份配置」：
 * <ul>
 *   <li><b>全局</b>：目标目录 = {@code templates/nokia_global}（{@link KeydroidxGlobalProfile#PROFILE_NAME}），
 *       标题「JAR 全局设置」，由百宝箱「JAR 全局设置」入口打开；</li>
 *   <li><b>单个 JAR</b>：目标目录 = {@code configs/<jar 目录名>}，标题为应用名，
 *       由百宝箱某应用的「选项 → 设置」打开（{@link #openForApp}）。</li>
 * </ul>
 * 因此本类内部只用 {@link #configDir} 区分目标，其余行/页逻辑共用一套。
 * <p>
 * 按设计原型 {@code prototypes/jar-global-settings-v2-full.html} 实现，本 Activity 内部
 * 维护「页面栈」：主列表 → 分组二级页 →（后续）三级子页，返回键逐级回退。
 * 与旧版 {@code ConfigActivity}（触屏表单）并存：主列表末行「原版设置界面」可进入旧界面，
 * 两者读写同一份 config.json。
 * <p>
 * 主题与桌面同源：{@link KeydroidxTheme#createBackgroundDrawable} 渐变 + 壁纸层、
 * {@link KeydroidxTheme#createSoftKeyDrawable} 底栏、{@link StatusBarController} 顶栏。
 * <p>
 * 按键语义：UP/DOWN 移焦点（循环）；CENTER 进入/切换/编辑；LEFT/RIGHT 调数值；
 * 左软键说明（当前行长文案）；右软键/BACK 返回上一级。
 */
public class KeydroidxJarGlobalSettingsActivity extends KeydroidxCompatBaseActivity
		implements KeydroidxPageHost {

	private static final String TAG = "JarGlobalSettings";

	/** 目标形态：全局设置（{@code templates/nokia_global}）。 */
	private static final int MODE_GLOBAL = 0;
	/** 目标形态：单个 JAR 应用设置（{@code configs/<jar 目录名>}）。 */
	private static final int MODE_APP = 1;

	/** 单应用形态标记（true = 编辑某个 JAR 的配置，缺省 = 全局配置）。 */
	private static final String EXTRA_MODE_APP = "jar_settings_app_mode";
	/** 单应用形态：应用名。 */
	private static final String EXTRA_APP_TITLE = "jar_settings_app_title";
	/** 单应用形态：应用转换后目录的绝对路径（用于推算 configs/data 目录）。 */
	private static final String EXTRA_APP_DIR = "jar_settings_app_dir";

	/** 主列表分组（与行序一一对应）。 */
	private static final String[] GROUP_TITLES = {"屏幕与显示", "字体", "按键与输入", "系统属性"};
	private static final String[] GROUP_ICONS = {
			KeydroidxIcons.ICON_DISPLAY, KeydroidxIcons.ICON_FONT,
			KeydroidxIcons.ICON_KEYPAD, KeydroidxIcons.ICON_SYSTEM};
	private static final String[] GROUP_SUBTITLES_FALLBACK = {
			"虚拟屏 / 缩放 / 图形 / FPS",
			"字号三档 / 预设 / 抗锯齿",
			"触摸 / 按键布局 / 虚拟键盘",
			"编码 / microedition 属性"};

	/** 聚焦行配色（高亮底上的反白；非聚焦行取主题 textColor/subTextColor）。 */
	private static final int COLOR_NAME_FOCUS = 0xFFFFFFFF;
	private static final int COLOR_SUB_FOCUS = 0xFFFFD0D9;

	/** 保持长宽比时锁定的宽高比（高/宽），与旧界面 ResolutionAutoFill 一致：开启瞬间锁定。 */
	private float aspectRatio;

	/**
	 * 当前是否处于数字编辑页：为 true 时由本 Activity 直接编辑 EditText（数字/退格/光标），
	 * 绕过 OEM 输入法对物理数字键的 T9 转换（设备实测搜狗 IoT 会把 300 转成符号）。
	 */
	private boolean numericEditing;

	/** 当前是否处于 HEX 颜色编辑页（允许 A-F 字母直编辑，同样绕过 IME）。 */
	private boolean hexEditing;

	/** 是否在着色器调节页：LSK=确定、RSK=取消（取消恢复进入前的参数值）。 */
	private boolean shaderTuning;
	private float[] shaderTuneBackup;

	// 加载/保存配置文件（对应旧界面 LoadProfileDialog / SaveProfileDialog 的选项）
	private boolean loadConfigChecked = true;
	private boolean loadKeyboardChecked = true;
	private String saveProfileName = "";
	private boolean saveConfigChecked = true;
	private boolean saveKeyboardChecked = true;
	private boolean saveDefaultChecked;

	private KeydroidxKeyBinding keyBinding;
	/** 最近一次被本层消费（DOWN）的 keyCode，用于吞掉配对的 UP / REPEAT。 */
	private int lastHandledDownKeyCode = KeyEvent.KEYCODE_UNKNOWN;

	private StatusBarController statusBarController;
	private boolean resumedFlag = false;
	private KeydroidxTheme.ThemeDef theme;

	/** 全局 profile（修改即时作用于内存；退出/切后台时 onPause 统一落盘，与旧界面一致）。 */
	private ProfileModel params;
	private File configDir;

	// ---- 目标形态（全局 / 单个 JAR） ----
	/** {@link #MODE_GLOBAL} 或 {@link #MODE_APP}。 */
	private int targetMode = MODE_GLOBAL;
	/** 单个 JAR 形态：应用名（页面标题）；全局形态为 null。 */
	private String appTitle;
	/** 单个 JAR 形态：应用数据目录（configs 同级 data 目录），用于「清除数据」。 */
	private File appDataDir;

	private ScrollView listScroll;
	private final List<RowViews> rowViews = new ArrayList<>();
	private final List<PageState> pageStack = new ArrayList<>();
	private Page currentPage;
	private int focusIndex = -1;
	private View selectedView;

	// ============================
	// 页面 / 行模型
	// ============================

	/** 页面重建函数：值/联动行随配置变化时用它重新生成，保证显示最新状态。 */
	private interface PageBuilder {
		Page build();
	}

	/** 一屏可纵向滚动的列表页。 */
	private static class Page {
		final String title;
		final List<Row> rows;
		final PageBuilder builder;
		/** 该页是否有行级长说明：只有 true 的页面，左软键才显示「说明」。 */
		final boolean showHelp;

		Page(String title, List<Row> rows, PageBuilder builder) {
			this(title, rows, builder, false);
		}

		Page(String title, List<Row> rows, PageBuilder builder, boolean showHelp) {
			this.title = title;
			this.rows = rows;
			this.builder = builder;
			this.showHelp = showHelp;
		}
	}

	/** 页面栈条目：返回时恢复上一页与其焦点。 */
	private static class PageState {
		final Page page;
		final int focus;

		PageState(Page page, int focus) {
			this.page = page;
			this.focus = focus;
		}
	}

	// 轻量函数式接口：minSdk 19 下不可用 java.util.function（需 API 24 / desugaring）

	/** 动态文本提供者（副行/数值随配置实时变化）。 */
	private interface TextProvider {
		String get();
	}

	/** 开关状态提供者。 */
	private interface StateProvider {
		boolean get();
	}

	/** 数值步进回调（-1 / +1）。 */
	private interface StepHandler {
		void step(int delta);
	}

	/** 单选回调（返回选中下标）。 */
	private interface PickHandler {
		void pick(int value);
	}

	/**
	 * 列表行定义。三种类型：
	 * NAV（右箭头，CENTER 进入）、TOGGLE（行内开关，CENTER/点击切换）、
	 * VALUE（‹ 值 ›，LEFT/RIGHT 步进，CENTER 数字编辑）。
	 */
	private static class Row {
		static final int NAV = 0;
		static final int TOGGLE = 1;
		static final int VALUE = 2;
		static final int INFO = 3;

		int type;
		String icon;
		String title;
		TextProvider subtitle;
		TextProvider value;
		StateProvider checked;
		Runnable action;
		StepHandler step;
		int minHeightDp = 34;
		/** 是否在行尾显示「>」：只有真正进入下一级的行才显示，执行型行必须关闭。 */
		boolean showArrow = true;
		/** 光标停在本行时左软键的文案与动作（null 表示沿用页面默认，如「说明」）。 */
		String leftSoftText;
		Runnable leftSoftAction;

		static Row nav(String icon, String title, TextProvider subtitle, Runnable action) {
			Row r = new Row();
			r.type = NAV;
			r.icon = icon;
			r.title = title;
			r.subtitle = subtitle;
			r.action = action;
			return r;
		}

		static Row toggle(String title, TextProvider subtitle,
				StateProvider checked, Runnable action) {
			Row r = new Row();
			r.type = TOGGLE;
			r.title = title;
			r.subtitle = subtitle;
			r.checked = checked;
			r.action = action;
			return r;
		}

		static Row value(String title, TextProvider subtitle, TextProvider value,
				StepHandler step, Runnable center) {
			Row r = new Row();
			r.type = VALUE;
			r.title = title;
			r.subtitle = subtitle;
			r.value = value;
			r.step = step;
			r.action = center;
			return r;
		}

		/** 只读展示行（无右控件、按下无动作），如宽高比例。 */
		static Row info(String title, TextProvider subtitle) {
			Row r = new Row();
			r.type = INFO;
			r.title = title;
			r.subtitle = subtitle;
			return r;
		}
	}

	/** 行视图引用集合（焦点反色时统一处理）。 */
	private static class RowViews {
		Row def;
		View root;
		ImageView icon;
		TextView name;
		TextView sub;
		TextView arrow;
		TextView value;
		TextView leftArrow;
		TextView rightArrow;
		View toggle;
	}

	// ============================
	// 入口（全局 / 单个 JAR）
	// ============================

	/**
	 * 打开某个 JAR 应用的设置（按键机版）。
	 *
	 * @param name 应用名（页面标题与各摘要行使用）
	 * @param path 应用的 {@code pathExt}（转换后目录，形如 {@code .../converted/<name>/<dex>}），
	 *             与 {@link Config#startApp} 一致：configDir = 上级的上级 + {@code /configs/<目录名>}
	 */
	public static void openForApp(Context context, String name, String path) {
		File appDir = path == null ? null : new File(path);
		File parent = appDir == null ? null : appDir.getParentFile();
		File workDir = parent == null ? null : parent.getParentFile();
		if (appDir == null || workDir == null) {
			KeydroidxLog.w(TAG, "openForApp: 无法定位工作目录, name=" + name + " path=" + path);
			Toast.makeText(context, "无法定位该应用的配置目录", Toast.LENGTH_SHORT).show();
			return;
		}
		Intent intent = new Intent(context, KeydroidxJarGlobalSettingsActivity.class);
		intent.putExtra(EXTRA_MODE_APP, true);
		intent.putExtra(EXTRA_APP_TITLE, name);
		intent.putExtra(EXTRA_APP_DIR, appDir.getAbsolutePath());
		context.startActivity(intent);
	}

	/** 解析 Intent 里的目标形态与目录（缺省即全局设置）。 */
	private void resolveTarget() {
		Intent intent = getIntent();
		if (intent != null && intent.getBooleanExtra(EXTRA_MODE_APP, false)) {
			targetMode = MODE_APP;
			appTitle = intent.getStringExtra(EXTRA_APP_TITLE);
			String appPath = intent.getStringExtra(EXTRA_APP_DIR);
			if (appPath != null) {
				File appDir = new File(appPath);
				File converted = appDir.getParentFile();
				File workDir = converted == null ? null : converted.getParentFile();
				if (workDir != null) {
					configDir = new File(workDir + Config.MIDLET_CONFIGS_DIR + appDir.getName());
					appDataDir = new File(workDir + Config.MIDLET_DATA_DIR + appDir.getName());
				}
			}
			if (configDir == null) {
				KeydroidxLog.w(TAG, "resolveTarget: 单应用形态目录解析失败，退回全局");
				targetMode = MODE_GLOBAL;
				appTitle = null;
			}
		}
		if (targetMode == MODE_GLOBAL) {
			configDir = new File(Config.getProfilesDir(), KeydroidxGlobalProfile.PROFILE_NAME);
		}
		if (configDir != null) {
			//noinspection ResultOfMethodCallIgnored
			configDir.mkdirs();
		}
	}

	/** 是否为单个 JAR 应用形态。 */
	private boolean isAppMode() {
		return targetMode == MODE_APP;
	}

	/** 页面/底栏标题：全局为「JAR 全局设置」，单应用为应用名。 */
	private String rootTitle() {
		if (isAppMode()) {
			return appTitle == null ? "应用设置" : appTitle;
		}
		return "JAR 全局设置";
	}

	// ============================
	// 生命周期
	// ============================

	@Override
	protected void onCreate(Bundle savedInstanceState) {
		// 壁纸解码预热：先起后台线程，首帧先铺主题渐变，解码完成后再叠加壁纸层（同桌面）
		KeydroidxWallpaper.preloadAsync(this, null);
		super.onCreate(savedInstanceState);
		setContentView(R.layout.activity_keydroidx_jar_settings);
		applyCurrentTheme();
		setupKeydroidxUi();

		resolveTarget();
		keyBinding = new KeydroidxKeyBinding(this);
		statusBarController = new StatusBarController(this);
		listScroll = findViewById(R.id.jarSettingsScroll);

		loadParams();
		bindBottomBarTouch();
		currentPage = buildRootPage();
		renderPage(currentPage, 0);
		KeydroidxLog.i(TAG, "按键机版 JAR 设置已打开：" + rootTitle()
				+ (configDir == null ? "（configDir 为空）" : " dir=" + configDir.getAbsolutePath()));
	}

	@Override
	protected void onResume() {
		super.onResume();
		resumedFlag = true;
		if (keyBinding != null) {
			keyBinding.reload();
		}
		// 对齐旧界面 onResume 的 loadParams(true)：重新读盘并重建当前页（保留焦点行）
		if (currentPage != null) {
			loadParams();
			rebuildCurrentPage();
		}
		scheduleStatusBarStart();
	}

	@Override
	protected void onPause() {
		// 对齐旧界面 ConfigActivity.onPause：退出/切后台时统一保存一次
		if (params != null && configDir != null) {
			persist();
		}
		resumedFlag = false;
		if (statusBarController != null) {
			statusBarController.stop();
		}
		super.onPause();
	}

	@Override
	public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
			@NonNull int[] grantResults) {
		super.onRequestPermissionsResult(requestCode, permissions, grantResults);
		// 双卡信号需要 READ_PHONE_STATE，控制器申请（REQ_PHONE_STATE=1001）后在此转发
		if (statusBarController != null && requestCode == 1001
				&& grantResults.length > 0
				&& grantResults[0] == PackageManager.PERMISSION_GRANTED) {
			statusBarController.onPermissionGranted();
		}
	}

	// ============================
	// 主题装配（同 KeydroidxDesktopActivity.applyCurrentTheme / applyWallpaper）
	// ============================

	private void applyCurrentTheme() {
		KeydroidxSettingsStorage storage = new KeydroidxSettingsStorage(this);
		theme = storage.getTheme();
		applyWallpaper(theme);
		View bottomBar = findViewById(R.id.bottomPanel);
		if (bottomBar != null) {
			bottomBar.setBackground(KeydroidxTheme.createSoftKeyDrawable(theme));
		}
		TextView bottomLeft = findViewById(R.id.bottomLeft);
		if (bottomLeft != null) {
			bottomLeft.setTextColor(theme.accentColor);
		}
		TextView bottomRight = findViewById(R.id.bottomRight);
		if (bottomRight != null) {
			bottomRight.setTextColor(theme.accentColor);
		}
	}

	/** 应用全屏背景：先铺主题渐变保证首帧立刻可见，自定义壁纸解码完成后再叠加。 */
	private void applyWallpaper(final KeydroidxTheme.ThemeDef themeDef) {
		final View wall = findViewById(R.id.wallpaper);
		if (wall == null) {
			return;
		}
		wall.setBackground(KeydroidxTheme.createBackgroundDrawable(themeDef));
		if (!KeydroidxWallpaper.hasCustomWallpaper(this)) {
			return;
		}
		if (KeydroidxWallpaper.isBitmapReady()) {
			wall.setBackground(KeydroidxWallpaper.createWallpaperDrawable(this, themeDef));
			return;
		}
		KeydroidxWallpaper.preloadAsync(this, () -> {
			if (isFinishing()) {
				return;
			}
			View w = findViewById(R.id.wallpaper);
			if (w != null) {
				w.setBackground(KeydroidxWallpaper.createWallpaperDrawable(
						KeydroidxJarGlobalSettingsActivity.this, themeDef));
			}
		});
	}

	/** 延迟启动状态栏控制器（首帧后约 200ms），带 onPause 防重入校验（同桌面）。 */
	private void scheduleStatusBarStart() {
		if (statusBarController == null) {
			return;
		}
		final Runnable task = () -> {
			if (!resumedFlag) {
				KeydroidxLog.d(TAG, "状态栏延迟启动取消：Activity 已非 resumed");
				return;
			}
			try {
				statusBarController.start();
			} catch (Exception e) {
				KeydroidxLog.w(TAG, "状态栏延迟启动异常: " + e.getMessage());
			}
		};
		if (getWindow() != null && getWindow().getDecorView() != null) {
			getWindow().getDecorView().postDelayed(task, 200);
		}
	}

	// ============================
	// 目标 profile 读写（全局 / 单个 JAR 共用）
	// ============================

	private void loadParams() {
		try {
			if (!isAppMode()) {
				// 全局形态：先确保全局 profile 存在（不存在则创建并注入桌面按键绑定）
				KeydroidxGlobalProfile.ensureGlobalProfile(this);
			}
			if (configDir == null) {
				KeydroidxLog.w(TAG, "loadParams: configDir 为空，无法读取配置");
				return;
			}
			params = ProfilesManager.loadConfig(configDir);
			if (params == null && isAppMode()) {
				// 对齐旧界面 ConfigActivity.loadConfig()：单应用配置缺失时先套用默认 profile
				// （默认即 nokia_global，因此同时带回屏幕配置与按键布局），再读一次
				String defProfile = PreferenceManager.getDefaultSharedPreferences(this)
						.getString(Constants.PREF_DEFAULT_PROFILE, null);
				if (defProfile != null) {
					File defDir = new File(Config.getProfilesDir(), defProfile);
					if (defDir.exists()) {
						FileUtils.copyFiles(defDir, configDir, null);
						params = ProfilesManager.loadConfig(configDir);
						KeydroidxLog.i(TAG, "单应用配置缺失，已套用默认 profile '" + defProfile + "'");
					}
				}
			}
			if (params == null) {
				// 对齐旧界面 loadConfig()：配置缺失时新建空配置，保证界面可用
				params = new ProfileModel(configDir);
			}
			// 保持长宽比已开启时，重建锁定比例（与旧界面打开时锁定的语义一致）
			if (params.screenKeepAspectRatio && params.screenWidth > 0) {
				aspectRatio = params.screenHeight / (float) params.screenWidth;
			}
		} catch (Exception e) {
			KeydroidxLog.e(TAG, "读取配置失败: " + e.getMessage(), e);
			Toast.makeText(this, isAppMode() ? "读取应用配置失败" : "读取全局配置失败",
					Toast.LENGTH_SHORT).show();
		}
	}

	/** 统一落盘（仅 onPause 调用，与旧界面保存时机一致）。 */
	private void persist() {
		if (params == null) {
			return;
		}
		try {
			ProfilesManager.saveConfig(params);
		} catch (Exception e) {
			KeydroidxLog.e(TAG, "保存配置失败: " + e.getMessage(), e);
		}
	}

	/** 重建当前页并保留焦点行（开关/步进/单选后刷新值与联动行，仅内存生效，不落盘）。 */
	private void rebuildCurrentPage() {
		if (currentPage == null) {
			return;
		}
		currentPage = currentPage.builder.build();
		renderPage(currentPage, focusIndex);
	}

	// ============================
	// 主列表页
	// ============================

	private Page buildRootPage() {
		String[] subs = summarize();
		List<Row> rows = new ArrayList<>();
		Row screen = Row.nav(GROUP_ICONS[0], GROUP_TITLES[0], () -> subs[0],
				() -> openPage(buildScreenPage()));
		screen.minHeightDp = 40;
		rows.add(screen);
		Row font = Row.nav(GROUP_ICONS[1], GROUP_TITLES[1], () -> subs[1],
				() -> openPage(buildFontPage()));
		font.minHeightDp = 40;
		rows.add(font);
		Row input = Row.nav(GROUP_ICONS[2], GROUP_TITLES[2], () -> subs[2],
				() -> openPage(buildInputPage()));
		input.minHeightDp = 40;
		rows.add(input);
		Row sys = Row.nav(GROUP_ICONS[3], GROUP_TITLES[3], () -> subs[3],
				() -> toast("「系统属性」子页待实现（下一步）"));
		sys.minHeightDp = 40;
		rows.add(sys);

		// 5-8. 配置管理动作：与四个分组同级直接放在主列表（不进「选项」菜单）
		Row restore = Row.nav(KeydroidxIcons.ICON_RESTORE, "恢复默认设置",
				() -> "全部选项恢复出厂值", this::confirmResetSettings);
		restore.minHeightDp = 36;
		restore.showArrow = false;
		rows.add(restore);

		Row resetLayout = Row.nav(KeydroidxIcons.ICON_REFRESH, "重置按键布局",
				() -> "删除当前配置的按键布局", this::confirmResetKeyLayout);
		resetLayout.minHeightDp = 36;
		resetLayout.showArrow = false;
		rows.add(resetLayout);

		Row load = Row.nav(KeydroidxIcons.ICON_FOLDER, "加载配置文件",
				() -> "从已保存的配置恢复", () -> {
					loadConfigChecked = true;
					loadKeyboardChecked = true;
					openPage(buildLoadProfilePage());
				});
		load.minHeightDp = 36;
		rows.add(load);

		Row save = Row.nav(KeydroidxIcons.ICON_DONE, "保存配置文件",
				() -> "把当前设置存为配置", () -> {
					saveProfileName = defaultProfileName();
					saveConfigChecked = true;
					saveKeyboardChecked = true;
					saveDefaultChecked = false;
					openPage(buildSaveProfilePage());
				});
		save.minHeightDp = 36;
		rows.add(save);

		// 单应用形态专属：启动该 JAR / 清除其存档数据（旧界面右上角菜单里的两项）
		if (isAppMode()) {
			Row start = Row.nav(KeydroidxIcons.ICON_PLAY, "启动应用",
					() -> "保存设置并运行该 JAR", this::launchCurrentApp);
			start.minHeightDp = 36;
			start.showArrow = false;
			rows.add(start);

			Row clearData = Row.nav(KeydroidxIcons.ICON_DELETE, "清除数据",
					() -> "删除该 JAR 的存档与数据", this::confirmClearAppData);
			clearData.minHeightDp = 36;
			clearData.showArrow = false;
			rows.add(clearData);
		}

		// 末行. 原版设置界面：按键机版尚未覆盖全部选项（如「系统属性」子页），
		//    保留一个通往旧版 ConfigActivity 编辑器的入口作为兜底。
		Row legacy = Row.nav(KeydroidxIcons.ICON_ADVANCED, "原版设置界面",
				() -> "J2ME-Loader 原生界面（含全部选项）", this::openLegacySettings);
		legacy.minHeightDp = 36;
		rows.add(legacy);

		return new Page(rootTitle(), rows, this::buildRootPage);
	}

	/**
	 * 打开原版（旧版 J2ME-Loader 触屏表单）设置界面。
	 * <p>本 Activity 与旧界面共享同一份 config.json，进入前先落盘，避免新界面里刚改的值
	 * 被旧界面读盘覆盖；返回时 {@link #onResume()} 会重新读盘并重建当前页，
	 * 旧界面里的修改同样能带回来。
	 */
	private void openLegacySettings() {
		KeydroidxLog.i(TAG, "打开原版设置界面（" + rootTitle() + "）");
		persist();
		if (isAppMode()) {
			// 单应用：与百宝箱「选项 → 设置」同一条路径（Config.startApp(..., true)）
			Config.startApp(this, appTitle, getIntent().getStringExtra(EXTRA_APP_DIR), true);
			return;
		}
		KeydroidxGlobalProfile.openGlobalSettings(this);
	}

	/** 单应用形态「启动应用」：先落盘，再按常规路径启动该 JAR（会走挂机判定）。 */
	private void launchCurrentApp() {
		persist();
		final String appPath = getIntent().getStringExtra(EXTRA_APP_DIR);
		KeydroidxLog.i(TAG, "从设置页启动应用: " + appTitle);
		// 有别的 JAR 在挂机时，启动入口会先弹确认弹窗——此时不能 finish，
		// 否则弹窗挂在正在结束的 Activity 上，用户会看不到。
		MidletStateStore.RunningInfo running =
				MidletStateStore.getRunning(getApplicationContext());
		boolean needConfirm = running != null && !running.appPath.equals(appPath);
		KeydroidxJarLauncher.launch(this, appTitle, appPath);
		if (!needConfirm) {
			finish();
		}
	}

	/** 单应用形态「清除数据」：二次确认后清空 data 目录（同旧界面 showClearDataDialog）。 */
	private void confirmClearAppData() {
		List<KeydroidxOptionsDialog.OptionItem> items = new ArrayList<>();
		items.add(new KeydroidxOptionsDialog.OptionItem(0, "确定", true, false, () -> {
			if (appDataDir == null) {
				toast("无法定位数据目录");
				return;
			}
			FileUtils.clearDirectory(appDataDir);
			KeydroidxLog.i(TAG, "已清除数据: " + appDataDir.getAbsolutePath());
			toast("已清除数据");
		}));
		items.add(new KeydroidxOptionsDialog.OptionItem(0, "取消", true, false, () -> {
		}));
		KeydroidxOptionsDialog.show(getSupportFragmentManager(),
				"清除数据\n将删除该应用的全部存档，确定？", items);
	}

	/** 主列表摘要：读取当前 profile 的值；失败时回退占位文案。 */
	private String[] summarize() {
		String[] subs = new String[GROUP_TITLES.length];
		System.arraycopy(GROUP_SUBTITLES_FALLBACK, 0, subs, 0, subs.length);
		if (params == null) {
			return subs;
		}
		subs[0] = params.screenWidth + "×" + params.screenHeight
				+ " · " + scaleTypeName(params.screenScaleType)
				+ " · " + graphicsModeName(params.graphicsMode);
		subs[1] = params.fontSizeSmall + " / " + params.fontSizeMedium + " / " + params.fontSizeLarge
				+ " · 抗锯齿 " + (params.fontAA ? "开" : "关");
		boolean touchMode = KeydroidxSettingsStorage.isTouchMode(this);
		subs[2] = layoutName(params.keyCodesLayout)
				+ " · 虚拟键盘 " + (touchMode ? "触屏接管" : (params.showKeyboard ? "开" : "关"));
		subs[3] = "编码 " + encodingOf(params.systemProperties);
		return subs;
	}

	// ============================
	// 「字体」二级页（6 行：小/中/大字号 + 字号预设 + 缩放像素 + 抗锯齿）
	// 对应旧界面「字体选项」组：fontSizeSmall/Medium/Large、fontApplyDimensions、fontAA
	// ============================

	/** 字号预设：与旧界面 addFontSizePreset 的 5 条数据完全一致（标题、小、中、大）。 */
	private static final String[][] FONT_PRESETS = {
			{"128 x 128", "9", "13", "15"},
			{"128 x 160", "13", "15", "20"},
			{"176 x 220", "15", "18", "22"},
			{"240 x 320", "18", "22", "26"},
			{"360 x 640", "22", "26", "30"},
	};

	private Page buildFontPage() {
		List<Row> rows = new ArrayList<>();
		rows.add(Row.value("小号字体", () -> "小号文字的字号（像素）",
				() -> params == null ? "--" : String.valueOf(params.fontSizeSmall),
				delta -> {
					if (params != null) {
						params.fontSizeSmall = clamp(params.fontSizeSmall + delta, 1, 99);
					}
				},
				() -> showNumberEditor("小号字体",
						params == null ? 18 : params.fontSizeSmall, 1, 99,
						value -> {
							if (params != null) {
								params.fontSizeSmall = value;
							}
						})));
		rows.add(Row.value("中号字体", () -> "中号文字的字号（像素）",
				() -> params == null ? "--" : String.valueOf(params.fontSizeMedium),
				delta -> {
					if (params != null) {
						params.fontSizeMedium = clamp(params.fontSizeMedium + delta, 1, 99);
					}
				},
				() -> showNumberEditor("中号字体",
						params == null ? 22 : params.fontSizeMedium, 1, 99,
						value -> {
							if (params != null) {
								params.fontSizeMedium = value;
							}
						})));
		rows.add(Row.value("大号字体", () -> "大号文字的字号（像素）",
				() -> params == null ? "--" : String.valueOf(params.fontSizeLarge),
				delta -> {
					if (params != null) {
						params.fontSizeLarge = clamp(params.fontSizeLarge + delta, 1, 99);
					}
				},
				() -> showNumberEditor("大号字体",
						params == null ? 26 : params.fontSizeLarge, 1, 99,
						value -> {
							if (params != null) {
								params.fontSizeLarge = value;
							}
						})));
		rows.add(Row.nav(null, "字号预设", () -> "按分辨率套用推荐的三档字号",
				() -> openPage(buildFontPresetPage())));
		rows.add(Row.toggle("按缩放后的像素显示",
				() -> "字体大小按缩放后的像素计算",
				() -> params != null && params.fontApplyDimensions,
				() -> {
					if (params != null) {
						params.fontApplyDimensions = !params.fontApplyDimensions;
					}
				}));
		rows.add(Row.toggle("抗锯齿",
				() -> "开启后字体边缘更平滑",
				() -> params != null && params.fontAA,
				() -> {
					if (params != null) {
						params.fontAA = !params.fontAA;
					}
				}));
		return new Page("字体", rows, this::buildFontPage);
	}

	/** 字号预设页：选中即写入三档字号并返回（同旧界面选择预设后的效果）。 */
	private Page buildFontPresetPage() {
		List<Row> rows = new ArrayList<>();
		for (String[] preset : FONT_PRESETS) {
			String title = preset[0];
			int small = Integer.parseInt(preset[1]);
			int medium = Integer.parseInt(preset[2]);
			int large = Integer.parseInt(preset[3]);
			Row row = Row.nav(null, title,
					() -> small + " / " + medium + " / " + large,
					() -> {
						if (params != null) {
							params.fontSizeSmall = small;
							params.fontSizeMedium = medium;
							params.fontSizeLarge = large;
						}
						toast("已应用 " + title);
						backPage();
					});
			row.showArrow = false;
			rows.add(row);
		}
		return new Page("字号预设", rows, this::buildFontPresetPage);
	}

	// ============================
	// 「按键与输入」二级页（14 行）
	// 对应旧界面虚拟键盘组（显示键盘/布局/形状/触感/强制不透明/透明度/隐藏延迟/五种颜色）
	// + 触屏输入开关 + 键位映射入口
	// ============================

	private Page buildInputPage() {
		List<Row> rows = new ArrayList<>();
		boolean touchMode = KeydroidxSettingsStorage.isTouchMode(this);

		// 1. 显示虚拟键盘：旧界面在触屏模式下强制关闭且不可开启
		rows.add(Row.toggle("显示虚拟键盘",
				() -> touchMode ? "触屏模式下由全局独立键盘接管"
						: (params != null && params.showKeyboard ? "已开启" : "已关闭"),
				() -> !touchMode && params != null && params.showKeyboard,
				() -> {
					if (touchMode) {
						toast("触屏模式下由全局独立键盘接管");
						return;
					}
					if (params != null) {
						params.showKeyboard = !params.showKeyboard;
					}
				}));

		// 2. 按键布局（Nokia/SE、Siemens、Motorola、Custom）
		rows.add(Row.nav(null, "按键布局",
				() -> params == null ? "--" : choiceLabel(R.array.PREF_LAYOUT_ENTRIES, params.keyCodesLayout),
				() -> {
					if (params != null) {
						showChoice("按键布局", R.array.PREF_LAYOUT_ENTRIES,
								params.keyCodesLayout, v -> params.keyCodesLayout = v);
					}
				}));

		// 3. 按键形状（椭圆/矩形/圆角矩形）
		rows.add(Row.nav(null, "按键形状",
				() -> params == null ? "--"
						: choiceLabel(R.array.pref_button_shape_entries, params.vkButtonShape),
				() -> {
					if (params != null) {
						showChoice("按键形状", R.array.pref_button_shape_entries,
								params.vkButtonShape, v -> params.vkButtonShape = v);
					}
				}));

		// 4. 触感反馈
		rows.add(Row.toggle("触感反馈", () -> "按键按下时震动",
				() -> params != null && params.vkFeedback,
				() -> {
					if (params != null) {
						params.vkFeedback = !params.vkFeedback;
					}
				}));

		// 5. 屏幕外按键强制不透明
		rows.add(Row.toggle("屏幕外按键强制不透明", () -> "屏幕外的按键保持完全不透明",
				() -> params != null && params.vkForceOpacity,
				() -> {
					if (params != null) {
						params.vkForceOpacity = !params.vkForceOpacity;
					}
				}));

		// 6. 透明度（旧界面 seekbar：0-255）
		rows.add(Row.value("透明度", () -> "0–255，越大越不透明",
				() -> params == null ? "--" : String.valueOf(params.vkAlpha),
				delta -> {
					if (params != null) {
						params.vkAlpha = clamp(params.vkAlpha + delta * 5, 0, 255);
					}
				},
				() -> showNumberEditor("透明度", params == null ? 64 : params.vkAlpha, 0, 255,
						v -> {
							if (params != null) {
								params.vkAlpha = v;
							}
						})));

		// 7. 隐藏延迟（0 或空 = 一直显示）
		rows.add(Row.value("隐藏延迟", () -> "毫秒；0 表示一直显示",
				() -> params == null ? "--"
						: (params.vkHideDelay > 0 ? params.vkHideDelay + " ms" : "0（一直显示）"),
				delta -> {
					if (params != null) {
						params.vkHideDelay = clamp(params.vkHideDelay + delta * 100, 0, 10000);
					}
				},
				() -> showNumberEditor("隐藏延迟", params == null ? 0 : params.vkHideDelay, 0, 10000,
						v -> {
							if (params != null) {
								params.vkHideDelay = v;
							}
						})));

		// 8-12. 五种按键颜色（色板 + 自定义 HEX）
		rows.add(Row.nav(null, "未按下背景色",
				() -> params == null ? "--" : hexColor(params.vkBgColor),
				() -> {
					if (params != null) {
						showColor("未按下背景色", params.vkBgColor, v -> params.vkBgColor = v);
					}
				}));
		rows.add(Row.nav(null, "未按下文字色",
				() -> params == null ? "--" : hexColor(params.vkFgColor),
				() -> {
					if (params != null) {
						showColor("未按下文字色", params.vkFgColor, v -> params.vkFgColor = v);
					}
				}));
		rows.add(Row.nav(null, "按下背景色",
				() -> params == null ? "--" : hexColor(params.vkBgColorSelected),
				() -> {
					if (params != null) {
						showColor("按下背景色", params.vkBgColorSelected,
								v -> params.vkBgColorSelected = v);
					}
				}));
		rows.add(Row.nav(null, "按下文字色",
				() -> params == null ? "--" : hexColor(params.vkFgColorSelected),
				() -> {
					if (params != null) {
						showColor("按下文字色", params.vkFgColorSelected,
								v -> params.vkFgColorSelected = v);
					}
				}));
		rows.add(Row.nav(null, "描边色",
				() -> params == null ? "--" : hexColor(params.vkOutlineColor),
				() -> {
					if (params != null) {
						showColor("描边色", params.vkOutlineColor, v -> params.vkOutlineColor = v);
					}
				}));

		// 13. 启用触屏输入
		rows.add(Row.toggle("启用触屏输入", () -> "允许触屏操作 JAR 界面",
				() -> params != null && params.touchInput,
				() -> {
					if (params != null) {
						params.touchInput = !params.touchInput;
					}
				}));

		// 14. 键位映射：进入旧版键位映射编辑器（逻辑同 ConfigActivity.showKeyMappings）
		rows.add(Row.nav(null, "键位映射", () -> "打开旧版键位映射编辑器",
				this::openKeyMapper));

		return new Page("按键与输入", rows, this::buildInputPage);
	}

	private String choiceLabel(int arrayRes, int index) {
		String[] arr = getResources().getStringArray(arrayRes);
		return index >= 0 && index < arr.length ? arr[index] : "--";
	}

	private String hexColor(int color) {
		return String.format(Locale.US, "#%06X", color & 0xFFFFFF);
	}

	/** 通用取色：色板 + 自定义 HEX，选中后写回并刷新。 */
	private void showColor(String title, int current, PickHandler onPick) {
		KeydroidxColorPaletteDialog.show(this, title, current & 0xFFFFFF,
				new KeydroidxColorPaletteDialog.Listener() {
					@Override
					public void onPick(int color) {
						onPick.pick(color);
						rebuildCurrentPage();
					}

					@Override
					public void onCustom() {
						showHexEditor(title, current & 0xFFFFFF, onPick);
					}
				});
	}

	/** 旧版键位映射编辑器：传配置目录与全局标记，逻辑同 ConfigActivity.showKeyMappings。 */
	private void openKeyMapper() {
		if (configDir == null) {
			return;
		}
		Intent intent = new Intent(Constants.ACTION_EDIT_PROFILE, Uri.parse(configDir.getPath()),
				this, KeyMapperActivity.class);
		// 只有全局形态才带全局标记（单应用形态按普通 profile 处理，否则会误用桌面绑定做基线）
		intent.putExtra(KeydroidxGlobalProfile.EXTRA_GLOBAL_PROFILE, !isAppMode());
		startActivity(intent);
	}

	// ============================
	// 「屏幕与显示」二级页（15 行，图形模式联动）
	// ============================

	private Page buildScreenPage() {
		List<Row> rows = new ArrayList<>();

		// 1. 屏幕尺寸（三级子页：宽/高/保持比例/交换/预设/存预设/比例）
		rows.add(Row.nav(null, "屏幕尺寸",
				() -> params == null ? "--" : params.screenWidth + " × " + params.screenHeight,
				() -> openPage(buildResolutionPage())));

		// 2. 缩放比例（10–1000，步进 5）
		rows.add(Row.value("缩放比例", null,
				() -> params == null ? "--" : params.screenScaleRatio + "%",
				delta -> {
					if (params != null) {
						params.screenScaleRatio = clamp(params.screenScaleRatio + delta * 5, 10, 1000);
					}
				},
				() -> {
					if (params != null) {
						showNumberEditor("缩放比例", params.screenScaleRatio, 10, 1000,
								v -> params.screenScaleRatio = v);
					}
				}));

		// 3. 屏幕方向（默认/自动/竖屏/横屏）
		rows.add(Row.nav(null, "屏幕方向",
				() -> params == null ? "--" : item(R.array.PREF_ORIENTATION_ENTRIES, params.orientation),
				() -> showChoice("屏幕方向", R.array.PREF_ORIENTATION_ENTRIES, params == null ? 0 : params.orientation,
						v -> params.orientation = v)));

		// 4. 屏幕对齐（左/顶部/居中/右/底部）
		rows.add(Row.nav(null, "屏幕对齐",
				() -> params == null ? "--" : item(R.array.pref_screen_gravity_entries, params.screenGravity),
				() -> showChoice("屏幕对齐", R.array.pref_screen_gravity_entries,
						params == null ? 0 : params.screenGravity, v -> params.screenGravity = v)));

		// 5. 缩放类型（不缩放/适应窗口/填充窗口）
		rows.add(Row.nav(null, "缩放类型",
				() -> params == null ? "--" : shortScaleType(params.screenScaleType),
				() -> showChoice("缩放类型", R.array.pref_scale_type_entries,
						params == null ? 0 : params.screenScaleType, v -> params.screenScaleType = v)));

		// 6. 背景颜色（色板 → 下一步）
		rows.add(Row.nav(null, "背景颜色",
				() -> params == null ? "--" : String.format(Locale.US, "#%06X",
						params.screenBackgroundColor & 0xFFFFFF),
				() -> {
					if (params != null) {
						showColorPicker();
					}
				}));

		// 7. 图形模式（软件/GLES/窗口[/表面]）
		rows.add(Row.nav(null, "图形模式",
				() -> params == null ? "--" : item(R.array.pref_graphics_mode_entries, params.graphicsMode),
				() -> showChoice("图形模式", R.array.pref_graphics_mode_entries,
						params == null ? 0 : params.graphicsMode, v -> params.graphicsMode = v)));

		// 8. 着色器（仅 GLES 态显示；参数调节 → 下一步）
		if (params != null && params.graphicsMode == 1) {
			rows.add(Row.nav(null, "着色器",
					() -> params == null ? "--"
							: (params.shader == null ? "快速(无过滤)" : params.shader.toString()),
					this::showShaderChoice));
		}

		// 9. 同步画面绘制（软件 / 表面 态显示）
		if (params != null && (params.graphicsMode == 0 || params.graphicsMode == 3)) {
			rows.add(Row.toggle("同步画面绘制", null,
					() -> params.parallelRedrawScreen,
					() -> {
						if (params != null) {
							params.parallelRedrawScreen = !params.parallelRedrawScreen;
						}
					}));
		}

		// 10. 图像虚化
		rows.add(Row.toggle("图像虚化", null,
				() -> params != null && params.screenFilter,
				() -> {
					if (params != null) {
						params.screenFilter = !params.screenFilter;
					}
				}));

		// 11. 实时处理模式
		rows.add(Row.toggle("实时处理模式", null,
				() -> params != null && params.immediateMode,
				() -> {
					if (params != null) {
						params.immediateMode = !params.immediateMode;
					}
				}));

		// 12. 隐藏软键栏（强制全屏）
		rows.add(Row.toggle("隐藏软键栏", null,
				() -> params != null && params.forceFullscreen,
				() -> {
					if (params != null) {
						params.forceFullscreen = !params.forceFullscreen;
					}
				}));

		// 13. 强制铺满（240×320 + 填充窗口；关闭按触屏/实体键机分别恢复，同旧界面逻辑）
		rows.add(Row.toggle("强制铺满", () -> "240×320 拉伸铺满",
				() -> params != null && params.screenWidth == 240
						&& params.screenHeight == 320 && params.screenScaleType == 2,
				() -> {
					if (params == null) {
						return;
					}
					boolean on = params.screenWidth == 240 && params.screenHeight == 320
							&& params.screenScaleType == 2;
					if (!on) {
						params.screenWidth = 240;
						params.screenHeight = 320;
						params.screenScaleType = 2;
					} else if (KeydroidxSettingsStorage.isTouchMode(this)) {
						// 触屏模式：维持 240×320 画布，仅切回等比适应（不塞入物理大屏尺寸）
						params.screenWidth = 240;
						params.screenHeight = 320;
						params.screenScaleType = 1;
					} else {
						params.screenWidth = getResources().getDisplayMetrics().widthPixels;
						params.screenHeight = getResources().getDisplayMetrics().heightPixels;
						params.screenScaleType = 1;
					}
				}));

		// 14. 显示 FPS
		rows.add(Row.toggle("显示 FPS", null,
				() -> params != null && params.showFps,
				() -> {
					if (params != null) {
						params.showFps = !params.showFps;
					}
				}));

		// 15. 限制 FPS（0 = 无限制，5–120 步进 5）
		rows.add(Row.value("限制 FPS", null,
				() -> params == null ? "--"
						: (params.fpsLimit == 0 ? "无限制" : params.fpsLimit + " FPS"),
				delta -> {
					if (params != null) {
						params.fpsLimit = clamp(params.fpsLimit + delta * 5, 0, 120);
					}
				},
				() -> {
					if (params != null) {
						showNumberEditor("限制 FPS（0 = 无限制）", params.fpsLimit, 0, 120,
								v -> params.fpsLimit = v);
					}
				}));

		// 只有本页的「隐藏软键栏 / 强制铺满 / 缩放类型」有长说明，其余页面不显示「说明」
		return new Page("屏幕与显示", rows, this::buildScreenPage, true);
	}

	// ============================
	// 「屏幕尺寸」三级子页（对应旧界面 screen_width/height + 交换 + 保持比例 + 预设/存预设）
	// ============================

	private Page buildResolutionPage() {
		List<Row> rows = new ArrayList<>();

		// 宽度/高度：LEFT/RIGHT ±10，保持长宽比开启时联动另一维（同旧界面 ResolutionAutoFill）
		rows.add(Row.value("宽度", null,
				() -> params == null ? "--" : String.valueOf(params.screenWidth),
				delta -> stepScreenSize(true, delta),
				() -> {
					if (params != null) {
						showNumberEditor("宽度", params.screenWidth, 1, 9999, v -> {
							params.screenWidth = v;
							if (params.screenKeepAspectRatio && aspectRatio > 0) {
								params.screenHeight = clamp(Math.round(v * aspectRatio), 1, 9999);
							}
						});
					}
				}));
		rows.add(Row.value("高度", null,
				() -> params == null ? "--" : String.valueOf(params.screenHeight),
				delta -> stepScreenSize(false, delta),
				() -> {
					if (params != null) {
						showNumberEditor("高度", params.screenHeight, 1, 9999, v -> {
							params.screenHeight = v;
							if (params.screenKeepAspectRatio && aspectRatio > 0) {
								params.screenWidth = clamp(Math.round(v / aspectRatio), 1, 9999);
							}
						});
					}
				}));

		rows.add(Row.toggle("保持长宽比", () -> "开启后锁定当前比例",
				() -> params != null && params.screenKeepAspectRatio,
				this::toggleKeepAspect));

		rows.add(Row.nav(null, "交换宽高",
				() -> params == null ? "--" : params.screenWidth + " × " + params.screenHeight,
				() -> {
					swapScreenSides();
					rebuildCurrentPage();
				}));

		rows.add(Row.nav(null, "分辨率预设", () -> "共 " + buildScreenPresets().size() + " 项",
				() -> openPage(buildPresetPage())));

		rows.add(Row.nav(null, "存为预设", () -> "保存当前宽高",
				() -> {
					saveResolutionPreset();
					rebuildCurrentPage();
				}));

		rows.add(Row.info("比例", this::aspectText));

		return new Page("屏幕尺寸", rows, this::buildResolutionPage);
	}

	/** 宽/高步进；保持比例开启时按锁定比例联动另一维。 */
	private void stepScreenSize(boolean width, int delta) {
		if (params == null) {
			return;
		}
		if (width) {
			params.screenWidth = clamp(params.screenWidth + delta * 10, 1, 9999);
			if (params.screenKeepAspectRatio && aspectRatio > 0) {
				params.screenHeight = clamp(Math.round(params.screenWidth * aspectRatio), 1, 9999);
			}
		} else {
			params.screenHeight = clamp(params.screenHeight + delta * 10, 1, 9999);
			if (params.screenKeepAspectRatio && aspectRatio > 0) {
				params.screenWidth = clamp(Math.round(params.screenHeight / aspectRatio), 1, 9999);
			}
		}
	}

	/**
	 * 保持长宽比开关：开启时锁定当前 高/宽 比例；宽或高无效时回弹为关（同旧界面）。
	 */
	private void toggleKeepAspect() {
		if (params == null) {
			return;
		}
		if (params.screenKeepAspectRatio) {
			params.screenKeepAspectRatio = false;
			return;
		}
		if (params.screenWidth <= 0 || params.screenHeight <= 0) {
			toast("宽高需大于 0");
			return;
		}
		params.screenKeepAspectRatio = true;
		aspectRatio = params.screenHeight / (float) params.screenWidth;
	}

	/** 交换宽高（同旧界面：仅互换两值）。 */
	private void swapScreenSides() {
		if (params == null) {
			return;
		}
		int tmp = params.screenWidth;
		params.screenWidth = params.screenHeight;
		params.screenHeight = tmp;
	}

	/** 比例展示（约分）：如 240×320 → 3 : 4。 */
	private String aspectText() {
		if (params == null || params.screenWidth <= 0 || params.screenHeight <= 0) {
			return "--";
		}
		int g = gcd(params.screenWidth, params.screenHeight);
		return (params.screenWidth / g) + " : " + (params.screenHeight / g)
				+ "（" + params.screenWidth + " × " + params.screenHeight + "）";
	}

	private static int gcd(int a, int b) {
		while (b != 0) {
			int t = a % b;
			a = b;
			b = t;
		}
		return Math.abs(a);
	}

	// ============================
	// 分辨率预设（固定 8 档 + 依屏幕推算 2 档 + 当前屏幕 + 用户自存，排序去重）
	// ============================

	/** 预设列表：与旧界面 fillScreenSizePresets 完全一致的数据与排序规则。 */
	private List<String> buildScreenPresets() {
		List<String> presets = new ArrayList<>();
		presets.add("128 x 128");
		presets.add("128 x 160");
		presets.add("132 x 176");
		presets.add("176 x 220");
		presets.add("240 x 320");
		presets.add("352 x 416");
		presets.add("640 x 360");
		presets.add("800 x 480");

		int w = getResources().getDisplayMetrics().widthPixels;
		int h = getResources().getDisplayMetrics().heightPixels;
		if (w > h) {
			presets.add(h * 3 / 4 + " x " + h);
			presets.add(h * 4 / 3 + " x " + h);
		} else {
			presets.add(w + " x " + w * 4 / 3);
			presets.add(w + " x " + w * 3 / 4);
		}
		presets.add(w + " x " + h);

		Set<String> saved = PreferenceManager.getDefaultSharedPreferences(this)
				.getStringSet("ResolutionsPreset", null);
		if (saved != null) {
			presets.addAll(saved);
		}
		Collections.sort(presets, (o1, o2) -> {
			int sep1 = o1.indexOf(" x ");
			int sep2 = o2.indexOf(" x ");
			if (sep1 == -1) {
				return sep2 != -1 ? -1 : 0;
			} else if (sep2 == -1) {
				return 1;
			}
			int r = Integer.decode(o1.substring(0, sep1))
					.compareTo(Integer.decode(o2.substring(0, sep2)));
			if (r != 0) {
				return r;
			}
			return Integer.decode(o1.substring(sep1 + 3))
					.compareTo(Integer.decode(o2.substring(sep2 + 3)));
		});
		String prev = null;
		for (Iterator<String> iterator = presets.iterator(); iterator.hasNext(); ) {
			String next = iterator.next();
			if (next.equals(prev)) {
				iterator.remove();
			} else {
				prev = next;
			}
		}
		return presets;
	}

	/** 预设选择页：长列表用页面承载（通用选项弹窗无滚动，11+ 项会溢出）。 */
	private Page buildPresetPage() {
		List<Row> rows = new ArrayList<>();
		String current = params == null ? null : params.screenWidth + " x " + params.screenHeight;
		for (String preset : buildScreenPresets()) {
			boolean selected = preset.equals(current);
			rows.add(Row.nav(null, selected ? "✓ " + preset : preset,
					selected ? () -> "当前" : null,
					() -> applyResolution(preset)));
		}
		return new Page("分辨率预设", rows, this::buildPresetPage);
	}

	/** 应用预设：写回宽高并返回屏幕尺寸页（同旧界面选中预设后填值）。 */
	private void applyResolution(String preset) {
		if (params == null) {
			return;
		}
		int sep = preset.indexOf(" x ");
		if (sep <= 0) {
			return;
		}
		params.screenWidth = parseIntSafe(preset.substring(0, sep));
		params.screenHeight = parseIntSafe(preset.substring(sep + 3));
		backPage();
	}

	/** 存为预设：宽高须 >0，重复时提示已存在（同旧界面 addResolutionToPresets）。 */
	private void saveResolutionPreset() {
		if (params == null) {
			return;
		}
		int w = params.screenWidth;
		int h = params.screenHeight;
		if (w <= 0 || h <= 0) {
			toast(getString(R.string.error));
			return;
		}
		String preset = w + " x " + h;
		if (buildScreenPresets().contains(preset)) {
			toast(getString(R.string.not_saved_exists));
			return;
		}
		SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(this);
		Set<String> set = preferences.getStringSet("ResolutionsPreset", null);
		if (set == null) {
			set = new HashSet<>(1);
		}
		if (set.add(preset)) {
			preferences.edit().putStringSet("ResolutionsPreset", set).apply();
			toast(getString(R.string.saved));
		} else {
			toast(getString(R.string.not_saved_exists));
		}
	}

	private static int parseIntSafe(String s) {
		try {
			return Integer.parseInt(s.trim());
		} catch (NumberFormatException e) {
			KeydroidxLog.w(TAG, "解析数字失败: " + s);
			return 0;
		}
	}

	// ============================
	// 单选弹窗（复用生态 KeydroidxOptionsDialog）
	// ============================

	private void showChoice(String title, int arrayRes, int selected, PickHandler onPick) {
		if (params == null) {
			return;
		}
		String[] arr = getResources().getStringArray(arrayRes);
		List<KeydroidxOptionsDialog.OptionItem> items = new ArrayList<>();
		for (int i = 0; i < arr.length; i++) {
			final int idx = i;
			Runnable action = () -> {
				if (params == null) {
					return;
				}
				onPick.pick(idx);
				rebuildCurrentPage();
			};
			if (idx == selected) {
				items.add(new KeydroidxOptionsDialog.OptionItem(
						KeydroidxIcons.ICON_CHECK, arr[i], true, false, action));
			} else {
				items.add(new KeydroidxOptionsDialog.OptionItem(0, arr[i], true, false, action));
			}
		}
		KeydroidxOptionsDialog.show(getSupportFragmentManager(), title, items);
	}

	/** 着色器列表：identity_filter + shaders 目录全部有效 .ini（解析逻辑同 ConfigActivity）。 */
	private List<ShaderInfo> loadShaders() {
		List<ShaderInfo> infos = new ArrayList<>();
		File dir = new File(Config.getEmulatorDir() + Config.SHADERS_DIR);
		if (!dir.exists()) {
			//noinspection ResultOfMethodCallIgnored
			dir.mkdirs();
		}
		File[] files = dir.listFiles(f -> f.isFile()
				&& f.getName().toLowerCase(Locale.US).endsWith(".ini"));
		if (files != null) {
			for (File file : files) {
				try {
					String text = FileUtils.getText(file.getAbsolutePath());
					String[] lines = text.split("[\\n\\r]+");
					ShaderInfo info = null;
					for (String line : lines) {
						if (line.startsWith("[")) {
							if (info != null && info.fragment != null && info.vertex != null) {
								infos.add(info);
							}
							info = new ShaderInfo(line.replaceAll("[\\[\\]]", ""), "unknown");
						} else if (info != null) {
							info.set(line);
						}
					}
					if (info != null && info.fragment != null && info.vertex != null) {
						infos.add(info);
					}
				} catch (Exception e) {
					KeydroidxLog.e(TAG, "解析着色器失败: " + file.getName(), e);
				}
			}
			Collections.sort(infos);
		}
		infos.add(0, new ShaderInfo(getString(R.string.identity_filter), "woesss"));
		return infos;
	}

	private void showShaderChoice() {
		if (params == null) {
			return;
		}
		List<ShaderInfo> infos = loadShaders();
		List<KeydroidxOptionsDialog.OptionItem> items = new ArrayList<>();
		for (int i = 0; i < infos.size(); i++) {
			final ShaderInfo info = infos.get(i);
			final int idx = i;
			boolean selected = idx == 0 ? params.shader == null
					: (params.shader != null && params.shader.equals(info));
			Runnable action = () -> {
				if (params == null) {
					return;
				}
				if (idx == 0) {
					params.shader = null;
				} else {
					// 与旧界面一致：首次选中时用参数默认值（Setting.def）生成 values
					info.initDefaultValues();
					params.shader = info;
				}
				rebuildCurrentPage();
			};
			if (selected) {
				items.add(new KeydroidxOptionsDialog.OptionItem(
						KeydroidxIcons.ICON_CHECK, info.toString(), true, false, action));
			} else {
				items.add(new KeydroidxOptionsDialog.OptionItem(
						0, info.toString(), true, false, action));
			}
		}
		// 尾部入口：当前着色器有可调参数时提供「调节参数…」（对应旧界面的着色器调节按钮）
		if (params.shader != null && hasShaderSettings(params.shader)) {
			items.add(new KeydroidxOptionsDialog.OptionItem(
					0, "调节参数…", true, false, this::openShaderTune));
		}
		KeydroidxOptionsDialog.show(getSupportFragmentManager(), "着色器", items);
	}

	// ============================
	// 着色器调节（对应旧 ShaderTuneDialog：≤4 个参数 + 重置 / 确定 / 取消）
	// ============================

	private static boolean hasShaderSettings(ShaderInfo shader) {
		if (shader == null || shader.settings == null) {
			return false;
		}
		for (ShaderInfo.Setting setting : shader.settings) {
			if (setting != null) {
				return true;
			}
		}
		return false;
	}

	/** 进入调节页：先补默认值并快照，取消时恢复（同旧弹窗「取消」语义）。 */
	private void openShaderTune() {
		if (params == null || params.shader == null || !hasShaderSettings(params.shader)) {
			return;
		}
		params.shader.initDefaultValues();
		float[] values = params.shader.values;
		shaderTuneBackup = values == null ? null : values.clone();
		shaderTuning = true;
		openPage(buildShaderTunePage());
	}

	private Page buildShaderTunePage() {
		List<Row> rows = new ArrayList<>();
		ShaderInfo shader = params == null ? null : params.shader;
		if (shader != null && shader.settings != null) {
			for (int i = 0; i < shader.settings.length; i++) {
				final int index = i;
				final ShaderInfo.Setting setting = shader.settings[i];
				if (setting == null) {
					continue;
				}
				// 与旧 ShaderTuneDialog 一致：步进缺省为区间 1/100
				if (setting.step <= 0f) {
					setting.step = (setting.max - setting.min) / 100f;
				}
				rows.add(Row.value(setting.name, null,
						() -> formatShaderValue(shader, index),
						delta -> stepShaderParam(shader, index, delta),
						null));
			}
		}
		if (rows.isEmpty()) {
			rows.add(Row.info("提示", () -> "当前着色器没有可调参数"));
		}
		rows.add(Row.nav(null, "重置为默认值", () -> "各参数恢复默认", () -> {
			resetShaderTune();
			rebuildCurrentPage();
		}));
		rows.add(Row.nav(null, "确定并保存", () -> "写回配置", this::confirmShaderTune));
		return new Page("着色器调节", rows, this::buildShaderTunePage);
	}

	private String formatShaderValue(ShaderInfo shader, int index) {
		if (shader == null || shader.values == null || index >= shader.values.length) {
			return "--";
		}
		return new java.text.DecimalFormat("#.######").format(shader.values[index]);
	}

	/** LEFT/RIGHT ±1 个 step，夹取到 [min, max]（同旧弹窗 SeekBar 的进度范围）。 */
	private void stepShaderParam(ShaderInfo shader, int index, int delta) {
		if (shader == null || shader.values == null || shader.settings == null) {
			return;
		}
		ShaderInfo.Setting setting = shader.settings[index];
		if (setting == null || setting.step <= 0f) {
			return;
		}
		int maxProgress = Math.max(0, (int) ((setting.max - setting.min) / setting.step));
		int progress = Math.round((shader.values[index] - setting.min) / setting.step);
		progress = clamp(progress + delta, 0, maxProgress);
		shader.values[index] = setting.min + progress * setting.step;
	}

	private void resetShaderTune() {
		if (params == null || params.shader == null || params.shader.values == null
				|| params.shader.settings == null) {
			return;
		}
		ShaderInfo shader = params.shader;
		for (int i = 0; i < shader.settings.length; i++) {
			if (shader.settings[i] != null) {
				shader.values[i] = shader.settings[i].def;
			}
		}
	}

	private void confirmShaderTune() {
		if (!shaderTuning) {
			backPage();
			return;
		}
		shaderTuning = false;
		shaderTuneBackup = null;
		backPage();
	}

	// ============================
	// 页面栈与渲染
	// ============================

	private void openPage(Page page) {
		if (currentPage != null) {
			pageStack.add(new PageState(currentPage, focusIndex));
		}
		currentPage = page;
		renderPage(page, 0);
	}

	/** 返回上一级；已在主列表则退出 Activity。 */
	private void backPage() {
		if (pageStack.isEmpty()) {
			finish();
			return;
		}
		// 着色器调节页取消（右软键/返回）：恢复进入前的参数值，与旧界面「取消」一致
		if (shaderTuning) {
			shaderTuning = false;
			if (params != null && params.shader != null) {
				params.shader.values = shaderTuneBackup;
			}
			shaderTuneBackup = null;
		}
		PageState state = pageStack.remove(pageStack.size() - 1);
		// 用 builder 重建上一页：摘要/联动行随配置变化刷新，焦点落回原行
		currentPage = state.page.builder.build();
		renderPage(currentPage, state.focus);
	}

	// ============================
	// 生态全屏编辑页（KeydroidxTextInputFragment）：数字输入
	// ============================

	/**
	 * 打开数字全屏编辑页（设计稿屏⑨）：确认后解析为整数、夹取到 [min,max] 并回调。
	 * 载体是生态通用输入页，按键语义由它自己声明（确认键确定、右软键退格/退出）。
	 */
	private void showNumberEditor(String title, int value, int min, int max, PickHandler onConfirm) {
		KeydroidxTextInputFragment page = KeydroidxTextInputFragment.newInstance(
				title, String.valueOf(value),
				"范围 " + min + "–" + max, false, 5);
		page.setOnConfirmListener(text -> {
			int parsed;
			try {
				parsed = Integer.parseInt(text.trim());
			} catch (NumberFormatException e) {
				KeydroidxLog.w(TAG, "数字编辑解析失败: " + text);
				toast("请输入数字");
				return;
			}
			onConfirm.pick(clamp(parsed, min, max));
			rebuildCurrentPage();
		});
		numericEditing = true;
		openFragment(page);
		applyNumericInputStyle(page);
	}

	/**
	 * 把生态输入页的 EditText 限制为纯数字：
	 * 1) {@code TYPE_CLASS_NUMBER} + 数字过滤器 —— 输入法切数字键盘/物理键只出数字，不弹拼音；
	 * 2) 清除 AppCompat 默认下划线 tint，背景统一为无边框深色填充（消除输入框亮色描边）。
	 */
	private void applyNumericInputStyle(KeydroidxTextInputFragment page) {
		EditText et = editorEditText(page);
		if (et == null) {
			return;
		}
		et.setInputType(InputType.TYPE_CLASS_NUMBER);
		et.setSingleLine(true);
		et.setFilters(new InputFilter[]{new InputFilter.LengthFilter(5)});
		applyEditorBackground(et);
	}

	/** 打开背景颜色色板（16 预设色 + 自定义 HEX）。 */
	private void showColorPicker() {
		KeydroidxColorPaletteDialog.show(this, "背景颜色",
				params.screenBackgroundColor & 0xFFFFFF,
				new KeydroidxColorPaletteDialog.Listener() {
					@Override
					public void onPick(int color) {
						params.screenBackgroundColor = color;
						rebuildCurrentPage();
					}

					@Override
					public void onCustom() {
						showHexEditor("背景颜色", params.screenBackgroundColor & 0xFFFFFF,
								v -> params.screenBackgroundColor = v);
					}
				});
	}

	/**
	 * 打开 HEX 颜色编辑页（6 位，0-9 / A-F）：确认后解析为颜色值并回调。
	 * 键盘直编辑绕过 OEM 输入法（同数字编辑页）。
	 */
	private void showHexEditor(String title, int current, PickHandler onConfirm) {
		KeydroidxTextInputFragment page = KeydroidxTextInputFragment.newInstance(
				title + "（HEX）", String.format(Locale.US, "%06X", current & 0xFFFFFF),
				"6 位十六进制（0-9 / A-F）", false, 6);
		page.setOnConfirmListener(text -> {
			String hex = text.trim().toUpperCase(Locale.US);
			if (hex.length() != 6) {
				toast("请输入 6 位十六进制");
				return;
			}
			int color;
			try {
				color = Integer.parseInt(hex, 16);
			} catch (NumberFormatException e) {
				KeydroidxLog.w(TAG, "HEX 解析失败: " + text);
				toast("HEX 格式不正确");
				return;
			}
			onConfirm.pick(color & 0xFFFFFF);
			rebuildCurrentPage();
		});
		hexEditing = true;
		numericEditing = false;
		openFragment(page);
		applyHexInputStyle(page);
	}

	/** HEX 编辑页：允许大写字母，长度 6，背景同数字编辑页。 */
	private void applyHexInputStyle(KeydroidxTextInputFragment page) {
		EditText et = editorEditText(page);
		if (et == null) {
			return;
		}
		et.setInputType(InputType.TYPE_CLASS_TEXT
				| InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
				| InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
		et.setSingleLine(true);
		et.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
		applyEditorBackground(et);
	}

	/** 取编辑页的 EditText（事务刚 commit，需先执行 pending 事务）。 */
	private EditText editorEditText(KeydroidxTextInputFragment page) {
		getSupportFragmentManager().executePendingTransactions();
		View root = page.getView();
		if (root == null) {
			return null;
		}
		EditText et = root.findViewById(io.github.cctyl.nokia.common.R.id.editInput);
		if (et == null) {
			KeydroidxLog.w(TAG, "编辑页未找到 editInput");
		}
		return et;
	}

	/** 清除输入框默认下划线 tint，统一为主题深色填充（无边框）。 */
	private void applyEditorBackground(EditText et) {
		androidx.core.view.ViewCompat.setBackgroundTintList(et, null);
		if (theme == null) {
			return;
		}
		float density = getResources().getDisplayMetrics().density;
		GradientDrawable bg = new GradientDrawable();
		bg.setShape(GradientDrawable.RECTANGLE);
		bg.setColor(theme.bgCenterColor);
		bg.setCornerRadius(3 * density);
		et.setBackground(bg);
	}

	// ============================
	// KeydroidxPageHost（生态 Fragment 子页宿主）
	// ============================

	@Override
	public void refreshPageBar() {
		Fragment f = getSupportFragmentManager().findFragmentById(R.id.pageContainer);
		if (f instanceof KeydroidxPage) {
			KeydroidxPage page = (KeydroidxPage) f;
			setBottomBar(toText(page.getSoftLeftText()), toText(page.getPageTitle()),
					toText(page.getSoftRightText()));
		} else if (currentPage != null) {
			setBottomBar(currentPage.showHelp ? "说明" : "", currentPage.title, "返回");
		}
	}

	@Override
	public void exitCurrent() {
		numericEditing = false;
		hexEditing = false;
		FragmentManager fm = getSupportFragmentManager();
		if (fm.isStateSaved()) {
			KeydroidxLog.w(TAG, "exitCurrent 跳过：Activity 状态已保存");
			return;
		}
		if (fm.getBackStackEntryCount() > 0) {
			fm.popBackStack();
		}
		if (currentPage != null) {
			setBottomBar(currentPage.showHelp ? "说明" : "", currentPage.title, "返回");
		}
	}

	@Override
	public void openFragment(@NonNull Fragment fragment) {
		FragmentManager fm = getSupportFragmentManager();
		if (fm.isStateSaved()) {
			KeydroidxLog.w(TAG, "openFragment 跳过：Activity 状态已保存");
			return;
		}
		fm.beginTransaction()
				.replace(R.id.pageContainer, fragment)
				.addToBackStack(null)
				.commit();
	}

	/** 当前是否有生态 Fragment 子页在前台（如全屏编辑页），有则按键优先交给它。 */
	private boolean hasForegroundFragment() {
		Fragment f = getSupportFragmentManager().findFragmentById(R.id.pageContainer);
		return f != null && f.isVisible();
	}

	private KeydroidxFocusHost foregroundFocusHost() {
		Fragment f = getSupportFragmentManager().findFragmentById(R.id.pageContainer);
		if (f instanceof KeydroidxFocusHost && f.isVisible()) {
			return (KeydroidxFocusHost) f;
		}
		return null;
	}

	/**
	 * 编辑页的按键直编辑：数字/字母（HEX 模式 A-F）插入、退格删除、左右移动光标。
	 * 只处理这些键，其余（确认/软键/返回）继续交给输入页 Fragment。
	 */
	private boolean handleEditorKey(int keyCode) {
		View focus = getCurrentFocus();
		if (!(focus instanceof EditText)) {
			return false;
		}
		EditText et = (EditText) focus;
		Editable text = et.getText();
		if (text == null) {
			return false;
		}
		int selStart = Math.max(et.getSelectionStart(), 0);
		int selEnd = Math.max(et.getSelectionEnd(), 0);
		int from = Math.min(selStart, selEnd);
		int to = Math.max(selStart, selEnd);

		char ch = 0;
		if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
			ch = (char) ('0' + keyCode - KeyEvent.KEYCODE_0);
		} else if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
			ch = (char) ('0' + keyCode - KeyEvent.KEYCODE_NUMPAD_0);
		} else if (hexEditing && keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_F) {
			ch = (char) ('A' + keyCode - KeyEvent.KEYCODE_A);
		}
		if (ch != 0) {
			text.replace(from, to, String.valueOf(ch));
			return true;
		}
		if (keyCode == KeyEvent.KEYCODE_DEL) {
			if (from != to) {
				text.delete(from, to);
			} else if (from > 0) {
				text.delete(from - 1, from);
			}
			return true;
		}
		if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
			et.setSelection(Math.max(0, selStart - 1));
			return true;
		}
		if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
			et.setSelection(Math.min(text.length(), selEnd + 1));
			return true;
		}
		return false;
	}

	/** 把解析后的动作转发给前台 Fragment；返回 false 表示未消费（交给 EditText 等 View）。 */
	private boolean dispatchToFragment(KeydroidxFocusHost host, int action, int keyCode) {
		switch (action) {
			case KeydroidxKeyBinding.ACTION_UP:
				return host.onDirection(KeydroidxKeyAction.UP);
			case KeydroidxKeyBinding.ACTION_DOWN:
				return host.onDirection(KeydroidxKeyAction.DOWN);
			case KeydroidxKeyBinding.ACTION_LEFT:
				return host.onDirection(KeydroidxKeyAction.LEFT);
			case KeydroidxKeyBinding.ACTION_RIGHT:
				return host.onDirection(KeydroidxKeyAction.RIGHT);
			case KeydroidxKeyBinding.ACTION_SELECT:
				return host.onSelect();
			case KeydroidxKeyBinding.ACTION_SOFT_LEFT:
				return host.onSoftLeft();
			case KeydroidxKeyBinding.ACTION_SOFT_RIGHT:
				return host.onSoftRight();
			default:
				if (keyCode == KeyEvent.KEYCODE_BACK) {
					return host.onBack();
				}
				return false;
		}
	}

	private static String toText(CharSequence cs) {
		return cs == null ? null : cs.toString();
	}

	private void renderPage(Page page, int focus) {
		LinearLayout list = findViewById(R.id.jarSettingsList);
		if (list == null) {
			KeydroidxLog.e(TAG, "列表容器缺失（jarSettingsList）");
			return;
		}
		list.removeAllViews();
		rowViews.clear();
		for (int i = 0; i < page.rows.size(); i++) {
			RowViews rv = buildRowView(page.rows.get(i), i);
			list.addView(rv.root);
			rowViews.add(rv);
		}
		// 着色器调节页：左软键=确定、右软键=取消（设计稿屏⑮），其余页由 updateBottomBar 按焦点行决定
		if (shaderTuning) {
			setBottomBar("确定", page.title, "取消");
		}
		int target = (focus < 0 || focus >= rowViews.size()) ? 0 : focus;
		setFocusIndex(target);
	}

	// ============================
	// 行视图构建
	// ============================

	private RowViews buildRowView(Row def, int index) {
		RowViews rv = new RowViews();
		rv.def = def;

		LinearLayout row = new LinearLayout(this);
		row.setOrientation(LinearLayout.HORIZONTAL);
		row.setGravity(Gravity.CENTER_VERTICAL);
		// WRAP_CONTENT + minHeight：点阵字体行盒放大后固定高度会裁掉文字
		row.setLayoutParams(new LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
		row.setMinimumHeight(KeydroidxDimens.dp(getResources(), def.minHeightDp));
		row.setPadding(KeydroidxDimens.dp(getResources(), 10), KeydroidxDimens.dp(getResources(), 4),
				KeydroidxDimens.dp(getResources(), 10), KeydroidxDimens.dp(getResources(), 4));
		row.setClickable(true);

		if (def.icon != null) {
			ImageView icon = new ImageView(this);
			icon.setLayoutParams(new LinearLayout.LayoutParams(
					KeydroidxDimens.dp(getResources(), 20), KeydroidxDimens.dp(getResources(), 20)));
			icon.setImageDrawable(KeydroidxIcons.get(this, def.icon, nameColor(), 20));
			row.addView(icon);
			rv.icon = icon;
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
					KeydroidxDimens.dp(getResources(), 8), 1);
			View gap = new View(this);
			gap.setLayoutParams(lp);
			row.addView(gap);
		}

		LinearLayout textCol = new LinearLayout(this);
		textCol.setOrientation(LinearLayout.VERTICAL);
		LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
				0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
		textCol.setLayoutParams(colLp);

		TextView name = new TextView(this);
		name.setLayoutParams(new LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
		name.setText(def.title);
		name.setTextColor(nameColor());
		KeydroidxFontManager.textSize(name, 12);
		textCol.addView(name);
		rv.name = name;

		if (def.subtitle != null) {
			String subText = def.subtitle.get();
			if (!TextUtils.isEmpty(subText)) {
				TextView sub = new TextView(this);
				sub.setLayoutParams(new LinearLayout.LayoutParams(
						LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
				sub.setText(subText);
				sub.setTextColor(subColor());
				sub.setSingleLine(true);
				sub.setEllipsize(TextUtils.TruncateAt.END);
				KeydroidxFontManager.textSize(sub, 9);
				textCol.addView(sub);
				rv.sub = sub;
			}
		}
		row.addView(textCol);

		switch (def.type) {
			case Row.NAV: {
				if (!def.showArrow) {
					break;
				}
				TextView arrow = new TextView(this);
				LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
						LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
				lp.setMarginStart(KeydroidxDimens.dp(getResources(), 6));
				arrow.setLayoutParams(lp);
				arrow.setText(">");
				arrow.setTextColor(subColor());
				KeydroidxFontManager.textSize(arrow, 13);
				row.addView(arrow);
				rv.arrow = arrow;
				break;
			}
			case Row.TOGGLE: {
				View toggle = createSwitchView(def.checked != null && def.checked.get());
				LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
						KeydroidxDimens.dp(getResources(), 26), KeydroidxDimens.dp(getResources(), 14));
				lp.setMarginStart(KeydroidxDimens.dp(getResources(), 6));
				toggle.setLayoutParams(lp);
				toggle.setClickable(true);
				toggle.setOnClickListener(v -> {
					setFocusIndex(index);
					performRowAction(def);
				});
				row.addView(toggle);
				rv.toggle = toggle;
				break;
			}
			case Row.VALUE: {
				LinearLayout vs = new LinearLayout(this);
				vs.setOrientation(LinearLayout.HORIZONTAL);
				vs.setGravity(Gravity.CENTER_VERTICAL);
				LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
						LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
				lp.setMarginStart(KeydroidxDimens.dp(getResources(), 6));
				vs.setLayoutParams(lp);

				TextView left = new TextView(this);
				left.setText("‹");
				left.setTextColor(subColor());
				KeydroidxFontManager.textSize(left, 12);
				left.setPadding(KeydroidxDimens.dp(getResources(), 4), 0,
						KeydroidxDimens.dp(getResources(), 4), 0);
				left.setClickable(true);
				left.setOnClickListener(v -> {
					setFocusIndex(index);
					if (def.step != null) {
						def.step.step(-1);
						rebuildCurrentPage();
					}
				});
				vs.addView(left);
				rv.leftArrow = left;

				TextView value = new TextView(this);
				value.setText(def.value != null ? def.value.get() : "--");
				value.setTextColor(subColor());
				KeydroidxFontManager.textSize(value, 11);
				vs.addView(value);
				rv.value = value;

				TextView right = new TextView(this);
				right.setText("›");
				right.setTextColor(subColor());
				KeydroidxFontManager.textSize(right, 12);
				right.setPadding(KeydroidxDimens.dp(getResources(), 4), 0,
						KeydroidxDimens.dp(getResources(), 4), 0);
				right.setClickable(true);
				right.setOnClickListener(v -> {
					setFocusIndex(index);
					if (def.step != null) {
						def.step.step(1);
						rebuildCurrentPage();
					}
				});
				vs.addView(right);
				rv.rightArrow = right;

				row.addView(vs);
				break;
			}
			default:
				break;
		}

		row.setOnClickListener(v -> {
			setFocusIndex(index);
			performRowAction(def);
		});
		rv.root = row;
		return rv;
	}

	/** 圆角轨道 + 圆形滑块（开 = 主题 accent，关 = 灰）。 */
	private View createSwitchView(boolean on) {
		FrameLayout track = new FrameLayout(this);
		GradientDrawable bg = new GradientDrawable();
		bg.setShape(GradientDrawable.RECTANGLE);
		bg.setCornerRadius(KeydroidxDimens.dp(getResources(), 7));
		bg.setColor(on ? accentColor() : 0xFF5A616B);
		track.setBackground(bg);

		View thumb = new View(this);
		GradientDrawable tb = new GradientDrawable();
		tb.setShape(GradientDrawable.OVAL);
		tb.setColor(0xFFFFFFFF);
		thumb.setBackground(tb);
		FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
				KeydroidxDimens.dp(getResources(), 10), KeydroidxDimens.dp(getResources(), 10));
		lp.gravity = Gravity.CENTER_VERTICAL | (on ? Gravity.END : Gravity.START);
		lp.setMarginStart(KeydroidxDimens.dp(getResources(), 2));
		lp.setMarginEnd(KeydroidxDimens.dp(getResources(), 2));
		track.addView(thumb, lp);
		return track;
	}

	/** 行主文字色：取主题 textColor，主题未就绪时回退白色。 */
	private int nameColor() {
		return theme != null ? theme.textColor : 0xFFFFFFFF;
	}

	/** 行次要文字色：取主题 subTextColor。 */
	private int subColor() {
		return theme != null ? theme.subTextColor : 0xFF8A94A0;
	}

	private int accentColor() {
		return theme != null ? theme.accentColor : 0xFFFF2E51;
	}

	// ============================
	// 焦点管理
	// ============================

	private void setFocusIndex(int index) {
		if (index < 0 || index >= rowViews.size()) {
			return;
		}
		if (selectedView != null) {
			selectedView.setBackground(null);
			applyRowTextColors(focusIndex, false);
		}
		focusIndex = index;
		selectedView = rowViews.get(index).root;
		selectedView.setBackground(KeydroidxTheme.createSelectionDrawable(this, 4));
		applyRowTextColors(index, true);
		scrollToVisible(index);
		updateBottomBar();
	}

	/** 底栏随焦点行刷新：行级左软键（如配置行的「删除」）优先，否则沿用页面说明开关。 */
	private void updateBottomBar() {
		if (shaderTuning || currentPage == null) {
			return;
		}
		String left = "";
		if (focusIndex >= 0 && focusIndex < rowViews.size()) {
			Row def = rowViews.get(focusIndex).def;
			if (def.leftSoftText != null) {
				left = def.leftSoftText;
			} else if (currentPage.showHelp) {
				left = "说明";
			}
		} else if (currentPage.showHelp) {
			left = "说明";
		}
		setBottomBar(left, currentPage.title, "返回");
	}

	/** 聚焦行反白：名称/副行/箭头/图标/数值一并切换，非聚焦行回到主题色。 */
	private void applyRowTextColors(int index, boolean focused) {
		if (index < 0 || index >= rowViews.size()) {
			return;
		}
		RowViews rv = rowViews.get(index);
		int nc = focused ? COLOR_NAME_FOCUS : nameColor();
		int sc = focused ? COLOR_SUB_FOCUS : subColor();
		rv.name.setTextColor(nc);
		if (rv.sub != null) {
			rv.sub.setTextColor(sc);
		}
		if (rv.arrow != null) {
			rv.arrow.setTextColor(sc);
		}
		if (rv.value != null) {
			rv.value.setTextColor(sc);
		}
		if (rv.leftArrow != null) {
			rv.leftArrow.setTextColor(sc);
		}
		if (rv.rightArrow != null) {
			rv.rightArrow.setTextColor(sc);
		}
		if (rv.icon != null) {
			rv.icon.setImageDrawable(KeydroidxIcons.get(this, rv.def.icon, nc, 20));
		}
	}

	private void moveFocus(int delta) {
		int count = rowViews.size();
		if (count == 0) {
			return;
		}
		int next = focusIndex < 0 ? 0 : focusIndex;
		for (int step = 0; step < count; step++) {
			next = (next + delta + count) % count;
			if (isItemSelectable(next)) {
				break;
			}
		}
		setFocusIndex(next);
	}

	/** 某行是否可被方向键选中（当前无禁用项，保留扩展点）。 */
	private boolean isItemSelectable(int index) {
		return true;
	}

	private void scrollToVisible(int index) {
		if (listScroll == null) {
			return;
		}
		// 必须等一帧：renderPage 刚 addView 的行尚未 measure/layout，
		// 此时 getTop/getBottom 均为 0，直接滚动会算错位置（焦点移出视口不跟随）。
		final int target = index;
		listScroll.post(() -> {
			if (target < 0 || target >= rowViews.size()) {
				return;
			}
			View child = rowViews.get(target).root;
			int top = child.getTop();
			int bottom = child.getBottom();
			int visibleTop = listScroll.getScrollY();
			int visibleBottom = visibleTop + listScroll.getHeight();
			if (top < visibleTop) {
				listScroll.smoothScrollTo(0, Math.max(top, 0));
			} else if (bottom > visibleBottom) {
				listScroll.smoothScrollTo(0, bottom - listScroll.getHeight());
			}
		});
	}

	// ============================
	// 动作分派
	// ============================

	private void performRowAction(Row def) {
		if (params == null && def.type != Row.NAV) {
			return;
		}
		switch (def.type) {
			case Row.NAV:
				if (def.action != null) {
					def.action.run();
				}
				break;
			case Row.TOGGLE:
				if (def.action != null) {
					def.action.run();
					rebuildCurrentPage();
				}
				break;
			case Row.VALUE:
				// CENTER = 数字全屏编辑（下一步）；左右键已由行内箭头/方向键直接步进
				if (def.action != null) {
					def.action.run();
				}
				break;
			default:
				break;
		}
	}

	private void onOptions() {
		// 着色器调节页：左软键即「确定」
		if (shaderTuning) {
			confirmShaderTune();
			return;
		}
		KeydroidxLog.i(TAG, "查看本项说明");
		// 左软键「说明」= 直接显示当前行的长文案（无说明时提示）
		String description = currentRowDescription();
		if (description == null) {
			toast("当前项没有说明");
			return;
		}
		showTextDialog(rowViews.get(focusIndex).def.title, description);
	}

	// ============================
	// 加载配置文件（对应旧 LoadProfileDialog：列表 + 2 个复选）
	// ============================

	private Page buildLoadProfilePage() {
		List<Row> rows = new ArrayList<>();
		// 先决定本次要搬运的内容，再选配置：选中配置即加载，不再需要「加载」行
		rows.add(Row.toggle("包含屏幕配置",
				() -> loadConfigChecked ? "将覆盖当前屏幕/字体/系统属性" : "不加载屏幕设置",
				() -> loadConfigChecked,
				() -> loadConfigChecked = !loadConfigChecked));
		rows.add(Row.toggle("包含按键布局",
				() -> loadKeyboardChecked ? "将覆盖当前按键布局" : "不加载按键布局",
				() -> loadKeyboardChecked,
				() -> loadKeyboardChecked = !loadKeyboardChecked));
		List<Profile> profiles = ProfilesManager.getProfilesForSettings();
		Collections.sort(profiles);
		if (profiles.isEmpty()) {
			rows.add(Row.info("（暂无已保存的配置）", () -> "可先用「保存配置文件」创建"));
		}
		for (Profile profile : profiles) {
			Row row = Row.nav(null, profile.getName(), () -> profileSummary(profile),
					() -> loadProfileNow(profile));
			row.showArrow = false;
			// 光标停在本配置上时左软键变「删除」；全局配置 nokia_global 受保护，不提供删除
			if (!KeydroidxGlobalProfile.PROFILE_NAME.equals(profile.getName())) {
				row.leftSoftText = "删除";
				row.leftSoftAction = () -> confirmDeleteProfile(profile.getName());
			}
			rows.add(row);
		}
		return new Page("加载配置文件", rows, this::buildLoadProfilePage);
	}

	private void confirmDeleteProfile(String name) {
		List<KeydroidxOptionsDialog.OptionItem> items = new ArrayList<>();
		items.add(new KeydroidxOptionsDialog.OptionItem(0, "删除", true, false,
				() -> doDeleteProfile(name)));
		items.add(new KeydroidxOptionsDialog.OptionItem(0, "取消", true, false, () -> {
		}));
		KeydroidxOptionsDialog.show(getSupportFragmentManager(),
				"删除配置\n确定删除「" + name + "」？", items);
	}

	private void doDeleteProfile(String name) {
		File dir = new File(Config.getProfilesDir(), name);
		boolean deleted = FileUtils.deleteDirectory(dir);
		KeydroidxLog.i(TAG, "删除配置 " + name + " -> " + deleted);
		toast(deleted ? "已删除 " + name : "删除失败");
		rebuildCurrentPage();
	}

	private String profileSummary(Profile profile) {
		boolean hasConfig = profile.hasConfig() || profile.hasOldConfig();
		return (hasConfig ? "有屏幕配置" : "无屏幕配置")
				+ " · " + (profile.hasKeyLayout() ? "有按键布局" : "无按键布局")
				+ " · 按确认加载";
	}

	/** 选中配置即执行加载（开关决定覆盖内容），完成后返回主列表。 */
	private void loadProfileNow(Profile profile) {
		if (!loadConfigChecked && !loadKeyboardChecked) {
			toast("请至少选择一项内容");
			return;
		}
		if (configDir == null) {
			return;
		}
		try {
			ProfilesManager.loadForSettings(profile, configDir.getPath(),
					loadConfigChecked, loadKeyboardChecked);
			// 同旧界面：加载后重读配置并刷新页面
			loadParams();
			toast("已加载 " + profile.getName());
			backPage();
		} catch (IOException e) {
			KeydroidxLog.e(TAG, "加载配置文件失败", e);
			toast("加载失败");
		}
	}

	// ============================
	// 保存配置文件（对应旧 SaveProfileDialog：名称 + 3 个复选 + 重名覆盖确认）
	// ============================

	private Page buildSaveProfilePage() {
		List<Row> rows = new ArrayList<>();
		rows.add(Row.value("名称", () -> "保存后的配置名（可修改）",
				() -> saveProfileName == null || saveProfileName.isEmpty() ? "(未命名)" : saveProfileName,
				null,
				this::editProfileName));
		rows.add(Row.toggle("包含屏幕配置", () -> "屏幕/字体/系统属性",
				() -> saveConfigChecked,
				() -> saveConfigChecked = !saveConfigChecked));
		rows.add(Row.toggle("包含按键布局", () -> "虚拟键盘布局",
				() -> saveKeyboardChecked,
				() -> saveKeyboardChecked = !saveKeyboardChecked));
		rows.add(Row.toggle("设为默认配置", () -> "新建应用默认使用该配置",
				() -> saveDefaultChecked,
				() -> saveDefaultChecked = !saveDefaultChecked));
		Row saveRow = Row.nav(null, "保存", () -> "写入配置文件", this::doSaveProfile);
		saveRow.showArrow = false;
		rows.add(saveRow);
		return new Page("保存配置文件", rows, this::buildSaveProfilePage);
	}

	/** 名称全屏编辑（默认已填好，可直接保存）。 */
	private void editProfileName() {
		KeydroidxTextInputFragment page = KeydroidxTextInputFragment.newInstance(
				"配置名称", saveProfileName == null ? "" : saveProfileName,
				"可修改名称；/ \\ : * ? \" < > | 会被过滤", false, 24);
		page.setOnConfirmListener(text -> {
			saveProfileName = text == null ? "" : text.trim();
			rebuildCurrentPage();
		});
		numericEditing = false;
		hexEditing = false;
		openFragment(page);
	}

	private String defaultProfileName() {
		List<Profile> profiles = ProfilesManager.getProfilesForSettings();
		for (int i = 1; i < 100; i++) {
			String name = "配置" + i;
			boolean exists = false;
			for (Profile profile : profiles) {
				if (profile.getName().equals(name)) {
					exists = true;
					break;
				}
			}
			if (!exists) {
				return name;
			}
		}
		return "配置" + (System.currentTimeMillis() % 10000);
	}

	private void doSaveProfile() {
		if (configDir == null) {
			return;
		}
		String name = saveProfileName == null ? "" : saveProfileName.trim()
				.replaceAll("[/\\\\:*?\"<>|]", "");
		if (name.isEmpty()) {
			toast("请输入配置名称");
			return;
		}
		File config = new File(Config.getProfilesDir(), name + Config.MIDLET_CONFIG_FILE);
		if (config.exists()) {
			confirmOverwriteProfile(name);
			return;
		}
		saveProfile(name);
	}

	/** 重名覆盖确认（同旧弹窗 alertRewriteExists）。 */
	private void confirmOverwriteProfile(String name) {
		List<KeydroidxOptionsDialog.OptionItem> items = new ArrayList<>();
		items.add(new KeydroidxOptionsDialog.OptionItem(0, "覆盖", true, false,
				() -> saveProfile(name)));
		items.add(new KeydroidxOptionsDialog.OptionItem(0, "取消", true, false, () -> {
			saveProfileName = name;
			rebuildCurrentPage();
		}));
		KeydroidxOptionsDialog.show(getSupportFragmentManager(),
				"配置已存在\n覆盖「" + name + "」？", items);
	}

	private void saveProfile(String name) {
		try {
			// 同旧界面：先保存当前参数，再复制到配置目录
			persist();
			Profile profile = new Profile(name);
			ProfilesManager.saveForSettings(profile, configDir.getPath(),
					saveConfigChecked, saveKeyboardChecked);
			if (saveDefaultChecked) {
				PreferenceManager.getDefaultSharedPreferences(this).edit()
						.putString(ru.playsoftware.j2meloader.util.Constants.PREF_DEFAULT_PROFILE, name)
						.apply();
			}
			toast("已保存 " + name);
			backPage();
		} catch (IOException e) {
			KeydroidxLog.e(TAG, "保存配置文件失败", e);
			toast("保存失败");
		}
	}

	/** 当前焦点行若有长说明（原界面 ⓘ 按钮内容），返回对应文案。 */
	private String currentRowDescription() {
		if (focusIndex < 0 || focusIndex >= rowViews.size()) {
			return null;
		}
		String title = rowViews.get(focusIndex).def.title;
		if (title == null) {
			return null;
		}
		switch (title) {
			case "隐藏软键栏":
				return getString(R.string.pref_force_fullscreen_hint);
			case "强制铺满":
				return getString(R.string.pref_force_stretch_fill_hint);
			case "缩放类型":
				return getString(R.string.pref_screen_scale_type_hint);
			default:
				return null;
		}
	}

	/** 长文本说明弹窗（可滚动，任意键关闭）。 */
	private void showTextDialog(String title, String message) {
		Dialog dialog = new Dialog(this);
		dialog.setContentView(R.layout.dialog_keydroidx_widget_options);
		dialog.setCancelable(false);
		if (dialog.getWindow() != null) {
			dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
					ViewGroup.LayoutParams.WRAP_CONTENT);
			dialog.getWindow().setGravity(Gravity.BOTTOM);
			dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
		}
		KeydroidxTheme.ThemeDef t = KeydroidxTheme.getCurrentTheme(this);
		TextView titleView = dialog.findViewById(R.id.widgetOptionsTitle);
		if (titleView != null) {
			titleView.setText(title);
			KeydroidxFontManager.textSize(titleView, 13);
		}
		View titleBar = dialog.findViewById(R.id.widgetOptionsTitleBar);
		if (titleBar != null) {
			titleBar.setBackground(KeydroidxTheme.createSoftKeyDrawable(t));
		}
		View bottomBar = dialog.findViewById(R.id.widgetOptionsBottomBar);
		if (bottomBar != null) {
			bottomBar.setBackground(KeydroidxTheme.createSoftKeyDrawable(t));
		}
		LinearLayout container = dialog.findViewById(R.id.widgetOptionsList);
		if (container != null) {
			container.removeAllViews();
			container.setBackground(KeydroidxTheme.createDialogBodyDrawable(t));
			ScrollView scroll = new ScrollView(this);
			scroll.setLayoutParams(new LinearLayout.LayoutParams(
					ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
			TextView text = new TextView(this);
			text.setText(message);
			text.setTextColor(t.textColor);
			int pad = KeydroidxDimens.dp(getResources(), 8);
			text.setPadding(pad, pad, pad, pad);
			KeydroidxFontManager.textSize(text, 11);
			scroll.addView(text);
			container.addView(scroll);
		}
		KeydroidxKeyBinding binding = new KeydroidxKeyBinding(this);
		dialog.setOnShowListener(d -> io.github.cctyl.nokia.common.ui.focus.KeydroidxDialogFocus
				.forceNonTouchMode(dialog));
		dialog.setOnKeyListener((d, keyCode, event) -> {
			if (event.getAction() != KeyEvent.ACTION_DOWN) {
				return true;
			}
			int action = binding.resolveAction(event);
			if (keyCode == KeyEvent.KEYCODE_BACK
					|| keyCode == KeyEvent.KEYCODE_SOFT_RIGHT
					|| keyCode == KeyEvent.KEYCODE_SOFT_LEFT
					|| keyCode == KeyEvent.KEYCODE_ENTER
					|| keyCode == KeyEvent.KEYCODE_DPAD_CENTER
					|| action == KeydroidxKeyBinding.ACTION_SELECT) {
				dialog.dismiss();
			}
			return true;
		});
		dialog.show();
	}

	/** 恢复默认设置（同旧界面：new ProfileModel(configDir)，退出时随 onPause 保存）。 */
	private void confirmResetSettings() {
		List<KeydroidxOptionsDialog.OptionItem> items = new ArrayList<>();
		items.add(new KeydroidxOptionsDialog.OptionItem(0, "确定", true, false, () -> {
			if (configDir == null) {
				return;
			}
			params = new ProfileModel(configDir);
			rebuildCurrentPage();
			toast("已恢复默认设置（退出时保存）");
		}));
		items.add(new KeydroidxOptionsDialog.OptionItem(0, "取消", true, false, () -> {
		}));
		KeydroidxOptionsDialog.show(getSupportFragmentManager(),
				"恢复默认设置\n将把所有选项恢复为默认值，确定？", items);
	}

	/** 重置按键布局（同旧界面：删除 profile 下的 keylayout 文件）。 */
	private void confirmResetKeyLayout() {
		List<KeydroidxOptionsDialog.OptionItem> items = new ArrayList<>();
		items.add(new KeydroidxOptionsDialog.OptionItem(0, "确定", true, false, () -> {
			if (configDir == null) {
				return;
			}
			File file = new File(configDir, Config.MIDLET_KEY_LAYOUT_FILE);
			boolean deleted = file.exists() && file.delete();
			toast(deleted ? "按键布局已重置" : "没有可重置的按键布局");
		}));
		items.add(new KeydroidxOptionsDialog.OptionItem(0, "取消", true, false, () -> {
		}));
		KeydroidxOptionsDialog.show(getSupportFragmentManager(),
				"重置按键布局\n将删除当前按键布局，确定？", items);
	}

	private void toast(String text) {
		Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
	}

	/** 底部软键栏触摸点击：等效对应物理软键（触屏机也可完整操作）。 */
	private void bindBottomBarTouch() {
		View left = findViewById(R.id.bottomLeft);
		View center = findViewById(R.id.bottomCenter);
		View right = findViewById(R.id.bottomRight);
		if (left != null) {
			left.setOnClickListener(v -> onOptions());
		}
		if (center != null) {
			center.setOnClickListener(v -> {
				if (focusIndex >= 0 && focusIndex < rowViews.size()) {
					performRowAction(rowViews.get(focusIndex).def);
				}
			});
		}
		if (right != null) {
			right.setOnClickListener(v -> backPage());
		}
	}

	// ============================
	// 按键分发（DOWN/UP 配对 + 连发过滤，同 KeydroidxDesktopActivity）
	// ============================

	@Override
	public boolean dispatchKeyEvent(@NonNull KeyEvent event) {
		if (event.getAction() != KeyEvent.ACTION_DOWN) {
			if (event.getKeyCode() == lastHandledDownKeyCode) {
				return true;
			}
			return super.dispatchKeyEvent(event);
		}

		if (keyBinding == null) {
			return super.dispatchKeyEvent(event);
		}
		keyBinding.reload();
		int action = keyBinding.resolveAction(event);

		// 生态 Fragment 子页（如全屏编辑页）在前台时，按键优先交给它；
		// 未消费的方向键/数字键继续下发到 View 层（EditText 光标移动与文本输入）。
		KeydroidxFocusHost host = foregroundFocusHost();
		if (host != null) {
			if (event.getRepeatCount() > 0 && !isDirectionAction(action)) {
				return true;
			}
			// 数字/HEX 编辑页：数字、字母（A-F）、退格、左右键由本层直接编辑 EditText，
			// 绕过 OEM 输入法对物理按键的 T9 转换（设备实测会把 300 转成符号/汉字）。
			if ((numericEditing || hexEditing) && handleEditorKey(event.getKeyCode())) {
				lastHandledDownKeyCode = event.getKeyCode();
				return true;
			}
			if (dispatchToFragment(host, action, event.getKeyCode())) {
				lastHandledDownKeyCode = event.getKeyCode();
				return true;
			}
			return super.dispatchKeyEvent(event);
		}

		// 长按连发只放行方向键，其余动作只响应首次按下
		if (event.getRepeatCount() > 0 && !isDirectionAction(action)) {
			return true;
		}

		if (handleAction(action, event.getKeyCode())) {
			lastHandledDownKeyCode = event.getKeyCode();
			return true;
		}
		return super.dispatchKeyEvent(event);
	}

	private boolean handleAction(int action, int keyCode) {
		switch (action) {
			case KeydroidxKeyBinding.ACTION_UP:
				moveFocus(-1);
				return true;
			case KeydroidxKeyBinding.ACTION_DOWN:
				moveFocus(1);
				return true;
			case KeydroidxKeyBinding.ACTION_LEFT:
				stepFocusedValue(-1);
				return true;
			case KeydroidxKeyBinding.ACTION_RIGHT:
				stepFocusedValue(1);
				return true;
			case KeydroidxKeyBinding.ACTION_SELECT:
				if (focusIndex >= 0 && focusIndex < rowViews.size()) {
					performRowAction(rowViews.get(focusIndex).def);
				}
				return true;
			case KeydroidxKeyBinding.ACTION_SOFT_LEFT: {
				// 行级左软键优先（如配置行的「删除」），否则走页面的「说明」
				Row focused = (focusIndex >= 0 && focusIndex < rowViews.size())
						? rowViews.get(focusIndex).def : null;
				if (focused != null && focused.leftSoftAction != null) {
					focused.leftSoftAction.run();
					return true;
				}
				onOptions();
				return true;
			}
			case KeydroidxKeyBinding.ACTION_SOFT_RIGHT:
				backPage();
				return true;
			default:
				if (keyCode == KeyEvent.KEYCODE_BACK) {
					backPage();
					return true;
				}
				return false;
		}
	}

	/** 左右键仅在 VALUE 行生效（步进 + 立即保存）。 */
	private void stepFocusedValue(int delta) {
		if (focusIndex < 0 || focusIndex >= rowViews.size()) {
			return;
		}
		Row def = rowViews.get(focusIndex).def;
		if (def.type == Row.VALUE && def.step != null) {
			def.step.step(delta);
			rebuildCurrentPage();
		}
	}

	private static boolean isDirectionAction(int action) {
		return action == KeydroidxKeyBinding.ACTION_UP
				|| action == KeydroidxKeyBinding.ACTION_DOWN
				|| action == KeydroidxKeyBinding.ACTION_LEFT
				|| action == KeydroidxKeyBinding.ACTION_RIGHT;
	}

	// ============================
	// 文案辅助
	// ============================

	private String item(int arrayRes, int index) {
		String[] arr = getResources().getStringArray(arrayRes);
		if (index < 0 || index >= arr.length) {
			return "--";
		}
		return arr[index];
	}

	/** 缩放类型短名（弹窗内保留完整说明，行内只显示短名）。 */
	private String shortScaleType(int type) {
		switch (type) {
			case 0: return "不缩放";
			case 2: return "填充窗口";
			default: return "适应窗口";
		}
	}

	private static int clamp(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}

	private static String scaleTypeName(int type) {
		switch (type) {
			case 0: return "不缩放";
			case 2: return "填充窗口";
			default: return "适应窗口";
		}
	}

	private static String graphicsModeName(int mode) {
		switch (mode) {
			case 0: return "软件";
			case 2: return "硬件(窗口)";
			case 3: return "硬件(表面)";
			default: return "硬件(GLES)";
		}
	}

	private static String layoutName(int layout) {
		switch (layout) {
			case 1: return "Siemens";
			case 2: return "Motorola";
			case 3: return "Custom";
			default: return "Nokia/SE";
		}
	}

	/** 从系统属性文本解析 microedition.encoding 行；缺失时回退默认值。 */
	private static String encodingOf(String systemProperties) {
		String fallback = "ISO-8859-1";
		if (TextUtils.isEmpty(systemProperties)) {
			return fallback;
		}
		String[] lines = systemProperties.split("[\\n\\r]+");
		for (int i = lines.length - 1; i >= 0; i--) {
			String line = lines[i].trim();
			if (line.startsWith("microedition.encoding:")) {
				String value = line.substring("microedition.encoding:".length()).trim();
				return value.isEmpty() ? fallback : value;
			}
		}
		return fallback;
	}
}
