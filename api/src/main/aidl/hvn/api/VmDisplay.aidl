package hvn.api;

import android.view.SurfaceControlViewHost.SurfacePackage;
import hvn.api.IVmDisplay;

parcelable VmDisplay {
    /** For SurfaceView.setChildSurfacePackage(). Fingers on it go to the guest without the caller. */
    SurfacePackage surface;
    IVmDisplay control;
}
