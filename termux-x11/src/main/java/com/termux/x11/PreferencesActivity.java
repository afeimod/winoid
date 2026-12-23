package com.termux.x11;

import android.os.Bundle;
import android.view.View;
import android.widget.FrameLayout;

/** Standalone entry for every upstream X11 preference screen. */
public final class PreferencesActivity extends LoriePreferences {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout content = new FrameLayout(this);
        content.setId(View.generateViewId());
        setContentView(content);
        setPreferenceViewId(content.getId());
        if (state == null) showFragment(new LoriePreferenceFragment());
    }
}
