package hvn.api;
parcelable VmCreateParams {
    const int CPU_ONE = 0;
    const int CPU_ALL = 1;
    const int NETWORK_NONE = 0;
    const int NETWORK_USER_VPN = 1;
    const int NETWORK_OTHER_USER_VPN = 2;
    const int NETWORK_PROXY = 3;

    String name;
    int memoryMib;
    int cpuMode = CPU_ONE;
    long diskSizeBytes;
    int networkMode = NETWORK_NONE;
    @nullable String proxyHost;
    int proxyPort;
    @nullable ParcelFileDescriptor installMediaFd;
    long installMediaSizeBytes;
    @nullable String guestUser;
    @nullable String sshPublicKey;
    @nullable String hostname;
}
