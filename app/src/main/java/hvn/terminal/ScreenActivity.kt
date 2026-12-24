package hvn.terminal

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.util.Rational
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import app.hvn.terminal.R
import hvn.api.VmInfo

/** Экран ВМ. */
class ScreenActivity : HostActivity() {
    private lateinit var id: String
    private lateinit var view: ScreenView
    private lateinit var status: TextView
    private lateinit var keys: View
    private var running = false
    private var opening = false
    private var openedOn = -1                                       // Display, на котором открыт экран
    private var touchpad = false

    /** Почему экрана сейчас нет, со слов службы. */
    private var trouble: String? = null

    /** Почему экран не открылся; по касанию — ещё раз. */
    private var problem: String? = null

    private var fullscreen = false
    private val leaveFullscreen = OnBackInvokedCallback { fullscreen(false) }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        id = intent.getStringExtra(EXTRA_VM) ?: return finish()
        title = intent.getStringExtra(EXTRA_TITLE)
        show(R.layout.screen)
        view = findViewById(R.id.screen)
        status = findViewById(R.id.status)
        keys = findViewById(R.id.keys_box)
        status.setOnClickListener {
            problem = null
            update()
        }
        val choices = getSharedPreferences(CHOICES, MODE_PRIVATE)
        touchpad = choices.getBoolean("$id.touchpad", false)
        view.fit = choices.getBoolean("$id.fit", false)
        view.onReady = ::update
        view.onMouseCaptured = { Toast.makeText(this, R.string.capture_hint, Toast.LENGTH_LONG).show() }
        val bar = KeyBar(findViewById(R.id.keys))
        bar.plain("⌨") { view.showKeyboard() }.contentDescription = getString(R.string.keyboard)
        bar.plain("Esc") { view.press(Key.ESCAPE) }
        bar.plain("Tab") { view.press(Key.TAB) }
        val modifiers = listOf("Ctrl" to GuestKeys.CTRL, "Alt" to GuestKeys.ALT, "Shift" to GuestKeys.SHIFT, "Super" to GuestKeys.SUPER)
            .map { (text, key) -> bar.toggle(text) { view.arm(key, it) } }
        view.onModifiersUsed = { modifiers.forEach { it.isChecked = false } }
        bar.arrows(view::press)
        for (key in Key.entries.filter { it.name.startsWith("F") }) bar.plain(key.name) { view.press(key) }
        view.requestFocus()
    }

    override fun onStart() {
        opening = false
        problem = null
        running = false                                             // до свежего списка
        super.onStart()
    }

    override fun onStop() {
        view.drop()
        super.onStop()
    }

    override fun onVms(vms: Result<List<VmInfo>>) {
        val vm = vms.getOrNull()?.find { it.vmId == id }
        if (vms.isSuccess && vm == null) return finish()
        running = vm?.state == VmInfo.STATE_RUNNING || vm?.state == VmInfo.STATE_PAUSED
        trouble = vms.exceptionOrNull()?.let { HostClient.message(this, it) }
            ?: if (vm?.state == VmInfo.STATE_RUNNING) null else vm?.stateText(this)
        if (!running) {
            view.drop()
            problem = null
        }
        update()
    }

    override fun onUnavailable(text: String, fix: Pair<String, () -> Unit>?) {
        running = false
        trouble = text
        view.drop()
        update()
    }

    private fun update() {
        val client = client
        if (client != null && running && view.ready && !view.shown && !opening && problem == null) {
            opening = true
            val params = view.params()
            client.call({ it.openDisplay(id, params) }, lost = ScreenView::close) { result ->
                opening = false
                result.onSuccess {
                    // Окно могли перенести на другой экран телефона, пока этот открывался.
                    if (running && view.display?.displayId == params.displayId) {
                        openedOn = params.displayId
                        view.show(it)
                        view.setTouchpad(touchpad)
                    } else {
                        ScreenView.close(it)
                    }
                }.onFailure { problem = HostClient.message(this, it) }
                update()
            }
        }
        val text = trouble ?: problem?.let { it + "\n" + getString(R.string.tap_to_connect) }
        status.text = text
        status.isClickable = trouble == null
        status.visibility = if (text == null) View.GONE else View.VISIBLE
    }

    /** Окно службы открыто для одного экрана телефона: на внешнем его надо открыть заново. */
    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        // Сам вид узнаёт о новом экране сразу после этого вызова.
        view.post {
            val display = view.display
            if (!view.shown || display == null || display.displayId == openedOn) return@post
            view.drop()
            update()
        }
    }

    // ---- вид ----

    private fun fullscreen(on: Boolean) {
        if (fullscreen == on) return
        fullscreen = on
        if (on) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, leaveFullscreen)
            Toast.makeText(this, R.string.fullscreen_hint, Toast.LENGTH_SHORT).show()
        } else {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(leaveFullscreen)
        }
        chrome()
    }

    private fun chrome() {
        val hidden = fullscreen || isInPictureInPictureMode
        if (hidden) actionBar?.hide() else actionBar?.show()
        keys.visibility = if (hidden) View.GONE else View.VISIBLE
        window.insetsController?.run {
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (fullscreen) hide(WindowInsets.Type.systemBars()) else show(WindowInsets.Type.systemBars())
        }
    }

    private fun enterPictureInPicture() {
        val picture = view.picture
        val ratio = (picture.width.toFloat() / picture.height).coerceIn(MIN_RATIO, MAX_RATIO)
        view.small = true
        val entered = enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
            .setSourceRectHint(view.pictureRect()).build())
        if (!entered) view.small = false
    }

    override fun onPictureInPictureModeChanged(on: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(on, config)
        view.small = on
        chrome()
    }

    // ---- меню ----

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.screen, menu)
        menu.findItem(R.id.touchpad).isChecked = touchpad
        menu.findItem(R.id.fit).isChecked = view.fit
        menu.findItem(R.id.picture_in_picture).isVisible = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.fullscreen -> fullscreen(true)
            R.id.touchpad -> {
                touchpad = choose(item, "touchpad")
                view.setTouchpad(touchpad)
            }
            R.id.fit -> view.fit = choose(item, "fit")
            R.id.capture -> view.captureMouse()
            R.id.picture_in_picture -> enterPictureInPicture()
            R.id.open_console -> startActivity(Intent(this, ConsoleActivity::class.java).putExtra(EXTRA_VM, id).putExtra(EXTRA_TITLE, title))
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun choose(item: MenuItem, name: String): Boolean {
        item.isChecked = !item.isChecked
        getSharedPreferences(CHOICES, MODE_PRIVATE).edit().putBoolean("$id.$name", item.isChecked).apply()
        return item.isChecked
    }

    private companion object {
        const val CHOICES = "screen"

        /** Пределы Android для картинки в картинке. */
        const val MIN_RATIO = 0.42f
        const val MAX_RATIO = 2.39f
    }
}
