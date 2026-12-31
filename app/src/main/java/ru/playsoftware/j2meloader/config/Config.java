/*
 * Copyright 2018 Nikita Shakarun
 * Copyright 2022 Arman Jussupgaliyev
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package ru.playsoftware.j2meloader.config;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Environment;

import java.io.File;

import javax.microedition.shell.MicroActivity;
import javax.microedition.util.ContextHolder;

import androidx.preference.PreferenceManager;

import ru.playsoftware.j2meloader.BuildConfig;
import ru.playsoftware.j2meloader.R;
import ru.playsoftware.j2meloader.nokia.KeydroidxGlobalProfile;
import ru.playsoftware.j2meloader.nokia.KeydroidxKeyBinding;

import static ru.playsoftware.j2meloader.util.Constants.*;

import ru.playsoftware.j2meloader.util.DexNames;
import ru.playsoftware.j2meloader.util.FileUtils;
import io.github.cctyl.nokia.common.log.KeydroidxLog;

public class Config {
	private static final String TAG = "Config";
	public static final String DEX_OPT_CACHE_DIR = "dex_opt";
	/**
	 * 安装期 dx 单批输入的 class 累计体积上限（字节）。
	 * dx 是全量进内存模型，峰值内存与输入总量线性相关；按此阈值把 JAR 拆成多批、每批独立一次 dx，
	 * 峰值就只取决于单批大小。低内存设备（4.4，堆 64MB 级）若仍 OOM，只需调小本常量。
	 */
	public static final int DEX_BATCH_MAX_BYTES = 256 * 1024;
	public static final String FS_DIR = "/fs/";
	public static final String MIDLET_CONFIG_FILE = "/config.json";
	public static final String MIDLET_CONFIGS_DIR = "/configs/";
	public static final String MIDLET_DATA_DIR = "/data/";
	/** 主 dex（第 1 批产物）。多批时的命名规则见 DexNames。 */
	public static final String MIDLET_DEX_FILE = "/" + DexNames.PRIMARY_FILE_NAME;
	public static final String MIDLET_ICON_FILE = "/icon.png";
	public static final String MIDLET_KEY_LAYOUT_FILE = "/VirtualKeyboardLayout";
	public static final String MIDLET_MANIFEST_FILE = MIDLET_DEX_FILE + ".conf";
	public static final String MIDLET_RES_DIR = "/res";
	public static final String MIDLET_RES_FILE = "/res.jar";
	public static final String SCREENSHOTS_DIR;
	public static final String SHADERS_DIR = "/shaders/";

	private static String emulatorDir;
	private static String dataDir;
	private static String configsDir;
	private static String profilesDir;
	private static String appDir;

	private static final SharedPreferences.OnSharedPreferenceChangeListener sPrefListener =
			(sharedPreferences, key) -> {
				if (key.equals(PREF_EMULATOR_DIR)) {
					initDirs(sharedPreferences.getString(key, emulatorDir));
				}
			};

	static {
		Context context = ContextHolder.getAppContext();
		String appName = "J2ME-Loader";
		if (!BuildConfig.FULL_EMULATOR) {
			appName = context.getString(R.string.app_name);
		}
		SCREENSHOTS_DIR = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
				+ "/" + appName;
		SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(context);
		String path = FileUtils.isExternalStorageLegacy() ?
				preferences.getString(PREF_EMULATOR_DIR, null) : null;
		if (!FileUtils.isExternalStorageLegacy()) {
			File externalDir = context.getExternalFilesDir(null);
			// 外部存储不可用/分区未挂载时 getExternalFilesDir 可能返回 null，直接取 path 会抛 NPE
			if (externalDir != null) {
				path = externalDir.getPath();
			} else {
				KeydroidxLog.w(TAG, "getExternalFilesDir 返回 null，外部存储不可用，进入回退链");
			}
		}
		if (path == null) {
			// 回退顺序：legacy 外部路径 → 应用内部 filesDir，保证静态块不抛异常
			File legacyDir = new File(Environment.getExternalStorageDirectory(), appName);
			if (legacyDir.exists() || legacyDir.mkdirs()) {
				path = legacyDir.getPath();
				KeydroidxLog.w(TAG, "工作目录回退 legacy 路径: " + path);
			} else {
				path = context.getFilesDir().getPath();
				KeydroidxLog.w(TAG, "工作目录回退内部 filesDir: " + path);
			}
		}
		initDirs(path);
		preferences.registerOnSharedPreferenceChangeListener(sPrefListener);
	}

	public static String getEmulatorDir() {
		return emulatorDir;
	}

	public static String getDataDir() {
		return dataDir;
	}

	public static String getConfigsDir() {
		return configsDir;
	}

	public static String getProfilesDir() {
		return profilesDir;
	}

	public static String getAppDir() {
		return appDir;
	}

	public static String getShadersDir() {
		return emulatorDir + SHADERS_DIR;
	}

	public static String getFsInternalDir() {
		return emulatorDir + FS_DIR + "c/";
	}

	public static String getFsExternalDir() {
		if (FileUtils.isExternalStorageLegacy()) {
			return Environment.getExternalStorageDirectory().getPath() + "/";
		} else {
			return emulatorDir + FS_DIR + "e/";
		}
	}

	public static void startApp(Context context, String name, String path, boolean showSettings) {
		startApp(context, name, path, showSettings, null);
	}

	public static void startApp(Context context, String name, String path, boolean showSettings, String arguments) {
		File appDir = new File(path);
		String workDir = appDir.getParentFile().getParent();
		File configDir = new File(workDir + Config.MIDLET_CONFIGS_DIR + appDir.getName());
		if (showSettings) {
			// 用户显式点「设置」：打开设置界面（沿用原行为）
			KeydroidxLog.i(TAG, "startApp: 显式打开设置界面 -> " + name);
			Intent intent = new Intent(ACTION_EDIT, Uri.parse(path),
					context, ConfigActivity.class);
			intent.putExtra(KEY_MIDLET_NAME, name);
			intent.putExtra(KEY_START_ARGUMENTS, arguments);
			context.startActivity(intent);
			return;
		}
		if (!configDir.exists()) {
			// 新 JAR：自动套用默认（全局）profile 设置，然后直接启动，不再弹设置界面
			KeydroidxGlobalProfile.ensureGlobalProfile(context);
			String defProfile = PreferenceManager.getDefaultSharedPreferences(context)
					.getString(PREF_DEFAULT_PROFILE, null);
			if (defProfile != null) {
				File defDir = new File(Config.getProfilesDir(), defProfile);
				if (defDir.exists()) {
					FileUtils.copyFiles(defDir, configDir, null);
					KeydroidxLog.i(TAG, "startApp: 新 JAR 套用默认 profile '" + defProfile
							+ "' -> " + configDir.getAbsolutePath());
				} else {
					KeydroidxLog.w(TAG, "startApp: 默认 profile 目录不存在: " + defDir);
				}
			} else {
				KeydroidxLog.w(TAG, "startApp: 未设置默认 profile，无法套用全局设置");
			}
		}
		if (configDir.exists()) {
			// 已有配置（或已套用全局设置）：直接启动
			KeydroidxLog.i(TAG, "startApp: 直接启动 -> " + name);
			Intent intent = new Intent(Intent.ACTION_DEFAULT, Uri.parse(path),
					context, MicroActivity.class);
			intent.putExtra(KEY_MIDLET_NAME, name);
			intent.putExtra(KEY_START_ARGUMENTS, arguments);
			// 键码表随 intent 传给 :midlet 进程（挂机菜单键/软键识别；extra 缺省时 MicroActivity 回退读 SP）
			intent.putExtra(KEY_KEYCODES, new KeydroidxKeyBinding(context).toKeyCodeArray());
			intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
			context.startActivity(intent);
			if (context instanceof android.app.Activity) {
				((android.app.Activity) context).overridePendingTransition(0, 0);
			}
		} else {
			// 没有任何兜底配置：仍走设置界面（保持原行为）
			KeydroidxLog.i(TAG, "startApp: 无默认配置，退回设置界面 -> " + name);
			Intent intent = new Intent(ACTION_EDIT, Uri.parse(path),
					context, ConfigActivity.class);
			intent.putExtra(KEY_MIDLET_NAME, name);
			intent.putExtra(KEY_START_ARGUMENTS, arguments);
			context.startActivity(intent);
		}
	}

	private static void initDirs(String path) {
		emulatorDir = path;
		dataDir = emulatorDir + MIDLET_DATA_DIR;
		configsDir = emulatorDir + MIDLET_CONFIGS_DIR;
		profilesDir = emulatorDir + "/templates/";
		appDir = emulatorDir + "/converted/";
	}
}
