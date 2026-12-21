package com.wa.mods.capture;

import android.util.Log;

/**
 * Optional mirror of every event to logcat under the WaTrace tag.
 */
final class LogcatSink implements WaTraceSink {
    private static final int MAX_LINE = 3800;

    @Override
    public void write(WaTraceEvent event, String line) {
        for (int i = 0; i < line.length(); i += MAX_LINE) {
            Log.i("WaTrace", line.substring(i, Math.min(line.length(), i + MAX_LINE)));
        }
    }
}
