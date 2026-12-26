package hvn.terminal

import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import app.hvn.terminal.R
import hvn.api.VmCreateParams

/** Ход создания машины: что уже сделано и что впереди. */
class OrderPage(private val kit: Kit, private val on: Events) {
    interface Events {
        fun back()
        fun autostart(on: Boolean)
        fun anyNetwork(on: Boolean)
        fun retry()
        fun cancel()
    }

    private val context = kit.context
    private val words = Words(context)
    val page = kit.page("", on::back)

    private val title = kit.text("", 20, bold = true).apply { gravity = Gravity.CENTER }
    private val bar = kit.meter(null)
    private val done = kit.text("", 14, R.color.note)
    private val dots = Order.Step.entries.map { Dot() }
    private var drawn: Order? = null

    fun show(order: Order) {
        val old = drawn
        drawn = order
        // Ход меняется часто, всё остальное — только когда его меняет человек или случилась ошибка.
        if (old == null || old.copy(step = order.step, done = order.done, total = order.total) != order) build(order)
        title.text = when {
            order.error != null -> context.getString(R.string.order_stopped)
            order.step == Order.Step.WAIT -> words.order(order)
            order.step == Order.Step.DOWNLOAD -> context.getString(R.string.order_downloading, order.release.title)
            else -> words.order(order.copy(total = 0))
        }
        bar.visibility = if (order.error == null) View.VISIBLE else View.INVISIBLE
        bar.isIndeterminate = order.total <= 0 || order.step == Order.Step.CHECK
        bar.progress = Sizes.percent(order.done, order.total) * 10
        done.text = when {
            order.step == Order.Step.COPY && order.total > 0 -> words.percent(Sizes.percent(order.done, order.total))
            order.total > 0 -> words.part(order.done, order.total)
            else -> words.size(order.release.bytes)
        }
        dots.forEachIndexed { i, dot -> dot.show(i + 1 - maxOf(order.step.ordinal, 1), order.error != null) }
    }

    private fun build(order: Order) = kit.run {
        page.head(order.plan.name, null)
        for (v in listOf(title, bar, done)) (v.parent as? LinearLayout)?.removeView(v)
        page.body.removeAllViews()
        page.foot.removeAllViews()
        page.body.run {
            add(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = fill(R.color.card_high, 28)
                setPadding(dp(20), dp(28), dp(20), dp(22))
                addView(badge(order.plan.os, 88))
                add(title, 16)
                add(bar, 14)
                add(LinearLayout(context).apply {
                    addView(done, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(text(order.release.site, 14, R.color.note))
                }, 14)
            }, 0)
            if (order.error != null) add(alarm(context.getString(R.string.order_failed), order.error, context.getString(R.string.retry) to on::retry), 20)
            else if (order.broken) add(button(context.getString(R.string.retry_now), Kit.Kind.TONE, click = on::retry), 14)
            val desktop = order.plan.wantedDesktop != VmCreateParams.DESKTOP_NONE
            val last = if (!desktop) context.getString(R.string.step_start)
            else context.getString(R.string.step_desktop, words.desktop(order.plan.wantedDesktop))
            add(card(
                row(context.getString(R.string.step_download), context.getString(R.string.step_download_note), dots[0]),
                row(context.getString(R.string.step_check), null, dots[1]),
                row(context.getString(R.string.step_disk, words.size(order.plan.diskGib.toLong() shl 30)), null, dots[2]),
                row(last, if (desktop) context.getString(R.string.step_desktop_note) else null, dots[3])), 20)
            add(card(
                switch(context.getString(R.string.autostart), null, 0, order.autostart, on::autostart),
                switch(context.getString(R.string.any_network), null, 0, order.anyNetwork, on::anyNetwork)), 20)
        }
        page.foot.add(button(context.getString(R.string.cancel_download), Kit.Kind.TEXT, click = on::cancel), 0)
    }

    /** Кружок шага: впереди — пустой, сейчас — закрашен, позади — с галочкой. */
    private inner class Dot : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val check = context.getDrawable(R.drawable.i_check)!!.mutate()
        private var left = 1
        private var failed = false

        init {
            layoutParams = LinearLayout.LayoutParams(kit.dp(28), kit.dp(28))
        }

        /** [left] — сколько шагов до этого: 0 — он идёт, меньше — сделан. */
        fun show(left: Int, failed: Boolean) {
            this.left = left
            this.failed = failed
            contentDescription = context.getString(if (left < 0) R.string.step_done else if (left == 0) R.string.step_now else R.string.step_later)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val r = width / 2f
            val edge = kit.dp(1).toFloat()
            paint.style = Paint.Style.FILL
            paint.color = kit.color(if (left < 0) R.color.primary else if (failed) R.color.alarm else R.color.accent)
            if (left <= 0) canvas.drawCircle(r, r, r - edge, paint)
            if (left >= 0) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2 * edge
                paint.color = kit.color(if (left > 0) R.color.outline else if (failed) R.color.danger else R.color.primary)
                canvas.drawCircle(r, r, r - edge, paint)
            } else {
                val inside = width / 6
                check.setBounds(inside, inside, width - inside, height - inside)
                check.setTint(kit.color(R.color.on_primary))
                check.draw(canvas)
            }
        }
    }
}
