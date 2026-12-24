package hvn.api;

import android.window.InputTransferToken;
import hvn.api.VmDisplaySize;

/** Where the screen of a machine is shown. Sizes are in pixels. */
parcelable VmDisplayParams {
    /** AttachedSurfaceControl.getInputTransferToken() of the window that will show the surface. */
    InputTransferToken hostToken;
    /** Display.getDisplayId() of that window. */
    int displayId;
    VmDisplaySize size;
    /** Any binder of the caller: the screen is closed when it dies. */
    IBinder client;
}
