package hvn.terminal

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.GestureDetector
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import kotlin.math.ceil
import kotlin.math.max

/** Рисует [Terminal] и переводит клавиатуру, экранную и настоящую, в байты для гостя. */
class ConsoleView(context: Context, attrs: AttributeSet?) : View(context, attrs), Typist {

    var session: ConsoleSession? = null
        set(value) {
            field = value
            scroll = 0
            fit()
            invalidate()
        }

    /** Нажаты кнопками под экраном и действуют на один следующий знак; набранного раньше не касаются. */
    var ctrl = false
        set(on) {
            if (on) finishWord()
            field = on
        }
    var alt = false
        set(on) {
            if (on) finishWord()
            field = on
        }
    var onModifiersUsed: () -> Unit = {}

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val fill = Paint()
    private var textSize = sp(13f)
    private var cellW = 1f
    private var cellH = 1f
    private var ascent = 0f

    /** На сколько строк экран отмотан в историю. */
    private var scroll = 0
    private var scrollRest = 0f
    private val glyph = CharArray(2)

    val cols get() = max((width / cellW).toInt(), 1)
    val rows get() = max((height / cellH).toInt(), 1)

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        measureCell()
    }

    private fun sp(n: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, n, resources.displayMetrics)

    private fun measureCell() {
        paint.textSize = textSize
        cellW = paint.measureText("M")
        ascent = -paint.fontMetrics.ascent
        cellH = ceil(paint.fontMetrics.descent + ascent)
    }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) = fit()

    private fun fit() {
        if (width == 0 || height == 0) return
        session?.locked { it.resize(cols, rows) }
    }

    // ---- рисование ----

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(BACKGROUND)
        session?.locked { t ->
            scroll = scroll.coerceIn(0, t.historySize)
            for (y in 0 until t.rows) for (x in 0 until t.cols) draw(canvas, t, x, y)
        }
    }

    private fun draw(canvas: Canvas, t: Terminal, x: Int, y: Int) {
        val c = t.cell(x, y - scroll)
        if (c == 0) return                                          // нарисована вместе с первой половиной
        val style = t.style(x, y - scroll)
        val flags = Style.flags(style)
        var fg = Style.fg(style).let { if (it == Style.NONE) FOREGROUND else Style.argb(it) }
        var bg = Style.bg(style).let { if (it == Style.NONE) BACKGROUND else Style.argb(it) }
        val wide = Terminal.width(c) == 2
        val cursor = scroll == 0 && t.cursorVisible && y == t.cursorY && (x == t.cursorX || wide && x + 1 == t.cursorX)
        if ((flags and Style.INVERSE != 0) != cursor) fg = bg.also { bg = fg }
        val left = x * cellW
        val top = y * cellH
        val right = left + if (wide) 2 * cellW else cellW
        if (bg != BACKGROUND) {
            fill.color = bg
            canvas.drawRect(left, top, right, top + cellH, fill)
        }
        if (c == ' '.code && flags and (Style.UNDERLINE or Style.STRIKE) == 0 || flags and Style.HIDDEN != 0) return
        paint.color = fg
        paint.alpha = if (flags and Style.DIM != 0) 150 else 255
        paint.isFakeBoldText = flags and Style.BOLD != 0
        paint.textSkewX = if (flags and Style.ITALIC != 0) -0.2f else 0f
        paint.isUnderlineText = flags and Style.UNDERLINE != 0
        paint.isStrikeThruText = flags and Style.STRIKE != 0
        canvas.drawText(glyph, 0, Character.toChars(c, glyph, 0), left, top + ascent, paint)
    }

    // ---- жесты ----

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            performClick()
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            scrollRest -= dy
            val lines = (scrollRest / cellH).toInt()
            if (lines != 0) {
                scrollRest -= lines * cellH
                scroll = max(scroll + lines, 0)                     // верхний предел — при рисовании
                invalidate()
            }
            return true
        }
    })

    private val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            textSize = (textSize * d.scaleFactor).coerceIn(sp(6f), sp(40f))
            measureCell()
            fit()
            invalidate()
            return true
        }
    })

    @SuppressLint("ClickableViewAccessibility")                     // performClick зовёт onSingleTapUp
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scale.onTouchEvent(e)
        if (!scale.isInProgress) gestures.onTouchEvent(e)
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        requestFocus()
        context.getSystemService(InputMethodManager::class.java)!!.showSoftInput(this, 0)
        return true
    }

    // ---- ввод ----

    override fun press(key: Key) {
        finishWord()
        send { it.key(key, ctrl, alt) }
    }

    override fun erase(count: Int) = repeat(count) { send { it.key(Key.BACKSPACE, ctrl, alt) } }

    override val modifierHeld get() = ctrl || alt

    fun type(text: CharSequence) {
        finishWord()
        typed(text)
    }

    fun paste(text: String) {
        finishWord()
        send { it.pasted(text) }
    }

    override fun typed(text: CharSequence) {
        if (text.isNotEmpty()) send { it.typed(text.toString(), ctrl, alt) }
    }

    private fun finishWord() {
        typing?.finishWord()
    }

    private fun send(bytes: (Terminal) -> ByteArray) {
        val s = session ?: return
        s.type(s.locked(bytes))
        scroll = 0
        if (ctrl || alt) {
            ctrl = false
            alt = false
            onModifiersUsed()
        }
        invalidate()
    }

    override fun onKeyDown(code: Int, event: KeyEvent): Boolean {
        // Правый Alt — AltGr: он выбирает знак, а не меняет его для гостя.
        val heldCtrl = event.isCtrlPressed
        val heldAlt = event.metaState and KeyEvent.META_ALT_LEFT_ON != 0
        finishWord()
        val key = Typing.KEYS[code]
        if (key != null) {
            send { it.key(key, ctrl || heldCtrl, alt || heldAlt, event.isShiftPressed) }
            return true
        }
        val c = event.getUnicodeChar(event.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_LEFT_ON or KeyEvent.META_ALT_ON).inv())
        if (c == 0 || c and KeyCharacterMap.COMBINING_ACCENT != 0) return super.onKeyDown(code, event)
        // Ctrl+C остаётся Ctrl+C и в русской раскладке.
        val latin = if (c > 0x7f && (ctrl || heldCtrl)) KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).get(code, 0) else 0
        send { it.typed(String(Character.toChars(if (latin != 0) latin else c)), ctrl || heldCtrl, alt || heldAlt) }
        return true
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(info: EditorInfo): InputConnection {
        Typing.describe(info)
        return Typing(this, this).also { typing = it }
    }

    private var typing: Typing? = null

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        session?.locked { it.allText() }?.let { info.text = Terminal.tail(it, MAX_SPOKEN) }
    }

    private companion object {
        const val FOREGROUND = 0xffe5e5e5.toInt()
        const val BACKGROUND = Color.BLACK
        const val MAX_SPOKEN = 4000
    }
}
