package hvn.api;

parcelable VmConsole {
    /** Two-way socket. */
    ParcelFileDescriptor stream;

    /**
     * The first historyBytes bytes were printed before this call. A terminal must not answer the queries in them: the guest
     * would take the answer for typed text.
     */
    int historyBytes;
}
