package ru.playsoftware.j2meloader.nokia;

import android.content.pm.PackageManager;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import java.io.File;

import io.github.cctyl.nokia.common.log.KeydroidxLog;
import io.github.cctyl.nokia.common.ui.KeydroidxFontManager;
import io.github.cctyl.nokia.common.ui.KeydroidxIcons;
import io.github.cctyl.nokia.common.ui.KeydroidxTheme;
import io.github.cctyl.nokia.common.util.KeydroidxDimens;

import ru.playsoftware.j2meloader.R;
import ru.playsoftware.j2meloader.config.Config;
import ru.playsoftware.j2meloader.config.ProfileModel;
import ru.playsoftware.j2meloader.config.ProfilesManager;

/**
 * JAR 全局设置（按键机版）—— 主列表页。
 * <p>
 * 按设计原型 {@code prototypes/jar-global-settings-v2-full.html} 屏① 实现：
 * 四个分组（屏幕与显示 / 字体 / 按键与输入 / 系统属性）+ 焦点高亮 + 底部软键栏。
 * 与旧版 {@code ConfigActivity}（触屏表单）并存，便于逐项对比功能是否齐全；
 * 旧界面与其入口均保留，确认后再切换。
 * <p>
 * 主题与桌面同源（沿用桌面 {@code KeydroidxDesktopActivity} 的装配方式）：
 * <ul>
 *     <li>背景：{@link KeydroidxTheme#createBackgroundDrawable} 主题渐变 +
 *         {@link KeydroidxWallpaper} 自定义壁纸（异步解码后叠加）；</li>
 *     <li>底栏：{@link KeydroidxTheme#createSoftKeyDrawable} 主题渐变，
 *         左右软键文字用 {@code theme.accentColor}；</li>
 *     <li>顶栏：{@link StatusBarController} 接管信号/WiFi/电量等真实状态图标
 *         （时钟由基类维护）；列表文字色取 {@code theme.textColor/subTextColor}。</li>
 * </ul>
 * <p>
 * 本步只做主列表：CENTER 确认与左软键「选项」暂以 Toast 占位，
 * 二级页 / 弹窗 / 选项菜单在后续步骤接入。
 * <p>
 * 按键语义（生态统一约定）：
 * <ul>
 *     <li>UP / DOWN：移动焦点（循环导航）；</li>
 *     <li>CENTER：确认当前分组（待接入子页）；</li>
 *     <li>左软键：选项菜单（待接入）；</li>
 *     <li>右软键 / BACK：返回上一界面；</li>
 *     <li>已消费按键的 UP / REPEAT 一并吞掉（DOWN/UP 配对），长按连发仅方向键放行。</li>
 * </ul>
 */
public class KeydroidxJarGlobalSettingsActivity extends KeydroidxBaseActivity {

	private static final String TAG = "JarGlobalSettings";

	/** 分组名（与行序一一对应）。 */
	private static final String[] GROUP_TITLES = {"屏幕与显示", "字体", "按键与输入", "系统属性"};
	/** 分组图标（Material Icons 矢量字符，来自 common KeydroidxIcons）。 */
	private static final String[] GROUP_ICONS = {
			KeydroidxIcons.ICON_DISPLAY, KeydroidxIcons.ICON_FONT,
			KeydroidxIcons.ICON_KEYPAD, KeydroidxIcons.ICON_SYSTEM};
	/** 摘要副行兜底文案：全局 profile 读取失败时使用，保证界面不为空。 */
	private static final String[] GROUP_SUBTITLES_FALLBACK = {
			"虚拟屏 / 缩放 / 图形 / FPS",
			"字号三档 / 预设 / 抗锯齿",
			"触摸 / 按键布局 / 虚拟键盘",
			"编码 / microedition 属性"};

	/** 聚焦行配色（高亮底上的反白；非聚焦行颜色取主题 textColor/subTextColor）。 */
	private static final int COLOR_NAME_FOCUS = 0xFFFFFFFF;
	private static final int COLOR_SUB_FOCUS = 0xFFFFD0D9;
	private static final int COLOR_ARROW_FOCUS = 0xFFFFFFFF;

	private KeydroidxKeyBinding keyBinding;
	/** 最近一次被本层消费（DOWN）的 keyCode，用于吞掉配对的 UP / REPEAT。 */
	private int lastHandledDownKeyCode = KeyEvent.KEYCODE_UNKNOWN;

	private StatusBarController statusBarController;
	private boolean resumedFlag = false;
	private KeydroidxTheme.ThemeDef theme;

	private ScrollView listScroll;
	private View[] itemViews;
	private ImageView[] rowIconViews;
	private TextView[] tvNames;
	private TextView[] tvSubtitles;
	private TextView[] tvArrows;
	private int focusIndex = -1;
	private View selectedView;

	@Override
	protected void onCreate(Bundle savedInstanceState) {
		// 壁纸解码预热：先起后台线程，首帧先铺主题渐变，解码完成后再叠加壁纸层（同桌面）
		KeydroidxWallpaper.preloadAsync(this, null);
		super.onCreate(savedInstanceState);
		setContentView(R.layout.activity_keydroidx_jar_settings);
		applyCurrentTheme();
		setupKeydroidxUi();

		keyBinding = new KeydroidxKeyBinding(this);
		statusBarController = new StatusBarController(this);
		listScroll = findViewById(R.id.jarSettingsScroll);

		buildList();
		refreshSummaries();
		bindBottomBarTouch();
		setBottomBar("选项", "JAR 全局设置", "返回");
		setFocusIndex(0);
		KeydroidxLog.i(TAG, "按键机版 JAR 全局设置已打开");
	}

	@Override
	protected void onResume() {
		super.onResume();
		resumedFlag = true;
		if (keyBinding != null) {
			keyBinding.reload();
		}
		// 从二级页/编辑页返回后重读全局 profile，保证摘要与最新配置一致
		refreshSummaries();
		scheduleStatusBarStart();
	}

	@Override
	protected void onPause() {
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

	/**
	 * 应用全屏背景：先铺主题渐变保证首帧立刻可见，自定义壁纸解码完成后再叠加。
	 */
	private void applyWallpaper(final KeydroidxTheme.ThemeDef themeDef) {
		final View wall = findViewById(R.id.wallpaper);
		if (wall == null) {
			return;
		}
		wall.setBackground(KeydroidxTheme.createBackgroundDrawable(themeDef));
		// 未设置自定义壁纸：主题渐变就是最终背景
		if (!KeydroidxWallpaper.hasCustomWallpaper(this)) {
			return;
		}
		// 已解码：一次性铺好「渐变 + 壁纸」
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
	// 列表构建（行结构同桌面设置分组页：图标 + 名称 + 摘要 + 箭头）
	// ============================

	private void buildList() {
		LinearLayout list = findViewById(R.id.jarSettingsList);
		if (list == null) {
			KeydroidxLog.e(TAG, "列表容器缺失（jarSettingsList），界面不完整");
			return;
		}
		int count = GROUP_TITLES.length;
		itemViews = new View[count];
		rowIconViews = new ImageView[count];
		tvNames = new TextView[count];
		tvSubtitles = new TextView[count];
		tvArrows = new TextView[count];

		for (int i = 0; i < count; i++) {
			LinearLayout row = new LinearLayout(this);
			row.setOrientation(LinearLayout.HORIZONTAL);
			row.setGravity(Gravity.CENTER_VERTICAL);
			// 高度 WRAP_CONTENT + minHeight：点阵字体行盒放大后固定高度会裁掉文字
			row.setLayoutParams(new LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
			row.setMinimumHeight(KeydroidxDimens.dp(getResources(), 40));
			row.setPadding(KeydroidxDimens.dp(getResources(), 10), KeydroidxDimens.dp(getResources(), 5),
					KeydroidxDimens.dp(getResources(), 10), KeydroidxDimens.dp(getResources(), 5));
			row.setClickable(true);

			ImageView icon = new ImageView(this);
			icon.setLayoutParams(new LinearLayout.LayoutParams(
					KeydroidxDimens.dp(getResources(), 20), KeydroidxDimens.dp(getResources(), 20)));
			icon.setImageDrawable(KeydroidxIcons.get(this, GROUP_ICONS[i], nameColor(), 20));
			row.addView(icon);
			rowIconViews[i] = icon;

			LinearLayout textCol = new LinearLayout(this);
			textCol.setOrientation(LinearLayout.VERTICAL);
			LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
					0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
			colLp.setMarginStart(KeydroidxDimens.dp(getResources(), 8));
			textCol.setLayoutParams(colLp);

			TextView name = new TextView(this);
			name.setLayoutParams(new LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
			name.setText(GROUP_TITLES[i]);
			name.setTextColor(nameColor());
			KeydroidxFontManager.textSize(name, 12);
			textCol.addView(name);
			tvNames[i] = name;

			TextView sub = new TextView(this);
			sub.setLayoutParams(new LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
			sub.setTextColor(subColor());
			sub.setSingleLine(true);
			sub.setEllipsize(TextUtils.TruncateAt.END);
			KeydroidxFontManager.textSize(sub, 9);
			textCol.addView(sub);
			tvSubtitles[i] = sub;

			row.addView(textCol);

			TextView arrow = new TextView(this);
			LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
			arrowLp.setMarginStart(KeydroidxDimens.dp(getResources(), 6));
			arrow.setLayoutParams(arrowLp);
			arrow.setText(">");
			arrow.setTextColor(subColor());
			KeydroidxFontManager.textSize(arrow, 13);
			row.addView(arrow);
			tvArrows[i] = arrow;

			final int index = i;
			row.setOnClickListener(v -> {
				setFocusIndex(index);
				onSelect();
			});

			list.addView(row);
			itemViews[i] = row;
		}
	}

	/** 行主文字色：取当前主题 textColor（深色渐变背景下为白），主题未就绪时回退白色。 */
	private int nameColor() {
		return theme != null ? theme.textColor : 0xFFFFFFFF;
	}

	/** 行次要文字色：取当前主题 subTextColor。 */
	private int subColor() {
		return theme != null ? theme.subTextColor : 0xFF8A94A0;
	}

	// ============================
	// 摘要副行：从全局 profile 读取当前值（不进子页即可核对关键配置）
	// ============================

	private void refreshSummaries() {
		String[] subs = new String[GROUP_TITLES.length];
		System.arraycopy(GROUP_SUBTITLES_FALLBACK, 0, subs, 0, subs.length);
		try {
			ProfileModel p = ProfilesManager.loadConfig(
					new File(Config.getProfilesDir(), KeydroidxGlobalProfile.PROFILE_NAME));
			if (p != null) {
				subs[0] = p.screenWidth + "×" + p.screenHeight
						+ " · " + scaleTypeName(p.screenScaleType)
						+ " · " + graphicsModeName(p.graphicsMode);
				subs[1] = p.fontSizeSmall + " / " + p.fontSizeMedium + " / " + p.fontSizeLarge
						+ " · 抗锯齿 " + (p.fontAA ? "开" : "关");
				boolean touchMode = KeydroidxSettingsStorage.isTouchMode(this);
				subs[2] = layoutName(p.keyCodesLayout)
						+ " · 虚拟键盘 " + (touchMode ? "触屏接管" : (p.showKeyboard ? "开" : "关"));
				subs[3] = "编码 " + encodingOf(p.systemProperties);
			}
		} catch (Exception e) {
			KeydroidxLog.w(TAG, "读取全局 profile 摘要失败，使用占位文案: " + e.getMessage());
		}
		if (tvSubtitles == null) {
			return;
		}
		for (int i = 0; i < tvSubtitles.length; i++) {
			if (tvSubtitles[i] != null) {
				tvSubtitles[i].setText(subs[i]);
			}
		}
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

	// ============================
	// 焦点管理（同 KeydroidxListPageFragment 焦点三件套的 Activity 版）
	// ============================

	private void setFocusIndex(int index) {
		if (itemViews == null || index < 0 || index >= itemViews.length) {
			return;
		}
		if (selectedView != null) {
			selectedView.setBackground(null);
			applyRowTextColors(focusIndex, false);
		}
		focusIndex = index;
		selectedView = itemViews[index];
		selectedView.setBackground(KeydroidxTheme.createSelectionDrawable(this, 4));
		applyRowTextColors(index, true);
		scrollToVisible(index);
	}

	/**
	 * 聚焦行反白：名称/副行/箭头/图标一并切换，保证高亮底上的可读性；
	 * 非聚焦行回到主题文字色。
	 */
	private void applyRowTextColors(int index, boolean focused) {
		if (index < 0 || index >= itemViews.length) {
			return;
		}
		tvNames[index].setTextColor(focused ? COLOR_NAME_FOCUS : nameColor());
		tvSubtitles[index].setTextColor(focused ? COLOR_SUB_FOCUS : subColor());
		tvArrows[index].setTextColor(focused ? COLOR_ARROW_FOCUS : subColor());
		rowIconViews[index].setImageDrawable(KeydroidxIcons.get(this, GROUP_ICONS[index],
				focused ? COLOR_NAME_FOCUS : nameColor(), 20));
	}

	private void moveFocus(int delta) {
		int count = itemViews.length;
		int next = focusIndex;
		for (int step = 0; step < count; step++) {
			next = (next + delta + count) % count;
			if (isItemSelectable(next)) {
				break;
			}
		}
		setFocusIndex(next);
	}

	/** 某行是否可被方向键选中（本页无禁用项，保留扩展点）。 */
	private boolean isItemSelectable(int index) {
		return true;
	}

	private void scrollToVisible(int index) {
		if (listScroll == null || itemViews == null
				|| index < 0 || index >= itemViews.length) {
			return;
		}
		View child = itemViews[index];
		int top = child.getTop();
		int bottom = child.getBottom();
		int visibleTop = listScroll.getScrollY();
		int visibleBottom = visibleTop + listScroll.getHeight();
		if (top < visibleTop) {
			listScroll.smoothScrollTo(0, Math.max(top, 0));
		} else if (bottom > visibleBottom) {
			listScroll.smoothScrollTo(0, bottom - listScroll.getHeight());
		}
	}

	// ============================
	// 动作（本步：CENTER / 左软键以 Toast 占位，下一步接入子页与选项菜单）
	// ============================

	private void onSelect() {
		if (focusIndex < 0 || focusIndex >= GROUP_TITLES.length) {
			return;
		}
		KeydroidxLog.i(TAG, "确认分组: " + GROUP_TITLES[focusIndex]);
		Toast.makeText(this, "「" + GROUP_TITLES[focusIndex] + "」子页待实现（下一步）",
				Toast.LENGTH_SHORT).show();
	}

	private void onOptions() {
		KeydroidxLog.i(TAG, "选项菜单（待实现）");
		Toast.makeText(this, "选项菜单待实现（下一步）", Toast.LENGTH_SHORT).show();
	}

	/** 底部软键栏触摸点击：等效对应物理软键（触屏机也可完整操作本页）。 */
	private void bindBottomBarTouch() {
		View left = findViewById(R.id.bottomLeft);
		View center = findViewById(R.id.bottomCenter);
		View right = findViewById(R.id.bottomRight);
		if (left != null) {
			left.setOnClickListener(v -> onOptions());
		}
		if (center != null) {
			center.setOnClickListener(v -> onSelect());
		}
		if (right != null) {
			right.setOnClickListener(v -> finish());
		}
	}

	// ============================
	// 按键分发（同 KeydroidxDesktopActivity 的 DOWN/UP 配对与连发过滤模式）
	// ============================

	@Override
	public boolean dispatchKeyEvent(@NonNull KeyEvent event) {
		if (event.getAction() != KeyEvent.ACTION_DOWN) {
			// 对应 DOWN 已被本层消费的 UP / REPEAT 一并吞掉，
			// 避免落入 view 层级被系统合成 performClick 造成双触发。
			if (event.getKeyCode() == lastHandledDownKeyCode) {
				return true;
			}
			return super.dispatchKeyEvent(event);
		}

		if (keyBinding == null) {
			return super.dispatchKeyEvent(event);
		}
		// 每次按键前重读绑定，保证从按键绑定设置返回后立即生效
		keyBinding.reload();
		int action = keyBinding.resolveAction(event);

		// 长按连发只放行方向键（方向键连发是 S40 既有行为），其余动作只响应首次按下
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
			case KeydroidxKeyBinding.ACTION_SELECT:
				onSelect();
				return true;
			case KeydroidxKeyBinding.ACTION_SOFT_LEFT:
				onOptions();
				return true;
			case KeydroidxKeyBinding.ACTION_SOFT_RIGHT:
				finish();
				return true;
			default:
				// 返回键未绑定动作时兜底为导航返回
				if (keyCode == KeyEvent.KEYCODE_BACK) {
					finish();
					return true;
				}
				return false;
		}
	}

	private static boolean isDirectionAction(int action) {
		return action == KeydroidxKeyBinding.ACTION_UP
				|| action == KeydroidxKeyBinding.ACTION_DOWN
				|| action == KeydroidxKeyBinding.ACTION_LEFT
				|| action == KeydroidxKeyBinding.ACTION_RIGHT;
	}
}
