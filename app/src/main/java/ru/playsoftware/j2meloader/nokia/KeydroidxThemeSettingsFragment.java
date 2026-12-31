package ru.playsoftware.j2meloader.nokia;

import io.github.cctyl.nokia.common.ui.KeydroidxFontManager;
import io.github.cctyl.nokia.common.ui.KeydroidxIcons;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentManager;

import io.github.cctyl.nokia.common.log.KeydroidxLog;
import io.github.cctyl.nokia.common.ui.KeydroidxTheme;
import io.github.cctyl.nokia.common.util.KeydroidxDimens;
import java.util.List;

import ru.playsoftware.j2meloader.R;

public class KeydroidxThemeSettingsFragment extends KeydroidxListPageFragment {

	private static final String TAG = "ThemeSettings";

	private KeydroidxSettingsStorage storage;
	private String currentThemeId;
	private List<KeydroidxTheme.ThemeDef> themes;
	private LinearLayout container;

	@Override
	protected int getLayoutRes() {
		return R.layout.fragment_keydroidx_wallpaper_settings;
	}

	@Override
	protected int getWallpaperRes() {
		return 0; // 遵循全局主题背景
	}

	@Override
	public String getPageTitle() {
		return "主题设置";
	}

	@Override
	public String getSoftLeftText() {
		return "选择";
	}

	@Override
	public String getSoftRightText() {
		return "返回";
	}

	@Override
	public boolean onSoftLeft() {
		return onSelect();
	}

	@Override
	public boolean onSoftRight() {
		FragmentManager fm = requireActivity().getSupportFragmentManager();
		if (fm.isStateSaved()) {
			KeydroidxLog.w(TAG, "onSoftRight 跳过退栈：Activity 状态已保存");
			return true;
		}
		fm.popBackStack();
		return true;
	}

	@Override
	public boolean onBack() {
		return onSoftRight();
	}

	@Override
	public boolean onSelect() {
		if (focusIndex >= 0 && focusIndex < themes.size()) {
			KeydroidxTheme.ThemeDef chosen = themes.get(focusIndex);
			storage.setThemeId(chosen.id);
			currentThemeId = chosen.id;

			// 刷新全局主题外观
			KeydroidxDesktopActivity host = (KeydroidxDesktopActivity) requireActivity();
			host.applyCurrentTheme();
			host.refreshPageBar();

			int savedFocus = focusIndex;
			rebuildList();
			setFocusIndex(savedFocus);
			Toast.makeText(requireContext(), "已切换主题：" + chosen.name, Toast.LENGTH_SHORT).show();
			return true;
		}
		return false;
	}

	@Override
	protected void onPageCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
		storage = new KeydroidxSettingsStorage(requireContext());
		currentThemeId = storage.getThemeId();
		themes = KeydroidxTheme.getThemes();
		listScroll = view.findViewById(R.id.scroll_wallpaper);
		container = view.findViewById(R.id.ll_wallpaper_list);

		rebuildList();

		// 默认高亮当前选中的主题
		int initialIndex = 0;
		for (int i = 0; i < themes.size(); i++) {
			if (themes.get(i).id.equals(currentThemeId)) {
				initialIndex = i;
				break;
			}
		}
		setFocusIndex(initialIndex);
	}

	private void rebuildList() {
		container.removeAllViews();
		int count = themes.size();
		itemViews = new View[count];
		int rowHeight = KeydroidxDimens.dp(getResources(), 44);
		int previewSize = KeydroidxDimens.dp(getResources(), 24);
		int margin = KeydroidxDimens.dp(getResources(), 10);

		for (int i = 0; i < count; i++) {
			final KeydroidxTheme.ThemeDef item = themes.get(i);
			final int itemIndex = i;

			LinearLayout row = new LinearLayout(requireContext());
			row.setOrientation(LinearLayout.HORIZONTAL);
			row.setGravity(Gravity.CENTER_VERTICAL);
			// 高度 WRAP_CONTENT + minHeight：大字号/点阵字体行盒放大后固定 44dp 会裁掉文字
			row.setLayoutParams(new LinearLayout.LayoutParams(
					ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
			row.setMinimumHeight(rowHeight);
			row.setPadding(margin, 0, margin, 0);

			// 1. 主题预览色块（圆形渐变）
			ImageView ivPreview = new ImageView(requireContext());
			LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(previewSize, previewSize);
			ivLp.rightMargin = margin;
			ivPreview.setLayoutParams(ivLp);

			GradientDrawable previewBg = new GradientDrawable(
					GradientDrawable.Orientation.TOP_BOTTOM,
					new int[]{item.bgStartColor, item.bgCenterColor, item.bgEndColor}
			);
			previewBg.setCornerRadius(previewSize / 2f);
			previewBg.setStroke(2, 0x88FFFFFF);
			ivPreview.setBackground(previewBg);
			row.addView(ivPreview);

			// 2. 主题名称
			TextView tv = new TextView(requireContext());
			tv.setText(item.name);
			tv.setTextColor(Color.WHITE);
			KeydroidxFontManager.textSize(tv, 12);
			LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
			tv.setLayoutParams(tvLp);
			row.addView(tv);

			// 3. 当前选中勾选标记
			if (item.id.equals(currentThemeId)) {
				ImageView ivCheck = new ImageView(requireContext());
				ivCheck.setLayoutParams(new LinearLayout.LayoutParams(previewSize, previewSize));
				ivCheck.setImageDrawable(KeydroidxIcons.get(requireContext(), KeydroidxIcons.ICON_CHECK, item.accentColor, 18));
				row.addView(ivCheck);
			}

			row.setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					setFocusIndex(itemIndex);
					onSelect();
				}
			});

			container.addView(row);
			itemViews[i] = row;
		}
	}
}
