package hvn.api;

import android.graphics.Bitmap;

/** Passed in VmDisplayParams. */
oneway interface IVmDisplayCallback {
    /** The screen is closed: by its owner, by the end of the machine or because it was opened again elsewhere. */
    void onClosed();

    /** See IVmDisplay.requestFrame(). */
    void onFrame(in Bitmap frame);
}
