package hvn.api;

import hvn.api.VmPort;

parcelable VmCreateParams {
    const int CPU_ONE = 0;
    /** As many virtual processors as the device has. */
    const int CPU_ALL = 1;
    const int NETWORK_NONE = 0;
    /** The network of the user who owns the machine, through the VPN if that user has one. No incoming connections except ports. */
    const int NETWORK_USER_VPN = 1;
    /** Reserved, ERR_UNSUPPORTED. */
    const int NETWORK_OTHER_USER_VPN = 2;
    /** Every TCP connection of the guest goes through an HTTP proxy (CONNECT); nothing goes past it. */
    const int NETWORK_PROXY = 3;
    const int DESKTOP_NONE = 0;
    /** Phosh, a desktop for phones. */
    const int DESKTOP_PHOSH = 1;
    /** Xfce, a light desktop for a mouse and a wide window. */
    const int DESKTOP_XFCE = 2;

    /** 1 to 64 characters, need not be unique. */
    String name;
    /** From 256 to half of the memory of the device. */
    int memoryMib;
    /** Only while cpuCount is 0. */
    int cpuMode = CPU_ONE;
    /** Multiple of 4096, at least 1 GiB for an empty disk, at most 256 GiB. */
    long diskSizeBytes;
    int networkMode = NETWORK_NONE;
    /** Only with NETWORK_PROXY, and required there. */
    @nullable String proxyHost;
    int proxyPort;
    /** Raw image (usually ISO) attached read-only next to the disk. Regular file opened for reading. createVm() only. */
    @nullable ParcelFileDescriptor installMediaFd;
    long installMediaSizeBytes;
    /**
     * Passed to cloud-init (NoCloud), so it works only in images that include it. The user gets sudo without a password, and
     * in systems with systemd the serial console signs the user in without one. No password is set.
     */
    @nullable String guestUser;
    /** One line, as in authorized_keys. Without guestUser goes to the default user of the image. */
    @nullable String sshPublicKey;
    @nullable String hostname;
    /** A screen with touch, keyboard and mouse, see IVmHost.openDisplay(). The serial console works either way. */
    boolean display;
    /** Sound of the guest is played by the device. */
    boolean speaker;
    /** The guest may record sound. Works only while the user allows the microphone to app.hvn.host. */
    boolean microphone;
    /**
     * A folder of the machine that both the guest and the user can write to. The user sees it as a place in Files, see
     * IVmHost.FILES_AUTHORITY; the guest mounts it as "mount -t virtiofs hvn DIRECTORY". With cloud-init and any of the three
     * fields above that is done at every boot, in /mnt/hvn. Deleted with the machine.
     */
    boolean sharedFolder;
    /**
     * Up to 8, with different host ports; needs a network. Any app of the user reaches them while the machine runs. The
     * machine does not start if one of the host ports is taken.
     */
    VmPort[] ports;
    /** A USB controller. Nothing is attached to it by itself, see IVmHost.attachUsbDevice(). */
    boolean usb;
    /**
     * Number of virtual processors, at most as many as the device has (Runtime.availableProcessors()). That many means the same
     * as CPU_ALL. 0: see cpuMode; in updateVm() a cpuMode equal to the current one then keeps the number. Since version 2;
     * version 1 ignores it.
     */
    int cpuCount;
    /**
     * A desktop that the guest downloads and installs at its first boot, showing the progress on the screen. For cloud images of
     * Debian; needs guestUser, display, NETWORK_USER_VPN and a disk of at least 8 GiB. Its scale fits the screen of the first
     * start, see IVmHost.startVmWithScreen(). In updateVm() DESKTOP_NONE keeps it; it cannot be changed. Since version 2; version 1
     * ignores it.
     */
    int desktop = DESKTOP_NONE;
}
