package ru.playsoftware.j2meloader.nokia;
import io.github.cctyl.nokia.common.ui.KeydroidxFontManager;

import android.app.Activity;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import android.widget.ScrollView;

import androidx.annotation.DrawableRes;
import androidx.annotation.LayoutRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import ru.playsoftware.j2meloader.R;

/**
 * 诺基亚页面 Fragment 抽象基类（模板方法模式，强制规范）。
 * <p>
 * 所有「中间内容区」的页面 Fragment 必须继承本类，禁止直接 extends Fragment。
 * 父类用 final 方法固化每个页面都必须执行的样板逻辑，子类<b>无法绕过</b>：
 * <ol>
 *   <li>{@link #onCreateView}（final）：自动 inflate {@link #getLayoutRes()} 声明的布局；</li>
 *   <li>{@link #onViewCreated}（final）：自动执行
 *       {@link KeydroidxCompatBaseActivity#scaleMidContent(View, boolean)} 缩放 +
 *       {@link KeydroidxCompatBaseActivity#fixMidContentHeight(View, boolean)} 高度调整（topAlign 时）+
 *       壁纸设置 → 回调 {@link #onPageCreated(View, Bundle)} → 最后
 *       {@link KeydroidxDesktopActivity#refreshPageBar()} 底部菜单栏装配；</li>
 *   <li>{@link #onPageCreated(View, Bundle)}：子类唯一初始化钩子，替代原先
 *       onViewCreated 中除样板外的部分。参数驱动的状态（分组号 / 模式 / 应用名等）
 *       请在 {@code onCreate} 里读 {@code getArguments()}，底栏装配必然晚于本钩子。</li>
 * </ol>
 * 子类只需实现三个方法：
 * <ul>
 *   <li>{@link #getLayoutRes()}：返回布局资源（宽度固定 240dp）；</li>
 *   <li>{@link #onPageCreated(View, Bundle)}：页面自己的初始化；</li>
 *   <li>特殊页面覆写 {@link #isTopAlign()}（默认 true，百宝箱等居中页返回 false）
 *       与 {@link #getWallpaperRes()}（默认 bg_keydroidx_menu）。</li>
 * </ul>
 * <p>
 * 背景：历史 bug 全部源于各页面手抄样板时漏写/写错缩放与高度调整
 * （见 docs/NOKIA_DEVELOPMENT_RULES.md「topAlign 缩放 + 根高不匹配 panelH 的二次缩放陷阱」）。
 * 固化为模板方法后，新页面想漏都不可能。
 */
public abstract class KeydroidxPageFragment extends Fragment implements KeydroidxPage {

	/** 子类声明页面布局（根宽固定 240dp，根高 match_parent）。 */
	@LayoutRes
	protected abstract int getLayoutRes();

	/** 是否贴容器顶部。true=贴顶（桌面/菜单/设置/向导等）；false=垂直居中（百宝箱）。 */
	protected boolean isTopAlign() {
		return true;
	}

	/** 页面壁纸资源；返回 0 表示不设置。默认深蓝渐变菜单壁纸。 */
	@DrawableRes
	protected int getWallpaperRes() {
		return R.drawable.bg_keydroidx_menu;
	}

	@Nullable
	@Override
	public final View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
								   @Nullable Bundle savedInstanceState) {
		return inflater.inflate(getLayoutRes(), container, false);
	}

	@Override
	public final void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
		super.onViewCreated(view, savedInstanceState);
		// 强制根视图透明，避免子页面 XML 误设不透明背景遮挡全局主题壁纸
		view.setBackgroundResource(0);

		KeydroidxDesktopActivity host = (KeydroidxDesktopActivity) requireActivity();
		boolean topAlign = isTopAlign();
		host.scaleMidContent(view, topAlign);
		// 应用当前全局主题（背景壁纸与软键栏渐变）
		host.applyCurrentTheme();
		// 子类初始化钩子（在此构建动态列表与子 View）
		onPageCreated(view, savedInstanceState);
		// 底部菜单栏由 KeydroidxPage 声明 + host.refreshPageBar() 自动装配。
		// 必须放在 onPageCreated 之后：页面标题常依赖子类的参数态字段（分组号 / 模式 / 应用名），
		// 早于本钩子装配会读到 Java 默认值（2026-10-13 回归报告「设置分组页中栏标题错误」即此因）。
		host.refreshPageBar();
		// 统一应用全局字体（确保子类动态添加的 TextView 全部生效）
		KeydroidxFontManager.applyFontToViewHierarchy(view);
	}

	/**
	 * 页面重新可见时重同步底栏，避免残留上一层的标题与软键（与 common 基类行为对齐）。
	 * <p>
	 * 覆盖「从子页面返回 / 切到其它 Activity 再回来」等不走 onViewCreated 的路径。
	 */
	@Override
	public void onResume() {
		super.onResume();
		Activity activity = getActivity();
		if (activity instanceof KeydroidxDesktopActivity) {
			((KeydroidxDesktopActivity) activity).refreshPageBar();
		}
	}

	/**
	 * 页面初始化钩子：在缩放与壁纸应用之后、底栏装配之前调用。
	 * 子类在此 findViewById / 构建列表 / 设置焦点等（替代原先 onViewCreated 的剩余部分）。
	 */
	protected void onPageCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
	}

	/**
	 * 通用滚动跟随辅助方法：确保目标子视图 {@code target} 完全处于 {@code scroll} 的可视区内。
	 * <p>
	 * 支持单层列表与任意多层嵌套容器（例如网格 {@code ScrollView -> Container -> Row -> Cell}），
	 * 会自动循环累加父级视图的 top 偏移量，计算出相对于 ScrollView 的真实垂直坐标。
	 *
	 * @param scroll 滚动容器
	 * @param target 需要滚入可视区的子视图
	 */
	public void smoothScrollToVisible(@Nullable ScrollView scroll, @Nullable View target) {
		if (scroll == null || target == null) return;
		scroll.post(() -> {
			if (scroll == null || !isAdded()) return;
			int scrollY = scroll.getScrollY();
			int itemTop = 0;
			View current = target;
			while (current != null && current != scroll && current.getParent() instanceof View) {
				itemTop += current.getTop();
				current = (View) current.getParent();
			}
			int itemBottom = itemTop + target.getHeight();
			int svHeight = scroll.getHeight();
			if (svHeight <= 0) return;
			if (itemTop < scrollY) {
				scroll.smoothScrollTo(0, itemTop);
			} else if (itemBottom > scrollY + svHeight) {
				scroll.smoothScrollTo(0, itemBottom - svHeight);
			}
		});
	}
}
