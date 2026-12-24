package hvn.api;

import android.view.MotionEvent;
import hvn.api.VmDisplaySize;

/** An open screen, see IVmHost.openDisplay(). After close() or the end of the machine the calls do nothing. */
oneway interface IVmDisplay {
    /** A finger touches the guest screen. */
    const int POINTER_TOUCH = 0;
    /** A finger moves the mouse, as on a touchpad: tap, tap and drag, two fingers to scroll or to click the right button. */
    const int POINTER_TOUCHPAD = 1;

    void resize(in VmDisplaySize size);

    /** Only the touch screen of the phone is concerned. POINTER_TOUCH at first. */
    void setPointerMode(int mode);

    /** @param keyCode Linux key code (KEY_ in input-event-codes.h), the same as KeyEvent.getScanCode(). */
    void sendKey(int keyCode, boolean down);

    /** Event of a real mouse or touchpad received by View.onCapturedPointerEvent(). ACTION_CANCEL: the capture is lost. */
    void sendCapturedPointer(in MotionEvent event);

    /** The machine keeps running. */
    void close();
}
