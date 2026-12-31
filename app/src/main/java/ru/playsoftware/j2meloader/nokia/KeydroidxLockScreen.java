package ru.playsoftware.j2meloader.nokia;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.widget.Toast;

import io.github.cctyl.nokia.common.log.KeydroidxLog;

/**
 * 一键锁屏工具。依赖设备管理员权限（DevicePolicyManager.lockNow）。
 * 未授权时跳转到系统设备管理员激活页，引导用户授权后才能在桌面通过绑定按键锁屏。
 */
public final class KeydroidxLockScreen {

	private static final String TAG = "LockScreen";

	private KeydroidxLockScreen() {
	}

	/** 执行锁屏：已激活设备管理员则直接 lockNow；否则跳转激活页引导授权。 */
	public static void lock(Context context) {
		if (context == null) return;
		KeydroidxLog.i(TAG, "锁屏请求");
		DevicePolicyManager dpm =
				(DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
		ComponentName admin = new ComponentName(context, KeydroidxDeviceAdminReceiver.class);
		if (dpm != null && dpm.isAdminActive(admin)) {
			KeydroidxLog.i(TAG, "设备管理员已激活，执行 lockNow 锁屏");
			dpm.lockNow();
		} else {
			KeydroidxLog.i(TAG, "设备管理员未激活，跳转系统激活页");
			Intent intent = new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN);
			intent.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin);
			intent.putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
					"启用后可通过桌面「锁屏」一键锁屏息屏");
			// 关键：系统 DeviceAdminAdd 拒绝以 NEW_TASK 启动（4.4 会报
			// "Cannot start ADD_DEVICE_ADMIN as a new task"，导致激活页弹不出、锁屏点击无反应）。
			// 本类调用方均为前台 Activity（KeydroidxDesktopActivity / Fragment 的 host 上下文），
			// 默认不加 NEW_TASK；仅当 context 非 Activity 才补 NEW_TASK 作兜底。
			if (!(context instanceof android.app.Activity)) {
				intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
			}
			// 环境性降级：部分精简 ROM / 手表 / 老 ROM 没有能处理 ADD_DEVICE_ADMIN 的 Activity，
			// 直接 startActivity 会抛 ActivityNotFoundException / SecurityException。
			// 先做可处理性检查，无处理者时只提示用户并记 w 级日志（非程序缺陷，不触发上报）。
			PackageManager pm = context.getPackageManager();
			ResolveInfo handler = pm != null ? pm.resolveActivity(intent, 0) : null;
			if (handler == null) {
				KeydroidxLog.w(TAG, "本机无设备管理员激活页处理者，无法跳转引导");
				Context app = context.getApplicationContext();
				Toast.makeText(app != null ? app : context, "本机无设备管理员设置，无法使用一键锁屏",
						Toast.LENGTH_SHORT).show();
				return;
			}
			try {
				context.startActivity(intent);
			} catch (Exception e) {
				// 处理者存在但仍被拒（如显式组件 Permission Denial）属环境性问题，记 w 不触发上报
				KeydroidxLog.w(TAG, "跳转设备管理员激活页失败", e);
			}
		}
	}
}
