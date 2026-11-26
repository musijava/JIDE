package com.jide.app.project;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CheckedTextView;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import com.jide.app.R;
import com.jide.app.ui.AppDialogs;

public final class MainPicker {

    public interface BuilderSource {
        AlertDialog.Builder builder();
    }

    public interface Callback {
        void onPicked(String main);
    }

    private MainPicker() { }

    /** 主线程调用 / Called on the main thread. */
    public static AlertDialog ask(Activity act, AlertDialog.Builder builder, List<String> mains,
            final Callback cb) {
        return ask(act, builder, mains, false, cb);
    }

    /**
     * forceAsk 只在存在候选时强制选择；不改变默认打包流程。
     * forceAsk forces the choice only when candidates exist and does not change the default
     * packaging flow.
     */
    public static AlertDialog ask(Activity act, AlertDialog.Builder builder, List<String> mains,
            boolean forceAsk, final Callback cb) {
        return ask(act, builder, mains, forceAsk, null, cb);
    }

    /**
     * 记住的条目只影响对话框初始勾选的行。
     * The remembered entry only affects the dialog's initial checked row.
     */
    public static AlertDialog ask(Activity act, AlertDialog.Builder builder, List<String> mains,
            boolean forceAsk, String rememberedMain, final Callback cb) {
        if (act.isFinishing() || act.isDestroyed()) {
            cb.onPicked("");
            return null;
        }
        String decided = forceAsk ? MainPick.resolveForRun(mains, null) : MainPick.resolve(mains);
        if (MainPick.ASK != decided) {
            cb.onPicked(decided);
            return null;
        }

        final String[] items = mains.toArray(new String[0]);
        final int checked = rememberedMain == null ? -1 : mains.indexOf(rememberedMain);
        final Context context = builder.getContext();
        final boolean dark = AppDialogs.isDark(context);
        final float density = context.getResources().getDisplayMetrics().density;
        ArrayAdapter<String> choices = new ArrayAdapter<String>(context,
                android.R.layout.simple_list_item_single_choice, items) {
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                CheckedTextView row = (CheckedTextView) super.getView(position, recycled, parent);
                row.setCheckMarkTintList(null);
                row.setCheckMarkDrawable(dark ? R.drawable.bg_compact_checkbox_dark
                        : R.drawable.bg_compact_checkbox);
                row.setTextColor(context.getResources().getColor(dark
                        ? R.color.database_table_text_dark : R.color.database_table_text));
                row.setTextSize(12);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinHeight(Math.round(36 * density));
                row.setPadding(Math.round(12 * density), Math.round(4 * density),
                        Math.round(12 * density), Math.round(4 * density));
                return row;
            }
        };
        final boolean[] settled = new boolean[1];
        final AlertDialog dialog = builder.setTitle(R.string.run_pick_main_title)
                .setSingleChoiceItems(choices, checked, (window, which) ->
                        ((AlertDialog) window).getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true))
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_ok, null)
                .create();
        View confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (confirm != null) confirm.setEnabled(checked >= 0);
        dialog.setOnShowListener(ignored -> {
            View button = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            button.setEnabled(dialog.getListView().getCheckedItemPosition() >= 0);
            button.setOnClickListener(view -> {
                if (settled[0] || !dialog.isShowing()) return;
                int which = dialog.getListView().getCheckedItemPosition();
                if (which < 0 || which >= items.length) return;
                settled[0] = true;
                dialog.dismiss();
                cb.onPicked(items[which]);
            });
        });
        dialog.setOnDismissListener(ignored -> {
            if (settled[0]) return;
            settled[0] = true;
            cb.onPicked("");
        });
        dialog.show();
        return dialog;
    }

    /**
     * 后台线程调用: 需要问就回主线程弹窗并等用户选完(界面已结束则直接返回取消)
     * Called on a background thread: when a choice is needed, show the dialog on the main
     * thread and wait for the user; a finished UI returns cancel immediately.
     */
    public static String pickBlocking(final Activity act, final BuilderSource source,
            final List<String> mains) throws InterruptedException {
        return pickBlocking(act, source, mains, false);
    }

    public static String pickBlocking(final Activity act, final BuilderSource source,
            final List<String> mains, final boolean forceAsk) throws InterruptedException {
        if (act.isFinishing()) return "";
        final String[] out = new String[1];
        final CountDownLatch latch = new CountDownLatch(1);
        act.runOnUiThread(new Runnable() {
            @Override public void run() {
                ask(act, source.builder(), mains, forceAsk, new Callback() {
                    @Override public void onPicked(String main) {
                        out[0] = main;
                        latch.countDown();
                    }
                });
            }
        });
        latch.await();
        return out[0] == null ? "" : out[0];
    }
}
