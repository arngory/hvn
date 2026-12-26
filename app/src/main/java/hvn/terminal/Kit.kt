package hvn.terminal

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.ScaleDrawable
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ReplacementSpan
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import app.hvn.terminal.R

/** Части, из которых собраны все страницы: размеры, цвета и отступы заданы один раз. */
class Kit(val context: Context) {
    enum class Kind { PRIMARY, TONE, OUTLINE, TEXT, ACCENT, DANGER }

    fun dp(n: Int) = (n * context.resources.displayMetrics.density + 0.5f).toInt()

    fun color(id: Int) = context.getColor(id)

    // ---- текст и значки ----

    fun text(s: CharSequence, size: Int = 16, color: Int = R.color.ink, bold: Boolean = false) = TextView(context).apply {
        text = s
        textSize = size.toFloat()
        setTextColor(color(color))
        if (bold) typeface = MEDIUM
    }

    fun note(s: CharSequence) = text(s, 14, R.color.note).apply { setPadding(dp(4), 0, dp(4), 0) }

    fun heading(s: CharSequence) = text(s, 15, R.color.primary, bold = true).apply {
        isAccessibilityHeading = true
        setPadding(dp(4), dp(4), dp(4), 0)
    }

    /** Без описания: рядом всегда есть текст. */
    fun icon(id: Int, color: Int = R.color.primary, size: Int = 24) = ImageView(context).apply {
        setImageResource(id)
        imageTintList = ColorStateList.valueOf(color(color))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    /** Значок системы на своей подложке; цвета у систем свои, а не из темы. */
    fun badge(os: Os, size: Int = 48) = ImageView(context).apply {
        setImageResource(os.icon)
        imageTintList = ColorStateList.valueOf(os.ink)
        background = shape(os.tint, size / 3)
        val inside = dp(size * 23 / 100)
        setPadding(inside, inside, inside, inside)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    // ---- фон ----

    private fun shape(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    fun fill(color: Int, radius: Int): Drawable = shape(color(color), radius)

    private fun ripple(content: Drawable?, color: Int, radius: Int) =
        RippleDrawable(ColorStateList.valueOf(color(color) and 0xFFFFFF or 0x24000000), content, shape(-1, radius))

    // ---- кнопки ----

    fun button(s: CharSequence, kind: Kind = Kind.PRIMARY, icon: Int = 0, click: () -> Unit): TextView {
        val (back, ink) = when (kind) {
            Kind.PRIMARY -> R.color.primary to R.color.on_primary
            Kind.TONE -> R.color.tone to R.color.on_tone
            Kind.ACCENT -> R.color.accent to R.color.on_accent
            Kind.DANGER -> 0 to R.color.danger
            Kind.OUTLINE, Kind.TEXT -> 0 to R.color.primary
        }
        return text(s, 16, ink, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(if (kind == Kind.TEXT || kind == Kind.DANGER) 48 else 56)
            setPadding(dp(18), dp(8), dp(18), dp(8))
            background = ripple(when {
                back != 0 -> fill(back, 28)
                kind == Kind.OUTLINE -> shape(0, 28, color(R.color.outline))
                else -> null
            }, ink, 28)
            if (icon != 0) {
                val picture = context.getDrawable(icon)!!.mutate()
                picture.setTint(color(ink))
                picture.setBounds(0, 0, dp(24), dp(24))
                text = SpannableStringBuilder(" ").append(s).apply { setSpan(Lead(picture, dp(10)), 0, 1, 0) }
                contentDescription = s
            }
            act(click)
        }
    }

    /** Обычный значок TextView прижимает к краю, а этот стоит вплотную к словам и вместе с ними по центру. */
    private class Lead(val picture: Drawable, val gap: Int) : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            if (fm != null) paint.getFontMetricsInt(fm)
            return picture.bounds.width() + gap
        }

        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val fm = paint.fontMetricsInt
            canvas.save()
            canvas.translate(x, y + (fm.ascent + fm.descent - picture.bounds.height()) / 2f)
            picture.draw(canvas)
            canvas.restore()
        }
    }

    fun iconButton(icon: Int, label: CharSequence, ink: Int = R.color.ink, back: Int = 0, click: () -> Unit) = ImageView(context).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(color(ink))
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = label
        tooltipText = label
        background = ripple(if (back == 0) null else fill(back, 24), ink, 24)
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        act(click)
    }

    /** Действие с подписью под значком; таких в ряду до четырёх. */
    fun tile(icon: Int, label: CharSequence, click: () -> Unit) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val box = FrameLayout(context)
        box.background = ripple(fill(R.color.card_high, 18), R.color.primary, 18)
        box.addView(icon(icon, R.color.ink), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        addView(box, LinearLayout.LayoutParams(MATCH_PARENT, dp(52)))
        addView(text(label, 13, bold = true).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            setPadding(0, dp(6), 0, 0)
        })
        box.isDuplicateParentStateEnabled = true
        act(click)
    }

    /** Весь [view] — одна кнопка; [back] — цвет подложки или 0. */
    fun tap(view: View, back: Int = 0, radius: Int = 0, click: () -> Unit) {
        view.background = ripple(if (back == 0) null else fill(back, radius), R.color.ink, radius)
        view.act(click)
    }

    private fun View.act(click: () -> Unit) {
        isFocusable = true
        setOnClickListener { click() }
        accessibilityDelegate = AS_BUTTON
    }

    // ---- ряды и карточки ----

    fun column(vararg views: View?, gap: Int = 0) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        for (v in views) if (v != null) add(v, gap)
    }

    // ---- сообщения ----

    /** Беда и чем её исправить; первое действие — главное. */
    fun alarm(title: CharSequence, text: CharSequence?, vararg actions: Pair<String, () -> Unit>) =
        message(R.drawable.i_warning, R.color.alarm, R.color.on_alarm, title, text, actions)

    /** Дело сделано, остался выбор. */
    fun good(title: CharSequence, text: CharSequence?, vararg actions: Pair<String, () -> Unit>) =
        message(R.drawable.i_check, R.color.good, R.color.on_good, title, text, actions)

    fun hint(text: CharSequence, vararg actions: Pair<String, () -> Unit>) =
        message(R.drawable.i_info, R.color.card, R.color.note, null, text, actions)

    private fun message(icon: Int, back: Int, ink: Int, title: CharSequence?, text: CharSequence?, actions: Array<out Pair<String, () -> Unit>>) =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = fill(back, 24)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            addView(LinearLayout(context).apply {
                addView(icon(icon, ink))
                addView(column(title?.let { text(it, 16, ink, bold = true) }, text?.let { text(it, 15, ink) }, gap = 3),
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
            })
            if (actions.isNotEmpty()) add(even(*actions.mapIndexed { i, (s, click) -> text(s, 15, if (i == 0) back else ink, bold = true).apply {
                gravity = Gravity.CENTER
                minHeight = dp(48)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = ripple(if (i == 0) fill(ink, 24) else shape(0, 24, color(ink)), ink, 24)
                act(click)
            } }.toTypedArray()), 14)
        }

    /** Видно, но менять нельзя. */
    fun freeze(view: View) {
        view.alpha = 0.55f
        fun off(v: View) {
            v.isEnabled = false
            if (v is ViewGroup) for (i in 0 until v.childCount) off(v.getChildAt(i))
        }
        off(view)
    }

    /** Поровну по ширине. */
    fun even(vararg views: View, gap: Int = 8) = LinearLayout(context).apply {
        isBaselineAligned = false                                   // иначе кнопка в две строки съехала бы вниз и обрезалась
        for (v in views) addView(v, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { if (childCount > 0) marginStart = dp(gap) })
    }

    fun LinearLayout.add(v: View, gap: Int) {
        val p = v.layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        if (childCount > 0) p.topMargin = dp(gap)
        addView(v, p)
    }

    /** Ряды в общей рамке с линиями между ними. */
    fun card(vararg rows: View?, back: Int = R.color.card) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = fill(back, 24)
        round(this, 24)
        dividerDrawable = object : ColorDrawable(color(R.color.line) and 0xFFFFFF or (0x90 shl 24)) {
            override fun getIntrinsicHeight() = dp(1)
        }
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
        for (r in rows) if (r != null) addView(r, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    fun round(view: View, radius: Int) {
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) = outline.setRoundRect(0, 0, v.width, v.height, dp(radius).toFloat())
        }
        view.clipToOutline = true
    }

    fun titles(title: CharSequence, note: CharSequence?, bold: Boolean = false, noteSize: Int = 14) = column(
        text(title, 16, bold = bold), note?.let { text(it, noteSize, R.color.note) }, gap = 2)

    /** [start] и [end] — виды по краям; без [click] ряд только показывает. */
    fun row(title: CharSequence, note: CharSequence? = null, start: View? = null, end: View? = null, bold: Boolean = false,
        click: (() -> Unit)? = null) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(64)
        setPadding(dp(16), dp(10), dp(if (end is ImageView && end.isClickable) 6 else 16), dp(10))
        if (start != null) addView(start)
        addView(titles(title, note, bold), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginStart = if (start != null) dp(14) else 0
            marginEnd = if (end != null) dp(12) else 0
        })
        if (end != null) addView(end)
        if (click != null) {
            background = ripple(null, R.color.ink, 0)
            act(click)
        }
    }

    /** Ряд, который ведёт на другую страницу. */
    fun link(title: CharSequence, note: CharSequence?, icon: Int, click: () -> Unit) =
        row(title, note, icon(icon), icon(R.drawable.i_go, R.color.note, 20), click = click)

    fun switch(title: CharSequence, note: CharSequence?, icon: Int, on: Boolean, change: (Boolean) -> Unit): View {
        val control = Knob(on)
        return row(title, note, if (icon != 0) icon(icon) else null, control).apply {
            background = ripple(null, R.color.ink, 0)
            isFocusable = true
            setOnClickListener {
                control.on = !control.on
                change(control.on)
            }
            // Ряд читается одним словом «включено» или «выключено», а не двумя соседними предметами.
            accessibilityDelegate = checked(Switch::class.java) { control.on }
        }
    }

    /** Переключатель рисуем сами: вид системного зависит от темы прошивки. */
    private inner class Knob(on: Boolean) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        var on = on
            set(value) {
                field = value
                invalidate()
            }

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(32))
        }

        override fun onDraw(canvas: Canvas) {
            val h = height.toFloat()
            val edge = dp(1).toFloat()
            paint.style = if (on) Paint.Style.FILL else Paint.Style.STROKE
            paint.strokeWidth = 2 * edge
            paint.color = color(if (on) R.color.primary else R.color.outline)
            val inside = if (on) 0f else edge
            canvas.drawRoundRect(inside, inside, width - inside, h - inside, h / 2, h / 2, paint)
            paint.style = Paint.Style.FILL
            paint.color = color(if (on) R.color.on_primary else R.color.outline)
            val right = on != (layoutDirection == LAYOUT_DIRECTION_RTL)
            canvas.drawCircle(if (right) width - h / 2 else h / 2, h / 2, dp(if (on) 12 else 8).toFloat(), paint)
        }
    }

    /** Вид клавиши, которая остаётся нажатой. */
    fun latch(key: TextView, on: Boolean, radius: Int) {
        key.background = ripple(fill(if (on) R.color.primary else R.color.card_high, radius), R.color.ink, radius)
        key.setTextColor(color(if (on) R.color.on_primary else R.color.ink))
    }

    fun checked(kind: Class<*>, on: () -> Boolean) = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = kind.name
            info.isCheckable = true
            info.isSelected = false
            info.setChecked(if (on()) AccessibilityNodeInfo.CHECKED_STATE_TRUE else AccessibilityNodeInfo.CHECKED_STATE_FALSE)
        }
    }

    /** Выбран всегда ровно один из [views]; [paint] рисует, каким он стал. */
    private fun <V : View> oneOf(views: List<V>, chosen: Int, pick: (Int) -> Unit, paint: (V, Boolean) -> Unit) {
        fun show(i: Int) = views.forEachIndexed { k, v ->
            v.isSelected = k == i
            paint(v, k == i)
        }
        views.forEachIndexed { i, v ->
            v.isFocusable = true
            v.setOnClickListener {
                show(i)
                pick(i)
            }
            v.accessibilityDelegate = checked(RadioButton::class.java) { v.isSelected }
        }
        show(chosen)
    }

    /** Один из нескольких: ряды с кружком. */
    fun choice(titles: List<Pair<CharSequence, CharSequence?>>, chosen: Int, pick: (Int) -> Unit): LinearLayout {
        val rows = titles.map { (title, note) ->
            row(title, note, RadioButton(context).apply {
                isClickable = false
                isFocusable = false
                background = null
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }).apply { background = ripple(null, R.color.ink, 0) }
        }
        oneOf(rows, chosen, pick) { row, on -> (row.getChildAt(0) as RadioButton).isChecked = on }
        return card(*rows.toTypedArray())
    }

    /** Один из нескольких: выбранный ряд закрашен. */
    fun chooser(rows: List<LinearLayout>, chosen: Int, pick: (Int) -> Unit): LinearLayout {
        oneOf(rows, chosen, pick) { row, on -> row.background = ripple(if (on) fill(R.color.accent, 0) else null, R.color.ink, 0) }
        return card(*rows.toTypedArray())
    }

    /** Две-три равные кнопки, нажата одна. */
    fun segments(labels: List<CharSequence>, chosen: Int, pick: (Int) -> Unit) = LinearLayout(context).apply {
        background = fill(R.color.card_high, 28)
        setPadding(dp(4), dp(4), dp(4), dp(4))
        val views = labels.map { text(it, 15, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(8), 0, dp(8), 0)
        } }
        oneOf(views, chosen, pick) { v, on ->
            v.background = ripple(if (on) fill(R.color.primary, 24) else null, R.color.ink, 24)
            v.setTextColor(color(if (on) R.color.on_primary else R.color.ink))
        }
        for (v in views) addView(v, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }

    /** Ползунок с названием слева и значением справа; деления — от 0 до [max]. */
    fun slider(title: CharSequence, max: Int, at: Int, note: CharSequence?, value: (Int) -> String, change: (Int) -> Unit): View {
        val shown = text(value(at), 18, bold = true)
        val bar = SeekBar(context).apply {
            this.max = max
            progress = at
            contentDescription = title
            stateDescription = value(at)                            // иначе TalkBack читает проценты
            progressDrawable = bar()
            maxHeight = dp(6)
            thumbTintList = ColorStateList.valueOf(color(R.color.primary))
            minimumHeight = dp(48)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    shown.text = value(progress)
                    stateDescription = shown.text
                    change(progress)
                }
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {}
            })
        }
        val top = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(text(title), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(shown)
            setPadding(dp(16), 0, dp(16), 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        return column(top, bar, note?.let { text(it, 14, R.color.note).apply { setPadding(dp(16), 0, dp(16), 0) } }).apply {
            setPadding(0, dp(14), 0, dp(14))
        }
    }

    class Input(val view: View, val edit: EditText, private val problem: TextView) {
        /** Ошибка — под самим полем; null убирает её. */
        fun error(text: Int?) {
            problem.visibility = if (text == null) View.GONE else View.VISIBLE
            if (text != null) problem.setText(text)
        }
    }

    fun field(
        label: CharSequence, value: String, type: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
        change: (String) -> Unit = {},
    ): Input {
        val edit = EditText(context).apply {
            id = View.generateViewId()
            inputType = type
            setText(value)
            textSize = 16f
            minHeight = dp(52)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = shape(color(R.color.background), 14, color(R.color.outline))
        }
        val name = text(label, 14, R.color.note).apply { labelFor = edit.id }
        val problem = text("", 14, R.color.danger).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val input = Input(column(name, edit, problem, gap = 6).apply { setPadding(dp(16), dp(12), dp(16), dp(12)) }, edit, problem)
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) {
                input.error(null)
                change(s.toString())
            }
        })
        return input
    }

    /** Один из нескольких рисунком и словами: рядом, поровну. */
    fun options(titles: List<Pair<CharSequence, CharSequence>>, chosen: Int, pick: (Int) -> Unit): LinearLayout {
        val views = titles.map { (title, note) ->
            column(text(title, 16, bold = true), text(note, 13, R.color.note), gap = 2).apply {
                setPadding(dp(12), dp(12), dp(12), dp(12))
                minimumHeight = dp(72)
                gravity = Gravity.CENTER_VERTICAL
            }
        }
        oneOf(views, chosen, pick) { v, on ->
            v.background = ripple(GradientDrawable().apply {
                setColor(color(if (on) R.color.accent else R.color.card))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(if (on) 2 else 1), color(if (on) R.color.primary else R.color.line))
            }, R.color.ink, 18)
        }
        return LinearLayout(context).apply {
            views.forEachIndexed { i, v ->
                addView(v, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { if (i > 0) marginStart = dp(8) })
            }
        }
    }

    /** Полоса доли; без [fraction] — просто «идёт». */
    fun meter(fraction: Float?) = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1000
        progressDrawable = bar()
        indeterminateTintList = ColorStateList.valueOf(color(R.color.primary))
        isIndeterminate = fraction == null
        if (fraction != null) progress = (fraction.coerceIn(0f, 1f) * 1000).toInt()
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(6))
    }

    private fun bar() = LayerDrawable(arrayOf(fill(R.color.tone, 3), ScaleDrawable(fill(R.color.primary, 3), Gravity.START, 1f, -1f))).apply {
        setId(0, android.R.id.background)
        setId(1, android.R.id.progress)
    }

    // ---- страница ----

    /** Полоса сверху: «назад», название, действия. */
    class Head(val view: View, private val title: TextView, private val subtitle: TextView, val actions: LinearLayout) {
        fun set(title: CharSequence, subtitle: CharSequence?) {
            this.title.text = title
            this.subtitle.text = subtitle
            this.subtitle.visibility = if (subtitle == null) View.GONE else View.VISIBLE
        }
    }

    /** Без [back] — первая страница приложения. */
    fun head(title: CharSequence, back: (() -> Unit)?): Head {
        val name = text(title, if (back != null) 22 else 32, bold = true).apply {
            isAccessibilityHeading = true
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val subtitle = text("", 14, R.color.note).apply { visibility = View.GONE }
        val actions = LinearLayout(context)
        val view = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            setPadding(dp(if (back != null) 6 else 20), dp(8), dp(6), dp(8))
            if (back != null) addView(iconButton(R.drawable.i_back, context.getString(R.string.back), click = back))
            addView(column(name, subtitle), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = if (back != null) dp(6) else 0 })
            addView(actions)
        }
        return Head(view, name, subtitle, actions)
    }

    /** [body] прокручивается, [foot] стоит внизу над клавиатурой. */
    class Page(val root: View, private val head: Head, val body: LinearLayout, val foot: LinearLayout) {
        val top get() = head.view
        val actions get() = head.actions

        fun head(title: CharSequence, subtitle: CharSequence?) = head.set(title, subtitle)
    }

    /** Вместо содержимого — почему его нет и чем это исправить. */
    fun trouble(page: Page, text: CharSequence, fix: Pair<String, () -> Unit>?) {
        page.body.removeAllViews()
        page.foot.removeAllViews()
        page.body.add(text(text, 17, R.color.note).apply { setPadding(dp(4), dp(24), dp(4), dp(8)) }, 0)
        if (fix != null) page.body.add(button(fix.first, click = fix.second), 16)
    }

    /** [wide] — содержимое занимает всю ширину. */
    fun page(title: CharSequence, back: (() -> Unit)?, wide: Boolean = false): Page {
        val head = head(title, back)
        val body = column().apply { setPadding(dp(16), dp(4), dp(16), dp(24)) }
        val foot = column().apply { setPadding(dp(16), dp(12), dp(16), dp(16)) }
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            clipToPadding = false
            addView(if (wide) body else centered(body))
        }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(R.color.background))
            addView(head.view)
            addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(centered(foot))
        }
        inside(root)
        return Page(root, head, body, foot)
    }

    /** Содержимое [root] не заходит под системные полосы, вырез камеры и клавиатуру; [then] узнаёт, видна ли она. */
    fun inside(root: View, then: (Boolean) -> Unit = {}) = root.setOnApplyWindowInsetsListener { v, insets ->
        val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
        v.setPadding(i.left, i.top, i.right, i.bottom)
        then(insets.isVisible(WindowInsets.Type.ime()))
        WindowInsets.CONSUMED
    }

    /** На широком окне строки не растягиваются на всю ширину. */
    private fun centered(v: View) = object : FrameLayout(context) {
        override fun onMeasure(width: Int, height: Int) {
            v.layoutParams.width = minOf(MeasureSpec.getSize(width), dp(MAX_WIDTH))
            super.onMeasure(width, height)
        }
    }.apply { addView(v, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL)) }

    // ---- лист снизу ----

    class Sheet(val dialog: Dialog, val body: LinearLayout)

    fun sheet(fill: Sheet.() -> Unit): Dialog {
        val dialog = Dialog(context, android.R.style.Theme_DeviceDefault_DayNight)
        val body = column().apply { setPadding(dp(16), dp(20), dp(16), dp(20)) }
        val scroll = ScrollView(context).apply {
            background = GradientDrawable().apply {
                setColor(color(R.color.background))
                val r = dp(28).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            addView(body)
            setOnApplyWindowInsetsListener { v, insets ->
                v.setPadding(0, 0, 0, insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime()).bottom)
                insets
            }
        }
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(scroll)
        dialog.window!!.apply {
            setBackgroundDrawable(ColorDrawable(0))
            setGravity(Gravity.BOTTOM)
            setLayout(minOf(context.resources.displayMetrics.widthPixels, dp(MAX_WIDTH)), WRAP_CONTENT)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.5f)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        Sheet(dialog, body).fill()
        dialog.show()
        return dialog
    }

    fun Sheet.title(s: CharSequence) = body.add(text(s, 20, bold = true).apply {
        isAccessibilityHeading = true
        setPadding(dp(4), 0, dp(4), dp(8))
    }, 0)

    fun Sheet.line() = body.addView(View(context).apply { setBackgroundColor(color(R.color.line)) },
        LinearLayout.LayoutParams(MATCH_PARENT, dp(1)).apply {
            topMargin = dp(6)
            bottomMargin = dp(6)
        })

    /** Строка листа действий: закрывает его и делает своё. */
    fun Sheet.action(icon: Int, title: CharSequence, note: CharSequence? = null, ink: Int = R.color.primary, click: () -> Unit) {
        body.addView(row(title, note, icon(icon, ink)) {
            dialog.dismiss()
            click()
        }.apply { minimumHeight = dp(56) })
    }

    companion object {
        /** Для экрана и консоли машины: они тёмные при любой теме телефона. */
        fun dark(page: Context) = Kit(ContextThemeWrapper(page, R.style.App_Machine).apply {
            applyOverrideConfiguration(Configuration().apply { uiMode = Configuration.UI_MODE_NIGHT_YES })
        })

        private const val MAX_WIDTH = 640
        private val MEDIUM: Typeface = Typeface.create(Typeface.DEFAULT, 500, false)

        private val AS_BUTTON = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
    }
}
