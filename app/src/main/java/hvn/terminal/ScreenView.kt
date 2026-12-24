package hvn.terminal

import android.content.Context
import android.graphics.Rect
import android.os.Binder
import android.os.RemoteException
import android.os.SystemClock
import android.util.AttributeSet
import android.util.Log
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import hvn.api.IVmDisplay
import hvn.api.VmDisplay
import hvn.api.VmDisplayParams
import hvn.api.VmDisplaySize

/**
 * Экран гостя. Картинку рисует и касания принимает окно службы, вложенное в [surface]; отсюда гостю уходят клавиши, мышь и
 * размеры.
 */
class ScreenView(context: Context, attrs: AttributeSet?) : ViewGroup(context, attrs), Typist {
    private val surface = SurfaceView(context)
    private var screen: VmDisplay? = null
    private var guest = Picture.DEFAULT
    private var told: Rect? = null

    /** Для службы: пока он жив, жив и экран. */
    private val token = Binder()

    /** Вид готов показать экран. */
    var onReady: () -> Unit = {}
    val ready get() = isAttachedToWindow && surface.width > 0 && rootSurfaceControl != null
    val shown get() = screen != null

    /** Разрешение гостя следует за окном. */
    var fit = false
        set(on) {
            field = on
            settle.run()
        }

    /** Окно временно маленькое (картинка в картинке): разрешение гостя не трогать. */
    var small = false

    private fun wanted(width: Int, height: Int) =
        if (small || width == 0 || height == 0) guest
        else if (fit) Picture.guestFor(width, height, resources.displayMetrics.density)
        else Picture.DEFAULT

    private val settle = Runnable {
        val wanted = wanted(width, height)
        if (wanted == guest) return@Runnable
        guest = wanted
        requestLayout()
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
        client = token
    }

    fun show(opened: VmDisplay) {
        screen = opened
        told = null
        surface.setChildSurfacePackage(opened.surface)
        tellSize()                                                  // пока экран открывался, окно могло измениться
    }

    fun drop() {
        val old = screen ?: return
        releaseKeys()
        screen = null
        close(old)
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

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        // Поворот, клавиатура и раскрытие телефона меняют размер в несколько шагов.
        removeCallbacks(settle)
        postDelayed(settle, SETTLE_MS)
    }

    private fun size() = VmDisplaySize().apply {
        viewWidth = surface.width
        viewHeight = surface.height
        guestWidth = guest.width
        guestHeight = guest.height
        guestDpi = GUEST_DPI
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

    // ---- клавиатура ----

    /** Нажатые у гостя: настоящие клавиши и кнопки-модификаторы под экраном. */
    private val held = LinkedHashSet<Int>()
    private val armed = LinkedHashSet<Int>()
    var onModifiersUsed: () -> Unit = {}

    private var typing: Typing? = null

    override val modifierHeld get() = armed.isNotEmpty()

    /** Модификатор остаётся нажатым до следующей клавиши или до повторного нажатия кнопки. */
    fun arm(modifier: Int, on: Boolean) {
        if (on == modifier in armed) return
        typing?.finishWord()
        if (on) armed += modifier else armed -= modifier
        key(modifier, on)
    }

    override fun press(key: Key) {
        typing?.finishWord()
        stroke(Stroke(GuestKeys.code(key), false))
    }

    override fun erase(count: Int) = repeat(count) { stroke(Stroke(GuestKeys.code(Key.BACKSPACE), false)) }

    override fun typed(text: CharSequence) = GuestKeys.strokes(text).forEach(::stroke)

    private fun stroke(s: Stroke) {
        if (s.shift) key(GuestKeys.SHIFT, true)
        key(s.key, true)
        key(s.key, false)
        if (s.shift) key(GuestKeys.SHIFT, false)
        if (armed.isEmpty()) return
        armed.forEach { key(it, false) }
        armed.clear()
        onModifiersUsed()
    }

    private fun key(code: Int, down: Boolean) = tell { it.sendKey(code, down) }

    private fun releaseKeys() {
        held.forEach { key(it, false) }
        held.clear()
        if (armed.isEmpty()) return
        armed.forEach { key(it, false) }
        armed.clear()
        onModifiersUsed()
    }

    override fun onKeyDown(code: Int, event: KeyEvent): Boolean {
        if (event.isSystem) return super.onKeyDown(code, event)
        if (hasPointerCapture() && event.isCtrlPressed && event.isAltPressed) releasePointerCapture()
        val scan = event.scanCode
        if (scan != 0) {
            // Повторяет удержанную клавишу сам гость.
            if (event.repeatCount == 0 && held.add(scan)) key(scan, true)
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
        if (held.remove(event.scanCode)) key(event.scanCode, false)
        return true
    }

    /** Отпускание клавиши, нажатой здесь, могло достаться другому окну. */
    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (!focused) return releaseKeys()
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

        /** Как у ВМ при запуске. */
        private const val GUEST_DPI = 160

        fun close(display: VmDisplay) {
            try {
                display.control.close()
            } catch (_: RemoteException) {
                // служба умерла, а с ней и экран
            }
            display.surface.release()
        }
    }
}
