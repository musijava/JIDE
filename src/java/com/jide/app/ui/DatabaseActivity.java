package com.jide.app.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

public final class DatabaseActivity extends Activity {
    public static final String EXTRA_OPEN_DATABASE = "com.jide.app.OPEN_DATABASE";
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent intent = new Intent(this, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
        finish();
    }
}
