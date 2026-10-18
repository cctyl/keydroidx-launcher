package ru.playsoftware.j2meloader.nokia;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Point;
import android.os.Build;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Toast;

import java.io.File;
import java.lang.ref.WeakReference;

import io.github.cctyl.nokia.common.log.KeydroidxLog;
import ru.playsoftware.j2meloader.R;
import ru.playsoftware.j2meloader.config.Config;
import ru.playsoftware.j2meloader.config.ProfileModel;
import ru.playsoftware.j2meloader.config.ProfilesManager;
import ru.playsoftware.mini_shizuku.Shizuku;

/**
 * 触屏模式双窗口解耦中枢控制器。
 * <p>
 * 将主业务屏幕（桌面 / JAR 游戏 / 弹窗）与虚拟物理键盘物理隔离为两个独立 Window：
 * 1. 主业务窗口：受控收缩在上半屏，完全不感知虚拟按键的存在，弹窗与布局自然归位；
 * 2. 虚拟按键窗口：使用独立 Panel Window 贴在屏幕下半部（Gravity.BOTTOM），
 *    设置 FLAG_NOT_FOCUSABLE 永不争夺输入焦点，触摸点击直接向前台 Activity 投递真实物理按键；
 * 3. 联动关闭 J2ME-Loader 原生虚拟键盘，彻底避免重叠。
 */
public final class KeydroidxTouchWindowController {

	private static final String TAG = "TouchWindow";
	private static int sDynamicKeypadHeightPx = 0;

	private static View sCurrentKeypadView = null;
	private static Activity sBoundActivity = null;
	private static WeakReference<Dialog> sActiveDialog = null;

	private KeydroidxTouchWindowController() {}

	public static Dialog getActiveDialog() {
		if (sActiveDialog != null) {
			Dialog d = sActiveDialog.get();
			if (d != null && d.isShowing()) {
				return d;
			}
		}
		return null;
	}

	/** 计算虚拟按键的标准物理像素高度（精确基于实际布局测量值） */
	public static int getKeypadHeightPx(Context context) {
		if (sDynamicKeypadHeightPx > 0) {
			return sDynamicKeypadHeightPx;
		}
		try {
			LayoutInflater inflater = LayoutInflater.from(context);
			View tempView = inflater.inflate(R.layout.keydroidx_virtual_keypad, null);
			int widthPx = context.getResources().getDisplayMetrics().widthPixels;
			tempView.measure(
					View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
					View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
			);
			int h = tempView.getMeasuredHeight();
			if (h > 0) {
				sDynamicKeypadHeightPx = h;
				return sDynamicKeypadHeightPx;
			}
		} catch (Exception ignored) {}
		DisplayMetrics dm = context.getResources().getDisplayMetrics();
		return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 250, dm));
	}

	/** 获取整块物理屏幕的实际像素总高度（包含状态栏与导航栏区域） */
	public static int getScreenTotalHeight(Context context) {
		WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
		if (wm != null) {
			Point point = new Point();
			wm.getDefaultDisplay().getRealSize(point);
			return point.y;
		}
		return context.getResources().getDisplayMetrics().heightPixels;
	}

	/**
	 * 主窗口（被虚拟键盘压缩后）所需的最小可用高度 dp：
	 * 顶栏 22dp + 底栏 24dp + 约 194dp 内容区，取自 240x320 设计基准的可操作下限。
	 * <p>
	 * 低于此值时虚拟键盘会把主界面压到无法操作（240x320 屏实测剩余仅 58dp，
	 * 用户既看不到也点不到任何设置项，只能卸载重装）。此时一律降级为
	 * 「不收缩窗口 + 不挂载键盘」，保证界面永远可用、设置永远可改。
	 */
	private static final int MIN_MAIN_WINDOW_DP = 240;

	/** 降级提示节流时间戳：避免每次 onResume 重复弹 Toast。 */
	private static long sLastDegradeToastMs = 0L;

	/** 取 {屏高 dp, 键盘高 dp}，统一换算口径（density 与布局实测同源）。 */
	private static int[] getScreenAndKeypadDp(Context context) {
		float density = context.getResources().getDisplayMetrics().density;
		if (density <= 0f) {
			density = 1f;
		}
		return new int[]{
				Math.round(getScreenTotalHeight(context) / density),
				Math.round(getKeypadHeightPx(context) / density)
		};
	}

	/** 当前屏幕上「屏高 − 键盘高」的剩余可用高度（dp）：即主窗口能被压缩到的高度。 */
	public static int getAvailableMainWindowDp(Context context) {
		if (context == null) return 0;
		int[] dp = getScreenAndKeypadDp(context);
		return dp[0] - dp[1];
	}

	/** 触屏模式在当前屏幕上是否可用：剩余高度足够承载主界面即可挂载键盘。 */
	public static boolean isTouchModeUsable(Context context) {
		return getAvailableMainWindowDp(context) >= MIN_MAIN_WINDOW_DP;
	}

	/** 触屏模式不可用的原因文案（设置页小字与降级 Toast 复用同一口径）。 */
	public static String getTouchModeBlockReason(Context context) {
		int[] dp = getScreenAndKeypadDp(context);
		int available = dp[0] - dp[1];
		return "屏幕过小：屏高 " + dp[0] + "dp，键盘需 " + dp[1] + "dp，剩余 " + available
				+ "dp（至少需 " + MIN_MAIN_WINDOW_DP + "dp）";
	}

	/** 降级时提示一次（节流 5 秒），说明键盘未启用的原因，避免用户以为程序坏了。 */
	private static void showDegradedToast(Context context) {
		long now = SystemClock.uptimeMillis();
		if (now - sLastDegradeToastMs < 5000L) return;
		sLastDegradeToastMs = now;
		try {
			Toast.makeText(context.getApplicationContext(),
					"屏幕过小，虚拟键盘已停用（可用高度不足 " + MIN_MAIN_WINDOW_DP + "dp），可在设置中关闭触屏模式",
					Toast.LENGTH_LONG).show();
		} catch (Exception e) {
			KeydroidxLog.w(TAG, "降级提示 Toast 失败: " + e.getMessage(), e);
		}
	}

	/**
	 * 在触屏模式下沉浸式隐藏系统底部的三大按键（菜单/Home/返回），
	 * 避免虚拟键盘被系统底部导航栏覆盖阻挡；
	 * 非触屏模式下恢复系统默认导航栏。
	 */
	public static void applyImmersiveNavigationBars(Activity activity) {
		if (activity == null || activity.isFinishing()) return;
		boolean touchMode = KeydroidxSettingsStorage.isTouchMode(activity);
		applyImmersiveNavigationBars(activity.getWindow(), touchMode);
	}

	/** 对指定 Window（Activity 窗口或 Dialog 窗口）应用全屏与沉浸式导航栏控制 */
	public static void applyImmersiveNavigationBars(Window window, boolean touchMode) {
		if (window == null) return;
		// 无论何种模式，整个桌面与模拟器均全屏运行，绝不展示 Android 系统原生状态栏
		window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);

		if (touchMode) {
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
				window.setDecorFitsSystemWindows(false);
				android.view.WindowInsetsController controller = window.getInsetsController();
				if (controller != null) {
					controller.hide(android.view.WindowInsets.Type.statusBars() | android.view.WindowInsets.Type.navigationBars());
					controller.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
				}
			}
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
				View decor = window.getDecorView();
				if (decor != null) {
					int flags = View.SYSTEM_UI_FLAG_FULLSCREEN
							| View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
							| View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
							| View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
							| View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
							| View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
					decor.setSystemUiVisibility(flags);
				}
			}
		} else {
			// 非触屏模式：依然隐藏状态栏，仅恢复系统导航栏
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
				android.view.WindowInsetsController controller = window.getInsetsController();
				if (controller != null) {
					controller.hide(android.view.WindowInsets.Type.statusBars());
					controller.show(android.view.WindowInsets.Type.navigationBars());
				}
			}
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
				View decor = window.getDecorView();
				if (decor != null) {
					int flags = View.SYSTEM_UI_FLAG_FULLSCREEN
							| View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
							| View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
					decor.setSystemUiVisibility(flags);
				}
			}
		}
	}

	/**
	 * 调整 Activity 主窗口的尺寸边界：
	 * 触屏模式下将窗口压缩在上半屏，为底部独立键盘空出真实物理空间；
	 * 非触屏模式下恢复全屏。
	 */
	public static void applyActivityWindowBounds(Activity activity) {
		if (activity == null || activity.isFinishing()) return;
		Window window = activity.getWindow();
		if (window == null) return;

		// 联动沉浸式控制系统底部三大导航键
		applyImmersiveNavigationBars(activity);

		WindowManager.LayoutParams p = window.getAttributes();
		boolean touchMode = KeydroidxSettingsStorage.isTouchMode(activity);
		if (touchMode) {
			if (!isTouchModeUsable(activity)) {
				// 降级：屏幕太小（如 240x320），键盘会把界面压到无法操作。
				// 只停止收缩与挂载，不改动用户的触屏模式设置，保证设置页仍可关闭它。
				p.gravity = Gravity.FILL;
				p.width = WindowManager.LayoutParams.MATCH_PARENT;
				p.height = WindowManager.LayoutParams.MATCH_PARENT;
				KeydroidxLog.w(TAG, "触屏模式降级：可用高度不足 -> " + getTouchModeBlockReason(activity)
						+ "；主窗口保持全屏，不挂载虚拟键盘");
				showDegradedToast(activity);
			} else {
				int keypadHeightPx = getKeypadHeightPx(activity);
				int screenHeight = getScreenTotalHeight(activity);
				p.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
				p.width = WindowManager.LayoutParams.MATCH_PARENT;
				p.height = Math.max(0, screenHeight - keypadHeightPx);
				KeydroidxLog.d(TAG, "applyActivityWindowBounds: 触屏模式，主窗口高度设为 " + p.height + " (全屏总高 " + screenHeight + ")");
				// 首帧布局后按窗口真实 top 偏移复核一次：部分 ROM 会把应用窗口整体下推
				// 一个刘海/状态栏高度，导致窗口底边压到虚拟键盘之下（底栏被盖住）。
				scheduleWindowBottomCorrection(activity, screenHeight, keypadHeightPx, 0);
			}
		} else {
			p.gravity = Gravity.FILL;
			p.width = WindowManager.LayoutParams.MATCH_PARENT;
			p.height = WindowManager.LayoutParams.MATCH_PARENT;
			KeydroidxLog.d(TAG, "applyActivityWindowBounds: 物理机模式，主窗口恢复全屏");
		}
		window.setAttributes(p);
	}

	/**
	 * 布局完成后按主窗口真实帧校正窗口高度，保证主窗口底边与虚拟键盘顶边严丝合缝。
	 * <p>
	 * 背景：部分 ROM（MIUI 等）在刘海 / 状态栏占位时，会把应用窗口整体下推一个
	 * 刘海高度（实测：1080x2340 设备 top 偏移 96px），于是「真实屏高 − 键盘高」
	 * 算出的高度会让窗口底边 = top偏移 + 高度，压到锚定真实屏底的虚拟键盘之下，
	 * 底部软键栏（24dp）被完全盖住。此处在布局完成后实测窗口 top 偏移，
	 * 把高度重算为「真实屏高 − 键盘高 − top 偏移」；正常设备 top 偏移为 0，
	 * 计算结果与原有值一致，不会产生任何额外留白。
	 *
	 * @param attempt 已执行轮次：仅「测量 + 复核」两轮，避免布局反复回调时抖动 / 死循环
	 */
	private static void scheduleWindowBottomCorrection(Activity activity, int screenHeightPx,
													  int keypadHeightPx, int attempt) {
		if (activity == null || activity.isFinishing() || attempt > 1) return;
		Window window = activity.getWindow();
		if (window == null) return;
		View decorView = window.getDecorView();
		if (decorView == null) return;

		decorView.post(() -> {
			if (activity.isFinishing() || activity.isDestroyed()) return;
			if (!KeydroidxSettingsStorage.isTouchMode(activity)) return;
			try {
				int[] location = new int[2];
				decorView.getLocationOnScreen(location);
				int topOffsetPx = Math.max(0, location[1]);
				int keypadTopPx = screenHeightPx - keypadHeightPx;
				int desiredHeightPx = Math.max(0, keypadTopPx - topOffsetPx);
				// 二次兜底：扣除刘海/状态栏偏移后若主窗口已不足最小可用高度（小屏 + 刘海机），
				// 直接回滚为全屏并卸载键盘，避免界面被压到无法操作。
				float density = activity.getResources().getDisplayMetrics().density;
				if (density <= 0f) density = 1f;
				if (desiredHeightPx < MIN_MAIN_WINDOW_DP * density) {
					WindowManager.LayoutParams full = window.getAttributes();
					full.gravity = Gravity.FILL;
					full.width = WindowManager.LayoutParams.MATCH_PARENT;
					full.height = WindowManager.LayoutParams.MATCH_PARENT;
					window.setAttributes(full);
					detachKeypadWindow(activity);
					KeydroidxLog.w(TAG, "触屏模式二次降级：校正后高度 " + desiredHeightPx
							+ "px 不足 " + MIN_MAIN_WINDOW_DP + "dp -> " + getTouchModeBlockReason(activity));
					showDegradedToast(activity);
					return;
				}
				WindowManager.LayoutParams lp = window.getAttributes();
				int currentHeightPx = lp.height;
				if (Math.abs(currentHeightPx - desiredHeightPx) > 1) {
					lp.height = desiredHeightPx;
					window.setAttributes(lp);
					KeydroidxLog.d(TAG, "窗口底边校正：top偏移=" + topOffsetPx
							+ " 高度 " + currentHeightPx + " -> " + desiredHeightPx
							+ " (键盘顶边=" + keypadTopPx + ")");
				} else {
					KeydroidxLog.d(TAG, "窗口底边校正：无需调整，高度=" + currentHeightPx
							+ " top偏移=" + topOffsetPx + " (键盘顶边=" + keypadTopPx + ")");
				}
			} catch (Exception e) {
				KeydroidxLog.w(TAG, "窗口底边校正失败: " + e.getMessage(), e);
				return;
			}
			// 尺寸变更后的下一帧再复核一次：偏移偶发在首次测量之后才稳定。
			scheduleWindowBottomCorrection(activity, screenHeightPx, keypadHeightPx, attempt + 1);
		});
	}

	/**
	 * 调整 Dialog 窗口的坐标边界：
	 * 触屏模式下将弹窗窗口底部吸附在虚拟键盘上沿（params.y = keypadHeightPx），
	 * 保证弹窗始终处于上半屏，绝对不遮盖底部虚拟键盘；
	 * 非触屏模式下贴底居中（params.y = 0）。
	 */
	public static void applyDialogWindowBounds(Dialog dialog) {
		if (dialog == null) return;
		sActiveDialog = new WeakReference<>(dialog);
		Window window = dialog.getWindow();
		if (window == null) return;
		View decorView = window.getDecorView();
		if (decorView != null) {
			decorView.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
				@Override
				public void onViewAttachedToWindow(View v) {}

				@Override
				public void onViewDetachedFromWindow(View v) {
					if (sActiveDialog != null && sActiveDialog.get() == dialog) {
						sActiveDialog = null;
					}
				}
			});
		}
		Context context = dialog.getContext();
		boolean touchMode = KeydroidxSettingsStorage.isTouchMode(context);

		// 为 Dialog 窗口强制应用沉浸式隐藏系统导航栏，杜绝弹窗时底部金刚键闪现跳动
		applyImmersiveNavigationBars(window, touchMode);

		if (touchMode) {
			// 屏幕过小降级时键盘并未挂载，弹窗不该再抬升，否则底部会空出一大块
			int keypadHeightPx = isTouchModeUsable(context) ? getKeypadHeightPx(context) : 0;
			window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
			window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
			window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
			WindowManager.LayoutParams lp = window.getAttributes();
			lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
			lp.y = keypadHeightPx;
			lp.flags &= ~WindowManager.LayoutParams.FLAG_DIM_BEHIND;
			lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
			window.setAttributes(lp);
			View decor = window.getDecorView();
			if (decor != null) {
				decor.post(() -> {
					if (dialog.isShowing() && KeydroidxSettingsStorage.isTouchMode(context)) {
						applyImmersiveNavigationBars(window, true);
						WindowManager.LayoutParams p = window.getAttributes();
						p.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
						p.y = keypadHeightPx;
						p.flags &= ~WindowManager.LayoutParams.FLAG_DIM_BEHIND;
						p.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
						window.setAttributes(p);
						window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
						window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
					}
				});
			}
			KeydroidxLog.d(TAG, "applyDialogWindowBounds: 触屏模式弹窗抬升并穿透触摸 y=" + keypadHeightPx);
		} else {
			window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
			WindowManager.LayoutParams lp = window.getAttributes();
			if (lp.y > 0) {
				lp.y = 0;
				window.setAttributes(lp);
			}
		}
	}

	/**
	 * 在前台 Activity 挂载独立虚拟键盘 Window（TYPE_APPLICATION_PANEL，无需悬浮窗权限）
	 */
	public static void attachKeypadWindow(Activity activity) {
		if (activity == null || activity.isFinishing()) return;
		if (!KeydroidxSettingsStorage.isTouchMode(activity) || !isTouchModeUsable(activity)) {
			// 非触屏模式，或屏幕过小（键盘会盖住整个界面）：一律确保键盘未挂载
			detachKeypadWindow(activity);
			return;
		}

		Window window = activity.getWindow();
		if (window == null) return;
		View decorView = window.getDecorView();
		if (decorView == null) return;

		decorView.post(() -> {
			if (activity.isFinishing() || activity.isDestroyed()) return;
			if (!KeydroidxSettingsStorage.isTouchMode(activity) || !isTouchModeUsable(activity)) return;

			// 若已有挂载在旧 Activity 上的窗口，先清理；若已挂载在当前 Activity 则幂等保持，避免闪烁
			if (sCurrentKeypadView != null) {
				if (sBoundActivity == activity) {
					return;
				}
				detachKeypadWindow(sBoundActivity);
			}

			try {
				int keypadHeightPx = getKeypadHeightPx(activity);
				WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
						WindowManager.LayoutParams.MATCH_PARENT,
						keypadHeightPx,
						WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
						WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
								| WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
								| WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
						android.graphics.PixelFormat.TRANSLUCENT
				);
				lp.token = decorView.getWindowToken();
				lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;

				LayoutInflater inflater = LayoutInflater.from(activity);
				View keypadContainer = inflater.inflate(R.layout.keydroidx_virtual_keypad, null);

				KeydroidxVirtualKeypadView keypadView = keypadContainer.findViewById(R.id.virtualKeypadView);
				if (keypadView == null && keypadContainer instanceof KeydroidxVirtualKeypadView) {
					keypadView = (KeydroidxVirtualKeypadView) keypadContainer;
				}

				if (keypadView != null) {
					keypadView.setOnVirtualKeyEventListener(new KeydroidxVirtualKeypadView.OnVirtualKeyEventListener() {
						@Override
						public void onVirtualKeyDown(int action, int defaultKeyCode) {
							sendKeyToForeground(activity, action, defaultKeyCode, KeyEvent.ACTION_DOWN);
						}

						@Override
						public void onVirtualKeyUp(int action, int defaultKeyCode) {
							sendKeyToForeground(activity, action, defaultKeyCode, KeyEvent.ACTION_UP);
						}
					});
				}

				keypadContainer.measure(
						View.MeasureSpec.makeMeasureSpec(activity.getResources().getDisplayMetrics().widthPixels, View.MeasureSpec.EXACTLY),
						View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
				);
				int measuredH = keypadContainer.getMeasuredHeight();
				if (measuredH > 0) {
					lp.height = measuredH;
				}

				activity.getWindowManager().addView(keypadContainer, lp);
				sCurrentKeypadView = keypadContainer;
				sBoundActivity = activity;
				KeydroidxLog.i(TAG, "attachKeypadWindow 成功挂载独立键盘窗口至 " + activity.getClass().getSimpleName());
			} catch (Exception e) {
				KeydroidxLog.e(TAG, "attachKeypadWindow 挂载失败: " + e.getMessage(), e);
			}
		});
	}

	/** 从当前 Activity 脱附并销毁独立虚拟键盘 Window */
	public static void detachKeypadWindow(Activity activity) {
		if (sCurrentKeypadView != null) {
			try {
				Activity act = sBoundActivity != null ? sBoundActivity : activity;
				if (act != null) {
					act.getWindowManager().removeViewImmediate(sCurrentKeypadView);
				}
			} catch (Exception ignored) {
			} finally {
				sCurrentKeypadView = null;
				sBoundActivity = null;
				KeydroidxLog.i(TAG, "detachKeypadWindow 独立键盘窗口已移除");
			}
		}
	}

	/** 向前台 Activity 发送虚拟按键事件 */
	private static void sendKeyToForeground(Activity activity, int action, int defaultKeyCode, int keyAction) {
		if (activity == null || activity.isFinishing()) return;

		// 挂机键（红键）：赋予真正的 Home 功能（关闭弹窗、退出子界面回待机屏、jar挂机后台运行）
		if (action == KeydroidxVirtualKeypadView.ACTION_HOME || defaultKeyCode == KeyEvent.KEYCODE_HOME || defaultKeyCode == KeyEvent.KEYCODE_ENDCALL) {
			if (keyAction == KeyEvent.ACTION_UP) {
				performHomeAction(activity);
			}
			return;
		}

		long now = SystemClock.uptimeMillis();
		int keyCode = defaultKeyCode;

		// 桌面环境下尝试优先使用自定义绑定的键码
		if (activity instanceof KeydroidxDesktopActivity) {
			KeydroidxKeyBinding binding = ((KeydroidxDesktopActivity) activity).getKeyBinding();
			if (binding != null && action >= 0) {
				int bound = binding.getKeyCode(action);
				if (KeydroidxKeyBinding.isBound(bound)) {
					keyCode = bound;
				}
			}
		}

		KeyEvent event = new KeyEvent(now, now, keyAction, keyCode, 0);

		// 若当前正有弹窗显示在前台，直接将按键投递给该弹窗，确保弹窗能够直接响应软键/返回/方向键
		Dialog activeDialog = getActiveDialog();
		if (activeDialog != null && activeDialog.isShowing()) {
			KeydroidxLog.i(TAG, "前台有活跃弹窗，直接投递按键 keyCode=" + keyCode + " action=" + keyAction);
			activeDialog.dispatchKeyEvent(event);
			return;
		}

		activity.dispatchKeyEvent(event);
	}

	/** 虚拟键盘红键触发的经典 Home 功能 */
	private static void performHomeAction(Activity activity) {
		if (activity == null || activity.isFinishing()) return;
		KeydroidxLog.i(TAG, "虚拟挂机键触发 Home 动作");
		// 1. 若有前台弹窗，优先关闭弹窗
		Dialog activeDialog = getActiveDialog();
		if (activeDialog != null && activeDialog.isShowing()) {
			try {
				activeDialog.dismiss();
			} catch (Exception ignored) {}
		}
		// 2. 若前台是 MicroActivity（JAR 应用），一键挂机后台运行并返回桌面
		if (activity instanceof javax.microedition.shell.MicroActivity) {
			((javax.microedition.shell.MicroActivity) activity).runInBackground();
			return;
		}
		// 3. 若前台是 KeydroidxDesktopActivity，清空返回栈回待机屏
		if (activity instanceof KeydroidxDesktopActivity) {
			((KeydroidxDesktopActivity) activity).goHome();
			return;
		}
		// 4. 其他场景兜底：启动系统 Home Intent
		try {
			android.content.Intent homeIntent = new android.content.Intent(android.content.Intent.ACTION_MAIN);
			homeIntent.addCategory(android.content.Intent.CATEGORY_HOME);
			homeIntent.setFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
			activity.startActivity(homeIntent);
		} catch (Exception ignored) {}
	}

	/**
	 * 切换触屏模式状态时，联动关闭 J2ME-Loader 全局 profile 与所有应用的虚拟键盘配置，
	 * 从数据源根除两套键盘重叠问题。
	 */
	public static void syncTouchModeToJ2meProfiles(Context context, boolean isTouchMode) {
		if (!isTouchMode || context == null) return;
		// 存储权限缺失时读 config.json 必然抛 FileNotFoundException(Permission denied)：
		// 本联动只是数据层「防重保险」（引擎层 MicroLoader.applyConfiguration 已按触屏模式
		// 强制关闭 J2ME 原生虚拟键盘），因此直接跳过，等用户真正使用 JAR 时经存储门禁授权，
		// 避免把权限问题当成程序缺陷落盘上报。
		if (KeydroidxStorageGate.needsStoragePermission(context.getApplicationContext())) {
			KeydroidxLog.i(TAG, "存储权限未授予，跳过触屏模式 profile 联动");
			return;
		}
		new Thread(() -> {
			try {
				// 0. 模板目录不可读（权限视图异常/被外部工具改坏）时直接跳过
				File profilesRoot = new File(Config.getProfilesDir());
				if (!profilesRoot.isDirectory() || !profilesRoot.canRead()) {
					KeydroidxLog.i(TAG, "模板目录不可读，跳过触屏模式 profile 联动: " + profilesRoot);
					return;
				}
				// 1. 关闭全局 Profile 的 ShowKeyboard
				File globalDir = new File(Config.getProfilesDir(), KeydroidxGlobalProfile.PROFILE_NAME);
				if (globalDir.exists()) {
					ProfileModel globalConfig = ProfilesManager.loadConfig(globalDir);
					if (globalConfig != null && globalConfig.showKeyboard) {
						globalConfig.showKeyboard = false;
						ProfilesManager.saveConfig(globalConfig);
						KeydroidxLog.i(TAG, "触屏模式联动：已自动关闭全局 Profile 的虚拟键盘");
					}
				}
				// 2. 遍历已安装应用的配置目录，自动关闭单应用已开启的原生虚拟键盘
				File configsDir = new File(new File(Config.getProfilesDir()).getParentFile(), Config.MIDLET_CONFIGS_DIR);
				if (configsDir.isDirectory() && configsDir.canRead()) {
					File[] appDirs = configsDir.listFiles();
					if (appDirs != null) {
						for (File dir : appDirs) {
							if (dir.isDirectory()) {
								ProfileModel appConfig = ProfilesManager.loadConfig(dir);
								if (appConfig != null && appConfig.showKeyboard) {
									appConfig.showKeyboard = false;
									ProfilesManager.saveConfig(appConfig);
									KeydroidxLog.i(TAG, "触屏模式联动：已自动关闭 " + dir.getName() + " 的虚拟键盘");
								}
							}
						}
					}
				}
			} catch (Throwable t) {
				KeydroidxLog.w(TAG, "syncTouchModeToJ2meProfiles 异常", t);
			}
		}, "sync-touch-profiles").start();
	}
}
