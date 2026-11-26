package com.jide.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.method.HideReturnsTransformationMethod;
import android.text.method.PasswordTransformationMethod;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toolbar;
import com.jide.app.R;
import com.jide.app.database.DatabaseCatalog;
import com.jide.app.database.DatabaseDriverManager;
import com.jide.app.database.DatabaseEngine;
import com.jide.app.database.DatabaseProfile;
import com.jide.app.database.DatabaseDriverVersions;
import com.jide.app.database.DatabaseStore;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DatabaseConnectionDialog {
    public interface Listener {
        default void onSave(DatabaseProfile profile, String password, SaveCallback callback) {
            callback.complete(new IllegalStateException("数据库保存回调尚未初始化"));
        }
        default void onSave(DatabaseProfile profile, String password, boolean remember, SaveCallback callback) {
            onSave(profile, password, callback);
        }
        void onDismiss();
    }
    public interface SaveCallback { void complete(Throwable error); }
    private final Activity mActivity;
    private final boolean mDark;
    private final Listener mListener;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService mCancelWorker = Executors.newCachedThreadPool();
    private final Map<String,String> mPasswords = new HashMap<String,String>();
    private AlertDialog mEditor;
    private Form mForm, mImportForm;
    private DatabaseProfile mImportProfile;
    private boolean mBusy, mClosed;
    public static final int IMPORT_DRIVER = 131;

    public DatabaseConnectionDialog(Activity activity, boolean dark, DatabaseProfile profile,
            String password, Bundle draft, Listener listener) {
        this(activity, dark, profile, password, true, draft, listener);
    }
    /**
     * 为调用方保留该遗留参数; 保存连接时始终保留密码。
     * Retains the legacy parameter for callers; saving a connection always retains its password.
     */
    public DatabaseConnectionDialog(Activity activity, boolean dark, DatabaseProfile profile,
            String password, boolean remembered, Bundle draft, Listener listener) {
        mActivity = activity; mDark = dark; mListener = listener;
        if (profile != null && password != null) mPasswords.put(profile.id, password);
        mForm = new Form(profile, draft);
        if(draft!=null&&draft.getBoolean("import",false)) { mImportForm=mForm;mImportProfile=driverProfile(mForm); }
        final Form form = mForm;
        mEditor = AppDialogs.builder(dialogContext())
                .setTitle(profile == null ? R.string.database_connection_add_title : R.string.database_connection_edit_title)
                .setView(form.view).setPositiveButton(profile == null ? R.string.action_ok : R.string.action_save, null)
                .setNegativeButton(R.string.database_cancel, null).create();
        AppDialogs.prepare(mEditor,mActivity,mDark,600);
        mEditor.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface d) {
                mEditor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { save(); }
                });
            }
        });
        mEditor.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface d) { close(); mListener.onDismiss(); }
        });
        mEditor.setCanceledOnTouchOutside(false);
    }
    public void show() { mEditor.show(); }
    public Bundle saveState() { Bundle state=mForm.draft();state.putBoolean("import",mImportForm!=null);return state; }
    public void close() {
        if (mClosed) return;
        mClosed = true; mForm.close(); mPasswords.clear();
        mWorker.shutdownNow(); mCancelWorker.shutdown();
        if (mEditor.isShowing()) mEditor.dismiss();
        mHandler.removeCallbacksAndMessages(null);
    }
    private void save() {
        if (mBusy || mForm.testing) return;
        final DatabaseProfile profile;
        try { profile = mForm.profile(); } catch(Exception invalid) { showIncompleteInput(); return; }
        mBusy = true; mForm.editingEnabled(false); mEditor.setCancelable(false);
        mEditor.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
        mListener.onSave(profile, mForm.password.getText().toString(), true, new SaveCallback() {
            @Override public void complete(Throwable error) {
                if (mClosed) return;
                mBusy = false;
                if (error == null) { mEditor.dismiss(); return; }
                mForm.editingEnabled(true); mEditor.setCancelable(true);
                mEditor.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
                mForm.status.setText(errorText(error));
            }
        });
    }
    private int dp(int value) { return (int)(value*mActivity.getResources().getDisplayMetrics().density+.5f); }
    private int color(int light,int dark) { return mActivity.getResources().getColor(mDark?dark:light); }
    private String getString(int resource,Object...args) { return mActivity.getString(resource,args); }
    private Context dialogContext() { return AppDialogs.context(mActivity,mDark); }
    private static String errorText(Throwable error) { return error.getMessage()==null?error.toString():error.getMessage(); }
    private void showIncompleteInput() {
        mForm.status.setText("");
        AppToast.show(mActivity, R.string.database_connection_incomplete, AppToast.LENGTH_SHORT);
    }
    private void showConnectionError(Throwable error) {
        if(mClosed||mActivity.isFinishing()||mActivity.isDestroyed())return;
        AlertDialog dialog=AppDialogs.builder(mActivity,mDark).setMessage(errorText(error))
                .setPositiveButton(android.R.string.ok,null).show();
        TextView message=(TextView)dialog.findViewById(android.R.id.message);if(message!=null)message.setTextIsSelectable(true);
    }
    private void themeViews(View view) {
        if(view instanceof TextView) { ((TextView)view).setTextColor(color(R.color.settings_title,R.color.settings_title_dark)); ((TextView)view).setHintTextColor(color(R.color.input_hint,R.color.input_hint_dark)); }
        if(view instanceof Button && !(view instanceof CheckBox)) view.setBackgroundResource(mDark?R.drawable.bg_app_dialog_button_dark:R.drawable.bg_app_dialog_button);
        else if(view instanceof EditText) view.setBackgroundResource(mDark?R.drawable.bg_app_dialog_input_dark:R.drawable.bg_app_dialog_input);
        if(view instanceof CheckBox) ((CheckBox)view).setButtonTintList(ColorStateList.valueOf(color(R.color.icon_action,R.color.icon_action_dark)));
        if(view instanceof ViewGroup) for(int i=0;i<((ViewGroup)view).getChildCount();i++) themeViews(((ViewGroup)view).getChildAt(i));
    }
    private void chooseDriverFile(Form form) {
        if (mBusy || form.testing) return;
        try { mImportProfile = driverProfile(form); }
        catch (Exception invalid) { form.status.setText(errorText(invalid)); return; }
        mImportForm = form;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.setType("*/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        try { mActivity.startActivityForResult(intent, IMPORT_DRIVER); }
        catch (android.content.ActivityNotFoundException missing) {
            mImportForm = null; mImportProfile = null; form.status.setText(R.string.database_picker_missing);
        }
    }

    private DatabaseProfile driverProfile(Form form) {
        return new DatabaseProfile(form.id, form.type.displayName + " JDBC", form.type,
                form.driverVersion, "localhost", form.type.defaultPort, "", "", false);
    }

    public boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != IMPORT_DRIVER) return false;
        final Form form = mImportForm;
        final DatabaseProfile profile = mImportProfile;
        mImportForm = null; mImportProfile = null;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null || form == null || form.closed || mClosed)
            return true;
        importDriverResult(form, profile, data.getData());
        return true;
    }

    private void importDriverResult(final Form form, final DatabaseProfile profile, final Uri uri) {
        if (form == null || form.closed || profile == null || uri == null) return;
        final int token = ++form.generation;
        form.cancelling = false; form.cancelFinished = false; form.pendingCompletion = null;
        form.testingControls(true); form.status.setText(R.string.database_loading);
        mWorker.execute(new Runnable() {
            @Override public void run() {
                Throwable failure = null;
                try {
                    form.beginTask();
                    form.drivers.importDriver(profile, mActivity.getContentResolver().openInputStream(uri), new DatabaseEngine.Progress() {
                        @Override public void onProgress(final String message) {
                            mHandler.post(new Runnable() {
                                @Override public void run() {
                                    if (!mClosed && !form.closed && token == form.generation && !form.cancelling)
                                        form.status.setText(message);
                                }
                            });
                        }
                    });
                } catch (Throwable error) { failure = error; }
                finally { form.endTask(); }
                final Throwable error = failure;
                mHandler.post(new Runnable() {
                    @Override public void run() {
                        if (mClosed || form.closed || token != form.generation) return;
                        form.deliver(new Runnable() {
                            @Override public void run() {
                                boolean cancelled = form.cancelling;
                                form.cancelling = false; form.testingControls(false);
                                form.status.setText(cancelled && error != null ? getString(R.string.database_cancelled)
                                        : error != null ? errorText(error)
                                        : getString(R.string.database_driver_imported, profile.type.displayName, profile.driverVersion));
                            }
                        });
                    }
                });
            }
        });
    }

    private final class Form {
        final View view;
        final EditText name, host, port, database, user, password;
        final Button typeButton, driverButton, testButton, importButton;
        final ImageButton passwordVisibility;
        final CheckBox tls;
        final TextView status;
        final DatabaseDriverManager drivers = new DatabaseDriverManager(mActivity);
        final DatabaseEngine engine;
        final String id;
        DatabaseCatalog.Type type;
        String driverVersion;
        boolean testing, cancelling, closed, passwordVisible;
        final Object taskLock=new Object();
        Thread taskThread;
        boolean cancelFinished;
        Runnable pendingCompletion;
        int generation;

        Form(DatabaseProfile original, Bundle draft) {
            view = LayoutInflater.from(dialogContext()).inflate(R.layout.dialog_database_connection, null, false);
            name = (EditText) view.findViewById(R.id.database_form_name);
            host = (EditText) view.findViewById(R.id.database_form_host);
            port = (EditText) view.findViewById(R.id.database_form_port);
            database = (EditText) view.findViewById(R.id.database_form_catalog);
            user = (EditText) view.findViewById(R.id.database_form_user);
            password = (EditText) view.findViewById(R.id.database_form_password);
            passwordVisibility = (ImageButton) view.findViewById(R.id.database_form_password_visibility);
            typeButton = (Button) view.findViewById(R.id.database_form_type);
            driverButton = (Button) view.findViewById(R.id.database_form_driver);
            testButton = (Button) view.findViewById(R.id.database_form_test);
            importButton = (Button) view.findViewById(R.id.database_form_import);
            password.setSaveEnabled(false);
            tls = (CheckBox) view.findViewById(R.id.database_form_tls);
            android.view.ViewGroup.MarginLayoutParams tlsSize =
                    (android.view.ViewGroup.MarginLayoutParams) tls.getLayoutParams();
            tlsSize.topMargin += dp(4);
            tls.setLayoutParams(tlsSize);
            status = (TextView) view.findViewById(R.id.database_form_status);
            id = draft != null ? draft.getString("id", DatabaseProfile.newId())
                    : original == null ? DatabaseProfile.newId() : original.id;
            type = original == null ? DatabaseCatalog.Type.MYSQL : original.type;
            driverVersion = original == null ? type.defaultDriverVersion : original.driverVersion;
            name.setText(original == null ? "" : original.name);
            host.setText(original == null ? "localhost" : original.host);
            port.setText(String.valueOf(original == null ? type.defaultPort : original.port));
            database.setText(original == null ? "" : original.database);
            user.setText(original == null ? "root" : original.user);
            password.setText(original == null ? "" : mPasswords.get(original.id));
            tls.setChecked(original != null && original.tls);
            if (draft != null) {
                try { type = DatabaseCatalog.Type.valueOf(draft.getString("type", "MYSQL")); }
                catch (IllegalArgumentException ignored) { type = DatabaseCatalog.Type.MYSQL; }
                driverVersion = draft.getString("driver", type.defaultDriverVersion);
                name.setText(draft.getString("name", "")); host.setText(draft.getString("host", "localhost"));
                port.setText(draft.getString("port", String.valueOf(type.defaultPort)));
                database.setText(draft.getString("database", "")); user.setText(draft.getString("user", "root"));
                tls.setChecked(draft.getBoolean("tls", false));
            }
            themeViews(view);
            view.findViewById(R.id.database_form_password_box).setBackgroundResource(
                    mDark ? R.drawable.bg_app_dialog_input_dark : R.drawable.bg_app_dialog_input);
            password.setBackground(null);
            password.setPadding(dp(8), dp(4), dp(32), dp(4));
            password.setTransformationMethod(PasswordTransformationMethod.getInstance());
            passwordVisibility.setBackgroundResource(mDark ? R.drawable.bg_icon_button_dark : R.drawable.bg_icon_button);
            passwordVisibility.setColorFilter(color(R.color.icon_action, R.color.icon_action_dark));
            passwordVisibility.setPadding(dp(9), dp(9), dp(9), dp(9));
            passwordVisibility.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { togglePasswordVisibility(); }
            });
            updateVersions();
            engine = new DatabaseEngine(drivers, new DatabaseEngine.Progress() {
                @Override public void onProgress(final String message) {
                    final int token = generation;
                    mHandler.post(new Runnable() {
                        @Override public void run() {
                            if (!mClosed && !closed && testing && !cancelling && token == generation) status.setText(message);
                        }
                    });
                }
            });
            typeButton.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { chooseType(); }
            });
            driverButton.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { chooseVersion(); }
            });
            importButton.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { chooseDriverFile(Form.this); }
            });
            testButton.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { if (testing) cancelTest(); else test(); }
            });
        }

        DatabaseProfile profile() {
            return new DatabaseProfile(id, name.getText().toString().trim(), type, driverVersion,
                    host.getText().toString().trim(), Integer.parseInt(port.getText().toString().trim()),
                    database.getText().toString().trim(), user.getText().toString(), tls.isChecked());
        }

        void togglePasswordVisibility() {
            if (closed || !password.isEnabled()) return;
            int start = password.getSelectionStart(), end = password.getSelectionEnd();
            passwordVisible = !passwordVisible;
            password.setTransformationMethod(passwordVisible ? HideReturnsTransformationMethod.getInstance()
                    : PasswordTransformationMethod.getInstance());
            password.setSelection(Math.max(0, Math.min(start, password.length())),
                    Math.max(0, Math.min(end, password.length())));
            passwordVisibility.setImageResource(passwordVisible ? R.drawable.git_ic_visibility_off : R.drawable.git_ic_visibility);
            passwordVisibility.setContentDescription(getString(passwordVisible
                    ? R.string.database_password_hide : R.string.database_password_show));
        }

        Bundle draft() {
            Bundle draft = new Bundle();
            draft.putString("id", id); draft.putString("type", type.name());
            draft.putString("driver", driverVersion);
            draft.putString("name", name.getText().toString()); draft.putString("host", host.getText().toString());
            draft.putString("port", port.getText().toString()); draft.putString("database", database.getText().toString());
            draft.putString("user", user.getText().toString()); draft.putBoolean("tls", tls.isChecked());
            return draft;
        }

        void updateVersions() {
            typeButton.setText(type.displayName); driverButton.setText(driverVersion);
        }

        void chooseType() {
            final DatabaseCatalog.Type[] types = DatabaseCatalog.Type.values();
            String[] names = new String[types.length];
            int selected = 0;
            for (int i = 0; i < types.length; i++) { names[i] = types[i].displayName; if (types[i] == type) selected = i; }
            AppDialogs.builder(dialogContext()).setTitle(R.string.database_type)
                    .setSingleChoiceItems(names, selected, new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int which) {
                            if (type != types[which]) {
                                type = types[which]; driverVersion = type.defaultDriverVersion;
                                updateVersions(); status.setText("");
                            }
                            d.dismiss();
                        }
                    }).setNegativeButton(R.string.database_cancel, null).show();
        }

        void chooseVersion() {
            List<String> preset = DatabaseCatalog.driverVersions(type);
            showVersions(preset);
        }

        void showVersions(List<String> preset) {
            final List<String> versions = new ArrayList<String>(preset);
            String current = driverVersion;
            if (!versions.contains(current)) versions.add(current);
            String[] items = new String[versions.size() + 2];
            for (int i = 0; i < versions.size(); i++) items[i] = versions.get(i);
            items[versions.size()] = getString(R.string.database_custom_version);
            items[versions.size()+1] = getString(R.string.database_workspace_all_versions);
            AppDialogs.builder(dialogContext())
                    .setTitle(R.string.database_driver_version)
                    .setSingleChoiceItems(items, versions.indexOf(current), new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int which) {
                            d.dismiss();
                            if (which == versions.size()) { customVersion(); return; }
                            if (which == versions.size()+1) { fetchVersions(); return; }
                            driverVersion = versions.get(which);
                            updateVersions(); status.setText("");
                        }
                    }).setNegativeButton(R.string.database_cancel, null).show();
        }

        void fetchVersions() {
            final DatabaseCatalog.Type requested=type;
            final int token=++generation;
            cancelling=false;cancelFinished=false;pendingCompletion=null;
            testingControls(true);status.setText(R.string.database_workspace_fetching_versions);
            mWorker.execute(()->{
                List<String> versions=null;Throwable failure=null;
                try{beginTask();versions=DatabaseDriverVersions.fetch(requested);}catch(Throwable error){failure=error;}
                finally{endTask();}
                final List<String> values=versions;final Throwable error=failure;
                mHandler.post(()->{
                    if(mClosed||closed||token!=generation)return;
                    deliver(()->{
                        boolean cancelled=cancelling;cancelling=false;testingControls(false);
                        if(cancelled){status.setText(R.string.database_cancelled);return;}
                        if(error!=null){status.setText(errorText(error));return;}
                        status.setText(getString(R.string.database_workspace_version_count,values.size()));showVersions(values);
                    });
                });
            });
        }

        void customVersion() {
            final EditText input = new EditText(dialogContext());
            input.setSingleLine(true); input.setHint(R.string.database_version_value);
            input.setText(driverVersion);
            input.setPadding(dp(8), dp(4), dp(8), dp(4));
            input.setMinHeight(dp(34));input.setMinimumHeight(dp(34));
            LinearLayout form = new LinearLayout(dialogContext());
            form.setPadding(dp(12), dp(4), dp(12), dp(4));
            form.addView(input, new LinearLayout.LayoutParams(-1, -2));
            final AlertDialog dialog = AppDialogs.builder(dialogContext())
                    .setTitle(R.string.database_custom_version).setView(form)
                    .setNegativeButton(R.string.database_cancel, null).setPositiveButton(android.R.string.ok, null).create();
            dialog.setOnShowListener(new DialogInterface.OnShowListener() {
                @Override public void onShow(DialogInterface d) {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            String version = input.getText().toString().trim();
                            try {
                                version = DatabaseCatalog.validateDriverVersion(version);
                                if (type == DatabaseCatalog.Type.MYSQL) DatabaseCatalog.legacyMysqlCoordinates(version);
                            } catch (IllegalArgumentException invalid) { input.setError(errorText(invalid)); return; }
                            driverVersion = version;
                            updateVersions(); status.setText(""); dialog.dismiss();
                        }
                    });
                }
            });
            dialog.show();
        }

        void testingControls(boolean busy) {
            testing = busy;
            editingEnabled(!busy);
            testButton.setText(busy ? R.string.database_cancel : R.string.database_test);
            testButton.setEnabled(!cancelling);
            view.findViewById(R.id.database_form_progress).setVisibility(busy ? View.VISIBLE : View.GONE);
        }

        void editingEnabled(boolean enabled) {
            boolean busy = !enabled;
            name.setEnabled(!busy); host.setEnabled(!busy); port.setEnabled(!busy); database.setEnabled(!busy);
            user.setEnabled(!busy); password.setEnabled(!busy); tls.setEnabled(!busy);
            passwordVisibility.setEnabled(!busy); passwordVisibility.setAlpha(busy ? .4f : 1f);
            typeButton.setEnabled(!busy); driverButton.setEnabled(!busy); importButton.setEnabled(!busy);
            testButton.setEnabled(!busy);
            if (mEditor != null) mEditor.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!busy);
        }

        void test() {
            final DatabaseProfile profile;
            try { profile = profile(); } catch (Exception invalid) {
                showIncompleteInput(); return;
            }
            final String value = password.getText().toString();
            final int token = ++generation;
            cancelling = false; cancelFinished = false; pendingCompletion = null;
            testingControls(true); status.setText(R.string.database_loading);
            mWorker.execute(new Runnable() {
                @Override public void run() {
                    DatabaseEngine.ConnectionInfo info = null;
                    Throwable failure = null;
                    try { beginTask();info = engine.testConnection(profile, value); } catch (Throwable error) { failure = error; }
                    finally { endTask(); }
                    final DatabaseEngine.ConnectionInfo result = info;
                    final Throwable error = failure;
                    mHandler.post(new Runnable() {
                        @Override public void run() {
                            if (mClosed || closed || token != generation) return;
                            deliver(new Runnable() {
                                @Override public void run() {
                                    boolean cancelled = cancelling; cancelling = false; testingControls(false);
                                    if (cancelled) status.setText(R.string.database_cancelled);
                                    else if (error != null) { status.setText(R.string.database_failed); showConnectionError(error); }
                                    else status.setText(getString(R.string.database_test_passed, result.productName, result.productVersion,
                                            result.driverName, result.driverVersion));
                                }
                            });
                        }
                    });
                }
            });
        }

        void cancelTest() {
            if (!testing || cancelling) return;
            cancelling = true; testingControls(true); status.setText(R.string.database_cancelling);
            cancelFinished = false;
            final int token = generation;
            mCancelWorker.execute(new Runnable() {
                @Override public void run() {
                    try { synchronized(taskLock){if(taskThread!=null)taskThread.interrupt();engine.cancel(); drivers.cancel();} }
                    finally {
                        mHandler.post(new Runnable() {
                            @Override public void run() {
                                if (mClosed || closed || token != generation) return;
                                cancelFinished = true;
                                Runnable pending = pendingCompletion; pendingCompletion = null;
                                if (pending != null) pending.run();
                            }
                        });
                    }
                }
            });
        }

        void deliver(Runnable completion) {
            if (closed || mClosed) return;
            if (cancelling && !cancelFinished) pendingCompletion = completion;
            else completion.run();
        }

        void beginTask() throws java.sql.SQLException {
            synchronized(taskLock){if(closed||cancelling)throw new java.sql.SQLException(getString(R.string.database_cancelled));taskThread=Thread.currentThread();}
        }
        void endTask() {
            synchronized(taskLock){taskThread=null;if(cancelling)Thread.interrupted();}
        }

        void close() {
            if (closed) return;
            closed = true; ++generation;
            password.setText("");
            mCancelWorker.execute(new Runnable() {
                @Override public void run() { drivers.cancel(); engine.cancel(); engine.close(); }
            });
        }
    }
}
