package hvn.terminal

import android.view.ViewGroup
import android.widget.Button
import android.widget.ToggleButton

/** Кнопки клавиш, которых нет на экранной клавиатуре. */
class KeyBar(private val box: ViewGroup) {
    fun plain(text: String, action: () -> Unit): Button =
        add(Button(box.context, null, android.R.attr.buttonBarButtonStyle), text).apply { setOnClickListener { action() } }

    fun toggle(text: String, set: (Boolean) -> Unit) =
        add(ToggleButton(box.context, null, android.R.attr.buttonBarButtonStyle), text).apply {
            textOn = text
            textOff = text
            setOnCheckedChangeListener { b, on ->
                b.isActivated = on
                b.alpha = if (on) 1f else 0.6f
                set(on)
            }
            alpha = 0.6f
        }

    fun arrows(press: (Key) -> Unit) {
        for ((text, key) in listOf("←" to Key.LEFT, "↑" to Key.UP, "↓" to Key.DOWN, "→" to Key.RIGHT, "Home" to Key.HOME,
            "End" to Key.END, "PgUp" to Key.PAGE_UP, "PgDn" to Key.PAGE_DOWN, "Del" to Key.DELETE)) plain(text) { press(key) }
    }

    private fun <T : Button> add(button: T, text: String): T {
        button.text = text
        button.isFocusable = false                                  // фокус и клавиатура остаются у экрана
        box.addView(button)
        return button
    }
}
