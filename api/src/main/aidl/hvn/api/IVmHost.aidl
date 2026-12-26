package hvn.api;

import hvn.api.HostUsbDevice;
import hvn.api.IVmHostCallback;
import hvn.api.VmConsole;
import hvn.api.VmCreateParams;
import hvn.api.VmDisplay;
import hvn.api.VmDisplayParams;
import hvn.api.VmDisplaySize;
import hvn.api.VmInfo;
import hvn.api.VmSnapshot;

/**
 * Virtual machines of the calling user.
 *
 * Bind to the service hvn.host.HvnHostService of the package app.hvn.host. The caller must hold the runtime permission
 * app.hvn.host.permission.MANAGE_VMS. Machines belong to the user, not to the app that created them: every client of the
 * same user sees all of them.
 *
 * Failures are reported as ServiceSpecificException with one of the ERR_ codes and an English message for logs.
 *
 * New methods are only added at the end. A service that does not know a method returns an empty reply, not an error, so
 * check getVersion() before calling anything newer than version 1.
 */
interface IVmHost {
    /** Version of this file. */
    const int VERSION = 2;

    /** See startVm(). */
    const String ACTION_START = "app.hvn.host.START";

    /**
     * DocumentsProvider with the shared folders, see VmCreateParams.sharedFolder. The root id of a folder is the id of its
     * machine: ACTION_VIEW of DocumentsContract.buildRootUri(FILES_AUTHORITY, vmId) opens it in Files.
     */
    const String FILES_AUTHORITY = "app.hvn.host.files";

    /** A parameter is out of range or two parameters contradict each other. */
    const int ERR_INVALID_ARGUMENT = 1;
    const int ERR_NOT_FOUND = 2;
    /** The machine is in a state that does not allow the call. See VmInfo.state. */
    const int ERR_BAD_STATE = 3;
    /** Too many machines, or too many snapshots or open consoles of one machine. */
    const int ERR_QUOTA = 4;
    const int ERR_NO_SPACE = 5;
    /** The device, the machine or its guest cannot do this. */
    const int ERR_UNSUPPORTED = 6;
    /** The image is damaged or has an unsupported format. */
    const int ERR_BAD_IMAGE = 7;
    /** The virtualization layer or the file system failed. */
    const int ERR_BACKEND = 8;
    const int ERR_CANCELLED = 9;

    /** Highest interface version the service supports. */
    int getVersion();

    /** All machines, oldest first. */
    List<VmInfo> listVms();

    VmInfo getVm(String vmId);

    /**
     * Creates a machine with an empty disk and returns its id. With params.installMediaFd the image is copied in the
     * background: the machine stays in STATE_IMPORTING until then.
     */
    String createVm(in VmCreateParams params);

    /**
     * Creates a machine from a ready disk image, raw or qcow2 (zlib compression, no backing file). qcow2 is converted to raw.
     * Copying goes on in the background, see STATE_IMPORTING and STATE_IMPORT_FAILED.
     *
     * @param params diskSizeBytes: 0 keeps the size of the image, a bigger value grows the disk.
     * @param image regular file opened for reading. It is read from the beginning; the caller may close its copy at once.
     */
    String importImage(in VmCreateParams params, in ParcelFileDescriptor image, long imageSizeBytes);

    /** Stops the import and deletes the machine. */
    void cancelImport(String vmId);

    /**
     * Starts a stopped machine. Returns before the guest boots; failures arrive as STATE_ERROR. May fail with ERR_BAD_STATE
     * when the caller is in the background. When the guest reboots, the machine goes through STATE_STARTING again by itself, unless
     * it has run for less than 15 seconds: a disk without a system would reboot forever.
     *
     * Right before the call, while the window of the caller is visible, call
     * startForegroundService(new Intent(ACTION_START).setComponent(...)) for this same service. Without it the machine works,
     * but Android mutes it as soon as the window of the client is gone, and gives it no microphone.
     *
     * A machine with a microphone hears silence until the user allows the microphone to app.hvn.host. To ask, open the activity
     * hvn.host.MicrophoneActivity of that package with startActivityForResult(): RESULT_OK means allowed. Takes effect at
     * the next start of a machine.
     */
    void startVm(String vmId);

    /**
     * force = true cuts the power: the guest may lose unsaved data.
     *
     * force = false asks the guest to shut down. The state changes to STATE_STOPPED only when the guest has done it, which
     * may never happen. ERR_UNSUPPORTED: the guest does not listen for the request. Guests set up through cloud-init (any of
     * guestUser, sshPublicKey, hostname) that run systemd do.
     */
    void stopVm(String vmId, boolean force);

    /** Freezes a running machine. Its memory stays occupied. */
    void pauseVm(String vmId);

    void resumeVm(String vmId);

    /**
     * Changes name, memory, processors, network, ports, display, speaker, microphone, shared folder and USB of a stopped machine; all
     * of them are set. A bigger diskSizeBytes grows the disk, 0 keeps it; the guest has to grow its partition itself, cloud-init
     * does. Other fields must be empty or equal to the current values. NETWORK_PROXY without an address keeps the current proxy.
     */
    void updateVm(String vmId, in VmCreateParams params);

    /** Deletes a stopped machine with its disk, snapshots and shared folder. */
    void deleteVm(String vmId);

    /**
     * Serial console of a running or paused machine: recent output, then live output; everything written to the stream is
     * typed to the guest. The stream ends when the machine is deleted or the client reads too slowly.
     *
     * Since version 2 also of a stopped one: what its guest printed last, for example why it did not boot. The service remembers
     * that while it lives; ERR_BAD_STATE: it does not.
     */
    VmConsole openConsole(String vmId);

    /**
     * TCP connection to a port of the running guest. Requires a network. A guest that refuses the connection is seen as the
     * end of the stream.
     */
    ParcelFileDescriptor connectGuestPort(String vmId, int port);

    /** Registered callbacks are dropped when the client process dies. */
    void registerCallback(IVmHostCallback callback);

    void unregisterCallback(IVmHostCallback callback);

    /**
     * Screen of a running or paused machine that has one. A machine has one open screen: opening it again, from any app,
     * closes the previous one. May take several seconds right after the start.
     */
    VmDisplay openDisplay(String vmId, in VmDisplayParams params);

    /** Snapshots of the disk, oldest first. One that is still being made is not there. */
    List<VmSnapshot> listSnapshots(String vmId);

    /**
     * Copies the disk of a stopped machine and returns the id of the snapshot. Copying goes on in the background, see
     * STATE_COPYING. A machine has up to 5 snapshots.
     */
    long takeSnapshot(String vmId);

    /** Replaces the disk with a copy of the snapshot, in the background. The present disk stays until the copy is ready. */
    void restoreSnapshot(String vmId, long snapshotId);

    void deleteSnapshot(String vmId, long snapshotId);

    /**
     * Writes the disk of a stopped machine as a qcow2 image, in the background. importImage() and QEMU read it.
     *
     * @param snapshotId 0: the present disk.
     * @param destination regular file opened for writing; what it had is lost once the call has succeeded. The caller may close
     * its copy at once. After a failure or cancelCopy() the file is empty; if the service dies meanwhile, it is incomplete.
     */
    void exportDisk(String vmId, long snapshotId, in ParcelFileDescriptor destination);

    /** Stops the copy. The machine and its disk stay as they were. Fails with ERR_BAD_STATE once the copy is complete. */
    void cancelCopy(String vmId);

    /** What is plugged into the device now. Android does not show hubs, ordinary keyboards and mice. */
    List<HostUsbDevice> listUsbDevices();

    /**
     * Gives a USB device to a running machine; Android and other machines cannot use it until it is taken back. Works only for
     * the user who is on the screen now. Cameras: ERR_UNSUPPORTED. May take several seconds.
     *
     * @param deviceName see HostUsbDevice.
     * @return false: Android is asking the user for permission, IVmHostCallback.onUsbPermission() follows.
     */
    boolean attachUsbDevice(String vmId, String deviceName);

    /**
     * Takes the device from the machine, together with its other devices of the same vendor and product. Android may see it
     * again only after it is plugged in anew.
     */
    void detachUsbDevice(String vmId, String deviceName);

    /**
     * startVm() with a screen of this size instead of 1280x720. Text consoles and installers may stay at the size they were
     * started with, so pass the size of the window that is going to show the machine. Ignored by a machine without a screen.
     */
    void startVmWithScreen(String vmId, in VmDisplaySize size);

    /** Deletes the install image of a stopped machine: once the system is installed, it only takes space. */
    void removeInstallMedia(String vmId);

    /** Space that the disk, the install image and the snapshots take on the device. The shared folder is not counted. */
    long getUsedBytes(String vmId);

    /**
     * Copies an install image, raw, to a stopped machine, in the background: see STATE_COPYING. It replaces the previous one,
     * which stays until the copy is ready. The machine then boots from it, whatever its disk has, until the guest itself
     * reboots or shuts down: that is how installers finish. An image given to createVm() is booted in the same way.
     *
     * @param image see importImage().
     */
    void attachInstallMedia(String vmId, in ParcelFileDescriptor image, long imageSizeBytes);

    /**
     * Creates a machine with a copy of the disk of a stopped one, in the background, and returns its id. Meanwhile the new machine
     * is in STATE_IMPORTING and the old one in STATE_COPYING; cancelImport() of the former and cancelCopy() of the latter both
     * stop the copy and delete the new machine. If it fails, the new one is in STATE_IMPORT_FAILED.
     *
     * To the guest it is the same machine: same host name, SSH keys and network card address. Settings are copied, except the
     * ports: two machines cannot listen on the same one. Snapshots, the install image and the shared folder are not copied.
     */
    String cloneVm(String vmId, String name);
}
