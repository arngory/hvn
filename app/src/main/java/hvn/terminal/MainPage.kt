package hvn.terminal

import android.graphics.Bitmap
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import app.hvn.terminal.R
import hvn.api.VmInfo

/**
 * Первая страница: машины, начатые загрузки и сколько места всё это занимает. [rail] — узкий столбец рядом со страницей
 * выбранной машины: экран и кнопки там, а здесь только строки.
 */
class MainPage(private val kit: Kit, private val on: Events, private val rail: Boolean = false) {
    interface Events {
        fun open(vm: VmInfo)
        fun screen(vm: VmInfo)
        fun start(vm: VmInfo)
        fun pause(vm: VmInfo)
        fun resume(vm: VmInfo)
        fun actions(vm: VmInfo)
        fun openOrder(order: Order)
        fun cancelOrder(order: Order)
        fun create(ownFile: Boolean = false)

        /** Самый короткий путь к первой машине: Debian, а с [desktop] — и со столом. */
        fun install(desktop: Boolean)
        fun about()
    }

    /** [used] приходит позже списка: пока его нет, строки без размера. [desktop] — служба умеет ставить рабочий стол. */
    class State(
        val vms: List<VmInfo>, val orders: List<Order>, val used: Map<String, Long>, val free: Long, val desktop: Boolean,
        val os: (VmInfo) -> Os, val frame: (VmInfo) -> Bitmap?,
    )

    private val context = kit.context
    private val words = Words(context)
    val page = kit.page(context.getString(R.string.machines), back = null)

    /** Текст и полоса строк, которые меняются на ходу: переписывать ради них всю страницу — терять место чтения TalkBack. */
    private val live = HashMap<String, Pair<TextView, ProgressBar?>>()

    init {
        page.actions.addView(kit.iconButton(R.drawable.i_info, context.getString(R.string.about)) { on.about() })
        if (rail) page.root.setBackgroundColor(kit.color(R.color.card))
    }

    fun message(text: String, fix: Pair<String, () -> Unit>?) {
        live.clear()
        page.top.visibility = View.VISIBLE
        kit.trouble(page, text, fix)
    }

    /** [chosen] — машина, страница которой рядом. */
    fun show(state: State, chosen: String? = null) {
        val empty = state.vms.isEmpty() && state.orders.isEmpty()
        live.clear()
        page.top.visibility = if (empty) View.GONE else View.VISIBLE
        page.body.removeAllViews()
        page.foot.removeAllViews()
        if (empty) return page.body.welcome(state.desktop)
        page.body.list(state, chosen)
        page.foot.gravity = Gravity.END
        page.foot.addView(kit.button(context.getString(R.string.new_machine), Kit.Kind.ACCENT, R.drawable.i_plus) { on.create() },
            LinearLayout.LayoutParams(if (rail) MATCH_PARENT else WRAP_CONTENT, WRAP_CONTENT))
    }

    fun live(vm: VmInfo, percent: Int?) = live[vm.vmId]?.let { (text, bar) ->
        text.text = state(vm, percent)
        bar?.isIndeterminate = percent == null
        bar?.progress = (percent ?: 0) * 10
    }

    fun live(order: Order) = live[key(order)]?.let { (text, bar) ->
        text.text = words.order(order)
        bar?.isIndeterminate = order.total <= 0
        bar?.progress = Sizes.percent(order.done, order.total) * 10
    }

    private var used = emptyMap<String, Long>()

    private fun state(vm: VmInfo, percent: Int? = null): String {
        val text = words.state(vm, percent)
        return if (vm.state == VmInfo.STATE_STOPPED) words.list(text, used[vm.vmId]?.let(words::size)) else text
    }

    private fun key(order: Order) = "order." + order.id

    private fun LinearLayout.list(state: State, chosen: String?) = kit.run {
        used = state.used
        val (big, small) = if (rail) emptyList<VmInfo>() to state.vms else state.vms.partition { it.state in ON }
        for (vm in big) add(bigCard(vm, state), 14)
        // Машину, которую ещё забирает служба, уже показывает её собственная строка.
        val orders = state.orders.filter { o -> state.vms.none { it.vmId == o.vmId } }
        val rows = small.map { vmRow(it, state, it.vmId == chosen) } + orders.map(::orderRow)
        if (rail) rows.forEach { add(it, 4) } else if (rows.isNotEmpty()) add(card(*rows.toTypedArray()), 14)
        val all = state.used.values.sum()
        if (state.used.isNotEmpty()) add(column(meter(all.toFloat() / (all + state.free).coerceAtLeast(1)),
            note(context.getString(R.string.space, words.size(all), words.size(state.free))), gap = 8), 14)
    }

    private fun bigCard(vm: VmInfo, state: State): View = kit.run {
        val os = state.os(vm)
        val open = vm.display && Action.SCREEN in Action.of(vm.state)
        val screen = Shot(kit, os, state.frame(vm), dim = vm.state != VmInfo.STATE_RUNNING)
        if (open) screen.setOnClickListener { on.screen(vm) }
        screen.contentDescription = context.getString(if (vm.display) R.string.open_screen_of else R.string.no_screen_of, vm.name)
        val toggle = when (vm.state) {
            VmInfo.STATE_PAUSED -> round(R.drawable.i_play, R.string.resume_of, vm) { on.resume(vm) }
            VmInfo.STATE_RUNNING -> round(R.drawable.i_pause, R.string.pause_of, vm) { on.pause(vm) }
            else -> null
        }
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = fill(R.color.card_high, 24)
            round(this, 24)
            addView(screen)
            addView(line(vm.vmId, vm.name, state(vm), os, busy = false, end = listOfNotNull(toggle, more(vm))) { on.open(vm) })
        }
    }

    private fun round(icon: Int, label: Int, vm: VmInfo, click: () -> Unit) =
        kit.iconButton(icon, context.getString(label, vm.name), R.color.on_tone, R.color.tone, click)

    private fun more(vm: VmInfo) = kit.iconButton(R.drawable.i_more, context.getString(R.string.actions_of, vm.name)) { on.actions(vm) }

    private fun vmRow(vm: VmInfo, state: State, chosen: Boolean): View {
        val start = if (Action.START in Action.of(vm.state)) round(R.drawable.i_play, R.string.start_of, vm) { on.start(vm) } else null
        val busy = vm.state == VmInfo.STATE_IMPORTING || vm.state == VmInfo.STATE_COPYING
        return line(vm.vmId, vm.name, state(vm), state.os(vm), busy, if (rail) emptyList() else listOfNotNull(start, more(vm)), chosen) { on.open(vm) }
    }

    private fun orderRow(order: Order): View {
        val cancel = kit.iconButton(R.drawable.i_close, context.getString(R.string.cancel_of, order.plan.name)) { on.cancelOrder(order) }
        return line(key(order), order.plan.name, words.order(order), order.plan.os, order.error == null, if (rail) emptyList() else listOf(cancel)) {
            on.openOrder(order)
        }.also { live(order) }
    }

    private fun line(key: String, title: String, text: String, os: Os, busy: Boolean, end: List<View>, chosen: Boolean = false, click: () -> Unit): View =
        kit.run {
            val note = text(text, 14, R.color.note)
            val bar = if (busy) meter(null).apply { (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(2) } else null
            live[key] = note to bar
            LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(if (rail) 64 else 74)
                setPadding(dp(if (rail) 12 else 16), dp(10), dp(6), dp(10))
                tap(this, if (chosen) R.color.accent else 0, if (rail) 18 else 0, click)
                isSelected = chosen
                addView(badge(os, if (rail) 40 else 48))
                addView(column(text(title, 17, bold = true), note, bar, gap = 3), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    marginStart = dp(14)
                    marginEnd = dp(8)
                })
                for (v in end) addView(v)
            }
        }

    // ---- первый запуск ----

    private fun LinearLayout.welcome(desktop: Boolean) = kit.run {
        add(LinearLayout(context).apply {
            for (r in Release.entries) addView(badge(r.os, 56), LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(10) })
            setPadding(dp(4), dp(28), 0, 0)
        }, 0)
        add(text(context.getString(R.string.welcome), 34, bold = true).apply {
            isAccessibilityHeading = true
            setPadding(dp(4), 0, 0, 0)
        }, 28)
        add(text(context.getString(R.string.welcome_note), 17, R.color.note).apply { setPadding(dp(4), 0, dp(4), 0) }, 8)
        val first = Release.DEBIAN
        val size = words.size(first.bytes)
        add(column(
            row(if (desktop) context.getString(R.string.first_choice, first.title) else first.title, context.getString(R.string.first_choice_note),
                badge(first.os, 56), bold = true).apply { setPadding(0, 0, 0, 0) },
            button(context.getString(R.string.install)) { on.install(desktop) },
            text(context.getString(if (desktop) R.string.first_choice_size else R.string.first_choice_size_only, size), 14, R.color.note)
                .apply { gravity = Gravity.CENTER },
            gap = 14).apply {
            background = fill(R.color.card_high, 28)
            setPadding(dp(16), dp(16), dp(16), dp(18))
        }, 24)
        val others = Release.entries.drop(1).joinToString(", ") { it.os.title }
        add(card(link(context.getString(R.string.other_system), others, R.drawable.i_globe) { on.create() },
            link(context.getString(R.string.own_image), context.getString(R.string.own_image_note), R.drawable.i_disc) { on.create(ownFile = true) }), 24)
    }

    private companion object {
        val ON = setOf(VmInfo.STATE_STARTING, VmInfo.STATE_RUNNING, VmInfo.STATE_PAUSED, VmInfo.STATE_STOPPING)
    }
}

/** Последний кадр экрана машины, 16:9; пока его нет — значок системы на тёмном. */
class Shot(kit: Kit, os: Os, frame: Bitmap?, dim: Boolean) : FrameLayout(kit.context) {
    init {
        setBackgroundColor(kit.color(R.color.machine_back))
        if (frame != null) addView(ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(frame)
            if (dim) alpha = 0.35f
        }, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        else addView(kit.badge(os, 56), LayoutParams(kit.dp(56), kit.dp(56), Gravity.CENTER))
    }

    override fun onMeasure(width: Int, height: Int) {
        val w = MeasureSpec.getSize(width)
        super.onMeasure(width, MeasureSpec.makeMeasureSpec(w * 9 / 16, MeasureSpec.EXACTLY))
    }
}
