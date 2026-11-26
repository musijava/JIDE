package com.jide.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;
import com.jide.app.R;
import com.jide.app.diagnostics.CrashReports;
import java.io.File;

final class CrashReportDialog {
    private final Activity owner;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final File filesDir;
    private AlertDialog dialog;
    private boolean checked;
    private boolean destroyed;
    private boolean resumed;
    private String waitingReport;

    CrashReportDialog(Activity owner) {
        this.owner = owner;
        filesDir = owner.getFilesDir();
    }

    void showPending(final boolean dark) {
        if (destroyed) return;
        resumed = true;
        if (waitingReport != null) {
            String report = waitingReport;
            waitingReport = null;
            show(report, dark);
        }
        if (checked) return;
        checked = true;
        new Thread(new Runnable() {
            @Override public void run() {
                final String report = CrashReports.readPending(filesDir);
                if (report == null) return;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (destroyed || owner.isFinishing() || owner.isDestroyed()) return;
                        if (resumed) show(report, dark);
                        else waitingReport = report;
                    }
                });
            }
        }, "jide-crash-report").start();
    }

    private void show(final String report, boolean dark) {
        dialog = AppDialogs.builder(owner, dark)
                .setTitle(R.string.crash_report_title)
                .setMessage(report)
                .setNeutralButton(R.string.crash_copy, null)
                .setPositiveButton(R.string.action_close, (which, button) -> acknowledge(report))
                .create();
        dialog.setOnCancelListener(ignored -> acknowledge(report));
        dialog.setOnShowListener(ignored -> {
            TextView message = (TextView) dialog.findViewById(android.R.id.message);
            if (message != null) message.setTextIsSelectable(true);
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> copy(report));
        });
        dialog.show();
    }

    private void copy(String report) {
        try {
            ClipboardManager clipboard = (ClipboardManager)
                    owner.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null) throw new IllegalStateException("clipboard unavailable");
            clipboard.setPrimaryClip(ClipData.newPlainText("JIDE crash", report));
            AppToast.show(owner, R.string.crash_copied, AppToast.LENGTH_SHORT);
        } catch (RuntimeException failure) {
            AppToast.show(owner, R.string.toast_copy_failed, AppToast.LENGTH_SHORT);
        }
    }

    private void acknowledge(final String report) {
        new Thread(new Runnable() {
            @Override public void run() { CrashReports.acknowledge(filesDir, report); }
        }, "jide-crash-acknowledge").start();
    }

    void pause() { resumed = false; }

    void close() {
        destroyed = true;
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }
}
