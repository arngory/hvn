package hvn.api;

import hvn.api.VmInfo;

/** Events arrive one at a time and in the order the changes happened. */
oneway interface IVmHostCallback {
    /** A machine was created or something in its VmInfo changed. */
    void onVmStateChanged(in VmInfo info);

    /** About twice a second in STATE_IMPORTING and STATE_COPYING. Conversion of qcow2 after the copy is not counted. */
    void onImportProgress(String vmId, long copiedBytes, long totalBytes);

    void onVmDeleted(String vmId);

    /** A USB device was plugged in, unplugged, attached to a machine or taken from it. See IVmHost.listUsbDevices(). */
    void onUsbDevicesChanged();

    /** The user has answered the question that attachUsbDevice() raised. If granted, call it again. */
    void onUsbPermission(String deviceName, boolean granted);
}
