package hvn.api;

import hvn.api.VmPort;

/** Snapshot of one machine. */
parcelable VmInfo {
    /** The image is being copied. cancelImport() is the only call allowed. */
    const int STATE_IMPORTING = 0;
    const int STATE_STOPPED = 1;
    /** The start is in progress. Only getVm() is useful until it ends. */
    const int STATE_STARTING = 2;
    const int STATE_RUNNING = 3;
    const int STATE_PAUSED = 4;
    const int STATE_STOPPING = 5;
    /** The last start failed, see lastErrorCode. The machine can be started, changed and deleted as a stopped one. */
    const int STATE_ERROR = 6;
    /** The image was not copied, see lastErrorCode. The machine has no disk; it can only be deleted. */
    const int STATE_IMPORT_FAILED = 7;

    /**
     * The disk of a stopped machine is being copied: a snapshot, its restoration or an export. cancelCopy() is the only call
     * allowed. STATE_STOPPED comes next; lastErrorCode tells whether the copy failed.
     */
    const int STATE_COPYING = 8;

    /** 32 hexadecimal digits, never reused. */
    String vmId;
    String name;
    /** One of STATE_. A client must accept values it does not know. */
    int state;
    int memoryMib;
    /** One of VmCreateParams.CPU_. */
    int cpuMode;
    /** Size of the disk the guest sees; it takes less space until filled. */
    long diskSizeBytes;
    /** One of VmCreateParams.NETWORK_. The proxy address is not returned. */
    int networkMode;
    /** 0: never ran or was powered off by stopVm(force=true); otherwise a VirtualMachineCallback.STOP_REASON_ value. */
    int lastStopReason;
    /** 0 or one of IVmHost.ERR_. */
    int lastErrorCode;
    /** English text for logs. */
    @nullable String lastErrorMessage;
    /** See VmCreateParams. */
    boolean display;
    boolean speaker;
    boolean microphone;
    boolean sharedFolder;
    boolean usb;
    VmPort[] ports;
}
