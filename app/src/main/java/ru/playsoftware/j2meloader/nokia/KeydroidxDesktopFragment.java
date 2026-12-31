package ru.playsoftware.j2meloader.nokia;
import io.github.cctyl.nokia.common.ui.KeydroidxFontManager;

import io.github.cctyl.nokia.common.log.KeydroidxLog;
import io.github.cctyl.nokia.common.ui.KeydroidxIcons;
import ru.playsoftware.j2meloader.nokia.iconpack.KeydroidxIconResolver;
import ru.playsoftware.j2meloader.nokia.utils.KeydroidxLunarCalendar;

import android.app.Activity;
import android.app.ActivityManager;
import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import io.github.cctyl.nokia.common.ui.KeydroidxTheme;
import io.github.cctyl.nokia.common.ui.drawable.KeydroidxDashedLineDrawable;
import android.location.LocationManager;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import io.github.cctyl.nokia.common.ui.focus.KeydroidxFocusHost;
import io.github.cctyl.nokia.common.util.KeydroidxDimens;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import ru.playsoftware.j2meloader.R;
import ru.playsoftware.mini_shizuku.Shizuku;


/**
 * 桌面待机屏中间内容碎片。
 * 支持方向键在快捷应用栏（动态数量）和桌面组件区之间导航。
 * 桌面组件由用户在桌面设置中配置，动态加载自 KeydroidxWidgetStorage。
 */
public class KeydroidxDesktopFragment extends KeydroidxPageFragment {

	private static final String TAG = "Desktop";

	private final List<View> focusTargets = new ArrayList<>();
	private final List<ShortcutApp> shortcutApps = new ArrayList<>();
	private final List<KeydroidxWidgetItem> widgetItems = new ArrayList<>();
	private int focusIndex = -1;
	private View selectedView = null;
	private KeydroidxSettingsStorage settingsStorage;
	private KeydroidxWidgetStorage widgetStorage;
	/** 选中快捷应用图标上方浮出的名称气泡 */
	private TextView shortcutNameBubble;
	private HorizontalScrollView shortcutBar;
	private Handler bubbleHandler;
	private static final long BUBBLE_DURATION = 2000;

	// ---- 桌面大时钟区（快捷栏上方：左时间，右日期 / 星期 · 农历） ----

	/** 大时钟时间/日期/星期农历三行文本，布局见 fragment_keydroidx_desktop.xml 的 clockPanel。 */
	private TextView tvDesktopClock;
	private TextView tvDesktopDate;
	private TextView tvDesktopLunar;
	/** 时钟区容器与右侧日期列引用：大时钟宽度自适应时测量可用宽度用。 */
	private LinearLayout clockPanel;
	private LinearLayout clockTextColumn;
	/** 日期行当前文本缓存：分钟 tick 只在跨天时重设一次日期与农历，避免重复 setText。 */
	private String lastDateText = "";
	/** 分钟级 tick：对齐下一分钟边界，onResume 启动、onPause 停止。 */
	private final Handler clockHandler = new Handler(Looper.getMainLooper());
	private final SimpleDateFormat clockMinuteFmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
	private final SimpleDateFormat clockDateFmt = new SimpleDateFormat("yyyy年M月d日", Locale.getDefault());
	private final Runnable clockTick = new Runnable() {
		@Override
		public void run() {
			if (!isAdded() || getView() == null) return;
			refreshClockTexts();
			// 对齐下一分钟边界（+200ms 容差），避免按固定 60s 轮询时的秒级漂移
			clockHandler.postDelayed(this, 60000 - System.currentTimeMillis() % 60000 + 200);
		}
	};

	/** 桌面「后台管理」组件行的后台进程计数缓存（后台线程刷新，主线程只读，避免 TCP 卡顿）。 */
	private volatile int cachedBgCount = -1;

	/**
	 * 离开过桌面后才需要在 onResume 重建内容区。
	 * 冷启动时 {@link #onPageCreated} 刚完成全量构建，紧接着的 onResume 会再构建一遍
	 * （快捷栏 + 组件区 + 开关栏全量重建，含若干主线程 Binder 调用），
	 * 等于把首屏耗时翻倍。
	 */
	private boolean contentDirty = false;

	/**
	 * 快捷栏图标 / 冻结角标的后台线程池。
	 * 原先每个快捷项各起一个线程，8 项就是 8 个线程并发做 PackageManager IPC + 位图分配，
	 * 冷启动时容易抢占 CPU 并引发 GC 抖动，拖慢主线程。
	 */
	private static final ExecutorService ICON_EXECUTOR = Executors.newFixedThreadPool(2);

	/**
	 * 音乐播放状态相关的跨进程调用专用单线程线程池。
	 * 这些调用（registerContentObserver / ContentProvider query / MediaSession）在对方
	 * 进程不在时都会同步等待其冷启动，必须挪出主线程；串行执行还能避免
	 * register 与 refresh 并发导致的竞态。
	 */
	private static final ExecutorService MUSIC_EXECUTOR = Executors.newSingleThreadExecutor();

	/** 音乐状态异步刷新的序号：只应用最后一次刷新的结果，避免乱序覆盖。 */
	private int musicRefreshSeq = 0;

	/** 冻结角标 View 的 tag（用于查找/去重）。 */
	private static final String TAG_FREEZE_BADGE = "freeze_badge";
	/** 组件行右侧信息文字的 tag（用于局部刷新，避免整区重建）。 */
	private static final String TAG_WIDGET_INFO = "widget_info";

	// ---- 单次组件区渲染内共享的实时数据快照 ----
	// 组件行原本各自独立查询（音乐行甚至查 3 次 ContentProvider），
	// 这些都是主线程同步 Binder 调用，组件越多越慢，故在同一次渲染内合并为一次。

	/** 音乐播放状态快照。 */
	private MusicSnapshot musicSnapshot;
	/** 内存信息快照（total &lt;= 0 表示尚未查询）。 */
	private long memTotal = -1;
	private long memAvail;
	/** 存储信息快照（total &lt;= 0 表示尚未查询）。 */
	private long storageTotal = -1;
	private long storageAvail;
	/** WiFi IP 文本快照。 */
	private String ipText;

	/** 快捷栏项数（动态） */
	private int shortcutCount = 0;
	/** 组件区项数（动态，由 widgetItems.size() 决定） */
	private int widgetCount = 0;

	// ---- 通知条（快捷栏下方，见 docs/通知中心功能设计.md 阶段二） ----

	/** 通知条是否参与焦点：1=显示并占用一个焦点位，0=隐藏（focusTargets 中无此条目）。 */
	private int notifBarCount = 0;
	private LinearLayout notifBar;
	private TextView notifBarText;
	private TextView notifBarBadge;
	private android.widget.ImageView notifBarIcon;

	/** 通知条空态文案（无通知时常驻显示，保持入口稳定）。 */
	private static final String EMPTY_NOTIF_TEXT = "暂无通知";

	/** 通知仓储订阅：通知到达/移除/清除后刷新通知条。回调在主线程（仓储已节流）。 */
	private final KeydroidxNotificationRepository.Listener notifRepoListener =
			new KeydroidxNotificationRepository.Listener() {
				@Override
				public void onNotificationsChanged() {
					if (!isAdded() || getView() == null) return;
					refreshNotifBar();
				}
			};

	/** 快捷栏第一个焦点索引 */
	private static final int SHORTCUT_FIRST = 0;

	/** 音乐播放器播放状态 ContentProvider URI（跨进程读取当前播放态） */
	private static final Uri MUSIC_PLAYBACK_URI =
			Uri.parse("content://io.github.cctyl.keydroidx.music.playback/state");
	/** 音乐播放器包名 / 播放详情 Activity（组件确认键打开） */
	private static final String MUSIC_PKG = "io.github.cctyl.keydroidx.music";
	private static final String MUSIC_PLAYER_ACTIVITY = "io.github.cctyl.keydroidx.music.ui.MusicPlayerActivity";

	/** 音乐组件刷新：ContentObserver 监听播放状态变化，仅重建音乐组件行 */
	private final ContentObserver musicPlaybackObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
		@Override
		public void onChange(boolean selfChange, Uri uri) {
			if (!isAdded() || getView() == null) return;
			// 播放状态变化：后台重新取一次最新状态，回来后只重建音乐组件行
			refreshMusicAsync();
		}
	};
	private boolean musicObserverRegistered = false;

	/**
	 * 「通知使用权」提示弹窗是否已在本次进程弹过：只提示一次，避免每次回到桌面都打扰用户。
	 * 用户选了「不再提示」后写入设置（{@link KeydroidxSettingsStorage#isNotifyAccessPromptDisabled}）永久关闭。
	 */
	private boolean notifyAccessPromptShown = false;

	// ---- 便捷开关栏 ----

	private HorizontalScrollView quickToggleScroll;
	private LinearLayout quickToggleBar;
	private View quickToggleDivider;
	private final List<KeydroidxQuickToggleItem> activeToggles = new ArrayList<>();
	private final List<View> toggleCells = new ArrayList<>();
	private boolean[] toggleStates = new boolean[0];
	/** 快捷开关图标尺寸（dp，随字号缩放），重绘亮度图标时复用。 */
	private int toggleIconSizeDp = 18;
	private BroadcastReceiver toggleStateReceiver;
	private boolean receiverRegistered = false;
	/**
	 * 应用卸载广播接收器：桌面正在显示时被卸载的应用，立即从顶部快捷栏消失。
	 * 卸载发生在别处（功能表卸载、百宝箱卸载 JAR、桌面不可见期间被卸载）时，
	 * 由 {@link KeydroidxSettingsStorage#pruneUnavailableAsync} 在下次加载配置时兜底清理。
	 */
	private BroadcastReceiver packageRemovedReceiver;
	private boolean packageReceiverRegistered = false;

	@Override
	protected int getLayoutRes() {
		return R.layout.fragment_keydroidx_desktop;
	}

	@Override
	protected int getWallpaperRes() {
		return R.drawable.bg_keydroidx_desktop;
	}

	@Override
	protected void onPageCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
		shortcutBar = view.findViewById(R.id.shortcutBar);
		shortcutNameBubble = view.findViewById(R.id.shortcutNameBubble);
		bubbleHandler = new Handler(Looper.getMainLooper());

		// 大时钟区（快捷栏上方）：绑定三行文本并立即渲染一次
		tvDesktopClock = view.findViewById(R.id.tvDesktopClock);
		tvDesktopDate = view.findViewById(R.id.tvDesktopDate);
		tvDesktopLunar = view.findViewById(R.id.tvDesktopLunar);
		clockPanel = view.findViewById(R.id.clockPanel);
		clockTextColumn = view.findViewById(R.id.clockTextColumn);
		// 缓存生命周期 = 视图生命周期：碎片 replace 后视图重建（带 XML 占位文案），
		// lastDateText 仍为今天会导致首次刷新被去重跳过、占位假日期残留（跨天才自愈），故先重置
		lastDateText = "";
		refreshClockTexts();

		// 点线分割线（快捷栏下方分割线已随托盘化移除，仅剩开关栏上方一条）
		View toggleDivider = view.findViewById(R.id.quickToggleDivider);
		if (toggleDivider != null) {
			toggleDivider.setBackground(new KeydroidxDashedLineDrawable(getResources(), 0x60FFFFFF, 3, 3));
		}

		settingsStorage = new KeydroidxSettingsStorage(requireContext());
		widgetStorage = new KeydroidxWidgetStorage(requireContext());

		// 通知条（快捷栏下方）：确认键进入通知中心。初始状态按当前通知快照装配
		notifBar = view.findViewById(R.id.notifBarContainer);
		notifBarText = view.findViewById(R.id.notifBarText);
		notifBarBadge = view.findViewById(R.id.notifBarBadge);
		notifBarIcon = view.findViewById(R.id.notifBarIcon);
		if (notifBar != null) {
			// 图标由 refreshNotifBar() 按有无通知切换（铃铛 / 静音铃铛）
			notifBar.setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					((KeydroidxDesktopActivity) requireActivity()).openNotificationCenter();
				}
			});
		}

		focusTargets.clear();
		shortcutApps.clear();
		widgetItems.clear();
		focusIndex = -1;
		selectedView = null;
		// 本次已完整构建过内容区：无论冷启动还是从返回栈恢复，
		// 紧接着的 onResume 都不必再重建一遍。
		contentDirty = false;

		// 通知条初始装配：焦点表已清空，notifBarCount 归零后按当前快照重新挂入
		notifBarCount = 0;
		refreshNotifBar();

		loadShortcutBarAsync(view);
		rebuildWidgetArea(view);
		// 音乐播放状态异步补齐：组件区已用默认/上次快照先渲染出来，主线程不等待
		refreshMusicAsync();

		// 便捷开关栏
		quickToggleScroll = view.findViewById(R.id.quickToggleScroll);
		quickToggleBar = view.findViewById(R.id.quickToggleBar);
		quickToggleDivider = view.findViewById(R.id.quickToggleDivider);
		if (quickToggleBar != null) {
			buildToggleBar();
			// 开关状态要读 Wifi/Settings/Bluetooth/Audio/Location 等多处系统服务，
			// 每开关 1~2 次 Binder 调用，累加起来会拖慢首帧。
			// 推迟到首帧绘制完成之后再同步：桌面先出来，指示灯随后补齐（延迟不可感知）。
			view.post(new Runnable() {
				@Override
				public void run() {
					if (!isAdded()) return;
					syncToggleStatesFromSystem();
				}
			});
			// mini_shizuku 在线状态需在后台探测（socket 操作，不能在主线程）。
			// 探测结果回来后若状态有变化，重绘开关图标——亮度图标依赖该状态
			// （未激活时固定显示 brightness_low）。
			KeydroidxQuickToggleManager.refreshShizukuStateAsync(new Runnable() {
				@Override
				public void run() {
					if (isAdded() && getView() != null) {
						renderToggleViews();
					}
				}
			});
		}

		// 注册广播接收器监听系统开关状态变化
		registerToggleReceiver();
		// 注册应用卸载广播：当场卸载的应用当场从快捷栏移除
		registerPackageRemovedReceiver();

		KeydroidxLog.i(TAG, "桌面待机屏初始化完成：快捷栏 " + shortcutCount
				+ " 项，组件区 " + widgetCount + " 项");
	}

	/** 刷新大时钟区：时间每分钟更新；日期与「星期 · 农历」只在跨天时重设一次。 */
	private void refreshClockTexts() {
		if (tvDesktopClock == null) return;
		Date now = new Date();
		tvDesktopClock.setText(clockMinuteFmt.format(now));
		String dateText = clockDateFmt.format(now);
		if (!dateText.equals(lastDateText)) {
			lastDateText = dateText;
			tvDesktopDate.setText(dateText);
			// 农历转换失败时降级为只显示「星期X」（工具类内部保证非 null）
			tvDesktopLunar.setText(KeydroidxLunarCalendar.toWeekLunarText(now));
		}
		fitClockToAvailableWidth();
	}

	/**
	 * 大时钟宽度自适应放大：运营商行移除后，让大时钟在时钟区内尽量撑满可用宽度。
	 * <p>
	 * 可用宽度 = clockPanel 内容宽 − 右侧日期/农历列的实测文本宽 − 间距与安全余量
	 * （右列 layout_weight=1 占满剩余宽度，其列宽不反映文本实际宽度，必须按
	 * paint.measureText 实测，否则 avail 会退化成当前时钟宽度而自锁）。
	 * <p>
	 * 基准字号仍是 keydroidx_font_display × fontScale（KeydroidxFontManager 的
	 * designPx tag 不被覆盖）：在当前字号上按 avail/textW 等比放大，并以
	 * display Token 的 1.5 倍基准（24sp × fontScale）为绝对上限——大 fontScale
	 * 下倍数自适应会得出夸张结果（如 1.8x 时超 3 倍），由绝对上限兜底，
	 * 保证「变大但协调」。字号用 setTextSize(PX) 直接设置、不写 tag，因此
	 * 「设置 → 字体大小」就地重应用（applyFontChangeInPlace）把字号重置回基准后，
	 * 下一次分钟 tick 会自动重新放大，无漂移、无需额外通知。
	 */
	private void fitClockToAvailableWidth() {
		if (tvDesktopClock == null || clockPanel == null) return;
		tvDesktopClock.post(new Runnable() {
			@Override
			public void run() {
				if (tvDesktopClock == null || clockPanel == null) return;
				int panelW = clockPanel.getWidth();
				if (panelW <= 0) return;
				float density = getResources().getDisplayMetrics().density;
				float padH = clockPanel.getPaddingLeft() + clockPanel.getPaddingRight();
				// 右列 layout_marginStart=4dp（XML），另留 2dp 安全余量防测量误差溢出换行
				float gap = 6f * density;
				float rightTextW = 0f;
				if (tvDesktopDate != null) {
					rightTextW = Math.max(rightTextW, tvDesktopDate.getPaint()
							.measureText(tvDesktopDate.getText().toString()));
				}
				if (tvDesktopLunar != null) {
					rightTextW = Math.max(rightTextW, tvDesktopLunar.getPaint()
							.measureText(tvDesktopLunar.getText().toString()));
				}
				float avail = panelW - padH - gap - rightTextW;
				String text = tvDesktopClock.getText().toString();
				if (avail <= 0 || text.isEmpty()) return;
				float textW = tvDesktopClock.getPaint().measureText(text);
				if (textW <= 0) return;
				float cur = tvDesktopClock.getTextSize();
				// 绝对上限：display Token(16sp) 的 1.875 倍基准（30sp）× fontScale。
				// 倍数自适应（avail/textW）只在小基准字号下生效；大 fontScale 下
				// 由上限兜底。行盒高度由 pinClockLineHeight 单独压回栏内，
				// 因此这里放大不会撑高横栏。
				float maxPx = 30f * density * KeydroidxFontManager.getFontScale();
				float target = Math.min(cur * avail / textW, maxPx);
				if (Math.abs(target - cur) >= 0.5f) {
					tvDesktopClock.setTextSize(TypedValue.COMPLEX_UNIT_PX, target);
				}
				pinClockLineHeight();
			}
		});
	}

	/**
	 * 把大时钟的行盒压回横栏高度内（「栏高不变、字体填满」）。
	 * <p>
	 * 点阵字体（ArkPixel/FusionPixel）descent 度量异常大：数字字形贴着行盒顶部
	 * 绘制，下方约 2/3 是纯空白。字号放大时行盒同比膨胀，会把 clockPanel 撑高、
	 * 挤占下方组件区。这里以右列（日期/农历，字号独立于时钟）的实测高度为栏目标高，
	 * 行盒超出部分用负 lineSpacing 裁掉——被裁的是行盒底部的空白，数字字形
	 * 贴顶绘制不受影响。每次 fit 后调用：字号变化 → 行盒变化 → 重新压平。
	 */
	private void pinClockLineHeight() {
		if (tvDesktopClock == null || clockTextColumn == null || clockPanel == null) return;
		int targetH = clockTextColumn.getHeight();
		if (targetH <= 0) return;
		float padV = clockPanel.getPaddingTop() + clockPanel.getPaddingBottom();
		float allowed = targetH - padV;
		if (allowed <= 0) return;
		// 净行高（剔除既有 spacing，保证重复调用幂等不叠加）
		float natural = tvDesktopClock.getLineHeight() - tvDesktopClock.getLineSpacingExtra();
		if (natural <= 0) return;
		// 最多裁掉 35% 行盒：正常度量下远用不到这个上限，纯防御异常字体把数字裁伤
		float spacing = Math.max(allowed - natural, -0.35f * natural);
		if (Math.abs(spacing - tvDesktopClock.getLineSpacingExtra()) < 0.5f) return;
		tvDesktopClock.setLineSpacing(spacing, 1f);
	}

	@Override
	public void onResume() {
		super.onResume();
		KeydroidxDesktopActivity host = (KeydroidxDesktopActivity) requireActivity();
		host.refreshPageBar();
		// 大时钟：先移除残留回调再立即刷一次，防止 onResume 重复进入时 tick 叠加
		clockHandler.removeCallbacks(clockTick);
		clockHandler.post(clockTick);
		// 注册音乐播放状态 ContentObserver（监听播放态变化刷新组件行）
		registerMusicPlaybackObserver();
		// 通知条：订阅通知变化并按最新快照刷新（从通知中心清除后回桌面立即同步）
		KeydroidxNotificationRepository.get().addListener(notifRepoListener);
		refreshNotifBar();
		// 异步刷新「后台管理」组件计数（含 shizuku TCP / dumpsys，不能在主线程）
		refreshBgCountAsync();
		// 音乐组件读取播放状态首选 MediaSession，它依赖通知使用权；
		// 未授予时主动弹窗说明并给一键入口，而不是默默退化到会冷启动音乐的 Provider 查询
		maybePromptNotificationAccess();

		if (!contentDirty) {
			// 冷启动：onPageCreated 刚完成全量构建，这里重复重建等于把首屏耗时翻倍
			return;
		}
		contentDirty = false;
		View view = getView();
		if (view == null) return;
		// 从桌面设置返回后刷新快捷栏/组件区/开关栏（可能有增删改）
		loadShortcutBarAsync(view);
		rebuildWidgetArea(view);
		// 音乐播放状态异步补齐：组件区已用默认/上次快照先渲染出来，主线程不等待
		refreshMusicAsync();
		if (quickToggleBar == null) return;
		buildToggleBar();
		syncToggleStatesFromSystem();
		// 重新探测 mini_shizuku 在线状态：用户在 Shizuku 激活页启动服务后回到桌面，
		// 缓存可能仍是旧值，会导致亮度图标停在不正确的档位。
		// 探测本身是 TCP，必须在后台线程（与上面的 refreshBgCountAsync 同理）。
		KeydroidxQuickToggleManager.refreshShizukuStateAsync(new Runnable() {
			@Override
			public void run() {
				if (isAdded() && getView() != null) {
					renderToggleViews();
				}
			}
		});
		KeydroidxLog.d(TAG, "桌面 onResume，已刷新组件区");
	}

	@Override
	public void onPause() {
		super.onPause();
		// 离开桌面后再次回来需要重建内容区（桌面设置可能增删改了组件/快捷栏/开关）
		contentDirty = true;
		// 停止大时钟分钟 tick，避免在不可见期间空转
		clockHandler.removeCallbacks(clockTick);
		unregisterToggleReceiver();
		unregisterPackageRemovedReceiver();
		unregisterMusicPlaybackObserver();
		// 通知条订阅随生命周期解除，避免持有已销毁的视图引用
		KeydroidxNotificationRepository.get().removeListener(notifRepoListener);
	}

	/** 后台线程统计「后台管理」存活进程数并回主线程刷新组件行（避免主线程 TCP 卡顿）。 */
	private void refreshBgCountAsync() {
		Context c = getContext();
		if (c == null) return;
		final Context appCtx = c.getApplicationContext();
		// 单独起线程，不占用 ICON_EXECUTOR：探测含 TCP，可能耗时较久，
		// 混进图标线程池会拖慢快捷栏图标的加载。
		new Thread(new Runnable() {
			@Override
			public void run() {
				KeydroidxBgManagerHelper.probeShizukuSync();
				final int count = KeydroidxBgManagerHelper.countBackgroundPackages(appCtx);
				Activity activity = getActivity();
				if (activity == null) return;
				activity.runOnUiThread(new Runnable() {
					@Override
					public void run() {
						if (!isAdded() || getView() == null) return;
						cachedBgCount = count;
						// 只改这一行的文字：整体重建会连带重查内存/存储/音乐 Provider
						updateBgManagerRowText(getView());
					}
				});
			}
		}, "desktop-bg-count").start();
	}

	/**
	 * 只刷新「后台管理」组件行右侧的计数文字，不整体重建组件区。
	 * 计数是异步回来的，此时重建整区属于纯浪费（还会造成组件行闪烁/焦点跳动）。
	 */
	private void updateBgManagerRowText(View view) {
		LinearLayout notifArea = view.findViewById(R.id.notificationArea);
		if (notifArea == null) return;
		for (int i = 0; i < widgetItems.size() && i < notifArea.getChildCount(); i++) {
			KeydroidxWidgetItem item = widgetItems.get(i);
			if (item.type != KeydroidxWidgetItem.TYPE_BG_MANAGER) continue;
			View row = notifArea.getChildAt(i);
			TextView infoTv = row.findViewWithTag(TAG_WIDGET_INFO);
			if (infoTv != null) {
				infoTv.setText(getWidgetInfoText(item));
			}
		}
	}

	// ---- 构建快捷栏 ----

	private void loadShortcutBarAsync(View view) {
		Context c = getContext();
		if (c == null) return;
		long loadStart = System.currentTimeMillis();
		// 图标包映射表后台预热（主线程不解析 XML；完成后回调里再刷新图标）
		KeydroidxIconResolver.warmUpAsync(c, null);
		KeydroidxLog.i(TAG, "图标包预热已触发，耗时 " + (System.currentTimeMillis() - loadStart) + "ms");

		settingsStorage.getShortcutAppsAsync(new KeydroidxSettingsStorage.OnShortcutAppsLoaded() {
			@Override
			public void onLoaded(List<ShortcutApp> apps) {
				if (!isAdded() || getView() == null) return;
				KeydroidxLog.i(TAG, "快捷栏配置就绪：" + apps.size() + " 项");
				rebuildShortcutBar(apps);
			}
		});
	}

	// ---- 通知条 ----

	/**
	 * 按通知仓储当前快照装配通知条：未读数 + 最新一条摘要。
	 * <p>
	 * 显示条件：设置开关开 且 已授予通知使用权。二者任一不满足即隐藏
	 * （未授权时显示「暂无通知」是假信息，不如不显示）。
	 * 满足条件时<b>常驻显示</b>，没有通知也显示空态文案，让用户始终有一个
	 * 进通知中心的稳定入口，而不是通知条时有时无地跳动。
	 */
	private void refreshNotifBar() {
		if (notifBar == null || !isAdded()) return;
		Context ctx = getContext();
		if (ctx == null) return;
		KeydroidxNotificationRepository repo = KeydroidxNotificationRepository.get();
		List<KeydroidxNotificationItem> items = repo.getItems();
		boolean granted = KeydroidxMusicSessionReader.isNotificationListenerEnabled(ctx);
		boolean show = KeydroidxSettingsStorage.isNotificationBarEnabled(ctx) && granted;
		if (show) {
			if (items.isEmpty()) {
				// 空态：静音铃铛 + 「暂无通知」，仍可确认键进入通知中心
				notifBarText.setText(EMPTY_NOTIF_TEXT);
				notifBarBadge.setVisibility(View.GONE);
				setNotifBarBell(true);
			} else {
				KeydroidxNotificationItem latest = repo.getLatest();
				int unread = repo.getUnreadCount();
				String countText = unread > 0
						? unread + " 条未读通知" : items.size() + " 条通知";
				String summary = latest != null ? latest.displayTitle() : "";
				if (latest != null && latest.text != null && latest.text.trim().length() > 0) {
					summary += "：" + latest.text;
				}
				notifBarText.setText(countText + " · " + summary);
				if (unread > 0) {
					notifBarBadge.setText(String.valueOf(unread));
					notifBarBadge.setVisibility(View.VISIBLE);
				} else {
					notifBarBadge.setVisibility(View.GONE);
				}
				setNotifBarBell(false);
			}
		}
		setNotifBarVisible(show);
	}

	/** 切换通知条铃铛图标：静音态（无通知）用划掉的铃铛，有通知用普通铃铛。 */
	private void setNotifBarBell(boolean muted) {
		if (notifBarIcon == null) return;
		notifBarIcon.setImageDrawable(io.github.cctyl.nokia.common.ui.KeydroidxIcons.get(
				notifBarIcon.getContext(),
				muted ? io.github.cctyl.nokia.common.ui.KeydroidxIcons.ICON_NOTIFICATIONS_OFF
						: io.github.cctyl.nokia.common.ui.KeydroidxIcons.ICON_NOTIFICATIONS,
				muted ? 0xFF7F8C9E : 0xFFB8C8EA, 14));
	}

	/**
	 * 切换通知条可见性，并把通知条作为焦点条目插入/移出 focusTargets
	 * （位置：快捷项之后、组件区之前）。
	 * notifBarCount 是分区索引计算的单一数据源，必须与 focusTargets 实际内容同步变更。
	 */
	private void setNotifBarVisible(boolean visible) {
		if (notifBar == null) return;
		boolean was = notifBarCount == 1;
		if (was == visible) {
			notifBar.setVisibility(visible ? View.VISIBLE : View.GONE);
			return;
		}
		notifBarCount = visible ? 1 : 0;
		notifBar.setVisibility(visible ? View.VISIBLE : View.GONE);
		if (visible) {
			int at = Math.min(shortcutCount, focusTargets.size());
			if (!focusTargets.contains(notifBar)) {
				focusTargets.add(at, notifBar);
			}
		} else {
			focusTargets.remove(notifBar);
		}
		if (focusIndex >= focusTargets.size()) {
			setFocusIndex(Math.max(0, focusTargets.size() - 1));
		}
	}

	private void rebuildShortcutBar(List<ShortcutApp> apps) {
		View view = getView();
		if (view == null) return;
		LinearLayout container = view.findViewById(R.id.shortcutContainer);
		if (container == null) return;

		long buildStart = System.currentTimeMillis();
		container.removeAllViews();

		shortcutApps.clear();
		shortcutApps.addAll(apps);
		shortcutCount = apps.size();
		focusIndex = -1;
		selectedView = null;

		focusTargets.clear();

		if (apps.isEmpty()) {
			Context ctx = getContext();
			if (ctx != null) {
				TextView hint = new TextView(ctx);
				hint.setLayoutParams(new LinearLayout.LayoutParams(
						LinearLayout.LayoutParams.WRAP_CONTENT, KeydroidxDimens.dp(getResources(), 34)));
				hint.setGravity(Gravity.CENTER);
				hint.setText("（无快捷应用）");
				hint.setTextColor(0xFF888888);
				KeydroidxFontManager.textSize(hint, 9);
				container.addView(hint);
			}
		} else {
			for (int i = 0; i < apps.size(); i++) {
				LinearLayout cell = createShortcutCell(apps.get(i), i);
				if (cell != null) {
					container.addView(cell);
					focusTargets.add(cell);
				}
			}
		}

		// 通知条焦点（排在快捷项之后、组件区之前；notifBarCount=0 时无此条目）
		if (notifBarCount == 1 && notifBar != null && !focusTargets.contains(notifBar)) {
			focusTargets.add(notifBar);
		}

		// 收集组件区焦点（排在快捷项之后）
		collectWidgetTargets(view);

		// 追加便捷开关栏的所有单元格到焦点列表
		for (View cell : toggleCells) {
			if (cell != null) {
				focusTargets.add(cell);
			}
		}

		long buildElapsed = System.currentTimeMillis() - buildStart;
		KeydroidxLog.i(TAG, "快捷栏已构建：" + apps.size() + " 项，共 " + focusTargets.size()
				+ " 个焦点，耗时 " + buildElapsed + "ms");

		view.post(() -> {
			if (!isAdded() || getContext() == null) return;
			if (focusTargets.size() > 0) {
				setFocusIndex(0);
			}
		});

		// 冻结角标不依赖图标包解析，先单独刷一次（后台查 PackageManager）
		refreshShortcutCellsAsync(container, false);

		Context ctx = getContext();
		if (ctx != null) {
			// 图标包映射表若尚未就绪则后台预热，完成后回主线程补一次图标刷新
			KeydroidxIconResolver.warmUpAsync(ctx, () -> {
				if (!isAdded() || getView() == null) return;
				refreshShortcutCellsAsync(container, true);
			});
		}
	}

	// ---- 组件区动态渲染 ----

	/**
	 * 注册音乐播放状态 ContentObserver（重复注册防抖）。
	 * <p>
	 * {@code registerContentObserver} 内部要先拿到 Provider 连接，对方进程不在时会触发
	 * 冷启动并同步等待（实测与 query 一样可阻塞 1s 以上），因此挪到后台线程执行。
	 * <p>
	 * 音乐刚被本应用的后台管理清理时<b>不注册</b>：注册一样会把它冷启动起来，等于用户
	 * 刚清完后台、桌面又把它拉起来。等 {@link #refreshMusicAsync()} 检测到它重新启动后再补注册。
	 */
	private void registerMusicPlaybackObserver() {
		Context ctx = getContext();
		if (ctx == null || musicObserverRegistered) return;
		if (KeydroidxBgManagerHelper.wasCleared(MUSIC_PKG)) {
			KeydroidxLog.i(TAG, "音乐已被后台管理清理，暂不注册播放状态监听（避免冷启动）");
			return;
		}
		final Context appCtx = ctx.getApplicationContext();
		MUSIC_EXECUTOR.execute(new Runnable() {
			@Override
			public void run() {
				try {
					appCtx.getContentResolver().registerContentObserver(
							MUSIC_PLAYBACK_URI, false, musicPlaybackObserver);
					musicObserverRegistered = true;
					KeydroidxLog.i(TAG, "已注册音乐播放状态 ContentObserver");
				} catch (Exception e) {
					KeydroidxLog.w(TAG, "注册音乐播放 ContentObserver 失败: " + e.getMessage());
				}
			}
		});
	}

	private void unregisterMusicPlaybackObserver() {
		Context ctx = getContext();
		if (ctx == null || !musicObserverRegistered) return;
		musicObserverRegistered = false;
		final Context appCtx = ctx.getApplicationContext();
		MUSIC_EXECUTOR.execute(new Runnable() {
			@Override
			public void run() {
				try {
					appCtx.getContentResolver().unregisterContentObserver(musicPlaybackObserver);
				} catch (Exception ignored) {}
			}
		});
	}

	/** 仅重建音乐播放组件行（保持焦点不丢失、其余组件不动），用当前快照重绘。 */
	private void rebuildMusicWidgetRowOnly(View view) {
		LinearLayout notifArea = view.findViewById(R.id.notificationArea);
		if (notifArea == null) return;
		for (int i = 0; i < widgetItems.size(); i++) {
			if (widgetItems.get(i).type == KeydroidxWidgetItem.TYPE_MUSIC_PLAYER) {
				// 仅替换该行 View，并更新焦点列表对应项
				View newRow = createWidgetRow(widgetItems.get(i));
				if (newRow == null) continue;
				View oldRow = notifArea.getChildAt(i);
				if (oldRow != null) {
					notifArea.removeViewAt(i);
				}
				notifArea.addView(newRow, i);
				int focusIdx = shortcutCount + notifBarCount + i;
				if (focusIdx >= 0 && focusIdx < focusTargets.size()) {
					focusTargets.set(focusIdx, newRow);
				}
				KeydroidxLog.i(TAG, "音乐播放组件行已刷新");
				break;
			}
		}
	}

	/** 重建桌面组件区：从 KeydroidxWidgetStorage 读取所有组件，动态创建行 View。 */
	private void rebuildWidgetArea(View view) {
		LinearLayout notifArea = view.findViewById(R.id.notificationArea);
		if (notifArea == null) return;

		// 同一次渲染共享一份实时数据快照：内存/存储/音乐原本每个组件行都独立查询一次
		//（音乐行甚至查 3 次 ContentProvider），都是主线程同步 Binder 调用，组件越多越慢。
		resetWidgetDataSnapshot();

		// 先清空旧 View（但保留其他非焦点子 View，如果有的话）
		notifArea.removeAllViews();
		widgetItems.clear();
		widgetItems.addAll(widgetStorage.getWidgets());
		widgetCount = widgetItems.size();

		if (widgetItems.isEmpty()) {
			Context c = getContext();
			if (c == null) return;
			// 无组件时显示提示
			TextView hint = new TextView(c);
			hint.setLayoutParams(new LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
			hint.setPadding(KeydroidxDimens.dp(getResources(), 22), KeydroidxDimens.dp(getResources(), 4),
					0, 0);
			hint.setText("无更多备忘");
			hint.setTextColor(0xFF888888);
			KeydroidxFontManager.textSize(hint, 9);
			notifArea.addView(hint);
			KeydroidxLog.i(TAG, "组件区为空");
		} else {
			for (int i = 0; i < widgetItems.size(); i++) {
				View row = createWidgetRow(widgetItems.get(i));
				if (row != null) {
					notifArea.addView(row);
				}
			}
			KeydroidxLog.i(TAG, "组件区已渲染 " + widgetItems.size() + " 个组件");
		}

		// 重建焦点列表（保留「快捷栏 + 通知条」头部，重建组件区部分）
		// 先清掉旧的组件区焦点（头部长度 = 快捷项 + 通知条）
		int headFocusCount = Math.min(focusTargets.size(), shortcutCount + notifBarCount);
		while (focusTargets.size() > headFocusCount) {
			focusTargets.remove(focusTargets.size() - 1);
		}
		// 头部重建后确保通知条焦点在位（notifBarCount=1 时），防御异步构建窗口内的缺席
		if (notifBarCount == 1 && notifBar != null && !focusTargets.contains(notifBar)) {
			focusTargets.add(Math.min(shortcutCount, focusTargets.size()), notifBar);
		}
		// 重新收集
		collectWidgetTargets(view);

		// 追加便捷开关栏的所有单元格到焦点列表
		for (View cell : toggleCells) {
			if (cell != null) {
				focusTargets.add(cell);
			}
		}

		// 如果当前焦点索引超出范围，复位
		if (focusIndex >= focusTargets.size()) {
			setFocusIndex(Math.max(0, focusTargets.size() - 1));
		}
	}

	// ---- 便捷开关栏 ----

	/** 构建开关单元格（根据 KeydroidxQuickToggleStorage 中启用的开关动态创建）。 */
	private void buildToggleBar() {
		if (quickToggleBar == null) return;
		List<View> oldToggleCells = new ArrayList<>(toggleCells);
		quickToggleBar.removeAllViews();
		toggleCells.clear();

		Context ctx = getContext();
		if (ctx == null) return;

		activeToggles.clear();
		activeToggles.addAll(KeydroidxQuickToggleStorage.getEnabledToggles(ctx));
		int count = activeToggles.size();

		if (count == 0) {
			if (quickToggleScroll != null) quickToggleScroll.setVisibility(View.GONE);
			if (quickToggleDivider != null) quickToggleDivider.setVisibility(View.GONE);
			toggleStates = new boolean[0];
			syncToggleFocusTargets(oldToggleCells);
			return;
		}

		if (quickToggleScroll != null) quickToggleScroll.setVisibility(View.VISIBLE);
		if (quickToggleDivider != null) quickToggleDivider.setVisibility(View.VISIBLE);

		if (toggleStates.length != count) {
			toggleStates = new boolean[count];
		}

		float fontScale = KeydroidxSettingsStorage.getFontScale(ctx);
		float toggleScale = 1.0f + (fontScale - 1.0f) * 0.6f;
		if (toggleScale < 0.8f) toggleScale = 0.8f;

		int cellHeight = KeydroidxDimens.dp(getResources(), Math.round(32 * toggleScale));
		boolean useWeight = count <= 4;
		int fixedCellWidth = KeydroidxDimens.dp(getResources(), Math.round(48 * toggleScale));
		int iconSize = Math.round(18 * toggleScale);
		toggleIconSizeDp = iconSize; // 存下来，renderToggleViews 重绘亮度图标时复用同一尺寸
		int dotSize = Math.max(3, Math.round(4 * toggleScale));
		int dotMarginTop = Math.max(1, Math.round(1 * toggleScale));

		for (int i = 0; i < count; i++) {
			KeydroidxQuickToggleItem item = activeToggles.get(i);
			LinearLayout cell = new LinearLayout(ctx);
			if (useWeight) {
				cell.setLayoutParams(new LinearLayout.LayoutParams(0, cellHeight, 1f));
			} else {
				cell.setLayoutParams(new LinearLayout.LayoutParams(fixedCellWidth, cellHeight));
			}
			cell.setOrientation(LinearLayout.VERTICAL);
			cell.setGravity(Gravity.CENTER);
			cell.setFocusable(true);
			cell.setClickable(true);

			// 图标（Material Icons 矢量字体）
			ImageView iv = new ImageView(ctx);
			iv.setLayoutParams(new LinearLayout.LayoutParams(
					KeydroidxDimens.dp(getResources(), iconSize), KeydroidxDimens.dp(getResources(), iconSize)));
			iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
			iv.setImageDrawable(KeydroidxIcons.get(ctx, item.getIconUnicode(ctx), 0xFFFFFFFF, iconSize));
			iv.setTag("icon");
			cell.addView(iv);

			// 状态指示小圆点
			View dot = new View(ctx);
			LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(
					KeydroidxDimens.dp(getResources(), dotSize), KeydroidxDimens.dp(getResources(), dotSize));
			dotLp.setMargins(0, KeydroidxDimens.dp(getResources(), dotMarginTop), 0, 0);
			dot.setLayoutParams(dotLp);
			dot.setTag("dot");
			cell.addView(dot);

			final int index = i;
			cell.setOnClickListener(v -> {
				toggleItem(index);
			});

			quickToggleBar.addView(cell);
			toggleCells.add(cell);
		}
		syncToggleFocusTargets(oldToggleCells);
	}

	/**
	 * 把当前开关单元格同步回焦点列表。
	 * <p>
	 * 开关栏位于焦点列表末尾。buildToggleBar() 重建开关栏后，
	 * 旧的单元格 View 已被从 quickToggleBar 移除，但 focusTargets
	 * 里仍可能残留旧引用。此处精确移除旧引用并追加新单元格，
	 * 避免方向键高亮/点击落到不可见的旧 View 上。
	 */
	private void syncToggleFocusTargets(List<View> oldCells) {
		boolean wasFocusedOnToggle = focusIndex >= 0 && focusIndex < focusTargets.size()
				&& oldCells.contains(focusTargets.get(focusIndex));
		for (View old : oldCells) {
			focusTargets.remove(old);
		}
		for (View cell : toggleCells) {
			if (cell != null) {
				focusTargets.add(cell);
			}
		}
		if (focusIndex >= focusTargets.size()) {
			setFocusIndex(Math.max(0, focusTargets.size() - 1));
		} else if (wasFocusedOnToggle && focusIndex >= 0) {
			setFocusIndex(focusIndex);
		}
	}

	/** 从系统同步所有已启用开关的真实状态并刷新视图。 */
	private void syncToggleStatesFromSystem() {
		if (activeToggles.isEmpty()) return;
		Context ctx = getContext();
		if (ctx == null) return;
		Context appCtx = ctx.getApplicationContext();
		if (toggleStates.length != activeToggles.size()) {
			toggleStates = new boolean[activeToggles.size()];
		}
		for (int i = 0; i < activeToggles.size(); i++) {
			toggleStates[i] = KeydroidxQuickToggleManager.isToggleOn(appCtx, activeToggles.get(i).type);
		}
		renderToggleViews();
	}

	/** 纯视图渲染：根据当前内存中的 toggleStates[] 刷新单元格图标和指示灯（0 延迟）。 */
	private void renderToggleViews() {
		Context ctx = getContext();
		for (int i = 0; i < toggleCells.size(); i++) {
			View cell = toggleCells.get(i);
			if (cell == null) continue;
			boolean on = (i < toggleStates.length) && toggleStates[i];
			KeydroidxQuickToggleItem item = (i < activeToggles.size()) ? activeToggles.get(i) : null;

			ImageView iv = cell.findViewWithTag("icon");
			if (iv != null) {
				// 亮度图标随档位变化（低/中/高/自动），需按当前档位重新取字符。
				// 亮度不是二值开关，档位由图标本身表达，故图标恒为全不透明
				// ——否则最暗档会被压到 0.35 透明度，几乎看不清。
				if (item != null && item.type == KeydroidxQuickToggleItem.TYPE_BRIGHTNESS) {
					if (ctx != null) {
						iv.setImageDrawable(KeydroidxIcons.get(ctx, item.getIconUnicode(ctx),
								0xFFFFFFFF, toggleIconSizeDp));
					}
					iv.setAlpha(1.0f);
				} else {
					iv.setAlpha(on ? 1.0f : 0.35f);
				}
			}
			View dot = cell.findViewWithTag("dot");
			if (dot != null) {
				android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
				gd.setShape(android.graphics.drawable.GradientDrawable.OVAL);
				gd.setColor(on ? 0xFF4FC3F7 : 0xFF445566);
				dot.setBackground(gd);
			}
		}
	}

	/** 切换指定索引的开关状态（0 毫秒乐观更新图标 + 执行）。 */
	private void toggleItem(int index) {
		if (index < 0 || index >= activeToggles.size() || index >= toggleStates.length) return;
		final Context ctx = getContext();
		if (ctx == null) return;
		final KeydroidxQuickToggleItem item = activeToggles.get(index);

		// 电源类操作（关机/重启/Recovery/Fastboot）不可逆且会丢失未保存数据：
		// 先二次确认，且不做状态乐观更新（它们本就没有持续的开关态）。
		if (KeydroidxQuickToggleItem.isPowerAction(item.type)) {
			confirmPowerAction(item);
			return;
		}

		// 亮度是四档循环（低→中→高→自动），不是二值开关：无法用 !state 预估下一态，
		// 因此不做乐观更新，由 toggleBrightness 在主线程同步推进档位后再统一渲染。
		if (item.type == KeydroidxQuickToggleItem.TYPE_BRIGHTNESS) {
			// toggleBrightness 忽略传入的 targetOn，自行切到下一档并同步写入档位缓存
			KeydroidxQuickToggleManager.toggle(ctx, item.type, false);
			// 此刻缓存已是新档位，渲染出来的图标与 Toast 提示才一致
			toggleStates[index] = KeydroidxQuickToggleManager.isBrightnessHigh(ctx);
			renderToggleViews();
			return;
		}

		final boolean targetOn = !toggleStates[index];

		// 1. 立即乐观更新内存状态并刷新 UI，消除点击延迟感
		toggleStates[index] = targetOn;
		renderToggleViews();

		// 2. 异步执行切换链路
		KeydroidxQuickToggleManager.toggle(ctx, item.type, targetOn);
	}

	/**
	 * 电源类操作的二次确认弹窗。
	 * 复用 {@link KeydroidxOptionsDialog}：它已接入用户按键映射（Dialog 是独立 Window，
	 * Activity 的按键分发对其无效）与当前主题配色，无需另造一个确认框。
	 */
	private void confirmPowerAction(final KeydroidxQuickToggleItem item) {
		KeydroidxLog.i(TAG, "电源操作二次确认: " + item.name + " type=" + item.type);
		List<KeydroidxOptionsDialog.OptionItem> options = new ArrayList<>();
		options.add(new KeydroidxOptionsDialog.OptionItem(
				item.getIconUnicode(), "确认" + item.name, true, false,
				new Runnable() {
					@Override
					public void run() {
						Context ctx = getContext();
						if (ctx == null) return;
						KeydroidxQuickToggleManager.toggle(ctx, item.type, true);
					}
				}));
		options.add(new KeydroidxOptionsDialog.OptionItem(
				KeydroidxIcons.ICON_CLOSE, "取消", true, false, null));
		KeydroidxOptionsDialog.show(getParentFragmentManager(), "确认" + item.name, options);
	}

	// ---- 广播接收器 ----

	private void registerToggleReceiver() {
		if (receiverRegistered) return;
		Context ctx = getContext();
		if (ctx == null) return;
		toggleStateReceiver = new BroadcastReceiver() {
			@Override
			public void onReceive(Context context, Intent intent) {
				if (!isAdded() || quickToggleBar == null) return;
				syncToggleStatesFromSystem();
				// 冻结状态变化后快捷栏角标也要跟着变（后台查 PackageManager）
				if (KeydroidxFreezeManager.ACTION_FREEZE_STATE_CHANGED.equals(intent.getAction())) {
					View v = getView();
					if (v != null) {
						refreshShortcutCellsAsync(v.findViewById(R.id.shortcutContainer), false);
					}
				}
			}
		};
		IntentFilter filter = new IntentFilter();
		filter.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
		filter.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
		filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
		filter.addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED);
		filter.addAction(AudioManager.RINGER_MODE_CHANGED_ACTION);
		filter.addAction(LocationManager.PROVIDERS_CHANGED_ACTION);
		filter.addAction("android.location.MODE_CHANGED");
		filter.addAction(KeydroidxFreezeManager.ACTION_FREEZE_STATE_CHANGED);
		// filter 含应用内自定义广播（ACTION_FREEZE_STATE_CHANGED），targetSdk 34 起未声明
		// 导出性时，Android 14+ 注册会抛 SecurityException；这些广播只来自系统与应用自身，
		// 因此声明为 NOT_EXPORTED。
		ContextCompat.registerReceiver(ctx, toggleStateReceiver, filter,
				ContextCompat.RECEIVER_NOT_EXPORTED);
		receiverRegistered = true;
		KeydroidxLog.i(TAG, "已注册开关栏广播接收器");
	}

	private void unregisterToggleReceiver() {
		if (toggleStateReceiver != null && receiverRegistered) {
			try {
				Context ctx = getContext();
				if (ctx != null) {
					ctx.unregisterReceiver(toggleStateReceiver);
				}
			} catch (Exception ignored) {}
			receiverRegistered = false;
			KeydroidxLog.i(TAG, "已注销开关栏广播接收器");
		}
	}

	/** 注册应用卸载广播（带 package data scheme，只接收卸载，不接收安装/替换）。 */
	private void registerPackageRemovedReceiver() {
		if (packageReceiverRegistered) return;
		Context ctx = getContext();
		if (ctx == null) return;
		packageRemovedReceiver = new BroadcastReceiver() {
			@Override
			public void onReceive(Context context, Intent intent) {
				if (!isAdded()) return;
				// EXTRA_REPLACING=true 表示这是应用更新过程中的临时移除，包马上会装回来，不能删
				if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
					KeydroidxLog.i(TAG, "收到包替换广播，跳过快捷栏清理: " + intent.getDataString());
					return;
				}
				String pkg = intent.getData() != null
						? intent.getData().getSchemeSpecificPart() : null;
				if (TextUtils.isEmpty(pkg)) {
					KeydroidxLog.w(TAG, "卸载广播缺少包名，忽略");
					return;
				}
				KeydroidxLog.i(TAG, "收到应用卸载广播: " + pkg);
				removeShortcutByPackage(pkg);
			}
		};
		IntentFilter filter = new IntentFilter(Intent.ACTION_PACKAGE_REMOVED);
		filter.addDataScheme("package");
		try {
			ctx.registerReceiver(packageRemovedReceiver, filter);
			packageReceiverRegistered = true;
			KeydroidxLog.i(TAG, "已注册应用卸载广播接收器");
		} catch (Exception e) {
			KeydroidxLog.e(TAG, "注册应用卸载广播失败", e);
		}
	}

	private void unregisterPackageRemovedReceiver() {
		if (packageRemovedReceiver != null && packageReceiverRegistered) {
			try {
				Context ctx = getContext();
				if (ctx != null) {
					ctx.unregisterReceiver(packageRemovedReceiver);
				}
			} catch (Exception ignored) {}
			packageReceiverRegistered = false;
			KeydroidxLog.i(TAG, "已注销应用卸载广播接收器");
		}
	}

	/**
	 * 从快捷栏移除指定包名的应用：更新内存列表 → 落盘 → 重建快捷栏。
	 * 包名不在快捷栏时直接返回，不做任何重建（卸载别的应用不应打断桌面焦点）。
	 */
	private void removeShortcutByPackage(String pkg) {
		if (TextUtils.isEmpty(pkg) || shortcutApps.isEmpty()) return;
		List<ShortcutApp> kept = new ArrayList<>(shortcutApps.size());
		List<String> removed = new ArrayList<>();
		for (ShortcutApp app : shortcutApps) {
			if (pkg.equals(KeydroidxSettingsStorage.packageOf(app))) {
				removed.add(app.label);
			} else {
				kept.add(app);
			}
		}
		if (removed.isEmpty()) {
			KeydroidxLog.d(TAG, "卸载的应用不在快捷栏，无需处理: " + pkg);
			return;
		}
		KeydroidxLog.i(TAG, "应用已卸载，从快捷栏移除 " + removed.size() + " 项: " + removed);
		shortcutApps.clear();
		shortcutApps.addAll(kept);
		if (settingsStorage != null) {
			settingsStorage.setShortcutApps(kept);
		}
		rebuildShortcutBar(kept);
	}

	/** 创建单个组件行 View。内存/存储带进度条，其余类型仅文字。 */
	private View createWidgetRow(KeydroidxWidgetItem item) {
		switch (item.type) {
			case KeydroidxWidgetItem.TYPE_MEMORY:
				return createWidgetRowWithProgress(item, 0xFF4FC3F7, getMemoryUsedRatio(), getMemoryPercentText());
			case KeydroidxWidgetItem.TYPE_STORAGE:
				return createWidgetRowWithProgress(item, 0xFF81C784, getStorageUsedRatio(), getStoragePercentText());
			case KeydroidxWidgetItem.TYPE_MUSIC_PLAYER:
				return createMusicPlayerWidgetRow(item);
			default:
				return createWidgetRowSimple(item);
		}
	}

	/** 创建带进度条的组件行（内存/存储）。 */
	private View createWidgetRowWithProgress(KeydroidxWidgetItem item, int fillColor, float usedRatio, String percentText) {
		Context ctx = getContext();
		if (ctx == null) return null;
		LinearLayout row = new LinearLayout(ctx);
		row.setLayoutParams(new LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
		row.setOrientation(LinearLayout.HORIZONTAL);
		row.setGravity(Gravity.CENTER_VERTICAL);
		row.setPadding(KeydroidxDimens.dp(getResources(), 2), KeydroidxDimens.dp(getResources(), 3),
				KeydroidxDimens.dp(getResources(), 2), KeydroidxDimens.dp(getResources(), 3));
		row.setFocusable(true);
		row.setClickable(true);

		// 图标（统一使用 Material Icons 矢量字体）
		ImageView iv = new ImageView(ctx);
		int iconSize = KeydroidxDimens.dp(getResources(), 20);
		iv.setLayoutParams(new LinearLayout.LayoutParams(iconSize, iconSize));
		iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
		String unicode = item.getTypeIconUnicode();
		if (!TextUtils.isEmpty(unicode)) {
			iv.setImageDrawable(KeydroidxIcons.get(ctx, unicode, 0xFFFFFFFF, 20));
		}
		iv.setPadding(0, 0, KeydroidxDimens.dp(getResources(), 4), 0);
		row.addView(iv);

		// 标签文字，弹性占满剩余空间
		TextView labelTv = new TextView(ctx);
		LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
				0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
		labelTv.setLayoutParams(labelLp);
		labelTv.setText(item.label);
		labelTv.setTextColor(0xFFFFFFFF);
		KeydroidxFontManager.textSize(labelTv, 11);
		labelTv.setSingleLine(true);
		row.addView(labelTv);

		// 进度条背景轨 50dp × 4dp，圆角 2dp
		int barW = KeydroidxDimens.dp(getResources(), 50);
		int barH = KeydroidxDimens.dp(getResources(), 4);
		LinearLayout barTrack = new LinearLayout(ctx);
		LinearLayout.LayoutParams trackLp = new LinearLayout.LayoutParams(barW, barH);
		trackLp.gravity = Gravity.CENTER_VERTICAL;
		barTrack.setLayoutParams(trackLp);
		barTrack.setOrientation(LinearLayout.HORIZONTAL);
		// 背景轨：半透明白色 #26FFFFFF，圆角 2dp
		android.graphics.drawable.GradientDrawable trackBg = new android.graphics.drawable.GradientDrawable();
		trackBg.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
		trackBg.setCornerRadius(KeydroidxDimens.dp(getResources(), 2));
		trackBg.setColor(0x26FFFFFF);
		barTrack.setBackground(trackBg);
		barTrack.setPadding(0, 0, 0, 0);

		// 进度条填充（子 View，动态宽度 = usedRatio * 50dp）
		View barFill = new View(ctx);
		int fillW = Math.max(0, (int) (usedRatio * barW));
		barFill.setLayoutParams(new LinearLayout.LayoutParams(fillW, barH));
		android.graphics.drawable.GradientDrawable fillBg = new android.graphics.drawable.GradientDrawable();
		fillBg.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
		fillBg.setCornerRadius(KeydroidxDimens.dp(getResources(), 2));
		fillBg.setColor(fillColor);
		barFill.setBackground(fillBg);
		barTrack.addView(barFill);
		row.addView(barTrack);

		// 百分比文字 9sp，进度条右侧 3dp
		TextView percentTv = new TextView(ctx);
		LinearLayout.LayoutParams pctLp = new LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
		pctLp.setMargins(KeydroidxDimens.dp(getResources(), 3), 0, 0, 0);
		percentTv.setLayoutParams(pctLp);
		percentTv.setText(percentText);
		percentTv.setTextColor(0x80FFFFFF);
		KeydroidxFontManager.textSize(percentTv, 9);
		percentTv.setSingleLine(true);
		row.addView(percentTv);

		setupWidgetRowClick(row, item);
		return row;
	}

	/** 创建「正在播放」音乐组件行（图标 + 歌名/歌手 + 歌词 + 进度条）。 */
	private View createMusicPlayerWidgetRow(KeydroidxWidgetItem item) {
		Context ctx = getContext();
		if (ctx == null) return null;
		MusicSnapshot music = getMusicSnapshot();
		LinearLayout row = new LinearLayout(ctx);
		row.setLayoutParams(new LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
		row.setOrientation(LinearLayout.HORIZONTAL);
		row.setGravity(Gravity.CENTER_VERTICAL);
		row.setPadding(KeydroidxDimens.dp(getResources(), 2), KeydroidxDimens.dp(getResources(), 3),
				KeydroidxDimens.dp(getResources(), 2), KeydroidxDimens.dp(getResources(), 3));
		row.setFocusable(true);
		row.setClickable(true);

		// 图标（Material Icons 音符）
		ImageView iv = new ImageView(ctx);
		int iconSize = KeydroidxDimens.dp(getResources(), 20);
		iv.setLayoutParams(new LinearLayout.LayoutParams(iconSize, iconSize));
		iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
		iv.setImageDrawable(KeydroidxIcons.get(ctx, KeydroidxIcons.ICON_MUSIC_NOTE, 0xFFFFFFFF, 20));
		iv.setPadding(0, 0, KeydroidxDimens.dp(getResources(), 5), 0);
		row.addView(iv);

		// 右侧：两行文本（歌名/歌手 + 歌词）
		LinearLayout textCol = new LinearLayout(ctx);
		textCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
		textCol.setOrientation(LinearLayout.VERTICAL);

		// 第一行：歌名 - 歌手 / 播放状态
		TextView titleTv = new TextView(ctx);
		titleTv.setLayoutParams(new LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
		titleTv.setTextColor(0xFFFFFFFF);
		KeydroidxFontManager.textSize(titleTv, 11);
		titleTv.setSingleLine(true);
		titleTv.setEllipsize(TextUtils.TruncateAt.END);
		titleTv.setText(music.title);
		textCol.addView(titleTv);

		// 第二行：当前歌词 / 占位
		TextView lyricTv = new TextView(ctx);
		lyricTv.setLayoutParams(new LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
		lyricTv.setTextColor(0xFFAAAAAA);
		KeydroidxFontManager.textSize(lyricTv, 9);
		lyricTv.setSingleLine(true);
		lyricTv.setEllipsize(TextUtils.TruncateAt.END);
		lyricTv.setText(music.lyric);
		textCol.addView(lyricTv);

		// 进度条（横条）
		int barW = KeydroidxDimens.dp(getResources(), 40);
		int barH = KeydroidxDimens.dp(getResources(), 3);
		LinearLayout barTrack = new LinearLayout(ctx);
		barTrack.setLayoutParams(new LinearLayout.LayoutParams(barW, barH));
		barTrack.setOrientation(LinearLayout.HORIZONTAL);
		android.graphics.drawable.GradientDrawable trackBg = new android.graphics.drawable.GradientDrawable();
		trackBg.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
		trackBg.setCornerRadius(KeydroidxDimens.dp(getResources(), 1));
		trackBg.setColor(0x26FFFFFF);
		barTrack.setBackground(trackBg);

		View barFill = new View(ctx);
		int fillW = Math.max(0, (int) (music.progress * barW));
		barFill.setLayoutParams(new LinearLayout.LayoutParams(fillW, barH));
		android.graphics.drawable.GradientDrawable fillBg = new android.graphics.drawable.GradientDrawable();
		fillBg.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
		fillBg.setCornerRadius(KeydroidxDimens.dp(getResources(), 1));
		fillBg.setColor(0xFF4FC3F7);
		barFill.setBackground(fillBg);
		barTrack.addView(barFill);

		LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(barW, barH);
		barLp.leftMargin = KeydroidxDimens.dp(getResources(), 5);
		barTrack.setLayoutParams(barLp);
		row.addView(textCol);
		row.addView(barTrack);

		setupWidgetRowClick(row, item);
		return row;
	}

	/** 音乐播放状态快照：一次播放状态读取的结果，供同一行的标题/歌词/进度复用。 */
	private static final class MusicSnapshot {
		String title = "音乐播放器（未播放）";
		String lyric = "暂无歌词";
		float progress;
		/** 是否正在播放（MediaSession 通道有效时才有意义）。 */
		boolean playing;
	}

	/**
	 * 清空实时数据快照，下次取用时重新查询（每次组件区渲染/音乐状态变化时调用）。
	 * 注意：不清除 musicSnapshot——音乐状态由 {@link #refreshMusicAsync()} 单独异步维护，
	 * 这里清掉会让每次重建组件区都先闪回「未播放」再跳回歌名。
	 */
	private void resetWidgetDataSnapshot() {
		memTotal = -1;
		storageTotal = -1;
		ipText = null;
	}

	/**
	 * 取音乐播放状态快照：<b>只返回已有缓存或默认值，绝不发起任何跨进程查询</b>。
	 * <p>
	 * 真实状态由 {@link #refreshMusicAsync()} 在后台线程补齐后局部刷新。
	 * 原先这里同步 query ContentProvider，而 Provider 所在进程不在时 AMS 会冷启动它，
	 * 主线程同步等待——实测「清理后台 → 返回桌面」时这一下要 1.2s（Skipped 75 frames /
	 * 单帧 1303ms），正是返回桌面卡顿的根因。
	 */
	private MusicSnapshot getMusicSnapshot() {
		if (musicSnapshot != null) {
			return musicSnapshot;
		}
		MusicSnapshot s = new MusicSnapshot();
		musicSnapshot = s;
		return s;
	}

	/** 组件区是否包含「正在播放」组件（没有就完全不必读播放状态）。 */
	private boolean hasMusicWidget() {
		for (int i = 0; i < widgetItems.size(); i++) {
			if (widgetItems.get(i).type == KeydroidxWidgetItem.TYPE_MUSIC_PLAYER) return true;
		}
		return false;
	}

	/**
	 * 后台线程刷新音乐播放状态，回来后只重建音乐组件行。
	 * <p>
	 * 读取顺序：
	 * <ol>
	 *   <li>MediaSession（{@link KeydroidxMusicSessionReader}）——只返回已注册的 session，
	 *       拿不到就是没在播放，<b>不会把对方进程冷启动起来</b>；</li>
	 *   <li>MediaSession 报告「正在播放」时，再查一次 Provider 补歌词——此时对方进程
	 *       必然存活（有前台服务），查询是毫秒级，不会冷启动；</li>
	 *   <li>MediaSession 不可用（未授予通知使用权 / API &lt; 21）时，回退到 Provider 查询。
	 *       仍在后台线程，主线程不卡；且只有确认对方进程存活时才查——已死就不查，
	 *       否则会把刚清理掉的音乐重新冷启动起来。</li>
	 * </ol>
	 * <p>
	 * 若音乐是本应用的后台管理刚清理掉的，结论已知（已停止），主线程立刻按「未播放」渲染，
	 * 后台只用 {@code ps -A} 确认它是否真的还没起来，全程不发任何跨进程查询。
	 */
	private void refreshMusicAsync() {
		if (!hasMusicWidget()) return;
		Context c = getContext();
		if (c == null) return;
		final Context appCtx = c.getApplicationContext();
		final boolean killedByUs = KeydroidxBgManagerHelper.wasCleared(MUSIC_PKG);
		if (killedByUs) {
			// 我们刚杀掉它 → 它一定没在播放。先把行刷成「未播放」，不必等后台线程
			musicSnapshot = new MusicSnapshot();
			View v = getView();
			if (v != null) rebuildMusicWidgetRowOnly(v);
		}
		final int seq = ++musicRefreshSeq;
		MUSIC_EXECUTOR.execute(new Runnable() {
			@Override
			public void run() {
				MusicSnapshot s;
				boolean revived = false;
				if (killedByUs) {
					if (KeydroidxBgManagerHelper.isPackageAlive(appCtx, MUSIC_PKG)) {
						// 它又活过来了：清掉标记，走正常读取
						KeydroidxBgManagerHelper.unmarkCleared(MUSIC_PKG);
						revived = true;
						s = buildMusicSnapshot(appCtx);
					} else {
						s = new MusicSnapshot();
					}
				} else {
					s = buildMusicSnapshot(appCtx);
				}
				final boolean needRegisterObserver = revived;
				// 只应用最后一次刷新的结果，避免多次刷新乱序覆盖
				if (seq != musicRefreshSeq) return;
				Activity activity = getActivity();
				if (activity == null) return;
				activity.runOnUiThread(new Runnable() {
					@Override
					public void run() {
						if (!isAdded() || getView() == null) return;
						musicSnapshot = s;
						rebuildMusicWidgetRowOnly(getView());
						// 音乐重启后原先的观察者注册已随对方进程失效，补注册一次
						if (needRegisterObserver) registerMusicPlaybackObserver();
					}
				});
			}
		});
	}

	/**
	 * 提示授予「通知使用权」（桌面首次出现音乐组件时弹一次）。
	 * <p>
	 * 音乐组件读取播放状态首选 MediaSession 通道（不冷启动对方进程），它依赖通知使用权；
	 * 未授予就只能退化到 ContentProvider 查询，而查询会把音乐进程冷启动起来。
	 * 这属于需要用户授权的能力，必须主动弹窗说明并给一键入口。
	 */
	private void maybePromptNotificationAccess() {
		if (notifyAccessPromptShown || !hasMusicWidget()) return;
		Context ctx = getContext();
		if (ctx == null) return;
		if (KeydroidxSettingsStorage.isNotifyAccessPromptDisabled(ctx)) return;
		if (KeydroidxMusicSessionReader.isNotificationListenerEnabled(ctx)) return;
		notifyAccessPromptShown = true;
		KeydroidxLog.i(TAG, "弹出通知使用权授予提示");
		KeydroidxMusicSessionReader.showGrantPrompt(getParentFragmentManager(), ctx, true);
	}

	/** 后台线程构建音乐快照：MediaSession 优先，不可用时回退 Provider 查询。 */
	private MusicSnapshot buildMusicSnapshot(Context appCtx) {
		KeydroidxMusicSessionReader.MusicState st = KeydroidxMusicSessionReader.read(appCtx, MUSIC_PKG);
		if (st != null && st.hasData()) {
			MusicSnapshot s = new MusicSnapshot();
			s.playing = st.playing;
			s.title = st.title
					+ (TextUtils.isEmpty(st.artist) ? "" : " - " + st.artist)
					+ (st.playing ? "" : "  [暂停]");
			s.progress = st.durationMs > 0 ? (float) st.positionMs / st.durationMs : 0f;
			// MediaSession 的 metadata 不含歌词，只在播放中补查（此时进程必在，不会冷启动）
			s.lyric = st.playing ? queryMusicProviderSnapshot(appCtx).lyric : "暂无歌词";
			return s;
		}
		// 回退 Provider：query 在对方进程不在时会把它冷启动起来。
		// 能判断存活（ps -A / getRunningAppProcesses）就先判一次，已死直接按未播放返回。
		if (!KeydroidxBgManagerHelper.isPackageAlive(appCtx, MUSIC_PKG)) {
			KeydroidxLog.i(TAG, "音乐进程未运行，跳过播放状态查询（避免冷启动）");
			return new MusicSnapshot();
		}
		return queryMusicProviderSnapshot(appCtx);
	}

	/**
	 * 查询音乐 Provider 拿播放状态（<b>只能在后台线程调用</b>）。
	 * 标题/歌词/进度一次查完，原先三者各查一次等于发 3 次跨进程查询。
	 */
	private MusicSnapshot queryMusicProviderSnapshot(Context ctx) {
		MusicSnapshot s = new MusicSnapshot();
		Cursor c = null;
		try {
			c = ctx.getContentResolver().query(MUSIC_PLAYBACK_URI, null, null, null, null);
			if (c == null || !c.moveToFirst()) return s;
			int iTitle = c.getColumnIndex("title");
			int iArtist = c.getColumnIndex("artist");
			int iPlaying = c.getColumnIndex("is_playing");
			int iLyric = c.getColumnIndex("lyric_text");
			int iPos = c.getColumnIndex("position_ms");
			int iDur = c.getColumnIndex("duration_ms");
			if (iTitle >= 0) {
				String title = c.getString(iTitle);
				String artist = iArtist >= 0 ? c.getString(iArtist) : null;
				if (title != null && !title.isEmpty()) {
					s.playing = iPlaying >= 0 && c.getInt(iPlaying) == 1;
					s.title = title
							+ (artist != null && !artist.isEmpty() ? " - " + artist : "")
							+ (s.playing ? "" : "  [暂停]");
				}
			}
			if (iLyric >= 0) {
				String lyric = c.getString(iLyric);
				if (lyric != null && !lyric.isEmpty()) s.lyric = lyric;
			}
			if (iPos >= 0 && iDur >= 0) {
				long dur = c.getLong(iDur);
				if (dur > 0) s.progress = (float) c.getLong(iPos) / dur;
			}
		} catch (Exception e) {
			KeydroidxLog.w(TAG, "读取音乐播放状态失败: " + e.getMessage());
		} finally {
			if (c != null) c.close();
		}
		return s;
	}

	/** 创建无进度条的普通组件行（日历/使用时长/可编辑类型）。 */
	private View createWidgetRowSimple(KeydroidxWidgetItem item) {
		Context ctx = getContext();
		if (ctx == null) return null;
		LinearLayout row = new LinearLayout(ctx);
		row.setLayoutParams(new LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
		row.setOrientation(LinearLayout.HORIZONTAL);
		row.setGravity(Gravity.CENTER_VERTICAL);
		row.setPadding(KeydroidxDimens.dp(getResources(), 2), KeydroidxDimens.dp(getResources(), 3),
				KeydroidxDimens.dp(getResources(), 2), KeydroidxDimens.dp(getResources(), 3));
		row.setFocusable(true);
		row.setClickable(true);

		// 图标（内置类型统一使用 Material Icons 矢量字体）
		ImageView iv = new ImageView(ctx);
		int iconSize = KeydroidxDimens.dp(getResources(), 20);
		iv.setLayoutParams(new LinearLayout.LayoutParams(iconSize, iconSize));
		iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
		String unicode = item.getTypeIconUnicode();
		if (!TextUtils.isEmpty(unicode)) {
			iv.setImageDrawable(KeydroidxIcons.get(ctx, unicode, 0xFFFFFFFF, 20));
		}
		if (item.type == KeydroidxWidgetItem.TYPE_QS_TILE && !TextUtils.isEmpty(item.value)) {
			try {
				String[] parts = item.value.split("/");
				if (parts.length == 2) {
					ComponentName cn = new ComponentName(parts[0], parts[1]);
					PackageManager pm = ctx.getPackageManager();
					ServiceInfo si = pm.getServiceInfo(cn, 0);
					Drawable d = si.loadIcon(pm);
					if (d == null && si.applicationInfo != null) d = si.applicationInfo.loadIcon(pm);
					if (d != null) iv.setImageDrawable(d);
				}
			} catch (Exception ignored) {
				KeydroidxLog.w(TAG, "load app icon failed: " + ignored.getMessage());
			}
		}
		iv.setPadding(0, 0, KeydroidxDimens.dp(getResources(), 5), 0);
		row.addView(iv);

		// 标签文字
		TextView labelTv = new TextView(ctx);
		labelTv.setLayoutParams(new LinearLayout.LayoutParams(
				0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
		labelTv.setText(getWidgetLabel(item));
		labelTv.setTextColor(0xFFFFFFFF);
		KeydroidxFontManager.textSize(labelTv, 11);
		labelTv.setSingleLine(true);
		row.addView(labelTv);

		// 右侧信息文字
		TextView infoTv = new TextView(ctx);
		infoTv.setLayoutParams(new LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
		infoTv.setTextColor(0xFFAAAAAA);
		KeydroidxFontManager.textSize(infoTv, 9);
		infoTv.setGravity(Gravity.END);
		infoTv.setSingleLine(true);
		infoTv.setText(getWidgetInfoText(item));
		// 打 tag：后台管理计数等异步数据回来后可只改这一处文字，无需整区重建
		infoTv.setTag(TAG_WIDGET_INFO);
		row.addView(infoTv);

		setupWidgetRowClick(row, item);
		return row;
	}

	/** 获取组件主标签文字。锁屏组件动态显示「按下XX键锁屏」（XX 为当前绑定的锁屏键名，非 keycode）。 */
	private String getWidgetLabel(KeydroidxWidgetItem item) {
		// 「后台管理」组件：item.label 是添加组件时写入的历史文案，
		// 按当前类型名渲染，避免老组件一直停留在旧名字上
		if (item.type == KeydroidxWidgetItem.TYPE_BG_MANAGER) {
			return KeydroidxWidgetItem.getTypeName(item.type);
		}
		if (item.type != KeydroidxWidgetItem.TYPE_LOCK_SCREEN) return item.label;
		KeydroidxDesktopActivity host = (KeydroidxDesktopActivity) requireActivity();
		KeydroidxKeyBinding kb = host != null ? host.getKeyBinding() : null;
		int kc = kb != null ? kb.getKeyCode(KeydroidxKeyBinding.ACTION_LOCK_SCREEN)
				: KeyEvent.KEYCODE_UNKNOWN;
		String keyName = KeydroidxKeyBinding.keyName(kc);
		KeydroidxLog.i(TAG, "锁屏组件提示文字: 按下" + keyName + "键锁屏");
		return "按下" + keyName + "键锁屏";
	}

	/** 获取组件右侧展示信息（无进度条类型）。 */
	private String getWidgetInfoText(KeydroidxWidgetItem item) {
		switch (item.type) {
			case KeydroidxWidgetItem.TYPE_CALENDAR:
				return getCalendarText();
			case KeydroidxWidgetItem.TYPE_USAGE:
				return getUsageText();
			case KeydroidxWidgetItem.TYPE_LOCK_SCREEN:
				return ""; // 提示文字已在主标签中，右侧留空
			case KeydroidxWidgetItem.TYPE_BG_MANAGER:
				if (!KeydroidxBgManagerHelper.isBgManagerAvailable()) {
					return "未激活";
				}
				if (cachedBgCount < 0) {
					return "…";
				}
				return cachedBgCount + " 个后台";
			case KeydroidxWidgetItem.TYPE_IP:
				return getWifiIpAddress();
			case KeydroidxWidgetItem.TYPE_QS_TILE:
				return "[快捷]";
			default:
				return item.getTypeTag();
		}
	}

	/**
	 * 获取 WiFi IPv4 地址（同一次渲染内缓存）。
	 * 组件区可能有多个 IP 组件，逐个查 WifiManager 会重复发起 Binder 调用。
	 */
	private String getWifiIpAddress() {
		if (ipText == null) {
			ipText = queryWifiIpAddress();
		}
		return ipText;
	}

	/** 实际查询 WiFi IPv4 地址；未连接 WiFi 或无 IP 时返回 "未连接"。 */
	private String queryWifiIpAddress() {
		try {
			Context ctx = getContext();
			if (ctx == null) return "未连接";
			WifiManager wifi = (WifiManager) ctx.getApplicationContext()
					.getSystemService(Context.WIFI_SERVICE);
			if (wifi == null) return "未连接";
			WifiInfo info = wifi.getConnectionInfo();
			if (info == null) return "未连接";
			int ip = info.getIpAddress();
			if (ip == 0) return "未连接";
			return String.format(Locale.US, "%d.%d.%d.%d",
					ip & 0xff, (ip >> 8) & 0xff,
					(ip >> 16) & 0xff, (ip >> 24) & 0xff);
		} catch (Exception e) {
			KeydroidxLog.w(TAG, "format ip address failed: " + e.getMessage());
			return "未连接";
		}
	}

	// ---- 进度条数据 ----

	/**
	 * 取内存信息快照（同一次渲染只查一次）。
	 * 比例与百分比文字原本各自调一次 {@code ActivityManager.getMemoryInfo()}，
	 * 即一个内存组件行发两次 Binder 调用。
	 */
	private void queryMemoryInfo() {
		if (memTotal >= 0) return;
		memTotal = 0;
		memAvail = 0;
		try {
			Context ctx = getContext();
			if (ctx == null) return;
			ActivityManager am = (ActivityManager) ctx
					.getSystemService(Context.ACTIVITY_SERVICE);
			if (am == null) return;
			ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
			am.getMemoryInfo(mi);
			memTotal = mi.totalMem;
			memAvail = mi.availMem;
		} catch (Exception e) {
			KeydroidxLog.w(TAG, "read memory info failed: " + e.getMessage());
			memTotal = 0;
		}
	}

	/** 返回已用比例 [0,1]。 */
	private float getMemoryUsedRatio() {
		queryMemoryInfo();
		if (memTotal <= 0) return 0;
		return (float) (memTotal - memAvail) / memTotal;
	}

	/** 返回已用百分比文字。 */
	private String getMemoryPercentText() {
		queryMemoryInfo();
		if (memTotal <= 0) return "";
		return (int) ((memTotal - memAvail) * 100 / memTotal) + "%";
	}

	/**
	 * 取存储信息快照（同一次渲染只构造一次 {@link StatFs}）。
	 * 比例与百分比文字原本各自构造一次 StatFs，即一次 statvfs 系统调用 ×2。
	 */
	private void queryStorageInfo() {
		if (storageTotal >= 0) return;
		storageTotal = 0;
		storageAvail = 0;
		try {
			File dataDir = Environment.getDataDirectory();
			StatFs stat = new StatFs(dataDir.getPath());
			if (Build.VERSION.SDK_INT >= 18) {
				storageTotal = stat.getBlockCountLong() * stat.getBlockSizeLong();
				storageAvail = stat.getAvailableBlocksLong() * stat.getBlockSizeLong();
			} else {
				storageTotal = (long) stat.getBlockCount() * stat.getBlockSize();
				storageAvail = (long) stat.getAvailableBlocks() * stat.getBlockSize();
			}
		} catch (Exception e) {
			KeydroidxLog.w(TAG, "read storage info failed: " + e.getMessage());
			storageTotal = 0;
		}
	}

	private float getStorageUsedRatio() {
		queryStorageInfo();
		if (storageTotal <= 0) return 0;
		return (float) (storageTotal - storageAvail) / storageTotal;
	}

	private String getStoragePercentText() {
		queryStorageInfo();
		if (storageTotal <= 0) return "";
		return (int) ((storageTotal - storageAvail) * 100 / storageTotal) + "%";
	}

	// ---- 不可编辑类型实时数据 ----

	private String getCalendarText() {
		try {
			Calendar cal = Calendar.getInstance();
			String[] weekDays = {"星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"};
			int dow = cal.get(Calendar.DAY_OF_WEEK) - 1; // 0=Sunday
			String weekDay = weekDays[dow];
			SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault());
			return weekDay + " " + sdf.format(cal.getTime());
		} catch (Exception e) {
			KeydroidxLog.w(TAG, "format date failed: " + e.getMessage());
			return "日历";
		}
	}

	private String getUsageText() {
		try {
			long uptime = android.os.SystemClock.elapsedRealtime() / 1000;
			long hours = uptime / 3600;
			long minutes = (uptime % 3600) / 60;
			if (hours > 0) {
				return hours + "小时" + minutes + "分";
			}
			return minutes + "分钟";
		} catch (Exception e) {
			KeydroidxLog.w(TAG, "format usage duration failed: " + e.getMessage());
			return "使用时长";
		}
	}

	/** 设置组件行的点击行为。 */
	private void setupWidgetRowClick(LinearLayout row, KeydroidxWidgetItem item) {
		switch (item.type) {
			case KeydroidxWidgetItem.TYPE_URL:
				row.setOnClickListener(v -> {
					String url = item.value;
					if (url != null && !url.isEmpty()) {
						KeydroidxLog.i(TAG, "打开网址组件: " + url);
						try {
							Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
							intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
							startActivity(intent);
						} catch (Exception e) {
							// 无浏览器（如手表/极简功能机未内置）属环境问题：按规范用 w，
							// 不烧自动上报配额，并 Toast 明确告知用户
							KeydroidxLog.w(TAG, "打开网址失败: " + url + " : " + e.getMessage());
							Context c = getContext();
							if (c != null) {
								Toast.makeText(c, "未找到可打开网址的浏览器", Toast.LENGTH_SHORT).show();
							}
						}
					}
				});
				break;
			case KeydroidxWidgetItem.TYPE_APP:
			case KeydroidxWidgetItem.TYPE_ACTIVITY:
				row.setOnClickListener(v -> {
					String pkgAndCls = item.value;
					if (pkgAndCls != null && pkgAndCls.contains("/")) {
						String[] parts = pkgAndCls.split("/", 2);
						String pkg = parts[0];
						String cls = parts[1];
						Context ctx = getContext();
						if (ctx == null) return;
						KeydroidxLog.i(TAG, "打开应用组件: " + pkgAndCls);

						Intent intent = new Intent(Intent.ACTION_MAIN);
						intent.setClassName(pkg, cls);
						intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

						if (KeydroidxFreezeManager.getInstance(ctx).isAppFrozen(pkg)) {
							KeydroidxFreezeManager.getInstance(ctx).unfreezeAndLaunch(intent, pkg, item.label);
							return;
						}

						try {
							startActivity(intent);
							KeydroidxLog.i(TAG, "启动应用组件成功: " + item.label);
						} catch (Exception e) {
							// 兜底：组件可能因应用更新/状态变化而失效，重新解析当前启用入口再试一次
							if (retryWithLaunchIntent(ctx, pkg, item.label)) {
								return;
							}
							if (e instanceof android.content.ActivityNotFoundException) {
								KeydroidxLog.w(TAG, "打开应用未找到或已被卸载: " + pkgAndCls, e);
								Toast.makeText(ctx, "未找到应用「" + item.label + "」，可能已被卸载", Toast.LENGTH_SHORT).show();
							} else {
								// 环境性/第三方问题：应用组件不存在或设备不支持，记 w 不触发上报
								KeydroidxLog.w(TAG, "打开应用失败: " + pkgAndCls, e);
								Toast.makeText(ctx, "打开应用失败: " + item.label, Toast.LENGTH_SHORT).show();
							}
						}
					}
				});
				break;
			case KeydroidxWidgetItem.TYPE_CALENDAR:
				row.setOnClickListener(v -> {
					KeydroidxLog.i(TAG, "打开日历");
					Context ctx = getContext();
					if (ctx == null) return;
					// 部分功能机 ROM（如展讯）日历包被出厂停用，且不响应 CATEGORY_APP_CALENDAR /
					// 通用 content:// VIEW：① 包停用 → 走解冻通道（内部带失败 Toast 兜底）；
					// ② 依次尝试 CATEGORY_APP_CALENDAR、默认启动入口、通用 VIEW；
					// ③ 全部失败 → 环境问题，用 w 记录并 Toast 提示，不烧自动上报配额。
					if (KeydroidxFreezeManager.getInstance(ctx).isAppFrozen("com.android.calendar")) {
						KeydroidxFreezeManager.getInstance(ctx).unfreezeAndLaunch(
								null, "com.android.calendar", "日历");
						return;
					}
					Intent calendarIntent = new Intent(Intent.ACTION_MAIN);
					calendarIntent.addCategory(Intent.CATEGORY_APP_CALENDAR);
					if (tryStartCalendar(ctx, calendarIntent, "CATEGORY_APP_CALENDAR")) return;
					Intent launch = null;
					try {
						launch = ctx.getPackageManager().getLaunchIntentForPackage("com.android.calendar");
					} catch (Exception e) {
						// 展讯 ROM 的 CTA 钩子可能对 PackageManager IPC 抛异常，环境问题用 w
						KeydroidxLog.w(TAG, "查询日历启动入口失败: " + e.getMessage());
					}
					if (launch != null && tryStartCalendar(ctx, launch, "getLaunchIntentForPackage")) return;
					Intent fallback = new Intent(Intent.ACTION_VIEW);
					fallback.setData(android.provider.CalendarContract.CONTENT_URI);
					if (tryStartCalendar(ctx, fallback, "ACTION_VIEW")) return;
					KeydroidxLog.w(TAG, "打开日历失败：系统无可用日历应用");
					Toast.makeText(ctx, "未找到可用的日历应用", Toast.LENGTH_SHORT).show();
				});
				break;
			case KeydroidxWidgetItem.TYPE_LOCK_SCREEN:
				// 锁屏组件：点击执行一键锁屏（需设备管理员权限，未授权跳转系统激活页）
				row.setOnClickListener(v -> {
					KeydroidxLog.i(TAG, "锁屏组件点击：执行锁屏");
					Context c = getContext();
					if (c != null) {
						KeydroidxLockScreen.lock(c);
					}
				});
				break;
			case KeydroidxWidgetItem.TYPE_BG_MANAGER:
				// 后台管理组件：点击进入「后台管理」页（组件与新按键动作两个入口共用同一套 UI）。
				row.setOnClickListener(v -> {
					KeydroidxLog.i(TAG, "后台管理组件点击：打开后台管理页");
					if (getActivity() instanceof KeydroidxDesktopActivity) {
						((KeydroidxDesktopActivity) getActivity())
								.openFragment(new KeydroidxBgManagerFragment());
					}
				});
				break;
			case KeydroidxWidgetItem.TYPE_IP:
				// IP地址组件：点击刷新 IP 并复制到剪贴板
				row.setOnClickListener(v -> {
					Context c = getContext();
					if (c == null) return;
					String ip = queryWifiIpAddress();
					if (!"未连接".equals(ip)) {
						ClipboardManager cm = (ClipboardManager) c
								.getSystemService(Context.CLIPBOARD_SERVICE);
						if (cm != null) {
							cm.setPrimaryClip(ClipData.newPlainText("IP", ip));
						}
					}
					Toast.makeText(c,
							"未连接".equals(ip) ? "WiFi未连接" : "已复制: " + ip,
							Toast.LENGTH_SHORT).show();
					KeydroidxLog.i(TAG, "IP组件点击: ip=" + ip);
					rebuildWidgetArea(getView());
				});
				break;
			case KeydroidxWidgetItem.TYPE_QS_TILE:
				// 快捷开关组件：触发已绑定的第三方 QS Tile
				row.setOnClickListener(v -> {
					triggerQsTile(item);
				});
				break;
			case KeydroidxWidgetItem.TYPE_MUSIC_PLAYER:
				// 正在播放组件：确认/点击进入音乐播放详情页
				row.setOnClickListener(v -> {
					launchMusicPlayer();
				});
				break;
			default:
				// 内存、存储、使用时长等不可编辑类型无点击行为
				break;
		}
	}

	/** 尝试启动日历 Intent，成功返回 true；ActivityNotFoundException 等环境类失败用 w 记录。 */
	private boolean tryStartCalendar(Context ctx, Intent intent, String tag) {
		try {
			intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
			ctx.startActivity(intent);
			KeydroidxLog.i(TAG, "打开日历成功: " + tag);
			return true;
		} catch (Exception e) {
			// 无匹配 Activity / 包停用属环境问题，按规范用 w（不落盘、不触发自动上报）
			KeydroidxLog.w(TAG, "打开日历尝试失败(" + tag + "): " + e.getMessage());
			return false;
		}
	}

	/** 启动音乐播放器详情页（音乐播放器未安装时提示）。 */
	private void launchMusicPlayer() {
		Context ctx = getContext();
		if (ctx == null) return;
		KeydroidxLog.i(TAG, "正在播放组件点击：打开音乐播放器");
		Intent intent = new Intent(Intent.ACTION_MAIN);
		intent.setClassName(MUSIC_PKG, MUSIC_PLAYER_ACTIVITY);
		intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

		if (KeydroidxFreezeManager.getInstance(ctx).isAppFrozen(MUSIC_PKG)) {
			KeydroidxFreezeManager.getInstance(ctx).unfreezeAndLaunch(intent, MUSIC_PKG, "音乐");
			return;
		}

		try {
			startActivity(intent);
			KeydroidxLog.i(TAG, "启动音乐播放器成功");
		} catch (Exception e) {
			if (retryWithLaunchIntent(ctx, MUSIC_PKG, "音乐")) {
				return;
			}
			// 未安装 / 被停用属外部环境问题（Toast 文案本身就是「未安装」）：用 w，不烧上报配额
			KeydroidxLog.w(TAG, "打开音乐播放器失败: " + e.getMessage(), e);
			Toast.makeText(ctx, "未安装音乐播放器", Toast.LENGTH_SHORT).show();
		}
	}

	/** 启动失败兜底：用 getLaunchIntentForPackage 重新解析启用入口并启动。 */
	private boolean retryWithLaunchIntent(Context ctx, String pkg, String label) {
		try {
			Intent retry = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
			if (retry == null) return false;
			retry.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
			startActivity(retry);
			KeydroidxLog.i(TAG, "兜底启动成功 " + label + " -> " + retry.getComponent());
			return true;
		} catch (Exception e2) {
			// 兜底路径失败同样是外部应用被卸载/停用的环境问题：用 w，不触发自动上报
			KeydroidxLog.w(TAG, "兜底启动也失败 " + label + ": " + e2.getMessage(), e2);
			return false;
		}
	}

	/** 触发第三方 QS Tile 快捷开关（支持特化通道、Shizuku、Root 多级执行）。 */
	private void triggerQsTile(KeydroidxWidgetItem item) {
		if (item == null || TextUtils.isEmpty(item.value)) return;
		final Context ctx = getContext();
		if (ctx == null) return;
		final String target = item.value.trim();
		final String label = item.label;
		KeydroidxLog.i(TAG, "触发快捷开关: " + label + " target=" + target);

		// 1. 小黑屋特化官方一键冻结通道（免 root、免 Shizuku、直接调用官方公开的 StopappActivity）
		if (target.contains("web1n.stopapp")) {
			try {
				Intent freezeIntent = new Intent();
				freezeIntent.setComponent(new ComponentName("web1n.stopapp", "web1n.stopapp.activity.StopappActivity"));
				freezeIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
				ctx.startActivity(freezeIntent);
				Toast.makeText(ctx, "已触发: " + label, Toast.LENGTH_SHORT).show();
				KeydroidxLog.i(TAG, "已直接拉起小黑屋一键冻结 StopappActivity");
				return;
			} catch (Exception e) {
				KeydroidxLog.e(TAG, "拉起小黑屋 StopappActivity 失败，尝试通用 Shell 通道", e);
			}
		}

		// 2. 通用 Shizuku / Root / Shell 通道
		new Thread(() -> {
			boolean executed = false;
			// 复合命令：先展开设置面板激活 Tile 交互通道，再触发 click-tile，支持带弹窗的第三方 App
			String cmd = "cmd statusbar expand-settings && sleep 0.1 && cmd statusbar click-tile " + target;

			// 优先使用 mini_shizuku 服务以 Shell 身份执行
			if (Shizuku.isRunning()) {
				executed = Shizuku.exec(cmd);
				KeydroidxLog.i(TAG, "Shizuku 执行 click-tile 结果: " + executed);
			}

			// 若 Shizuku 未运行，尝试 root su 执行；
			// 门禁：仅 root 模式且服务端不是 root 身份时才起 su（见 KeydroidxQuickToggleManager#isRootFallbackAllowed）
			if (!executed && KeydroidxQuickToggleManager.isRootFallbackAllowed(ctx)) {
				KeydroidxRootShell.Result r = KeydroidxRootShell.exec(ctx, cmd, 8000L);
				if (r.isSuccess()) {
					executed = true;
					KeydroidxLog.i(TAG, "Root 执行 click-tile 成功");
				} else {
					KeydroidxLog.w(TAG, "root click-tile failed: code=" + r.code + " out=" + r.out.trim());
				}
			}

			final boolean success = executed;
			if (getActivity() != null) {
				getActivity().runOnUiThread(() -> {
					if (success) {
						Toast.makeText(ctx, "已触发: " + label, Toast.LENGTH_SHORT).show();
					} else {
						// 提示需要激活 mini_shizuku
						Toast.makeText(ctx, "快捷开关需在高级设置中激活 mini_shizuku 服务", Toast.LENGTH_LONG).show();
					}
				});
			}
		}).start();
	}

	// ---- 快捷栏 ----

	private LinearLayout createShortcutCell(ShortcutApp app, int index) {
		Context ctx = getContext();
		if (ctx == null) return null;
		float fontScale = KeydroidxSettingsStorage.getFontScale(ctx);
		// 图标缩放比字体小一号：进行适当弱化，避免视觉过大（如 1.3x 字体对应约 1.15x 图标）
		float iconScale = 1.0f + (fontScale - 1.0f) * 0.6f;
		if (iconScale < 0.8f) iconScale = 0.8f;

		int iconBase = Math.round(22 * iconScale);
		int cellW = Math.round(36 * iconScale);
		// 高度按「图标 + 四周 padding + 2dp 呼吸」实测收紧（原 34×iconScale 在大
		// iconScale 下比内容多出约 5dp 垂直富余，gravity 居中摊到上下，托盘上下
		// 各出现明显空条），托盘背景高度随之收紧。
		int padding = Math.max(1, Math.round(4 * iconScale));
		int cellH = iconBase + padding * 2 + Math.round(2 * iconScale);

		LinearLayout cell = new LinearLayout(ctx);
		cell.setLayoutParams(new LinearLayout.LayoutParams(KeydroidxDimens.dp(getResources(), cellW), KeydroidxDimens.dp(getResources(), cellH)));
		cell.setOrientation(LinearLayout.VERTICAL);
		cell.setGravity(Gravity.CENTER);
		cell.setPadding(
				KeydroidxDimens.dp(getResources(), padding),
				KeydroidxDimens.dp(getResources(), padding),
				KeydroidxDimens.dp(getResources(), padding),
				KeydroidxDimens.dp(getResources(), padding));
		cell.setClickable(true);
		cell.setTag(app);

		FrameLayout iconContainer = new FrameLayout(ctx);
		iconContainer.setLayoutParams(new LinearLayout.LayoutParams(
				KeydroidxDimens.dp(getResources(), iconBase), KeydroidxDimens.dp(getResources(), iconBase)));

		ImageView iv = new ImageView(ctx);
		iv.setLayoutParams(new FrameLayout.LayoutParams(
				FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
		Drawable icon = loadShortcutIconMemory(app);
		if (icon != null) {
			iv.setImageDrawable(icon);
		} else {
			try {
				iv.setImageDrawable(ContextCompat.getDrawable(ctx, R.mipmap.ic_launcher));
			} catch (Exception ignored) {
				KeydroidxLog.w(TAG, "load fallback launcher icon failed: " + ignored.getMessage());
			}
		}
		iconContainer.addView(iv);

		// 冻结角标不在这里同步查询：isAppFrozen() 是一次 PackageManager Binder 调用，
		// 快捷栏 8 项就是 8 次主线程 IPC（应用不存在时还要构造异常）。
		// 改为随图标一起在后台线程解析（见 refreshShortcutCellsAsync / applyFreezeBadge）。

		cell.addView(iconContainer);

		cell.setOnClickListener(v -> launchShortcutApp(app));
		return cell;
	}

	private Drawable loadShortcutIconMemory(ShortcutApp app) {
		try {
			if (app.type == ShortcutApp.TYPE_ANDROID) {
				Intent intent = app.getLaunchIntent();
				if (intent != null && intent.getComponent() != null) {
					Context ctx = getContext();
					if (ctx != null) {
						// 图标包命中（单应用覆盖 → 全局图标包）时直接返回，未命中返回 null 走后台加载
						Drawable d = KeydroidxIconResolver.resolvePackIcon(ctx,
								intent.getComponent().getPackageName(), intent.getComponent(), app.label);
						if (d != null) return d;
					}
				}
			}
		} catch (Exception e) {
			KeydroidxLog.w(TAG, "加载快捷栏图标(内存)失败: " + app.label);
		}
		return null;
	}

	private Drawable loadShortcutIconNow(ShortcutApp app) {
		try {
			if (app.type == ShortcutApp.TYPE_J2ME && app.iconPath != null) {
				Drawable d = Drawable.createFromPath(app.iconPath);
				if (d != null) return d;
			}
			if (app.type == ShortcutApp.TYPE_ANDROID) {
				Intent intent = app.getLaunchIntent();
				if (intent != null && intent.getComponent() != null) {
					String pkg = intent.getComponent().getPackageName();
					try {
						Context ctx = getContext();
						if (ctx != null) {
							// 图标包优先（单应用覆盖 → 全局图标包）
							Drawable packIcon = KeydroidxIconResolver.resolvePackIcon(
									ctx, pkg, intent.getComponent(), app.label);
							if (packIcon != null) return packIcon;
						}
					} catch (Exception ignored) {
						KeydroidxLog.w(TAG, "load pack icon failed: " + ignored.getMessage());
					}
					try {
						if (getActivity() != null) {
							// 未命中图标包 → 应用原图标；冻结（停用）应用取 Activity 图标会抛
							// NameNotFoundException，统一降级到应用级图标
							return KeydroidxAppIconCache.loadIconWithFallback(
									getActivity().getPackageManager(), pkg,
									intent.getComponent(), null);
						}
					} catch (Exception ignored) {
						KeydroidxLog.w(TAG, "load activity icon failed: " + ignored.getMessage());
					}
				}
			}
		} catch (Exception e) {
			KeydroidxLog.w(TAG, "加载快捷栏图标失败: " + app.label);
		}
		return null;
	}

	/**
	 * 后台解析快捷栏单元格的「图标 + 冻结角标」，完成后回主线程更新。
	 * <p>
	 * 走共享线程池（ICON_EXECUTOR）：原先每个快捷项各起一个线程，8 项就是 8 个线程
	 * 并发做 PackageManager IPC + 位图分配，冷启动时容易抢占 CPU 并引发 GC 抖动，
	 * 反而拖慢主线程的首帧渲染。
	 *
	 * @param withIcons 是否同时重新加载图标；false 表示只刷新冻结角标
	 *                  （冻结状态广播后调用，不必重解码图标）
	 */
	/**
	 * 图标包 / 单应用图标覆盖变化后的外部刷新入口（图标包设置页、更换图标流程调用）。
	 * 冻结角标一并重算，不做图标以外的重建。
	 */
	public void onIconPackChanged() {
		View v = getView();
		if (v == null) return;
		refreshShortcutCellsAsync(v.findViewById(R.id.shortcutContainer), true);
	}

	private void refreshShortcutCellsAsync(final LinearLayout container, final boolean withIcons) {
		if (container == null || shortcutApps.isEmpty()) return;
		final Handler mainHandler = new Handler(Looper.getMainLooper());
		final Resources res = container.getResources();
		final int targetPx = computeShortcutIconTargetPx();
		final Context appCtx = requireContext().getApplicationContext();
		for (int i = 0; i < shortcutApps.size(); i++) {
			final ShortcutApp app = shortcutApps.get(i);
			final int index = i;
			ICON_EXECUTOR.execute(new Runnable() {
				@Override
				public void run() {
					// 预缩放到实际显示尺寸，避免大图每帧缩小绘制（低端机快速滚动叠影的诱因）
					final Drawable icon = withIcons
							? scaleShortcutIcon(loadShortcutIconNow(app), targetPx, res)
							: null;
					final boolean frozen = isShortcutAppFrozen(app, appCtx);
					mainHandler.post(new Runnable() {
						@Override
						public void run() {
							if (!isAdded() || getView() == null) return;
							if (index >= container.getChildCount()) return;
							View child = container.getChildAt(index);
							if (!(child instanceof LinearLayout)) return;
							View firstChild = ((LinearLayout) child).getChildAt(0);
							if (!(firstChild instanceof FrameLayout)) return;
							FrameLayout iconBox = (FrameLayout) firstChild;
							if (withIcons && icon != null) {
								View ivChild = iconBox.getChildAt(0);
								if (ivChild instanceof ImageView) {
									((ImageView) ivChild).setImageDrawable(icon);
								}
							}
							applyFreezeBadge(iconBox, frozen, res);
						}
					});
				}
			});
		}
	}

	/** 快捷应用当前是否处于冻结状态（PackageManager IPC，仅在后台线程调用）。 */
	private static boolean isShortcutAppFrozen(ShortcutApp app, Context ctx) {
		if (app.type != ShortcutApp.TYPE_ANDROID) return false;
		Intent intent = app.getLaunchIntent();
		if (intent == null) return false;
		String pkg = intent.getComponent() != null
				? intent.getComponent().getPackageName()
				: intent.getPackage();
		if (TextUtils.isEmpty(pkg)) return false;
		return KeydroidxFreezeManager.getInstance(ctx).isAppFrozen(pkg);
	}

	/** 显示/移除快捷图标右下角的冻结角标（幂等）。 */
	private void applyFreezeBadge(FrameLayout iconBox, boolean frozen, Resources res) {
		View existing = iconBox.findViewWithTag(TAG_FREEZE_BADGE);
		if (!frozen) {
			if (existing != null) iconBox.removeView(existing);
			return;
		}
		if (existing != null) return;
		Context ctx = getContext();
		if (ctx == null) return;
		ImageView badgeIv = new ImageView(ctx);
		float fontScale = KeydroidxSettingsStorage.getFontScale(ctx);
		float iconScale = 1.0f + (fontScale - 1.0f) * 0.6f;
		if (iconScale < 0.8f) iconScale = 0.8f;
		int badgeSize = Math.max(KeydroidxDimens.dp(res, 8), Math.round(KeydroidxDimens.dp(res, 10) * iconScale));
		FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(badgeSize, badgeSize);
		badgeLp.gravity = Gravity.BOTTOM | Gravity.END;
		badgeIv.setLayoutParams(badgeLp);
		badgeIv.setImageResource(R.drawable.ic_keydroidx_ice_badge);
		badgeIv.setTag(TAG_FREEZE_BADGE);
		iconBox.addView(badgeIv);
	}

	/** 快捷图标目标显示尺寸（与 createShortcutCell 的 iconBase 保持一致），单位 px。 */
	private int computeShortcutIconTargetPx() {
		Context ctx = getContext();
		if (ctx == null) return 0;
		float fontScale = KeydroidxSettingsStorage.getFontScale(ctx);
		float iconScale = 1.0f + (fontScale - 1.0f) * 0.6f;
		if (iconScale < 0.8f) iconScale = 0.8f;
		int iconBase = Math.round(22 * iconScale);
		return KeydroidxDimens.dp(getResources(), iconBase);
	}

	/** 把任意 Drawable 预缩放为 targetPx 见方的小位图（等比适配，居中），失败时原样返回。 */
	private Drawable scaleShortcutIcon(Drawable d, int targetPx, Resources res) {
		if (d == null || res == null || targetPx <= 0) return d;
		try {
			int w = d.getIntrinsicWidth();
			int h = d.getIntrinsicHeight();
			if (w <= 0 || h <= 0) return d;
			float scale = Math.min((float) targetPx / w, (float) targetPx / h);
			int nw = Math.max(1, Math.round(w * scale));
			int nh = Math.max(1, Math.round(h * scale));
			Bitmap bmp = Bitmap.createBitmap(targetPx, targetPx, Bitmap.Config.ARGB_8888);
			Canvas canvas = new Canvas(bmp);
			d.setBounds((targetPx - nw) / 2, (targetPx - nh) / 2,
					(targetPx - nw) / 2 + nw, (targetPx - nh) / 2 + nh);
			d.draw(canvas);
			canvas.setBitmap(null);
			return new BitmapDrawable(res, bmp);
		} catch (Exception e) {
			KeydroidxLog.w(TAG, "快捷图标预缩放失败: " + e.getMessage());
			return d;
		}
	}

	private void launchShortcutApp(ShortcutApp app) {
		Context ctx = getContext();
		if (ctx == null) return;
		KeydroidxLog.i(TAG, "启动快捷栏应用: " + app.label);
		try {
			if (app.type == ShortcutApp.TYPE_ANDROID) {
				String pkg = null;
				Intent intent = app.getLaunchIntent();
				if (intent != null) {
					if (intent.getComponent() != null) pkg = intent.getComponent().getPackageName();
					else if (!TextUtils.isEmpty(intent.getPackage())) pkg = intent.getPackage();
				}

				if (pkg != null && KeydroidxFreezeManager.getInstance(ctx).isAppFrozen(pkg)) {
					KeydroidxFreezeManager.getInstance(ctx).unfreezeAndLaunch(app.getLaunchIntent(), pkg, app.label);
					return;
				}

				if (intent != null) {
					intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
					try {
						startActivity(intent);
					} catch (Exception e) {
						// 兜底：缓存的组件可能因应用更新/停用而失效，
						// 重新解析当前「启用」入口再试，成功则修正存储的 intentUri
						if (pkg != null) {
							Intent retry = null;
							try {
								retry = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
							} catch (Exception pmEx) {
								KeydroidxLog.w(TAG, "快捷栏应用查询启动入口失败(" + app.label + "): " + pmEx.getMessage());
							}
							if (retry != null) {
								retry.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
								try {
									startActivity(retry);
									app.intentUri = retry.toUri(Intent.URI_INTENT_SCHEME);
									settingsStorage.setShortcutApps(new ArrayList<>(shortcutApps));
									KeydroidxLog.i(TAG, "快捷栏应用兜底启动成功并修正缓存: "
											+ app.label + " -> " + retry.getComponent());
									return;
								} catch (Exception retryEx) {
									KeydroidxLog.w(TAG, "快捷栏应用兜底启动异常(" + app.label + "): " + retryEx.getMessage());
								}
							}
						}
						// 兜底失败或未找到可用入口：属于外部应用被卸载/停用等环境问题，非启动器自身缺陷
						if (e instanceof android.content.ActivityNotFoundException) {
							KeydroidxLog.w(TAG, "启动快捷栏应用未找到或已被卸载: " + app.label
									+ (pkg != null ? " (" + pkg + ")" : ""), e);
							Toast.makeText(ctx, "未找到应用「" + app.label + "」，可能已被卸载", Toast.LENGTH_SHORT).show();
							return;
						}
						throw e;
					}
					return;
				}
			}
			if (app.type == ShortcutApp.TYPE_J2ME) {
				KeydroidxJarLauncher.launch(requireActivity(), app.label, app.appKey);
			}
		} catch (android.content.ActivityNotFoundException e) {
			KeydroidxLog.w(TAG, "启动快捷栏应用未找到或已被卸载: " + app.label, e);
			Toast.makeText(ctx, "未找到应用「" + app.label + "」，可能已被卸载", Toast.LENGTH_SHORT).show();
		} catch (Exception e) {
			// 环境性/第三方问题：快捷栏应用组件不存在或权限被拒，记 w 不触发上报
			KeydroidxLog.w(TAG, "启动快捷栏应用失败: " + app.label, e);
			Toast.makeText(ctx, "启动失败: " + app.label, Toast.LENGTH_SHORT).show();
		}
	}

	// ---- 焦点收集 ----

	private void collectWidgetTargets(View view) {
		LinearLayout notifArea = view.findViewById(R.id.notificationArea);
		if (notifArea == null) return;
		for (int i = 0; i < notifArea.getChildCount(); i++) {
			View child = notifArea.getChildAt(i);
			if (child.isFocusable()) {
				focusTargets.add(child);
			}
		}
	}

	// ---- KeydroidxFocusHost ----

	@Override
	public boolean onDirection(int direction) {
		if (focusTargets.isEmpty()) return false;
		if (focusIndex < 0) {
			setFocusIndex(0);
			return true;
		}
		switch (direction) {
			case KeydroidxKeyBinding.ACTION_UP: return moveUp();
			case KeydroidxKeyBinding.ACTION_DOWN: return moveDown();
			case KeydroidxKeyBinding.ACTION_LEFT: return moveLeft();
			case KeydroidxKeyBinding.ACTION_RIGHT: return moveRight();
			default: return false;
		}
	}

	@Override
	public boolean onSelect() {
		if (focusIndex < 0 || focusIndex >= focusTargets.size()) return false;
		View v = focusTargets.get(focusIndex);
		if (v != null) v.performClick();
		return true;
	}

	@Override
	public boolean onSoftLeft() {
		((KeydroidxDesktopActivity) requireActivity()).openMenu();
		return true;
	}

	@Override
	public boolean onSoftRight() {
		((KeydroidxDesktopActivity) requireActivity()).openDesktopSettings();
		return true;
	}

	@Override
	public boolean onBack() {
		return false;
	}

	// ---- KeydroidxPage ----

	@Override
	public String getPageTitle() { return null; }

	@Override
	public String getSoftLeftText() { return "功能表"; }

	@Override
	public String getSoftRightText() { return "桌面设置"; }

	// ---- 导航 ----
	// 分区顺序（自上而下）：顶部快捷栏 → 通知条 → 组件区 → 便捷开关栏。
	// 索引一律从上往下累加，notifBarCount（0/1）是通知条是否占用一个焦点位的单一数据源。

	private int headCount() { return shortcutCount + notifBarCount; }
	private int shortcutLast() { return shortcutCount; }
	private int notifFirst() { return shortcutCount; }
	private int notifLast() { return headCount(); }
	private int widgetFirst() { return notifLast(); }
	private int widgetLast() { return widgetFirst() + widgetCount; }
	private int toggleCount() { return toggleCells.size(); }
	private int toggleFirst() { return widgetLast(); }
	private int toggleLast() { return toggleFirst() + toggleCount(); }

	private boolean isInShortcuts() { return focusIndex >= SHORTCUT_FIRST && focusIndex < shortcutLast(); }
	private boolean isInNotifBar() { return notifBarCount > 0 && focusIndex >= notifFirst() && focusIndex < notifLast(); }
	private boolean isInWidgets() { return focusIndex >= widgetFirst() && focusIndex < widgetLast(); }
	private boolean isInToggles() { return focusIndex >= toggleFirst() && focusIndex < toggleLast(); }

	private boolean moveUp() {
		int newIdx = focusIndex;
		if (isInShortcuts()) {
			// 在顶部快捷栏按 UP：循环跳到底部区域（开关栏或组件区最末项）
			if (toggleCount() > 0) newIdx = toggleFirst();
			else if (widgetCount > 0) newIdx = widgetLast() - 1;
		} else if (isInNotifBar()) {
			// 在通知条按 UP：回到快捷栏末项；无快捷项则循环到底部
			if (shortcutCount > 0) newIdx = shortcutLast() - 1;
			else if (toggleCount() > 0) newIdx = toggleLast() - 1;
			else if (widgetCount > 0) newIdx = widgetLast() - 1;
		} else if (isInWidgets()) {
			// 在组件区按 UP：上一行组件，若已是第一行则跳入通知条或顶部快捷栏
			if (focusIndex > widgetFirst()) {
				newIdx = focusIndex - 1;
			} else {
				if (notifBarCount > 0) newIdx = notifFirst();
				else if (shortcutCount > 0) newIdx = SHORTCUT_FIRST;
				else if (toggleCount() > 0) newIdx = toggleFirst();
			}
		} else if (isInToggles()) {
			// 在开关栏按 UP：直接向上离开开关栏，跳入组件区末项、通知条或顶部快捷栏
			if (widgetCount > 0) {
				newIdx = widgetLast() - 1;
			} else if (notifBarCount > 0) {
				newIdx = notifFirst();
			} else if (shortcutCount > 0) {
				newIdx = SHORTCUT_FIRST;
			}
		}
		return applyFocus(newIdx);
	}

	private boolean moveDown() {
		int newIdx = focusIndex;
		if (isInShortcuts()) {
			// 在顶部快捷栏按 DOWN：先落通知条，再组件区，再开关栏
			if (notifBarCount > 0) {
				newIdx = notifFirst();
			} else if (widgetCount > 0) {
				newIdx = widgetFirst();
			} else if (toggleCount() > 0) {
				newIdx = toggleFirst();
			}
		} else if (isInNotifBar()) {
			// 在通知条按 DOWN：进入组件区第一项或开关栏；都无则循环回快捷栏
			if (widgetCount > 0) {
				newIdx = widgetFirst();
			} else if (toggleCount() > 0) {
				newIdx = toggleFirst();
			} else if (shortcutCount > 0) {
				newIdx = SHORTCUT_FIRST;
			}
		} else if (isInWidgets()) {
			// 在组件区按 DOWN：下一行组件，若已是最后一行则跳入开关栏（或循环回顶部）
			if (focusIndex < widgetLast() - 1) {
				newIdx = focusIndex + 1;
			} else if (toggleCount() > 0) {
				newIdx = toggleFirst();
			} else if (shortcutCount > 0) {
				newIdx = SHORTCUT_FIRST;
			}
		} else if (isInToggles()) {
			// 在开关栏按 DOWN：直接向下离开开关栏，循环回到顶部快捷栏或组件区第一项
			if (shortcutCount > 0) {
				newIdx = SHORTCUT_FIRST;
			} else if (widgetCount > 0) {
				newIdx = widgetFirst();
			}
		}
		return applyFocus(newIdx);
	}

	private boolean moveLeft() {
		int newIdx = focusIndex;
		if (isInShortcuts()) {
			// 快捷栏横向循环向左
			if (focusIndex > SHORTCUT_FIRST) {
				newIdx = focusIndex - 1;
			} else if (shortcutCount > 1) {
				newIdx = shortcutLast() - 1;
			}
		} else if (isInNotifBar()) {
			// 通知条为单行，横向保持聚焦
			return false;
		} else if (isInWidgets()) {
			// 组件区为纵向单列，按 LEFT 保持聚焦，不横向乱跳
			return false;
		} else if (isInToggles()) {
			// 开关栏横向循环向左
			if (focusIndex > toggleFirst()) {
				newIdx = focusIndex - 1;
			} else if (toggleCount() > 1) {
				newIdx = toggleLast() - 1;
			}
		}
		return applyFocus(newIdx);
	}

	private boolean moveRight() {
		int newIdx = focusIndex;
		if (isInShortcuts()) {
			// 快捷栏横向循环向右
			if (focusIndex < shortcutLast() - 1) {
				newIdx = focusIndex + 1;
			} else if (shortcutCount > 1) {
				newIdx = SHORTCUT_FIRST;
			}
		} else if (isInNotifBar()) {
			// 通知条为单行，按 RIGHT 保持聚焦，不横向乱跳
			return false;
		} else if (isInWidgets()) {
			// 组件区为纵向单列，按 RIGHT 保持聚焦，不横向乱跳
			return false;
		} else if (isInToggles()) {
			// 开关栏横向循环向右
			if (focusIndex < toggleLast() - 1) {
				newIdx = focusIndex + 1;
			} else if (toggleCount() > 1) {
				newIdx = toggleFirst();
			}
		}
		return applyFocus(newIdx);
	}

	private boolean applyFocus(int newIdx) {
		if (newIdx < 0 || newIdx >= focusTargets.size()) return false;
		if (newIdx != focusIndex) {
			scrollToVisible(newIdx);
			setFocusIndex(newIdx);
			return true;
		}
		return false;
	}

	private void scrollToVisible(int index) {
		if (index < 0 || index >= focusTargets.size()) return;
		View target = focusTargets.get(index);
		if (target == null) return;

		if (isInShortcuts()) {
			ViewParent parent = target.getParent();
			while (parent instanceof View) {
				View pv = (View) parent;
				if (pv.getId() == R.id.shortcutBar) {
					int scrollX = target.getLeft() - pv.getPaddingLeft();
					pv.scrollTo(Math.max(0, scrollX - KeydroidxDimens.dp(getResources(), 12)), 0);
					return;
				}
				parent = pv.getParent();
			}
		} else if (isInToggles()) {
			if (quickToggleScroll != null) {
				int scrollX = target.getLeft() - quickToggleScroll.getPaddingLeft();
				quickToggleScroll.smoothScrollTo(Math.max(0, scrollX - KeydroidxDimens.dp(getResources(), 16)), 0);
			}
		}
	}

	private void setFocusIndex(int index) {
		if (index < 0 || index >= focusTargets.size()) return;
		if (focusIndex >= 0 && focusIndex < focusTargets.size()) {
			View old = focusTargets.get(focusIndex);
			if (old != null) old.setBackgroundResource(0);
		}
		focusIndex = index;
		View v = focusTargets.get(index);
		if (v != null) {
			Context ctx = getContext();
			if (ctx != null) {
				v.setBackground(createDesktopSelectionDrawable(4));
			}
			selectedView = v;
		}
		if (isInShortcuts() && v != null) {
			showShortcutBubble(index, v);
		} else {
			hideShortcutBubble();
		}
	}

	/**
	 * 桌面焦点高亮（参照诺基亚 S40 选中样式）：选中项底色变实（主题 focusColor 提高到
	 * 80% 不透明度），并叠加一圈主题强调色描边（经典蓝主题下即浅亮蓝框）。
	 * 颜色全部取自当前主题，切换翡翠绿/琥珀金等主题时自动联动。
	 * 仅桌面使用；common 的 {@code KeydroidxTheme.createSelectionDrawable} 保持原样，
	 * 不影响设置页 / Music 等生态内其它列表的高亮。
	 */
	private Drawable createDesktopSelectionDrawable(float radiusDp) {
		Context ctx = getContext();
		if (ctx == null) return null;
		float density = ctx.getResources().getDisplayMetrics().density;
		KeydroidxTheme.ThemeDef theme = KeydroidxTheme.getCurrentTheme(ctx);
		GradientDrawable gd = new GradientDrawable();
		gd.setShape(GradientDrawable.RECTANGLE);
		gd.setColor(raiseAlphaTo(theme.focusColor, 0xCC));
		gd.setCornerRadius(radiusDp * density);
		gd.setStroke(Math.max(1, Math.round(density)), theme.accentColor);
		return gd;
	}

	/** 把颜色 alpha 通道替换为指定值（保留 RGB），用于把半透明焦点色提实。 */
	private static int raiseAlphaTo(int color, int alpha) {
		return (color & 0x00FFFFFF) | (alpha << 24);
	}

	private void showShortcutBubble(int index, View cell) {
		if (shortcutNameBubble == null || shortcutBar == null) return;
		if (index < 0 || index >= shortcutApps.size()) return;
		ShortcutApp app = shortcutApps.get(index);
		shortcutNameBubble.setText(app.label);

		int contentW = (int) (240 * getResources().getDisplayMetrics().density);
		View parent = (View) shortcutNameBubble.getParent();
		if (parent != null && parent.getWidth() > 0) contentW = parent.getWidth();
		shortcutNameBubble.measure(
				View.MeasureSpec.makeMeasureSpec(Math.max(0, contentW - 4), View.MeasureSpec.AT_MOST),
				View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
		int bw = shortcutNameBubble.getMeasuredWidth();

		int cx = shortcutBar.getLeft() + (cell.getLeft() - shortcutBar.getScrollX()) + cell.getWidth() / 2;
		int left = cx - bw / 2;
		int maxLeft = contentW - bw - 2;
		if (left < 2) left = 2;
		if (left > maxLeft) left = Math.max(2, maxLeft);
		shortcutNameBubble.setX(left);
		// 名称气泡改为在图标上方弹出：底边贴快捷栏顶边（上方是大时钟区，短暂覆盖其底部，2s 后自动隐藏）
		shortcutNameBubble.setY(shortcutBar.getTop() - shortcutNameBubble.getMeasuredHeight()
				- KeydroidxDimens.dp(getResources(), 1));
		shortcutNameBubble.setVisibility(View.VISIBLE);

		bubbleHandler.removeCallbacks(bubbleHideRunnable);
		bubbleHandler.postDelayed(bubbleHideRunnable, BUBBLE_DURATION);
	}

	private final Runnable bubbleHideRunnable = () -> hideShortcutBubble();

	private void hideShortcutBubble() {
		if (bubbleHandler != null) bubbleHandler.removeCallbacks(bubbleHideRunnable);
		if (shortcutNameBubble != null) shortcutNameBubble.setVisibility(View.GONE);
	}

	@Override
	public void onDestroyView() {
		super.onDestroyView();
		unregisterToggleReceiver();
		unregisterPackageRemovedReceiver();
		if (bubbleHandler != null) bubbleHandler.removeCallbacks(bubbleHideRunnable);
		bubbleHandler = null;
		shortcutNameBubble = null;
		shortcutBar = null;
		quickToggleScroll = null;
		quickToggleBar = null;
		quickToggleDivider = null;
		toggleCells.clear();
		activeToggles.clear();
	}
}
