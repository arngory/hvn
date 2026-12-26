package hvn.terminal

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import app.hvn.terminal.R

/** Клавиши, которых нет на экранной клавиатуре: полоской или сеткой. */
class KeyBar(private val kit: Kit) {
    private val keys = ArrayList<View>()
    private val latches = ArrayList<(Boolean) -> Unit>()

    fun plain(text: String, press: () -> Unit) = plain(cap(text), press)

    private fun plain(key: View, press: () -> Unit) {
        kit.tap(key, R.color.card_high, RADIUS, press)
        keys += key.apply { isFocusable = false }                   // фокус и клавиатура остаются у экрана
    }

    /** Остаётся нажатой, пока её не нажмут снова или не позовут [release]. */
    fun latch(text: String, set: (Boolean) -> Unit) {
        val key = cap(text)
        var on = false
        fun show(now: Boolean) {
            on = now
            kit.latch(key, now, RADIUS)
        }
        show(false)
        key.setOnClickListener {
            show(!on)
            set(on)
        }
        key.accessibilityDelegate = kit.checked(TextView::class.java) { on }
        latches += ::show
        keys += key
    }

    fun arrows(press: (Key) -> Unit) {
        for ((text, key) in listOf("←" to Key.LEFT, "↑" to Key.UP, "↓" to Key.DOWN, "→" to Key.RIGHT)) plain(cap(text, 20)) { press(key) }
    }

    /** Нажатые клавиши уже подействовали. */
    fun release() = latches.forEach { it(false) }

    fun strip(): View = HorizontalScrollView(kit.context).apply {
        isHorizontalScrollBarEnabled = false
        addView(LinearLayout(context).apply {
            setPadding(kit.dp(4), kit.dp(6), kit.dp(4), kit.dp(6))
            for (key in keys) addView(key, LinearLayout.LayoutParams(WRAP_CONTENT, kit.dp(48)).apply { setMargins(kit.dp(3), 0, kit.dp(3), 0) })
        })
    }

    fun grid(columns: Int): View = kit.run {
        column(*keys.chunked(columns).map { even(*it.toTypedArray(), gap = 6) }.toTypedArray(), gap = 6)
    }

    private fun cap(text: String, size: Int = 15) = kit.text(text, size, bold = true).apply {
        gravity = Gravity.CENTER
        minWidth = kit.dp(48)
        minHeight = kit.dp(48)
        setPadding(kit.dp(10), 0, kit.dp(10), 0)
    }

    private companion object {
        const val RADIUS = 12
    }
}
