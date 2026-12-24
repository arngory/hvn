package hvn.api;

/** A TCP port of the guest that apps on the device reach at 127.0.0.1:hostPort. */
parcelable VmPort {
    /** From 1024. */
    int hostPort;
    int guestPort;
}
