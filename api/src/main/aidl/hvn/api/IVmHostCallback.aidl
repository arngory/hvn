package hvn.api;

import hvn.api.VmInfo;

oneway interface IVmHostCallback {
    void onVmStateChanged(in VmInfo info);
    void onImportProgress(String vmId, long copiedBytes, long totalBytes);
    void onVmDeleted(String vmId);
}
