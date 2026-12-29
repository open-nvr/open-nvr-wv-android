package org.opennvr.android.tv;

import android.view.KeyEvent;
import android.view.View;

/** One full-screen page of the TV interface. {@link TvActivity} keeps them in a stack. */
abstract class Screen {
    final TvActivity tv;
    View view;
    /** What had focus when this screen was covered, to give it back on return. */
    View lastFocus;

    Screen(TvActivity tv) {
        this.tv = tv;
    }

    /** Builds the views, once. */
    abstract View create();

    /** The screen is on top and visible: start video, timers, loading. */
    void onShow() {
    }

    /** Covered by another screen, removed, or the app left the foreground: stop them. */
    void onHide() {
    }

    /** Every key event goes here first; true means it was used. */
    boolean onKey(KeyEvent event) {
        return false;
    }
}
