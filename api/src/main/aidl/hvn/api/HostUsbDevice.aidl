package hvn.api;
/** A USB device plugged into the phone. */
parcelable HostUsbDevice {
    /** Changes every time the device is plugged in. */
    String deviceName;
    /** Manufacturer and product as the device names itself; untrusted text. */
    @nullable String label;
    int vendorId;
    int productId;
    /** vmId of the machine that has it now. */
    @nullable String attachedTo;
}
