package hvn.terminal

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.hardware.input.InputManager
import android.os.Bundle
import android.util.Rational
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import app.hvn.terminal.R
import hvn.api.VmCreateParams
import hvn.api.VmDisplaySize
import hvn.api.VmInfo

/**
 * Экран машины: картинка во всё окно, и вся она принимает касания. Управление — в панели, которая выдвигается от правого края.
 * На широком окне, если палец двигает мышь, рядом с картинкой стоят клавиши и тачпад.
 */
class ScreenActivity : MachineActivity() {
    private lateinit var id: String
    private lateinit var kit: Kit
    private lateinit var view: ScreenView
    private lateinit var root: LinearLayout

    /** Картинка и всё, что поверх неё. */
    private lateinit var stage: FrameLayout

    /** Клавиши над экранной клавиатурой. */
    private lateinit var strip: FrameLayout

    /** Клавиши и тачпад рядом с картинкой. */
    private lateinit var side: FrameLayout
    private lateinit var handle: View
    private lateinit var panel: View
    private lateinit var notice: Notice
    private var bars = emptyList<KeyBar>()

    private var running = false
    private var opening = false
    private var openedOn = -1                                       // Display, на котором открыт экран
    private var density = 0
    private var wide = false
    private var typing = false
    private var panelOpen = false
    private var touchpad = false

    /** Почему экрана сейчас нет, со слов службы, и что с этим сделать. */
    private var trouble: Pair<String, Pair<String, () -> Unit>?>? = null

    /** Почему экран не открылся. */
    private var problem: String? = null

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        id = intent.getStringExtra(EXTRA_VM) ?: return finish()
        title = intent.getStringExtra(EXTRA_TITLE)
        touchpad = Machines.touchpad(this, id)
        window.addFlags(WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
        hideBars(window)
        view = ScreenView(this)
        strip = FrameLayout(this)
        side = FrameLayout(this)
        stage = FrameLayout(this)
        root = LinearLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(stage, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
                addView(strip, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(side)
        }
        stage.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        build()
        kit.inside(root) {
            typing = it
            arrange()
        }
        setContentView(root)
        view.onReady = ::update
        view.onClosed = {
            problem = getString(R.string.screen_closed)
            update()
        }
        view.onFrame = { runCatching { Machines.keepFrame(applicationContext, id, it) } }
        view.onMouseCaptured = { Toast.makeText(this, R.string.capture_hint, Toast.LENGTH_LONG).show() }
        view.onModifiersUsed = { bars.forEach(KeyBar::release) }
        view.requestFocus()
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, ::back)
    }

    /** Всё, кроме самой картинки: размеры здесь — от плотности экрана, а набор кнопок — от ширины окна. */
    private fun build() {
        density = resources.configuration.densityDpi
        wide = wide(this)
        kit = Kit.dark(this)
        if (stage.childCount > 1) stage.removeViews(1, stage.childCount - 1)
        strip.removeAllViews()
        side.removeAllViews()
        view.disarm()
        handle = FrameLayout(this).apply {
            addView(kit.icon(R.drawable.i_go, R.color.ink, 20).apply {
                scaleX = -1f
                background = kit.fill(R.color.card, 10)
            }, FrameLayout.LayoutParams(kit.dp(20), kit.dp(56), Gravity.END or Gravity.CENTER_VERTICAL))
            contentDescription = getString(R.string.panel)
            setOnClickListener { openPanel(true) }
            // Жест «назад» от этого же края отнял бы касание.
            addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ -> v.systemGestureExclusionRects = listOf(Rect(0, 0, r - l, b - t)) }
        }
        val tools = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tools(tools, inSide = false)
        tools.addView(kit.iconButton(R.drawable.i_go, getString(R.string.hide_panel)) { openPanel(false) })
        panel = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            background = kit.fill(R.color.card, 28)
            setPadding(kit.dp(6), kit.dp(8), kit.dp(6), kit.dp(8))
            addView(tools)
        }
        val message = FrameLayout(this)
        stage.addView(handle, FrameLayout.LayoutParams(kit.dp(32), kit.dp(72), Gravity.END or Gravity.CENTER_VERTICAL))
        stage.addView(panel, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = kit.dp(8) })
        stage.addView(message, FrameLayout.LayoutParams(minOf(kit.dp(400), resources.displayMetrics.widthPixels - kit.dp(32)), WRAP_CONTENT, Gravity.CENTER))
        notice = Notice(kit, message)
        view.over = listOf(handle, panel, message)
        val above = KeyBar(kit).apply {
            common(this)
            arrows(view::press)
            for ((text, key) in FAR + ("Del" to Key.DELETE)) plain(text) { view.press(key) }
            functions(this)
        }
        strip.addView(above.strip())
        val beside = KeyBar(kit).apply {
            common(this)
            for ((text, key) in listOf("Home" to Key.HOME, "End" to Key.END)) plain(text) { view.press(key) }
            arrows(view::press)
        }
        side.addView(controls(beside), FrameLayout.LayoutParams(kit.dp(SIDE), MATCH_PARENT))
        bars = listOf(above, beside)
    }

    private fun common(bar: KeyBar) {
        bar.plain("Esc") { view.press(Key.ESCAPE) }
        bar.plain("Tab") { view.press(Key.TAB) }
        for ((text, key) in listOf("Ctrl" to GuestKeys.CTRL, "Alt" to GuestKeys.ALT, "Shift" to GuestKeys.SHIFT, "Super" to GuestKeys.SUPER)) {
            bar.latch(text) { view.arm(key, it) }
        }
    }

    private fun functions(bar: KeyBar) {
        for (key in Key.entries.filter { it.name.matches(FUNCTION) }) bar.plain(key.name) { view.press(key) }
    }

    private fun tools(to: LinearLayout, inSide: Boolean) {
        fun tool(icon: Int, label: Int, on: Boolean = false, click: () -> Unit) = to.addView(
            kit.iconButton(icon, getString(label), if (on) R.color.on_primary else R.color.ink, if (on) R.color.primary else 0) {
                openPanel(false)
                click()
            })
        tool(R.drawable.i_back, R.string.to_machine) { toMachine(id) }
        tool(R.drawable.i_keyboard, R.string.keyboard) { view.showKeyboard() }
        if (inSide || wide) tool(R.drawable.i_touchpad, R.string.touchpad, on = inSide) { setTouchpad(!inSide) }
        tool(R.drawable.i_console, R.string.console) { vm()?.let(::console) }
        if (packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            tool(R.drawable.i_pip, R.string.picture_in_picture) { enterPictureInPicture() }
        }
        tool(R.drawable.i_more, R.string.more) { vm()?.let(::menu) }
    }

    private fun controls(keys: KeyBar) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(kit.color(R.color.background))
        setPadding(kit.dp(8), kit.dp(8), kit.dp(8), kit.dp(8))
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER
            tools(this, inSide = true)
        })
        addView(keys.grid(4), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = kit.dp(12) })
        addView(Pad(context, getString(R.string.touchpad), view::moveMouse).apply {
            background = kit.fill(R.color.card_high, 20)
            foreground = context.getDrawable(R.drawable.i_touchpad)
            foregroundGravity = Gravity.CENTER
            foregroundTintList = ColorStateList.valueOf(kit.color(R.color.note))
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = kit.dp(12) })
        val buttons = listOf(R.string.mouse_left to MotionEvent.BUTTON_PRIMARY, R.string.mouse_right to MotionEvent.BUTTON_SECONDARY)
            .map { (name, button) -> MouseButton(context, getString(name)) { view.mouseButton(button, it) }.apply {
                background = kit.fill(R.color.card_high, 16)
            } }
        addView(kit.even(*buttons.toTypedArray()), LinearLayout.LayoutParams(MATCH_PARENT, kit.dp(56)).apply { topMargin = kit.dp(8) })
    }

    override fun onStart() {
        opening = false
        problem = null
        running = false                                             // до свежего списка
        super.onStart()
    }

    override fun onStop() {
        if (::view.isInitialized) view.drop()
        super.onStop()
    }

    // ---- состояние машины ----

    private fun vm() = vms.find { it.vmId == id }

    override fun render() {
        val vm = vm() ?: return finish()
        running = vm.state == VmInfo.STATE_RUNNING || vm.state == VmInfo.STATE_PAUSED
        if (!running) {
            view.drop()
            problem = null
        }
        trouble = Notice.of(this, vm, busy(vm), { start(vm) }, { resume(vm) })
        view.fixed = if (Machines.fit(this, vm)) null else Machines.size(this, id)
        update()
    }

    override fun onUnavailable(text: String, fix: Pair<String, () -> Unit>?) {
        if (isFinishing) return
        running = false
        trouble = text to fix
        view.drop()
        update()
    }

    private fun update() {
        val moved = arrange()                                       // место картинки изменилось: открывать, когда оно станет известно
        val client = client
        if (!moved && client != null && running && view.ready && !view.shown && !opening && problem == null) {
            opening = true
            val params = view.params()
            client.call({ it.openDisplay(id, params) }, lost = ScreenView::close) { result ->
                opening = false
                result.onSuccess {
                    // Окно могли перенести на другой экран телефона, пока этот открывался.
                    if (running && view.display?.displayId == params.displayId) {
                        openedOn = params.displayId
                        view.framed = version >= 2
                        view.show(it)
                        view.setTouchpad(touchpad && side.visibility != View.VISIBLE)
                    } else {
                        ScreenView.close(it)
                    }
                }.onFailure { problem = HostClient.message(this, it) }
                update()
            }
        }
        val said = trouble ?: problem?.let { it to (getString(R.string.open_again) to {
            problem = null
            update()
        }) }
        notice.say(said.takeUnless { isInPictureInPictureMode })
    }

    /** Окно службы открыто для одного экрана телефона: на внешнем его надо открыть заново. */
    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        if (config.densityDpi != density || wide(this) != wide) build()
        arrange()
        // Сам вид узнаёт о новом экране сразу после этого вызова.
        view.post {
            val display = view.display
            if (view.shown && display != null && display.displayId != openedOn) view.drop()
            update()
        }
    }

    // ---- вид ----

    /** Что сейчас видно, кроме картинки; true — её место изменилось. */
    private fun arrange(): Boolean {
        val whole = isInPictureInPictureMode
        val beside = !whole && touchpad && version >= 2 && wide
        val before = side.visibility
        val keys = strip.visibility
        fun show(v: View, on: Boolean) {
            v.visibility = if (on) View.VISIBLE else View.GONE
        }
        show(side, beside)
        show(strip, typing && !beside && !whole)
        show(panel, panelOpen && !beside && !whole)
        show(handle, !panelOpen && !beside && !whole)
        // Спрятанная кнопка держала бы Ctrl у гостя, а отпустить её было бы нечем.
        if (before != side.visibility || keys != strip.visibility) view.disarm()
        if (before == side.visibility) return false
        view.setTouchpad(touchpad && !beside)
        return true
    }

    private fun openPanel(on: Boolean) {
        panelOpen = on
        arrange()
    }

    /** Касания у края легко принять за жест «назад»: с первого раза он только показывает панель. */
    private fun back() {
        if (panelOpen || side.visibility == View.VISIBLE || !view.shown) finish() else openPanel(true)
    }

    /** Касание картинки достаётся окну службы, а сюда приходит только известие о нём. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (panelOpen && (event.actionMasked == MotionEvent.ACTION_OUTSIDE || event.actionMasked == MotionEvent.ACTION_DOWN && !panel.hit(event))) {
            openPanel(false)
        }
        return super.dispatchTouchEvent(event)
    }

    private fun View.hit(event: MotionEvent) = Rect().also(::getGlobalVisibleRect).contains(event.x.toInt(), event.y.toInt())

    private fun setTouchpad(on: Boolean) {
        touchpad = on
        Machines.keepTouchpad(this, id, on)
        arrange()
        view.setTouchpad(on && side.visibility != View.VISIBLE)
    }

    private fun setFit(on: Boolean) {
        Machines.keepFit(this, id, on)
        view.fixed = if (on) null else Machines.size(this, id)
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
        moved = true
        view.small = on
        panelOpen = false
        update()
    }

    // ---- меню ----

    private fun sheet(fill: Kit.Sheet.() -> Unit): Dialog = kit.sheet(fill).also { hideBars(it.window!!) }

    private fun menu(vm: VmInfo) = sheet { kit.run {
        val can = Action.of(vm.state)
        body.add(text(getString(R.string.finger), 14, R.color.note).apply { setPadding(dp(4), 0, dp(4), 0) }, 0)
        body.add(segments(listOf(getString(R.string.finger_touch), getString(R.string.finger_mouse)), if (touchpad) 1 else 0) { setTouchpad(it == 1) }, 8)
        body.add(text(getString(R.string.screen_size), 14, R.color.note).apply { setPadding(dp(4), 0, dp(4), 0) }, 14)
        body.add(segments(listOf(getString(R.string.size_window), getString(R.string.size_fixed)), if (view.fixed == null) 0 else 1) { setFit(it == 0) }, 8)
        body.add(Space(context), 6)
        action(R.drawable.i_keyboard, "Ctrl + Alt + Del", getString(R.string.more_keys)) { keys() }
        if (mouse()) action(R.drawable.i_touchpad, getString(R.string.capture), getString(R.string.capture_hint)) { view.captureMouse() }
        if (vm.usb && Action.USB in can) for (d in details.usb) {
            val here = d.attachedTo == vm.vmId
            if (!here && d.attachedTo != null) continue
            action(R.drawable.i_usb, UsbNames.title(d.label, d.vendorId, d.productId), getString(if (here) R.string.usb_here else R.string.usb_free)) {
                if (here) detachUsb(vm, d) else attachUsb(vm, d)
            }
        }
        if (vm.sharedFolder && Action.FILES in can) action(R.drawable.i_folder, getString(R.string.shared_folder), getString(R.string.open_in_files)) { folder(vm) }
        if (Action.SHUT_DOWN in can) {
            line()
            action(R.drawable.i_power, getString(R.string.shut_down), getString(R.string.shut_down_note)) { shutDown(vm) }
        }
    } }

    private fun mouse() = getSystemService(InputManager::class.java).run {
        inputDeviceIds.any { id -> getInputDevice(id)?.let { !it.isVirtual && it.supportsSource(InputDevice.SOURCE_MOUSE) } == true }
    }

    private fun keys() = sheet { kit.run {
        val chords = KeyBar(this)
        fun chord(text: String, vararg codes: Int) = chords.plain(text) {
            dialog.dismiss()
            view.chord(*codes)
        }
        chord("Ctrl+Alt+Del", GuestKeys.CTRL, GuestKeys.ALT, GuestKeys.code(Key.DELETE))
        chord("Alt+F4", GuestKeys.ALT, GuestKeys.code(Key.F4))
        chord("PrtSc", GuestKeys.PRINT_SCREEN)
        body.add(chords.grid(3), 0)
        body.add(KeyBar(this).also(::functions).grid(4), 14)
    } }

    companion object {
        /** Ширина столбца с клавишами и тачпадом, dp. */
        private const val SIDE = 304

        /** Пределы Android для картинки в картинке. */
        private const val MIN_RATIO = 0.42f
        private const val MAX_RATIO = 2.39f
        private val FUNCTION = Regex("F\\d+")
        private val FAR = listOf("Home" to Key.HOME, "End" to Key.END, "PgUp" to Key.PAGE_UP, "PgDn" to Key.PAGE_DOWN)

        fun wide(context: Context) = context.resources.configuration.run { screenWidthDp >= 840 && smallestScreenWidthDp >= 600 }

        private fun hideBars(window: Window) = window.insetsController!!.run {
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsets.Type.systemBars())
        }

        /** С каким размером запускать машину: под место, которое займёт её картинка, или с постоянным. */
        fun guestSize(page: Activity, vm: VmInfo): VmDisplaySize {
            val metrics = page.windowManager.currentWindowMetrics
            val around = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.displayCutout() or WindowInsets.Type.captionBar())
            val density = page.resources.displayMetrics.density
            val beside = if (Machines.touchpad(page, vm.vmId) && wide(page)) (SIDE * density).toInt() else 0
            val width = metrics.bounds.width() - around.left - around.right - beside
            val height = metrics.bounds.height() - around.top - around.bottom
            // Рабочий стол начинает с размера окна, даже если дальше не должен за ним следовать.
            val fit = vm.desktop != VmCreateParams.DESKTOP_NONE || Machines.fit(page, vm)
            // Имя пользователя бывает только у готовых облачных образов, а в них — одна консоль; что в остальных, неизвестно.
            val text = Machines.user(page, vm.vmId) != null && !vm.installMedia
            val guest = if (fit) Picture.guest(width, height, density) else Picture.fixed(width, height, text)
            val place = Picture.inside(width, height, guest)
            return VmDisplaySize().apply {
                viewWidth = place.width
                viewHeight = place.height
                guestWidth = guest.width
                guestHeight = guest.height
                guestDpi = if (fit) Picture.dpi(density) else Picture.DPI
            }
        }
    }
}

/** Почему экрана или консоли сейчас нет, и кнопка, которая это исправит. */
class Notice(private val kit: Kit, private val box: FrameLayout) {
    private var said: Pair<String, String?>? = null

    init {
        box.visibility = View.GONE
    }

    fun say(text: Pair<String, Pair<String, () -> Unit>?>?) {
        val next = text?.let { it.first to it.second?.first }
        if (next == said) return
        said = next
        box.removeAllViews()
        box.visibility = if (text == null) View.GONE else View.VISIBLE
        if (text != null) box.addView(kit.hint(text.first, *listOfNotNull(text.second).toTypedArray()))
    }

    companion object {
        /** null — машина работает. */
        fun of(page: Context, vm: VmInfo, busy: Boolean, start: () -> Unit, resume: () -> Unit): Pair<String, Pair<String, () -> Unit>?>? {
            if (vm.state == VmInfo.STATE_RUNNING) return null
            val can = if (busy) emptySet() else Action.of(vm.state)
            val error = if (vm.state == VmInfo.STATE_ERROR && vm.lastErrorCode != 0) HostClient.message(page, vm.lastErrorCode, vm.lastErrorMessage) else null
            return listOfNotNull(Words(page).state(vm), error).joinToString("\n") to when {
                Action.START in can -> page.getString(R.string.start) to start
                Action.RESUME in can -> page.getString(R.string.resume) to resume
                else -> null
            }
        }
    }
}

/** Тачпад: касания уходят гостю как есть, жесты разбирает служба. */
@SuppressLint("ViewConstructor")
private class Pad(context: Context, name: String, private val move: (MotionEvent) -> Unit) : View(context) {
    init {
        contentDescription = name
    }

    @SuppressLint("ClickableViewAccessibility")                     // щелчок с TalkBack — кнопками под тачпадом
    override fun onTouchEvent(event: MotionEvent): Boolean {
        move(event)
        return true
    }
}

/** Кнопка мыши: нажата, пока её держит палец. */
@SuppressLint("ViewConstructor")
private class MouseButton(context: Context, name: String, private val press: (Boolean) -> Unit) : View(context) {
    init {
        contentDescription = name
        isClickable = true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> hold(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> hold(false)
        }
        return true
    }

    private fun hold(on: Boolean) {
        alpha = if (on) 0.6f else 1f
        press(on)
    }

    /** Так нажимает TalkBack. */
    override fun performClick(): Boolean {
        super.performClick()
        press(true)
        press(false)
        return true
    }
}
