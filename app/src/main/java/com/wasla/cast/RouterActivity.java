package com.wasla.cast;

import android.app.Activity;
import android.app.UiModeManager;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;

/** Picks this device's role: a TV opens the receiver screen, a phone opens the sender. */
public class RouterActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        boolean isTv = false;
        try {
            UiModeManager um = (UiModeManager) getSystemService(UI_MODE_SERVICE);
            isTv = um != null && um.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION;
        } catch (Exception ignored) {
        }
        if (!isTv) {
            isTv = !getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN);
        }
        startActivity(new Intent(this, isTv ? ReceiverActivity.class : MainActivity.class));
        finish();
    }
}
