package dev.salih.tvhome;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;

/**
 * For the tablet: opens a continue-watching entry by id (am start -n dev.salih.tvhome/.OpenActivity --es id <id>) or
 * switches to an input (--es input <id from /inputs>). An activity rather than a provider call, since Android lets an
 * app start another app's screen only from the front. Shows nothing itself. Behind the DUMP permission, like the list.
 */
public final class OpenActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String id = getIntent().getStringExtra("id"), input = getIntent().getStringExtra("input");
        if (input != null) {
            boolean switched;
            try { switched = Inputs.open(this, input); } catch (RuntimeException e) { switched = false; }
            if (!switched) Log.w("TvHomeInputs", "no input " + input);
        } else {
            boolean opened = false;
            for (Entry e : Continue.entries(this)) if (e.id().equals(id)) { opened = Continue.open(this, e); break; }
            if (!opened) Log.w("TvHomeContinue", "nothing to open for id " + id);
        }
        finish();
    }
}
