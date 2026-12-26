package hvn.api;
/**
 * The guest picture is stretched to the view, so both should have the same proportions. A machine starts with 1280x720, unless
 * IVmHost.startVmWithScreen() gives another size. Desktop systems follow a new resolution; text consoles and installers may not
 * show anything after it grows.
 */
parcelable VmDisplaySize {
    int viewWidth;
    int viewHeight;
    /** Resolution of the guest, 64 to 4096. Rounded down to a multiple of 8. */
    int guestWidth;
    int guestHeight;
    /** Reported to the guest as the physical size of its screen. */
    int guestDpi;
}
