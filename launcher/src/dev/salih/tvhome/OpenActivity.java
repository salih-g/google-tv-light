package dev.salih.tvhome;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;

/**
 * Opens a continue-watching entry by id for the tablet: am start -n dev.salih.tvhome/.OpenActivity --es id <id>.
 * Shows nothing itself. Behind the DUMP permission, like the list.
 */
public final class OpenActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String id = getIntent().getStringExtra("id");
        boolean opened = false;
        for (Entry e : Continue.entries(this)) if (e.id().equals(id)) { opened = Continue.open(this, e); break; }
        if (!opened) Log.w("TvHomeContinue", "nothing to open for id " + id);
        finish();
    }
}
