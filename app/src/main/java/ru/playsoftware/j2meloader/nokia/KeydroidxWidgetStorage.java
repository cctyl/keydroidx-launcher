package ru.playsoftware.j2meloader.nokia;

import android.content.Context;
import android.content.SharedPreferences;

import io.github.cctyl.nokia.common.log.KeydroidxLog;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 桌面组件的 SharedPreferences 持久化。
 * 组件列表上限 {@link #MAX_COUNT} 项，以 JSON 数组形式存储。
 * 首次启动时自动写入默认组件（日历、后台管理）。
 */
public class KeydroidxWidgetStorage {
	private static final String TAG = "WidgetStorage";


	private static final String PREFS_NAME = "nokia_desktop_widgets";
	private static final String KEY_WIDGETS = "widget_list";
	private static final String KEY_INITIALIZED = "widgets_initialized";
	/** 旧版默认 3g.qq.com 网址组件是否已清理（一次性迁移标记） */
	private static final String KEY_LEGACY_URL_CLEANED = "legacy_default_url_widget_cleaned";
	/** 旧版默认「内存」组件是否已换成后台管理（一次性迁移标记） */
	private static final String KEY_LEGACY_MEMORY_SWAPPED = "legacy_default_memory_widget_swapped";
	/** 旧版默认「音乐播放器」组件是否已清理（一次性迁移标记） */
	private static final String KEY_LEGACY_MUSIC_REMOVED = "legacy_default_music_widget_removed";
	public static final int MAX_COUNT = 15;

	/** 音乐播放器优先级列表（包名, 显示名）。取第一个已安装的。 */
	private static final String[][] MUSIC_APP_PRIORITY = {
			{"com.netease.cloudmusic", "网易云音乐"},
			{"com.tencent.qqmusic", "QQ音乐"},
			{"com.kugou.android", "酷狗音乐"},
			{"cn.kuwo.player", "酷我音乐"},
			{"cmccwm.mobilemusic", "咪咕音乐"},
			{"com.spotify.music", "Spotify"},
	};

	private final SharedPreferences prefs;

	public KeydroidxWidgetStorage(Context context) {
		prefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
		initDefaultsIfNeeded(context.getApplicationContext());
		removeLegacyDefaultUrlWidgetIfNeeded();
		replaceLegacyDefaultMemoryWidgetIfNeeded();
		removeLegacyDefaultMusicWidgetIfNeeded();
	}

	/**
	 * 一次性迁移：把旧版默认写入的「内存」组件换成「后台管理」（最近任务）。
	 * <p>
	 * 默认组件只在首次启动写入一次（KEY_INITIALIZED 守卫），旧版本设备上已
	 * 持久化的「内存」不会因默认列表变化而更新；这里按精确特征
	 * （TYPE_MEMORY + label "内存" + value 空）原位替换为 TYPE_BG_MANAGER，
	 * 用户手动添加的内存组件不受影响。
	 */
	private void replaceLegacyDefaultMemoryWidgetIfNeeded() {
		if (prefs.getBoolean(KEY_LEGACY_MEMORY_SWAPPED, false)) return;
		List<KeydroidxWidgetItem> list = getWidgets();
		for (int i = 0; i < list.size(); i++) {
			KeydroidxWidgetItem item = list.get(i);
			if (item.type == KeydroidxWidgetItem.TYPE_MEMORY
					&& "内存".equals(item.label)
					&& (item.value == null || item.value.isEmpty())) {
				list.set(i, new KeydroidxWidgetItem(
						KeydroidxWidgetItem.TYPE_BG_MANAGER, "最近任务", ""));
				setWidgets(list);
				KeydroidxLog.i(TAG, "已迁移旧版默认内存组件 -> 后台管理（最近任务）");
				break;
			}
		}
		prefs.edit().putBoolean(KEY_LEGACY_MEMORY_SWAPPED, true).apply();
	}

	/**
	 * 一次性迁移：清理旧版默认写入的「音乐播放器」组件（默认组件收敛为日历 + 后台管理）。
	 * <p>
	 * 默认组件只在首次启动写入一次（KEY_INITIALIZED 守卫），旧版本设备上已持久化的
	 * 默认音乐组件不会因默认列表变化而消失；这里按精确特征（TYPE_APP + label 为
	 * {@link #MUSIC_APP_PRIORITY} 中的显示名 + value 以对应包名开头）只删自动写入的
	 * 默认项。注意：用户手动添加的音乐组件若恰好同名同值无法与默认项区分，会被一并
	 * 清理——与既有两次迁移（网址/内存）取「精确特征匹配」的取舍一致。
	 */
	private void removeLegacyDefaultMusicWidgetIfNeeded() {
		if (prefs.getBoolean(KEY_LEGACY_MUSIC_REMOVED, false)) return;
		List<KeydroidxWidgetItem> list = getWidgets();
		List<KeydroidxWidgetItem> removed = new ArrayList<>();
		for (KeydroidxWidgetItem item : list) {
			if (isDefaultMusicWidget(item)) {
				removed.add(item);
			}
		}
		if (!removed.isEmpty()) {
			list.removeAll(removed);
			setWidgets(list);
			KeydroidxLog.i(TAG, "已清理旧版默认音乐组件 " + removed.size() + " 项");
		}
		prefs.edit().putBoolean(KEY_LEGACY_MUSIC_REMOVED, true).apply();
	}

	/** 是否为旧版默认逻辑写入的音乐组件（按优先级清单的包名+显示名精确匹配）。 */
	private static boolean isDefaultMusicWidget(KeydroidxWidgetItem item) {
		if (item.type != KeydroidxWidgetItem.TYPE_APP || item.value == null) return false;
		for (String[] entry : MUSIC_APP_PRIORITY) {
			String pkg = entry[0];
			String label = entry[1];
			if (label.equals(item.label) && item.value.startsWith(pkg + "/")) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 一次性清理旧版本默认写入的 3g.qq.com 网址组件。
	 * <p>
	 * 默认组件只在首次启动写入一次（KEY_INITIALIZED 守卫），旧版本用户设备上
	 * 已经持久化了该组件，仅从默认列表移除不会使其消失；这里按精确特征
	 * （TYPE_URL + label "3g.qq.com" + value "http://wkypub.top:9999"）匹配，
	 * 只删这一个自动写入的默认项，用户自行添加的网址组件不受影响。
	 */
	private void removeLegacyDefaultUrlWidgetIfNeeded() {
		if (prefs.getBoolean(KEY_LEGACY_URL_CLEANED, false)) return;
		List<KeydroidxWidgetItem> list = getWidgets();
		KeydroidxWidgetItem legacy = null;
		for (KeydroidxWidgetItem item : list) {
			if (item.type == KeydroidxWidgetItem.TYPE_URL
					&& "3g.qq.com".equals(item.label)
					&& "http://wkypub.top:9999".equals(item.value)) {
				legacy = item;
				break;
			}
		}
		if (legacy != null) {
			list.remove(legacy);
			setWidgets(list);
			KeydroidxLog.i(TAG, "已清理旧版默认网址组件: 3g.qq.com");
		}
		prefs.edit().putBoolean(KEY_LEGACY_URL_CLEANED, true).apply();
	}

	/**
	 * 首次启动时写入默认组件（仅一次，由 KEY_INITIALIZED 守卫）。
	 * 同步执行，因为只跑一次且数据量很小。
	 */
	private void initDefaultsIfNeeded(Context ctx) {
		if (prefs.getBoolean(KEY_INITIALIZED, false)) return;
		KeydroidxLog.i(TAG, "首次启动，写入默认组件");

		List<KeydroidxWidgetItem> defaults = new ArrayList<>();

		// 1. 日历组件
		defaults.add(new KeydroidxWidgetItem(KeydroidxWidgetItem.TYPE_CALENDAR, "日历", ""));
		KeydroidxLog.i(TAG, "默认组件: 日历");

		// 2. 后台管理组件（点击打开最近任务页，桌面显示类型名「最近任务」）
		defaults.add(new KeydroidxWidgetItem(KeydroidxWidgetItem.TYPE_BG_MANAGER, "最近任务", ""));
		KeydroidxLog.i(TAG, "默认组件: 后台管理（最近任务）");

		setWidgets(defaults);
		prefs.edit().putBoolean(KEY_INITIALIZED, true).apply();
		KeydroidxLog.i(TAG, "默认组件写入完成，共 " + defaults.size() + " 个");
	}

	/** 读取全部已添加组件，按存储顺序返回。 */
	public List<KeydroidxWidgetItem> getWidgets() {
		List<KeydroidxWidgetItem> result = new ArrayList<>();
		String json = prefs.getString(KEY_WIDGETS, null);
		if (json == null || json.isEmpty()) {
			KeydroidxLog.i(TAG, "getWidgets: 无已配置组件");
			return result;
		}
		try {
			JSONArray arr = new JSONArray(json);
			for (int i = 0; i < arr.length(); i++) {
				result.add(KeydroidxWidgetItem.fromJson(arr.getJSONObject(i)));
			}
			KeydroidxLog.i(TAG, "getWidgets: 读取 " + result.size() + " 个组件");
		} catch (JSONException e) {
			KeydroidxLog.e(TAG, "getWidgets 解析失败", e);
		}
		return result;
	}

	/** 整体保存组件列表（新增/删除/排序共用）。 */
	public void setWidgets(List<KeydroidxWidgetItem> widgets) {
		JSONArray arr = new JSONArray();
		for (KeydroidxWidgetItem item : widgets) {
			try {
				arr.put(item.toJson());
			} catch (JSONException e) {
				KeydroidxLog.e(TAG, "setWidgets 序列化失败: " + item.label, e);
			}
		}
		prefs.edit().putString(KEY_WIDGETS, arr.toString()).apply();
		KeydroidxLog.i(TAG, "setWidgets: 保存 " + widgets.size() + " 个组件");
	}

	/** 替换指定下标位置的组件（应用/网址/Activity 编辑「换绑」使用）。下标越界时忽略。 */
	public void updateWidget(int index, KeydroidxWidgetItem item) {
		List<KeydroidxWidgetItem> list = getWidgets();
		if (index < 0 || index >= list.size()) {
			KeydroidxLog.w(TAG, "updateWidget: 下标越界 index=" + index + " size=" + list.size());
			return;
		}
		list.set(index, item);
		setWidgets(list);
		KeydroidxLog.i(TAG, "updateWidget: 更新下标 " + index + " -> " + item.label);
	}

	/** 追加一个组件；已达上限时拒绝并返回 false。 */
	public boolean addWidget(KeydroidxWidgetItem item) {
		List<KeydroidxWidgetItem> list = getWidgets();
		if (list.size() >= MAX_COUNT) {
			KeydroidxLog.w(TAG, "addWidget: 已达上限 " + MAX_COUNT + "，拒绝添加 " + item.label);
			return false;
		}
		list.add(item);
		setWidgets(list);
		return true;
	}

	/** 删除指定组件（删除模式「删除已选」使用）。 */
	public void removeWidgets(List<KeydroidxWidgetItem> toRemove) {
		if (toRemove == null || toRemove.isEmpty()) return;
		List<KeydroidxWidgetItem> list = getWidgets();
		list.removeAll(toRemove);
		setWidgets(list);
		KeydroidxLog.i(TAG, "removeWidgets: 删除 " + toRemove.size() + " 个组件");
	}

	/** 是否已达组件数量上限。 */
	public boolean isFull() {
		return getWidgets().size() >= MAX_COUNT;
	}
}
