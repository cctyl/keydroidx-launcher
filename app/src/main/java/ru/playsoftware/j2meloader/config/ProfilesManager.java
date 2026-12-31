/*
 * Copyright 2018 Nikita Shakarun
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

import android.os.Build;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;

import javax.microedition.lcdui.keyboard.VirtualKeyboard;
import javax.microedition.util.ContextHolder;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import ru.playsoftware.j2meloader.util.FileUtils;
import ru.playsoftware.j2meloader.util.XmlUtils;
import io.github.cctyl.nokia.common.log.KeydroidxLog;

public class ProfilesManager {

	private static final String TAG = "ProfilesManager";
	private static final Gson gson = new GsonBuilder().setPrettyPrinting().create();

	static ArrayList<Profile> getProfiles() {
		File root = new File(Config.getProfilesDir());
		return getList(root);
	}

	@NonNull
	private static ArrayList<Profile> getList(File root) {
		File[] dirs = root.listFiles();
		if (dirs == null) {
			return new ArrayList<>();
		}
		int size = dirs.length;
		Profile[] profiles = new Profile[size];
		for (int i = 0; i < size; i++) {
			profiles[i] = new Profile(dirs[i].getName());
		}
		return new ArrayList<>(Arrays.asList(profiles));
	}

	static void load(Profile from, String toPath, boolean config, boolean keyboard)
			throws IOException {
		if (!config && !keyboard) {
			return;
		}
		File dstConfig = new File(toPath, Config.MIDLET_CONFIG_FILE);
		File dstKeyLayout = new File(toPath, Config.MIDLET_KEY_LAYOUT_FILE);
		try {
			if (config) {
				File source = from.getConfig();
				if (source.exists())
					FileUtils.copyFileUsingChannel(source, dstConfig);
				else {
					ProfileModel params = loadConfig(from.getDir());
					if (params != null) {
						params.dir = dstConfig.getParentFile();
						saveConfig(params);
					}
				}
			}
			if (keyboard) FileUtils.copyFileUsingChannel(from.getKeyLayout(), dstKeyLayout);
		} catch (FileNotFoundException e) {
			KeydroidxLog.w(TAG, "load: profile 文件缺失或不可读: " + from.getDir(), e);
		}
	}

	static void save(Profile profile, String fromPath, boolean config, boolean keyboard)
			throws IOException {
		if (!config && !keyboard) {
			return;
		}
		profile.create();
		File srcConfig = new File(fromPath, Config.MIDLET_CONFIG_FILE);
		File srcKeyLayout = new File(fromPath, Config.MIDLET_KEY_LAYOUT_FILE);
		try {
			if (config) FileUtils.copyFileUsingChannel(srcConfig, profile.getConfig());
			if (keyboard) FileUtils.copyFileUsingChannel(srcKeyLayout, profile.getKeyLayout());
		} catch (FileNotFoundException e) {
			KeydroidxLog.w(TAG, "save: profile 文件缺失或不可读: " + fromPath, e);
		}
	}

	@Nullable
	public static ProfileModel loadConfig(File dir) {
		if (dir == null) {
			KeydroidxLog.w(TAG, "loadConfig: 配置目录为 null，跳过");
			return null;
		}
		File file = new File(dir, Config.MIDLET_CONFIG_FILE);
		ProfileModel params = null;
		if (file.exists()) {
			try (FileReader reader = new FileReader(file)) {
				params = gson.fromJson(reader, ProfileModel.class);
				// 空文件 / 内容为 "null" / 被截断时 Gson 返回 null；此时写 params.dir 会抛 NPE
				if (params == null) {
					KeydroidxLog.w(TAG, "loadConfig: 配置文件内容为空或非法，按无配置处理: " + file);
				} else {
					params.dir = dir;
				}
			} catch (FileNotFoundException e) {
				// exists() 为 true 却打不开：多为存储权限缺失或文件权限被外部工具改坏，
				// 属预期内的环境问题，按日志规范记 w（不落「待上传」标记）。
				KeydroidxLog.w(TAG, "loadConfig: 配置文件不可读，跳过: " + file, e);
			} catch (Exception e) {
				KeydroidxLog.e(TAG, "loadConfig: ", e);
			}
		}
		if (params == null) {
			File oldFile = new File(dir, "config.xml");
			if (oldFile.exists()) {
				try (FileInputStream in = new FileInputStream(oldFile)) {
					HashMap<String, Object> map = XmlUtils.readMapXml(in);
					JsonElement json = gson.toJsonTree(map);
					params = gson.fromJson(json, ProfileModel.class);
					if (params == null) {
						// 同样防 Gson 返回 null：空 map / null 节点时不能直接写 params.dir
						KeydroidxLog.w(TAG, "loadConfig: 旧配置文件内容为空或非法，跳过迁移: " + oldFile);
					} else {
						params.dir = dir;
						// Fix keyboard shape for old configs
						if (params.vkType == 1 || params.vkType == 2) {
							params.vkButtonShape = VirtualKeyboard.ROUND_RECT_SHAPE;
						}
						if (saveConfig(params) && oldFile.delete()) {
							KeydroidxLog.d(TAG, "loadConfig: old config file deleted");
						}
					}
				} catch (FileNotFoundException e) {
					KeydroidxLog.w(TAG, "loadConfig: 旧配置文件不可读，跳过: " + oldFile, e);
				} catch (Exception e) {
					KeydroidxLog.e(TAG, "loadConfig: ", e);
				}
			}
		}
		if (params == null) {
			return null;
		}
		switch (params.version) {
			case 0:
				if (params.hwAcceleration) {
					params.graphicsMode = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ? 2 : 3;
				}
				updateSystemProperties(params);
			case 1:
				params.fontAA = true;

			case 2:
				if (params.screenScaleToFit) {
					if (params.screenKeepAspectRatio) {
						params.screenScaleType = 1;
					} else {
						params.screenScaleType = 2;
					}
				} else {
					params.screenScaleType = 0;
				}
				params.screenGravity = 1;

				params.version = ProfileModel.VERSION;
				ProfilesManager.saveConfig(params);
				break;
		}
		return params;
	}

	public static boolean saveConfig(ProfileModel p) {
		try (FileWriter writer = new FileWriter(new File(p.dir, Config.MIDLET_CONFIG_FILE))) {
			gson.toJson(p, writer);
			writer.close();
			return true;
		} catch (FileNotFoundException e) {
			// 写不进去基本是存储权限缺失/目录不存在：预期内，记 w 不触发上报。
			KeydroidxLog.w(TAG, "saveConfig: 配置文件不可写，跳过: " + p.dir, e);
		} catch (Exception e) {
			KeydroidxLog.e(TAG, "saveConfig: ", e);
		}
		return false;
	}

	public static void updateSystemProperties(ProfileModel params) {
		String defaultProperties = ContextHolder.getAssetAsString("defaults/system.props");
		String properties = params.systemProperties;
		StringBuilder sb = new StringBuilder();
		if (properties == null) {
			params.systemProperties = defaultProperties;
			return;
		}
		sb.append(properties);
		String[] defaults = defaultProperties.split("[\\n\\r]+");
		for (String line : defaults) {
			if (properties.contains(line.substring(0, line.indexOf(':')))) continue;
			sb.append(line).append('\n');
		}
		params.systemProperties = sb.toString();
	}

	// ============================
	// 按键机版设置界面入口：包内逻辑原样转发，仅放宽可见性（不改变任何行为）
	// ============================

	public static ArrayList<Profile> getProfilesForSettings() {
		return getProfiles();
	}

	public static void loadForSettings(Profile from, String toPath, boolean config, boolean keyboard)
			throws IOException {
		load(from, toPath, config, keyboard);
	}

	public static void saveForSettings(Profile profile, String fromPath, boolean config, boolean keyboard)
			throws IOException {
		save(profile, fromPath, config, keyboard);
	}
}
