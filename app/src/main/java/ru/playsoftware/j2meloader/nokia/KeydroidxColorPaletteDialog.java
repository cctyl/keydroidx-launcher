package ru.playsoftware.j2meloader.nokia;

import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.cctyl.nokia.common.log.KeydroidxLog;
import io.github.cctyl.nokia.common.ui.KeydroidxFontManager;
import io.github.cctyl.nokia.common.ui.focus.KeydroidxDialogFocus;
import io.github.cctyl.nokia.common.ui.KeydroidxTheme;
import io.github.cctyl.nokia.common.util.KeydroidxDimens;
import ru.playsoftware.j2meloader.R;

/**
 * 颜色色板弹窗（背景色 + 虚拟键盘 5 色共用）：
 * 4×4 预设色块 + 「自定义（输入 HEX）」行；方向键在网格内移动，确认键选择。
 * <p>
 * 复用 {@code dialog_keydroidx_widget_options} 布局（标题栏 / 列表容器 / 软键栏），
 * 窗口配置与主题配色与 {@link KeydroidxOptionsDialog} 一致。弹窗是独立 Window，
 * 按键必须自己接入 {@link KeydroidxKeyBinding}（与通用选项弹窗同一规范）。
 */
public class KeydroidxColorPaletteDialog {

    private static final String TAG = "ColorPalette";

    /** 回调：选中预设色 / 选择自定义 HEX。 */
    public interface Listener {
        void onPick(int color);

        void onCustom();
    }

    /** 16 个预设色（与原型屏⑥一致，4 列 × 4 行）。 */
    private static final int[] PRESET_COLORS = {
            0x000000, 0xFFFFFF, 0xD0D0D0, 0x808080,
            0xC0C0C0, 0x404040, 0xB3261E, 0xFF2E51,
            0xA15C00, 0xF7C948, 0x2E7D32, 0x1E5AA8,
            0x0E7490, 0x6D28D9, 0x8B5E3C, 0xF5F7F9
    };

    private static final int CUSTOM_INDEX = PRESET_COLORS.length;

    private KeydroidxColorPaletteDialog() {
    }

    public static void show(Context context, String title, int currentColor, Listener listener) {
        Dialog dialog = new Dialog(context);
        dialog.setContentView(R.layout.dialog_keydroidx_widget_options);
        dialog.setCancelable(false);
        dialog.setCanceledOnTouchOutside(false);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            dialog.getWindow().setGravity(Gravity.BOTTOM);
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }

        KeydroidxTheme.ThemeDef theme = KeydroidxTheme.getCurrentTheme(context);
        TextView titleView = dialog.findViewById(R.id.widgetOptionsTitle);
        if (titleView != null) {
            titleView.setText(title);
            KeydroidxFontManager.textSize(titleView, 13);
        }
        View titleBar = dialog.findViewById(R.id.widgetOptionsTitleBar);
        if (titleBar != null) {
            titleBar.setBackground(KeydroidxTheme.createSoftKeyDrawable(theme));
        }
        View bottomBar = dialog.findViewById(R.id.widgetOptionsBottomBar);
        if (bottomBar != null) {
            bottomBar.setBackground(KeydroidxTheme.createSoftKeyDrawable(theme));
        }

        LinearLayout container = dialog.findViewById(R.id.widgetOptionsList);
        if (container == null) {
            KeydroidxLog.w(TAG, "色板弹窗缺少列表容器");
            return;
        }
        container.removeAllViews();
        container.setBackground(KeydroidxTheme.createDialogBodyDrawable(theme));

        int density = Math.max(1, (int) context.getResources().getDisplayMetrics().density);
        int pad = KeydroidxDimens.dp(context.getResources(), 3);

        View[] cells = new View[PRESET_COLORS.length];
        for (int row = 0; row < 4; row++) {
            LinearLayout rowLayout = new LinearLayout(context);
            rowLayout.setOrientation(LinearLayout.HORIZONTAL);
            rowLayout.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            for (int col = 0; col < 4; col++) {
                final int index = row * 4 + col;
                View cell = new View(context);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, KeydroidxDimens.dp(context.getResources(), 42), 1f);
                lp.setMargins(pad, pad, pad, pad);
                cell.setLayoutParams(lp);
                cell.setClickable(true);
                cell.setOnClickListener(v -> pick(dialog, index, listener));
                cells[index] = cell;
                rowLayout.addView(cell);
            }
            container.addView(rowLayout);
        }

        // 自定义 HEX 行
        TextView custom = new TextView(context);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(pad, pad, pad, pad);
        custom.setLayoutParams(clp);
        custom.setPadding(KeydroidxDimens.dp(context.getResources(), 8),
                KeydroidxDimens.dp(context.getResources(), 7),
                KeydroidxDimens.dp(context.getResources(), 8),
                KeydroidxDimens.dp(context.getResources(), 7));
        custom.setText("自定义（输入 HEX）   ›");
        custom.setTextColor(theme.textColor);
        KeydroidxFontManager.textSize(custom, 11);
        custom.setClickable(true);
        custom.setOnClickListener(v -> {
            dialog.dismiss();
            listener.onCustom();
        });
        container.addView(custom);

        // 底部说明
        TextView hint = new TextView(context);
        hint.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        hint.setPadding(KeydroidxDimens.dp(context.getResources(), 8),
                KeydroidxDimens.dp(context.getResources(), 3),
                KeydroidxDimens.dp(context.getResources(), 8),
                KeydroidxDimens.dp(context.getResources(), 6));
        hint.setText("当前：" + String.format(java.util.Locale.US, "%06X", currentColor & 0xFFFFFF));
        hint.setTextColor(theme.subTextColor);
        KeydroidxFontManager.textSize(hint, 9);
        container.addView(hint);

        int[] focus = {0};
        paintCells(context, cells, currentColor & 0xFFFFFF, focus[0], true);

        KeydroidxKeyBinding binding = new KeydroidxKeyBinding(context);
        int[] lastHandledKey = {KeyEvent.KEYCODE_UNKNOWN};
        int[] lastSeenDownKey = {KeyEvent.KEYCODE_UNKNOWN};
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) {
                // 配对 UP：吞掉
                if (keyCode == lastHandledKey[0]) {
                    lastHandledKey[0] = KeyEvent.KEYCODE_UNKNOWN;
                    lastSeenDownKey[0] = KeyEvent.KEYCODE_UNKNOWN;
                    return true;
                }
                boolean orphan = event.getRepeatCount() == 0 && keyCode != lastSeenDownKey[0];
                lastSeenDownKey[0] = KeyEvent.KEYCODE_UNKNOWN;
                if (!orphan) {
                    return true;
                }
                // 孤立 UP：窗口首个导航键/确认键的 DOWN 会被系统吞掉，用 UP 补一次按下
                KeydroidxLog.i(TAG, "色板弹窗：孤立 UP 补处理 " + KeydroidxKeyBinding.keyName(keyCode));
                lastHandledKey[0] = keyCode;
                return dispatchPaletteKey(dialog, cells, context, currentColor, focus, listener,
                        binding, new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
            }
            lastSeenDownKey[0] = keyCode;
            boolean handled = dispatchPaletteKey(dialog, cells, context, currentColor, focus,
                    listener, binding, event);
            if (handled) {
                lastHandledKey[0] = keyCode;
            }
            return handled;
        });

        // 同 KeydroidxOptionsDialog：Dialog 窗口的首个导航键会被触摸模式吞掉，show 后强制退出该状态
        dialog.setOnShowListener(d -> KeydroidxDialogFocus.forceNonTouchMode(dialog));
        dialog.show();
        KeydroidxLog.i(TAG, "色板弹窗已打开: " + title);
    }

    /**
     * 色板弹窗按键处理（DOWN 语义）：返回/选择/方向移动/自定义行。
     * 孤立 UP 会合成 DOWN 事件复用本方法。
     */
    private static boolean dispatchPaletteKey(Dialog dialog, View[] cells, Context context,
            int currentColor, int[] focus, Listener listener, KeydroidxKeyBinding binding,
            KeyEvent event) {
        int keyCode = event.getKeyCode();
        int action = binding.resolveAction(event);

        // 长按连发：只放行方向键（网格连续移动是预期行为）
        if (event.getRepeatCount() > 0) {
            if (action != KeydroidxKeyBinding.ACTION_UP
                    && action != KeydroidxKeyBinding.ACTION_DOWN
                    && action != KeydroidxKeyBinding.ACTION_LEFT
                    && action != KeydroidxKeyBinding.ACTION_RIGHT) {
                return true;
            }
        }

        if (keyCode == KeyEvent.KEYCODE_BACK
                || keyCode == KeyEvent.KEYCODE_SOFT_RIGHT
                || action == KeydroidxKeyBinding.ACTION_SOFT_RIGHT
                || action == KeydroidxKeyBinding.ACTION_HANGUP) {
            KeydroidxLog.i(TAG, "色板弹窗：返回");
            dialog.dismiss();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_SOFT_LEFT
                || keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER
                || action == KeydroidxKeyBinding.ACTION_SELECT
                || action == KeydroidxKeyBinding.ACTION_SOFT_LEFT) {
            pick(dialog, focus[0], listener);
            return true;
        }

        int dir = -1;
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP || action == KeydroidxKeyBinding.ACTION_UP) {
            dir = 0;
        } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN || action == KeydroidxKeyBinding.ACTION_DOWN) {
            dir = 1;
        } else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || action == KeydroidxKeyBinding.ACTION_LEFT) {
            dir = 2;
        } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || action == KeydroidxKeyBinding.ACTION_RIGHT) {
            dir = 3;
        }
        if (dir >= 0) {
            focus[0] = move(focus[0], dir);
            KeydroidxLog.d(TAG, "move dir=" + dir + " focus=" + focus[0]);
            paintCells(context, cells, currentColor & 0xFFFFFF, focus[0], true);
        }
        return true;
    }

    private static void pick(Dialog dialog, int index, Listener listener) {
        KeydroidxLog.i(TAG, "pick index=" + index
                + " color=" + String.format(java.util.Locale.US, "%06X", PRESET_COLORS[Math.min(index, PRESET_COLORS.length - 1)] & 0xFFFFFF));
        if (index == CUSTOM_INDEX) {
            dialog.dismiss();
            listener.onCustom();
        } else {
            dialog.dismiss();
            listener.onPick(PRESET_COLORS[index] & 0xFFFFFF);
        }
    }

    /** 方向键网格导航：4 列环绕；最后一行 DOWN 进「自定义」，自定义 UP 回网格最后一行。 */
    private static int move(int index, int dir) {
        if (index == CUSTOM_INDEX) {
            return dir == 0 ? 12 : CUSTOM_INDEX;
        }
        int row = index / 4;
        int col = index % 4;
        switch (dir) {
            case 0:
                if (row > 0) {
                    row--;
                }
                break;
            case 1:
                if (row < 3) {
                    row++;
                } else {
                    return CUSTOM_INDEX;
                }
                break;
            case 2:
                col = (col + 3) % 4;
                break;
            default:
                col = (col + 1) % 4;
                break;
        }
        return row * 4 + col;
    }

    private static void paintCells(Context context, View[] cells, int currentColor,
                                   int focusIndex, boolean hasFocus) {
        float density = context.getResources().getDisplayMetrics().density;
        for (int i = 0; i < cells.length; i++) {
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.RECTANGLE);
            // 必须补不透明 alpha：0xD0D0D0 直接 setColor 会被当作 alpha=0 全透明
            bg.setColor(PRESET_COLORS[i] | 0xFF000000);
            bg.setCornerRadius(3 * density);
            boolean isCurrent = (PRESET_COLORS[i] & 0xFFFFFF) == currentColor;
            boolean isFocus = hasFocus && i == focusIndex;
            if (isFocus) {
                bg.setStroke((int) (2.5f * density), 0xFF64B5F6);
            } else if (isCurrent) {
                bg.setStroke((int) (2f * density), 0xFFFFFFFF);
            } else {
                bg.setStroke(Math.max(1, (int) density), 0xFF666666);
            }
            cells[i].setBackground(bg);
        }
    }
}
