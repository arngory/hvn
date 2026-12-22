package hvn.api;
parcelable VmInfo {
    const int STATE_IMPORTING = 0;
    const int STATE_STOPPED = 1;
    const int STATE_STARTING = 2;
    const int STATE_RUNNING = 3;
    const int STATE_PAUSED = 4;
    const int STATE_STOPPING = 5;
    const int STATE_ERROR = 6;

    String vmId;
    String name;
    int state;
    int memoryMib;
    int cpuMode;
    long diskSizeBytes;
    int networkMode;
    int lastStopReason;
    int lastErrorCode;
    @nullable String lastErrorMessage;
}
