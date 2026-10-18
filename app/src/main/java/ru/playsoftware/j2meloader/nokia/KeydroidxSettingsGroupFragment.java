package ru.playsoftware.j2meloader.nokia;
import io.github.cctyl.nokia.common.ui.KeydroidxFontManager;

import io.github.cctyl.nokia.common.log.KeydroidxLog;
import io.github.cctyl.nokia.common.ui.KeydroidxIcons;
import io.github.cctyl.nokia.common.permission.KeydroidxPermissionManager;
import io.github.cctyl.nokia.common.update.KeydroidxUpdatePrefs;
import com.hjq.permissions.OnPermissionCallback;
import com.hjq.permissions.Permission;

import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import io.github.cctyl.nokia.common.ui.KeydroidxTheme;
import io.github.cctyl.nokia.common.util.KeydroidxDimens;
import java.util.ArrayList;
import java.util.List;

import ru.playsoftware.j2meloader.R;
import ru.playsoftware.j2meloader.nokia.iconpack.KeydroidxIconPack;
import ru.playsoftware.j2meloader.nokia.iconpack.KeydroidxIconPackManager;

/**
 * 桌面设置二级分组页。同一套纵向列表结构，按传入的分组 ID 展示不同细项：
 * <ul>
 *     <li>{@link #GROUP_APPEARANCE} 外观与显示：字体大小、界面字体、主题设置、壁纸设置；</li>
 *     <li>{@link #GROUP_KEYS} 按键与操作：按键绑定、应用向导；</li>
 *     <li>{@link #GROUP_CONTENT} 桌面内容：顶部快捷栏设置、桌面组件设置；</li>
 *     <li>{@link #GROUP_SYSTEM} 系统与权限：日志记录、默认桌面设置、通知中心、
 *         系统权限自检、自动检查更新、保活服务。</li>
 * </ul>
 * 由 {@link KeydroidxDesktopSettingsFragment} 通过 {@link #newInstance(int)} 打开。
 */
public class KeydroidxSettingsGroupFragment extends KeydroidxListPageFragment {

	public static final String ARG_GROUP = "group";

	public static final int GROUP_APPEARANCE = 0;
	public static final int GROUP_KEYS = 1;
	public static final int GROUP_CONTENT = 2;
	public static final int GROUP_SYSTEM = 3;

	/** 分组名（页面标题 + 顶部小标题）。 */
	public static String getGroupTitle(int group) {
		switch (group) {
			case GROUP_APPEARANCE: return "外观与显示";
			case GROUP_KEYS: return "按键与操作";
			case GROUP_CONTENT: return "桌面内容";
			case GROUP_SYSTEM: return "系统与权限";
			default: return "设置";
		}
	}

	private static String[] iconsOf(int group) {
		switch (group) {
			case GROUP_APPEARANCE:
				return new String[]{
						KeydroidxIcons.ICON_FONT,         // 字体大小
						KeydroidxIcons.ICON_FONT,         // 界面字体（像素字体/自定义字体）
						KeydroidxIcons.ICON_PALETTE,      // 主题设置
						KeydroidxIcons.ICON_WALLPAPER,    // 壁纸设置
						KeydroidxIcons.ICON_PALETTE,      // 图标包
				};
			case GROUP_KEYS:
				return new String[]{
						KeydroidxIcons.ICON_KEYPAD,       // 按键绑定
						KeydroidxIcons.ICON_ACTIVITY,     // 应用向导
						KeydroidxIcons.ICON_KEYPAD,       // 触屏模式
				};
			case GROUP_CONTENT:
				return new String[]{
						KeydroidxIcons.ICON_SHORTCUTS,    // 顶部快捷栏设置
						KeydroidxIcons.ICON_WIDGETS,      // 桌面组件设置
						KeydroidxIcons.ICON_TOGGLES,      // 快捷开关
				};
			case GROUP_SYSTEM:
				return new String[]{
						KeydroidxIcons.ICON_LOG,          // 日志记录
						KeydroidxIcons.ICON_HOME,         // 默认桌面设置
						KeydroidxIcons.ICON_NOTIFICATIONS, // 通知中心
						KeydroidxIcons.ICON_SETTINGS,     // 核心权限管理
						KeydroidxIcons.ICON_DOWNLOAD,     // 自动检查更新
						KeydroidxIcons.ICON_SHIELD,       // 保活服务
				};
			default:
				return new String[0];
		}
	}

	private static String[] namesOf(int group) {
		switch (group) {
			case GROUP_APPEARANCE:
				return new String[]{"字体大小", "字体选择", "主题设置", "壁纸设置", "图标包"};
			case GROUP_KEYS:
				return new String[]{"按键绑定", "应用向导", "触屏模式"};
			case GROUP_CONTENT:
				return new String[]{"顶部快捷栏设置", "桌面组件设置", "快捷开关"};
			case GROUP_SYSTEM:
				return new String[]{"日志记录", "默认桌面设置", "通知中心", "系统权限自检", "自动检查更新", "保活服务"};
			default:
				return new String[0];
		}
	}

	/** 字体大小档位（分组页 → 字体大小），作用于全部应用内文字。 */
	private static final float[] FONT_SCALES = {0.85f, 1.0f, 1.15f, 1.3f, 1.5f, 1.8f, 2.0f};
	private static final String[] FONT_LABELS = {"较小 (0.85x)", "标准 (1.0x)", "较大 (1.15x)", "特大 (1.3x)", "超大 (1.5x)", "巨大 (1.8x)", "极巨 (2.0x)"};

	/** 触屏模式项在「按键与操作」分组中的索引。 */
	private static final int KEYS_INDEX_TOUCH_MODE = 2;

	private int group;
	private String[] itemIcons;
	private String[] itemNames;
	private TextView[] tvNames;
	private ImageView[] ivIcons;
	private TextView[] tvArrows;
	/** 每行名称下方的原因小字（仅不可用项显示，如屏幕过小时的触屏模式）。 */
	private TextView[] tvHints;

	public static KeydroidxSettingsGroupFragment newInstance(int group) {
		KeydroidxSettingsGroupFragment f = new KeydroidxSettingsGroupFragment();
		Bundle args = new Bundle();
		args.putInt(ARG_GROUP, group);
		f.setArguments(args);
		return f;
	}

	@Override
	protected int getLayoutRes() {
		return R.layout.fragment_keydroidx_settings_group;
	}

	@Override
	public void onCreate(@Nullable Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		// 分组号必须在这里（onCreate）读取：getPageTitle() 直接返回 getGroupTitle(group)，
		// 而底栏紧随 onPageCreated 装配 —— 若在 onPageCreated 里才赋值，装配时仍为 Java 默认值
		// 0（= GROUP_APPEARANCE），非首个分组的中栏会错误显示「外观与显示」。
		Bundle args = getArguments();
		group = args != null ? args.getInt(ARG_GROUP, GROUP_APPEARANCE) : GROUP_APPEARANCE;
	}

	@Override
	protected void onPageCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
		itemIcons = iconsOf(group);
		itemNames = namesOf(group);

		// 顶部小标题 = 分组名
		TextView title = view.findViewById(R.id.settingsTitle);
		if (title != null) {
			title.setText(getGroupTitle(group));
		}

		LinearLayout listLayout = view.findViewById(R.id.settingsList);
		if (listLayout == null) return;

		listScroll = view.findViewById(R.id.settingsScroll);
		constrainScrollHeight(view, listScroll);

		itemViews = new View[itemNames.length];
		tvNames = new TextView[itemNames.length];
		ivIcons = new ImageView[itemNames.length];
		tvArrows = new TextView[itemNames.length];
		tvHints = new TextView[itemNames.length];
		for (int i = 0; i < itemNames.length; i++) {
			LinearLayout row = new LinearLayout(requireContext());
			row.setOrientation(LinearLayout.HORIZONTAL);
			row.setGravity(Gravity.CENTER_VERTICAL);
			// 高度 WRAP_CONTENT + minHeight：fontScale/点阵字体行盒放大后固定 36dp 会裁掉文字
			row.setLayoutParams(new LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
			row.setMinimumHeight(KeydroidxDimens.dp(getResources(), 36));
			row.setPadding(KeydroidxDimens.dp(getResources(), 10), KeydroidxDimens.dp(getResources(), 4),
					KeydroidxDimens.dp(getResources(), 10), KeydroidxDimens.dp(getResources(), 4));
			row.setClickable(true);

			// 图标（Material Icons 矢量字符）
			ImageView ivIcon = new ImageView(requireContext());
			ivIcon.setLayoutParams(new LinearLayout.LayoutParams(
					KeydroidxDimens.dp(getResources(), 20), KeydroidxDimens.dp(getResources(), 20)));
			ivIcon.setImageDrawable(KeydroidxIcons.get(requireContext(), itemIcons[i], 0xFFFFFFFF, 20));
			row.addView(ivIcon);

			// 间距
			row.addView(spaceView(KeydroidxDimens.dp(getResources(), 8), 1));

			// 文本列：名称 + 其下方的原因小字（仅不可用项显示）
			LinearLayout textColumn = new LinearLayout(requireContext());
			textColumn.setOrientation(LinearLayout.VERTICAL);
			textColumn.setLayoutParams(new LinearLayout.LayoutParams(
					0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

			// 名称（动态：字体大小档位 / 日志开关状态 / 默认桌面状态）
			TextView tvName = new TextView(requireContext());
			tvName.setLayoutParams(new LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
			tvName.setText(getItemDisplayName(i));
			tvName.setTextColor(0xFFFFFFFF);
			KeydroidxFontManager.textSize(tvName, 12);
			tvNames[i] = tvName;
			ivIcons[i] = ivIcon;
			textColumn.addView(tvName);

			// 原因小字：默认隐藏，由 refreshRowState 在禁用时填充并显示
			TextView tvHint = new TextView(requireContext());
			tvHint.setLayoutParams(new LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
			tvHint.setTextColor(0xFF8A94A0);
			KeydroidxFontManager.textSize(tvHint, 9);
			tvHint.setVisibility(View.GONE);
			tvHints[i] = tvHint;
			textColumn.addView(tvHint);
			row.addView(textColumn);

			// 箭头
			TextView tvArrow = new TextView(requireContext());
			tvArrow.setLayoutParams(new LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
			tvArrow.setText(">");
			tvArrow.setTextColor(0xFFAAAAAA);
			KeydroidxFontManager.textSize(tvArrow, 13);
			tvArrows[i] = tvArrow;
			row.addView(tvArrow);

			final int index = i;
			row.setOnClickListener(v -> {
				if (isItemDisabled(index)) {
					// 不可按下：只提示原因，不移动焦点、不触发开关
					Toast.makeText(requireContext(), getItemDisabledReason(index), Toast.LENGTH_LONG).show();
					return;
				}
				setFocusIndex(index);
				onSelect();
			});

			listLayout.addView(row);
			itemViews[i] = row;
			refreshRowState(i);
		}

		setFocusIndex(0);

		KeydroidxLog.i("SettingsGroup", "分组页初始化完成: " + getGroupTitle(group));
	}

	/** 取列表项名称：字体大小显示当前档位；日志记录显示开关状态；默认桌面根据状态动态展示。 */
	private String getItemDisplayName(int index) {
		if (group == GROUP_APPEARANCE && index == 0) {
			float cur = KeydroidxSettingsStorage.getFontScale(requireContext());
			String label = null;
			for (int i = 0; i < FONT_SCALES.length; i++) {
				if (Math.abs(FONT_SCALES[i] - cur) < 0.001f) {
					label = FONT_LABELS[i];
					break;
				}
			}
			if (label == null) {
				label = String.format(java.util.Locale.US, "自定义 (%.2fx)", cur);
			}
			return "字体大小：" + label;
		}
		if (group == GROUP_APPEARANCE && index == 4) {
			return "图标包：" + iconPackDisplayName();
		}
		if (group == GROUP_KEYS && index == KEYS_INDEX_TOUCH_MODE) {
			if (!KeydroidxSettingsStorage.isTouchMode(requireContext())) {
				return "触屏模式：关闭";
			}
			// 已开启但屏幕过小：键盘实际未挂载，需让用户知道并能进来关闭
			return KeydroidxTouchWindowController.isTouchModeUsable(requireContext())
					? "触屏模式：开启" : "触屏模式：开启（键盘已停用）";
		}
		if (group == GROUP_SYSTEM && index == 0) {
			return KeydroidxSettingsStorage.isFileLogEnabled(requireContext())
					? "日志记录：开启" : "日志记录：关闭";
		}
		if (group == GROUP_SYSTEM && index == 1) {
			boolean isDefault = ((KeydroidxDesktopActivity) requireActivity()).isDefaultLauncher();
			return isDefault ? "默认桌面：已设置" : "默认桌面设置";
		}
		if (group == GROUP_SYSTEM && index == 2) {
			return KeydroidxMusicSessionReader.isNotificationListenerEnabled(requireContext())
					? "通知中心：已授权" : "通知中心：未授权";
		}
		if (group == GROUP_SYSTEM && index == 3) {
			boolean coreGranted = io.github.cctyl.nokia.common.permission.KeydroidxPermissionManager.isCorePermissionsGranted(requireContext());
			return coreGranted ? "系统权限：已就绪" : "系统权限：待修复";
		}
		if (group == GROUP_SYSTEM && index == 4) {
			boolean enabled = KeydroidxUpdatePrefs.isAutoCheckEnabled(requireContext());
			String ignored = KeydroidxUpdatePrefs.getIgnoredVersion(requireContext());
			String text = enabled ? "自动检查更新：每日" : "自动检查更新：关闭";
			if (enabled && !ignored.isEmpty()) {
				text += "（已忽略 v" + ignored + "）";
			}
			return text;
		}
		if (group == GROUP_SYSTEM && index == 5) {
			return KeydroidxSettingsStorage.isDesktopKeepAliveEnabled(requireContext())
					? "保活服务：开启" : "保活服务：关闭";
		}
		return itemNames[index];
	}

	/**
	 * 该项是否不可用（置灰、不可按下、不可选中）。
	 * <p>
	 * 目前只有「触屏模式」会因屏幕过小而禁用：屏高减去虚拟键盘高度后不足
	 * {@code KeydroidxTouchWindowController.MIN_MAIN_WINDOW_DP} 下限时，
	 * 键盘会把界面压到无法操作（240x320 屏剩余仅 58dp）。
	 * 但<b>已开启时必须保持可点</b>，否则小屏用户将无法关闭触屏模式（只能卸载重装）。
	 */
	private boolean isItemDisabled(int index) {
		if (group != GROUP_KEYS || index != KEYS_INDEX_TOUCH_MODE) return false;
		if (KeydroidxSettingsStorage.isTouchMode(requireContext())) return false;
		return !KeydroidxTouchWindowController.isTouchModeUsable(requireContext());
	}

	/** 禁用原因小字（与降级 Toast 同一口径，避免用户困惑）。 */
	private String getItemDisabledReason(int index) {
		if (group == GROUP_KEYS && index == KEYS_INDEX_TOUCH_MODE) {
			return KeydroidxTouchWindowController.getTouchModeBlockReason(requireContext());
		}
		return "";
	}

	/** 方向键循环导航跳过禁用项，实现「不可选中」。 */
	@Override
	protected boolean isItemSelectable(int index) {
		return !isItemDisabled(index);
	}

	/** 刷新指定行的名称、置灰状态与原因小字。 */
	private void refreshRowState(int index) {
		if (tvNames == null || index < 0 || index >= tvNames.length || tvNames[index] == null) return;
		boolean disabled = isItemDisabled(index);
		tvNames[index].setText(getItemDisplayName(index));
		tvNames[index].setTextColor(disabled ? 0xFF7A828C : 0xFFFFFFFF);
		if (ivIcons != null && ivIcons[index] != null) {
			ivIcons[index].setAlpha(disabled ? 0.45f : 1f);
		}
		if (tvArrows != null && tvArrows[index] != null) {
			tvArrows[index].setTextColor(disabled ? 0xFF4A525C : 0xFFAAAAAA);
		}
		if (tvHints != null && tvHints[index] != null) {
			if (disabled) {
				tvHints[index].setText(getItemDisabledReason(index));
				tvHints[index].setVisibility(View.VISIBLE);
			} else {
				tvHints[index].setVisibility(View.GONE);
			}
		}
	}

	/** 当前全局图标包展示名（设置项文案；纯内存查询，未知外部包回退为包名） */
	private String iconPackDisplayName() {
		String id = KeydroidxSettingsStorage.getIconPackId(requireContext());
		if (KeydroidxIconPackManager.isNone(id)) {
			return "不使用图标包";
		}
		KeydroidxIconPack pack = KeydroidxIconPackManager.get().findPack(id);
		return pack != null ? pack.getDisplayName() : id;
	}

	@Override
	public boolean onSelect() {
		KeydroidxLog.d("SettingsGroup", "onSelect 当前 focusIndex=" + focusIndex);
		if (focusIndex < 0) return false;
		KeydroidxDesktopActivity host = (KeydroidxDesktopActivity) requireActivity();
		switch (group) {
			case GROUP_APPEARANCE:
				return onSelectAppearance(host);
			case GROUP_KEYS:
				return onSelectKeys(host);
			case GROUP_CONTENT:
				return onSelectContent(host);
			case GROUP_SYSTEM:
				return onSelectSystem(host);
			default:
				return false;
		}
	}

	private boolean onSelectAppearance(KeydroidxDesktopActivity host) {
		switch (focusIndex) {
			case 0:
				KeydroidxLog.i("SettingsGroup", "字体大小设置");
				showFontScaleDialog();
				return true;
			case 1:
				KeydroidxLog.i("SettingsGroup", "进入字体选择");
				host.openFragment(new KeydroidxFontSettingsFragment());
				return true;
			case 2:
				KeydroidxLog.i("SettingsGroup", "进入主题设置");
				host.openFragment(new KeydroidxThemeSettingsFragment());
				return true;
			case 3:
				KeydroidxLog.i("SettingsGroup", "进入壁纸设置");
				host.openFragment(new KeydroidxWallpaperSettingsFragment());
				return true;
			case 4:
				KeydroidxLog.i("SettingsGroup", "进入图标包设置");
				host.openFragment(KeydroidxIconPackSettingsFragment.newInstance());
				return true;
			default:
				return false;
		}
	}

	private boolean onSelectKeys(KeydroidxDesktopActivity host) {
		switch (focusIndex) {
			case 0:
				KeydroidxLog.i("SettingsGroup", "按键绑定");
				host.openFragment(new KeydroidxKeyBindFragment());
				return true;
			case 1:
				KeydroidxLog.i("SettingsGroup", "进入应用向导");
				host.getSupportFragmentManager().beginTransaction()
						.replace(R.id.midPanel, new KeydroidxKeyBindWizardFragment())
						.addToBackStack(null)
						.commit();
				return true;
			case 2:
				toggleTouchMode(host);
				return true;
			default:
				return false;
		}
	}

	private boolean onSelectContent(KeydroidxDesktopActivity host) {
		switch (focusIndex) {
			case 0:
				KeydroidxLog.i("SettingsGroup", "进入快捷栏设置");
				host.openFragment(new KeydroidxShortcutSettingsFragment());
				return true;
			case 1:
				KeydroidxLog.i("SettingsGroup", "进入桌面组件设置");
				host.openFragment(new KeydroidxWidgetSettingsFragment());
				return true;
			case 2:
				KeydroidxLog.i("SettingsGroup", "进入快捷开关设置");
				host.openFragment(new KeydroidxQuickToggleSettingsFragment());
				return true;
			default:
				return false;
		}
	}

	private boolean onSelectSystem(KeydroidxDesktopActivity host) {
		switch (focusIndex) {
			case 0:
				KeydroidxLog.i("SettingsGroup", "日志记录开关");
				toggleLogEnabled();
				return true;
			case 1:
				KeydroidxLog.i("SettingsGroup", "默认桌面设置：引导设为默认桌面");
				host.requestSetDefaultLauncher();
				return true;
			case 2:
				KeydroidxLog.i("SettingsGroup", "进入通知中心设置");
				host.openFragment(new KeydroidxNotificationSettingsFragment());
				return true;
			case 3:
				KeydroidxLog.i("SettingsGroup", "进入系统权限自检页");
				host.openFragment(new KeydroidxPermissionCheckFragment());
				return true;
			case 4:
				KeydroidxLog.i("SettingsGroup", "自动检查更新开关");
				toggleAutoUpdateCheck();
				return true;
			case 5:
				KeydroidxLog.i("SettingsGroup", "保活服务开关");
				toggleDesktopKeepAlive();
				return true;
			default:
				return false;
		}
	}

	/** 切换触屏模式开关并立即生效。 */
	private void toggleTouchMode(KeydroidxDesktopActivity host) {
		boolean next = !KeydroidxSettingsStorage.isTouchMode(requireContext());
		// 开启前拦截：屏幕过小会盖住整个界面（关闭不受限，保证用户永远能自救）
		if (next && !KeydroidxTouchWindowController.isTouchModeUsable(requireContext())) {
			String reason = KeydroidxTouchWindowController.getTouchModeBlockReason(requireContext());
			KeydroidxLog.w("SettingsGroup", "拒绝开启触屏模式: " + reason);
			Toast.makeText(requireContext(), reason, Toast.LENGTH_LONG).show();
			return;
		}
		host.setTouchModeEnabled(next);
		KeydroidxLog.i("SettingsGroup", "触屏模式切换为: " + (next ? "开启" : "关闭"));
		refreshRowState(KEYS_INDEX_TOUCH_MODE);
		// 关闭后该项在小屏上转为禁用态，焦点不该继续停在它上面
		if (isItemDisabled(KEYS_INDEX_TOUCH_MODE) && focusIndex == KEYS_INDEX_TOUCH_MODE) {
			setFocusIndex(0);
		}
	}

	/**
	 * 切换日志记录开关并实时生效：
	 * 开启=输出详细日志（全级别）；关闭=仅输出 ERROR 及以上。
	 * 默认值：debug 版开启，release 版关闭。
	 */
	private void toggleLogEnabled() {
		boolean next = !KeydroidxSettingsStorage.isFileLogEnabled(requireContext());
		KeydroidxSettingsStorage.setFileLogEnabled(requireContext(), next);
		KeydroidxLog.i("SettingsGroup", "日志记录切换为: " + (next ? "开启(详细)" : "关闭(仅错误)"));
		if (tvNames != null && tvNames.length > 0 && tvNames[0] != null) {
			tvNames[0].setText(getItemDisplayName(0));
		}
	}

	/**
	 * 切换自动检查更新开关（core 通用能力，默认开启）：
	 * 开启=每日检查一次 GitHub 新版本并发通知；关闭=仅保留「关于」页手动检查。
	 */
	private void toggleAutoUpdateCheck() {
		boolean next = !KeydroidxUpdatePrefs.isAutoCheckEnabled(requireContext());
		KeydroidxUpdatePrefs.setAutoCheckEnabled(requireContext(), next);
		KeydroidxLog.i("SettingsGroup", "自动检查更新切换为: " + (next ? "每日" : "关闭"));
		if (tvNames != null && tvNames.length > 4 && tvNames[4] != null) {
			tvNames[4].setText(getItemDisplayName(4));
		}
	}

	/**
	 * 切换桌面常驻保活开关并立即生效：
	 * 开启=拉起 {@link KeydroidxDesktopKeepAliveService}（通知栏出现常驻通知）；
	 * 关闭=停掉该服务并撤下通知，桌面进程失去前台优先级（更易被系统回收，按 HOME 需冷启动）。
	 * 默认开启，关闭状态在下次桌面 onCreate 同样生效（见 KeydroidxDesktopActivity）。
	 */
	private void toggleDesktopKeepAlive() {
		boolean next = !KeydroidxSettingsStorage.isDesktopKeepAliveEnabled(requireContext());
		KeydroidxSettingsStorage.setDesktopKeepAliveEnabled(requireContext(), next);
		if (next) {
			KeydroidxDesktopKeepAliveService.start(requireContext());
		} else {
			KeydroidxDesktopKeepAliveService.stop(requireContext());
		}
		KeydroidxLog.i("SettingsGroup", "保活服务切换为: " + (next ? "开启" : "关闭"));
		if (tvNames != null && tvNames.length > 5 && tvNames[5] != null) {
			tvNames[5].setText(getItemDisplayName(5));
		}
	}

	/** 弹出字体大小选择弹窗（复用通用选项弹窗），选择后保存并重建 Activity 立即生效。 */
	private void showFontScaleDialog() {
		float cur = KeydroidxSettingsStorage.getFontScale(requireContext());
		List<KeydroidxOptionsDialog.OptionItem> items = new ArrayList<>();
		for (int i = 0; i < FONT_LABELS.length; i++) {
			final float scale = FONT_SCALES[i];
			final String label = FONT_LABELS[i];
			String itemLabel = Math.abs(scale - cur) < 0.001f
					? label + "（当前）" : label;
			items.add(new KeydroidxOptionsDialog.OptionItem(0, itemLabel, true, false, () -> {
				KeydroidxSettingsStorage.setFontScale(requireContext(), scale);
				KeydroidxLog.i("SettingsGroup", "字体大小已设置: " + label + " scale=" + scale);
				// 就地重应用代替 recreate()：避免重建 Resources/重解码位图引发 OOM（2026-10-17 复现结论）
				((KeydroidxDesktopActivity) requireActivity()).applyFontChangeInPlace();
				if (tvNames != null && tvNames.length > 0 && tvNames[0] != null) {
					tvNames[0].setText(getItemDisplayName(0));
				}
			}));
		}
		// 增加自定义倍率选项（支持手动输入 0.5 ~ 3.5x）
		items.add(new KeydroidxOptionsDialog.OptionItem(0, "自定义倍率...", true, false, () -> {
			KeydroidxDesktopActivity host = (KeydroidxDesktopActivity) requireActivity();
			host.openFragment(new KeydroidxCustomFontScaleFragment());
		}));
		KeydroidxOptionsDialog.show(getParentFragmentManager(), "字体大小", items);
	}

	@Override
	public boolean onSoftLeft() {
		return onSelect();
	}

	@Override
	public boolean onSoftRight() {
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
		return getGroupTitle(group);
	}

	@Override
	public String getSoftLeftText() {
		return "选择";
	}

	@Override
	public String getSoftRightText() {
		return "返回";
	}



	private View spaceView(int w, int h) {
		View v = new View(requireContext());
		v.setLayoutParams(new LinearLayout.LayoutParams(w, h));
		return v;
	}
}
