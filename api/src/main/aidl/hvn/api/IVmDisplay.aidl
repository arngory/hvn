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

    /**
     * Picture of the guest as it is now, without its mouse pointer: IVmDisplayCallback.onFrame() follows, before onClosed() of a
     * later close(). Nothing follows while the screen is of one colour: the guest has not drawn on it yet or has blanked it.
     * Since version 2.
     *
     * @param maxWidth 64 to 1024 pixels; the proportions are kept.
     */
    void requestFrame(int maxWidth);

    /**
     * Touch of a touchpad that the client draws next to the screen, in pixels of the device: the gestures of POINTER_TOUCHPAD.
     * Since version 2.
     */
    void sendTouchpad(in MotionEvent event);

    /** A mouse button that the client draws. @param button MotionEvent.BUTTON_PRIMARY, _SECONDARY or _TERTIARY. Since version 2. */
    void setMouseButton(int button, boolean down);
}
