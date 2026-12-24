package hvn.terminal

import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager

/** Кто принимает набранное на экранной клавиатуре. */
interface Typist {
    fun typed(text: CharSequence)
    fun press(key: Key)
    fun erase(count: Int)

    /** Ctrl или Alt ждёт следующего знака. */
    val modifierHeld: Boolean
}

/** Экранная клавиатура. Гостю уходит только законченное: недобранное слово она ещё может заменить. */
class Typing(private val view: View, private val to: Typist) : BaseInputConnection(view, false) {
    private var composing = ""

    /** Недобранное человек набрал раньше, чем нажал кнопку или клавишу. */
    fun finishWord() {
        if (finish()) view.context.getSystemService(InputMethodManager::class.java)!!.restartInput(view)
    }

    override fun commitText(text: CharSequence, position: Int): Boolean {
        composing = ""
        to.typed(text)
        return true
    }

    override fun setComposingText(text: CharSequence, position: Int): Boolean {
        composing = text.toString()
        if (to.modifierHeld) finishWord()                           // Ctrl+C не ждёт конца слова
        return true
    }

    override fun finishComposingText(): Boolean {
        finish()
        return true
    }

    /** true — было что отправить. */
    private fun finish(): Boolean {
        val text = composing
        composing = ""
        to.typed(text)
        return text.isNotEmpty()
    }

    override fun deleteSurroundingText(before: Int, after: Int): Boolean {
        to.erase(before.coerceAtMost(MAX_DELETE))
        return true
    }

    override fun deleteSurroundingTextInCodePoints(before: Int, after: Int) = deleteSurroundingText(before, after)

    override fun performEditorAction(action: Int): Boolean {
        to.press(Key.ENTER)
        return true
    }

    companion object {
        private const val MAX_DELETE = 64

        /** Без подсказок и запоминания: здесь набирают команды и пароли. */
        fun describe(info: EditorInfo) {
            info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            info.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_NONE
        }

        val KEYS = mapOf(
            KeyEvent.KEYCODE_DPAD_UP to Key.UP, KeyEvent.KEYCODE_DPAD_DOWN to Key.DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT to Key.LEFT, KeyEvent.KEYCODE_DPAD_RIGHT to Key.RIGHT,
            KeyEvent.KEYCODE_MOVE_HOME to Key.HOME, KeyEvent.KEYCODE_MOVE_END to Key.END,
            KeyEvent.KEYCODE_PAGE_UP to Key.PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN to Key.PAGE_DOWN,
            KeyEvent.KEYCODE_INSERT to Key.INSERT, KeyEvent.KEYCODE_FORWARD_DEL to Key.DELETE,
            KeyEvent.KEYCODE_DEL to Key.BACKSPACE, KeyEvent.KEYCODE_TAB to Key.TAB, KeyEvent.KEYCODE_ESCAPE to Key.ESCAPE,
            KeyEvent.KEYCODE_ENTER to Key.ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER to Key.ENTER,
            KeyEvent.KEYCODE_F1 to Key.F1, KeyEvent.KEYCODE_F2 to Key.F2, KeyEvent.KEYCODE_F3 to Key.F3,
            KeyEvent.KEYCODE_F4 to Key.F4, KeyEvent.KEYCODE_F5 to Key.F5, KeyEvent.KEYCODE_F6 to Key.F6,
            KeyEvent.KEYCODE_F7 to Key.F7, KeyEvent.KEYCODE_F8 to Key.F8, KeyEvent.KEYCODE_F9 to Key.F9,
            KeyEvent.KEYCODE_F10 to Key.F10, KeyEvent.KEYCODE_F11 to Key.F11, KeyEvent.KEYCODE_F12 to Key.F12,
        )
    }
}
