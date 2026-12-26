package hvn.terminal

import android.app.Activity

/** Любая страница приложения. */
abstract class PageActivity : Activity() {
    override fun onStart() {
        super.onStart()
        shown++
    }

    override fun onStop() {
        shown--
        super.onStop()
    }

    companion object {
        private var shown = 0

        /** Видна ли сейчас хоть одна страница; в главном потоке. */
        val seen get() = shown > 0
    }
}
