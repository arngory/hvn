package hvn.terminal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.Region
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import hvn.api.IVmDisplay
import hvn.api.IVmDisplayCallback
import hvn.api.VmDisplay
import hvn.api.VmDisplayParams
import hvn.api.VmDisplaySize

/**
 * Экран гостя. Картинку рисует и касания принимает окно службы, вложенное в [surface]; отсюда гостю уходят клавиши, мышь и
 * размеры.
 */
class ScreenView(context: Context) : ViewGroup(context), Typist {
    private val surface = SurfaceView(context)
    private var screen: VmDisplay? = null
    private var guest = Picture.DEFAULT
    private var told: Rect? = null

    /** Для службы: пока он жив, жив и экран. Свой у каждого открытия: известие о прежнем экране может опоздать. */
    private inner class Token : IVmDisplayCallback.Stub() {
        override fun onFrame(frame: Bitmap) = this@ScreenView.onFrame(frame)

        override fun onClosed() {
            post {
                if (token !== this) return@post
                token = null
                if (screen == null) return@post                     // ещё открывается: остальное сделает show()
                drop()
                this@ScreenView.onClosed()
            }
        }
    }

    private var token: Token? = null

    /** Экран закрыла служба. */
    var onClosed: () -> Unit = {}

    /** Последний кадр: приходит в потоке Binder уже после [drop]. */
    var onFrame: (Bitmap) -> Unit = {}

    /** Служба умеет отдавать кадр. */
    var framed = false

    /** Вид готов показать экран. */
    var onReady: () -> Unit = {}
    val ready get() = isAttachedToWindow && !isLayoutRequested && surface.width > 0 && rootSurfaceControl != null
    val shown get() = screen != null

    /** Разрешение гостя; null — следует за окном. */
    var fixed: Picture? = Picture.DEFAULT
        set(size) {
            field = size
            settle.run()
        }

    /** Окно временно маленькое (картинка в картинке): разрешение гостя не трогать. */
    var small = false
        set(on) {
            field = on
            if (!on) settleSoon()                                   // окно могло вырасти раньше, чем пришло это известие
        }

    private fun wanted(width: Int, height: Int) =
        fixed ?: if (small || width == 0 || height == 0) guest else Picture.guest(width, height, density)

    private val density get() = resources.displayMetrics.density

    private val settle = Runnable {
        val wanted = wanted(width, height)
        if (wanted == guest) return@Runnable
        guest = wanted
        requestLayout()
    }

    /** Поворот, клавиатура и раскрытие телефона меняют размер в несколько шагов. */
    private fun settleSoon() {
        removeCallbacks(settle)
        postDelayed(settle, SETTLE_MS)
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        addView(surface)
        requestUnbufferedDispatch(InputDevice.SOURCE_ANY)
    }

    // ---- картинка ----

    fun params() = VmDisplayParams().apply {
        hostToken = rootSurfaceControl!!.inputTransferToken
        displayId = display.displayId
        size = size()
        client = Token().also { token = it }
    }

    fun show(opened: VmDisplay) {
        if (token == null) {                                        // закрыт раньше, чем показан
            close(opened)
            return onClosed()
        }
        screen = opened
        told = null
        surface.setChildSurfacePackage(opened.surface)
        tellSize()                                                  // пока экран открывался, окно могло измениться
        openHole()
    }

    fun drop() {
        captureOnFocus = false
        val old = screen ?: return
        pressed.release()
        if (hasPointerCapture()) releasePointerCapture()            // без экрана мышь осталась бы ничьей: ни у гостя, ни у телефона
        if (framed) tell { it.requestFrame(FRAME_WIDTH) }
        screen = null
        token = null
        close(old)
        openHole()
    }

    fun setTouchpad(on: Boolean) = tell { it.setPointerMode(if (on) IVmDisplay.POINTER_TOUCHPAD else IVmDisplay.POINTER_TOUCH) }

    val picture get() = guest

    /** Место картинки в окне. */
    fun pictureRect() = Rect().also(surface::getGlobalVisibleRect)

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        val h = MeasureSpec.getSize(heightSpec)
        setMeasuredDimension(w, h)
        if (screen == null) guest = wanted(w, h)                    // открыть сразу с нужным разрешением
        val place = if (w == 0 || h == 0) Picture(0, 0) else Picture.inside(w, h, guest)
        surface.measure(MeasureSpec.makeMeasureSpec(place.width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(place.height, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val x = (r - l - surface.measuredWidth) / 2
        val y = (b - t - surface.measuredHeight) / 2
        surface.layout(x, y, x + surface.measuredWidth, y + surface.measuredHeight)
        tellSize()
        if (screen == null && surface.width > 0) post { if (ready) onReady() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) = settleSoon()

    private fun size() = VmDisplaySize().apply {
        viewWidth = surface.width
        viewHeight = surface.height
        guestWidth = guest.width
        guestHeight = guest.height
        guestDpi = if (fixed != null) Picture.DPI else Picture.dpi(density)
    }

    private fun tellSize() {
        if (screen == null || surface.width == 0 || surface.height == 0) return
        val now = Rect(surface.width, surface.height, guest.width, guest.height)
        if (now == told) return
        told = now
        tell { it.resize(size()) }
    }

    private fun tell(call: (IVmDisplay) -> Unit) {
        try {
            call(screen?.control ?: return)
        } catch (e: RemoteException) {
            Log.i(TAG, "display", e)                                // служба умерла: об этом скажет список ВМ
        }
    }

    // ---- касания ----

    /** То, что нарисовано поверх картинки и берёт касания само. */
    var over: List<View> = emptyList()
    private var hole: Region? = null
    private val layoutDone = ViewTreeObserver.OnGlobalLayoutListener(::openHole)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnGlobalLayoutListener(layoutDone)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnGlobalLayoutListener(layoutDone)
        super.onDetachedFromWindow()
    }

    /** Окно службы лежит под нашим и получает только те касания, которых наше не берёт. */
    private fun openHole() {
        val root = rootSurfaceControl ?: return
        val next = if (screen == null) null else touchable(rootView, surface, over)
        if (next == hole) return
        hole = next
        root.setTouchableRegion(next)
    }

    /** Тачпад рядом с экраном: касания с него. */
    fun moveMouse(event: MotionEvent) = tell { it.sendTouchpad(event) }

    /** [button] — MotionEvent.BUTTON_. */
    fun mouseButton(button: Int, down: Boolean) = tell { it.setMouseButton(button, down) }

    // ---- клавиатура ----

    private val pressed = Pressed({ code, down -> tell { it.sendKey(code, down) } }) { onModifiersUsed() }

    /** Кнопки-модификаторы отпущены. */
    var onModifiersUsed: () -> Unit = {}

    private var typing: Typing? = null

    override val modifierHeld get() = pressed.modifier

    fun arm(modifier: Int, on: Boolean) {
        typing?.finishWord()
        pressed.arm(modifier, on)
    }

    fun disarm() = pressed.disarm()

    override fun press(key: Key) {
        typing?.finishWord()
        pressed.stroke(Stroke(GuestKeys.code(key), false))
    }

    /** Все клавиши сразу, например Ctrl+Alt+Del; числа — коды Linux. */
    fun chord(vararg codes: Int) {
        typing?.finishWord()
        pressed.chord(*codes)
    }

    override fun erase(count: Int) = repeat(count) { pressed.stroke(Stroke(GuestKeys.code(Key.BACKSPACE), false)) }

    override fun typed(text: CharSequence) = GuestKeys.strokes(text).forEach(pressed::stroke)

    override fun onKeyDown(code: Int, event: KeyEvent): Boolean {
        if (event.isSystem) return super.onKeyDown(code, event)
        if (hasPointerCapture() && event.isCtrlPressed && event.isAltPressed) releasePointerCapture()
        val scan = event.scanCode
        if (scan != 0) {
            // Повторяет удержанную клавишу сам гость.
            if (event.repeatCount == 0) pressed.down(scan)
            return true
        }
        // Клавиша от экранной клавиатуры.
        Typing.KEYS[code]?.let {
            press(it)
            return true
        }
        val c = event.unicodeChar
        if (c == 0 || c and KeyCharacterMap.COMBINING_ACCENT != 0) return super.onKeyDown(code, event)
        typing?.finishWord()
        typed(String(Character.toChars(c)))
        return true
    }

    override fun onKeyUp(code: Int, event: KeyEvent): Boolean {
        if (event.isSystem) return super.onKeyUp(code, event)
        pressed.up(event.scanCode)
        return true
    }

    /** Отпускание клавиши, нажатой здесь, могло достаться другому окну. */
    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (!focused) return pressed.release()
        if (!captureOnFocus) return
        captureOnFocus = false
        requestPointerCapture()
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(info: EditorInfo): InputConnection {
        Typing.describe(info)
        return Typing(this, this).also { typing = it }
    }

    fun showKeyboard() {
        requestFocus()
        context.getSystemService(InputMethodManager::class.java)!!.showSoftInput(this, 0)
    }

    // ---- мышь ----

    private var captureOnFocus = false
    var onMouseCaptured: () -> Unit = {}

    /** Окну без фокуса Android мышь не отдаёт, а при выборе в меню фокус ещё у меню. */
    fun captureMouse() {
        requestFocus()
        if (hasWindowFocus()) requestPointerCapture() else captureOnFocus = true
    }

    override fun onCapturedPointerEvent(event: MotionEvent): Boolean {
        tell { it.sendCapturedPointer(event) }
        return true
    }

    override fun onPointerCaptureChange(captured: Boolean) {
        super.onPointerCaptureChange(captured)
        if (captured) return onMouseCaptured()
        val now = SystemClock.uptimeMillis()
        val lost = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        tell { it.sendCapturedPointer(lost) }
        lost.recycle()
    }

    companion object {
        private const val TAG = "Hvn"
        private const val SETTLE_MS = 300L
        private const val FRAME_WIDTH = 720

        fun close(display: VmDisplay) {
            try {
                display.control.close()
            } catch (_: RemoteException) {
                // служба умерла, а с ней и экран
            }
            display.surface.release()
        }

        private fun place(v: View): Rect {
            val at = IntArray(2)
            v.getLocationInWindow(at)
            return Rect(at[0], at[1], at[0] + v.width, at[1] + v.height)
        }

        /** Всё окно [root], кроме картинки, и то, что лежит поверх неё. */
        fun touchable(root: View, picture: View, over: List<View>) = Region(0, 0, root.width, root.height).apply {
            op(place(picture), Region.Op.DIFFERENCE)
            for (v in over) if (v.isShown) op(place(v), Region.Op.UNION)
        }
    }
}
