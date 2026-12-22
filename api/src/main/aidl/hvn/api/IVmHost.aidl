package hvn.api;

import hvn.api.IVmHostCallback;
import hvn.api.VmCreateParams;
import hvn.api.VmInfo;

interface IVmHost {
    const int ERR_INVALID_ARGUMENT = 1;
    const int ERR_NOT_FOUND = 2;
    const int ERR_BAD_STATE = 3;
    const int ERR_QUOTA = 4;
    const int ERR_NO_SPACE = 5;
    const int ERR_UNSUPPORTED = 6;
    const int ERR_BAD_IMAGE = 7;
    const int ERR_BACKEND = 8;
    const int ERR_CANCELLED = 9;

    List<VmInfo> listVms();
    VmInfo getVm(String vmId);
    String createVm(in VmCreateParams params);
    String importImage(in VmCreateParams params, in ParcelFileDescriptor image, long imageSizeBytes);
    void cancelImport(String vmId);
    void startVm(String vmId);
    void stopVm(String vmId, boolean force);
    void pauseVm(String vmId);
    void resumeVm(String vmId);
    void updateVm(String vmId, in VmCreateParams params);
    void deleteVm(String vmId);
    ParcelFileDescriptor openConsole(String vmId);
    ParcelFileDescriptor connectGuestPort(String vmId, int port);
    void registerCallback(IVmHostCallback callback);
    void unregisterCallback(IVmHostCallback callback);
}
