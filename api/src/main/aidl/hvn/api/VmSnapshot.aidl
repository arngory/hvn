package hvn.api;
/** Copy of the disk of one machine. Settings, memory and the shared folder are not in it. */
parcelable VmSnapshot {
    /** Also the time of creation, milliseconds since the epoch. */
    long snapshotId;
    /** Size of the disk the guest saw. */
    long diskSizeBytes;
    /** Space the copy takes on the device. */
    long usedBytes;
}
