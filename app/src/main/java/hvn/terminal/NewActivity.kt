package hvn.terminal

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import app.hvn.terminal.R
import hvn.api.VmCreateParams
import hvn.api.VmInfo
import java.util.Properties
import kotlin.concurrent.thread

/** Новая машина: откуда система, какой быть машине, её сеть и устройства. */
class NewActivity : HostActivity() {
    private enum class Step { SOURCE, SETUP, NETWORK, DEVICES }
    private enum class Source { EMPTY, INSTALLER, IMAGE }

    private lateinit var kit: Kit
    private lateinit var words: Words
    private lateinit var page: Kit.Page
    private var vms = emptyList<VmInfo>()

    /** Почему службы нет; null — связь есть. */
    private var trouble: Pair<String, Pair<String, () -> Unit>?>? = null
    private var version = 0

    private var step = Step.SOURCE
    private var ownFile = false
    private var release = Release.DEBIAN
    private var source = Source.EMPTY
    private var uri: Uri? = null

    /** Выбранный файл; null — ещё не прочитан. */
    private var file: Result<ImageFile>? = null

    /** Для чего составлен [plan]: выпуск, файл или пустой диск. */
    private var begun = ""
    private var plan = Plan()
    private var sending: Sending? = null
    private val back = OnBackInvokedCallback { go(if (step == Step.SETUP) Step.SOURCE else Step.SETUP) }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        kit = Kit(this)
        words = Words(this)
        page = kit.page(getString(R.string.new_machine), { if (step == Step.SOURCE) finish() else back.onBackInvoked() })
        sending = (lastNonConfigurationInstance as? Sending)?.also { it.page = this }
        ownFile = saved?.getBoolean(EXTRA_OWN_FILE) ?: intent.getBooleanExtra(EXTRA_OWN_FILE, false)
        if (saved != null) {
            release = Release.entries[saved.getInt(RELEASE)]
            source = Source.entries[saved.getInt(SOURCE)]
            begun = saved.getString(BEGUN, "")
            saved.getSerializable(PLAN, Properties::class.java)?.let { plan = Plan.load(it) }
            saved.getParcelable(FILE, Uri::class.java)?.let(::read)
        }
        setContentView(page.root)
        go(Step.entries[saved?.getInt(STEP) ?: 0])
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBoolean(EXTRA_OWN_FILE, ownFile)
        out.putInt(RELEASE, release.ordinal)
        out.putInt(SOURCE, source.ordinal)
        out.putString(BEGUN, begun)
        out.putInt(STEP, step.ordinal)
        out.putParcelable(FILE, uri)
        out.putSerializable(PLAN, Properties().also(plan::save))
    }

    override fun onVms(vms: Result<List<VmInfo>>) {
        val before = version to trouble
        this.vms = vms.getOrDefault(this.vms)
        version = client?.version ?: 0
        trouble = vms.exceptionOrNull()?.let { HostClient.message(this, it) to null }
        if (before != version to trouble) draw()                    // чужие машины меняются сами, а здесь человек печатает
    }

    override fun onUnavailable(text: String, fix: Pair<String, () -> Unit>?) {
        trouble = text to fix
        draw()
    }

    private fun go(to: Step) {
        if (step == Step.SOURCE && to != Step.SOURCE) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
        }
        if (step != Step.SOURCE && to == Step.SOURCE) onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back)
        step = to
        draw()
        (page.body.parent.parent as View).scrollTo(0, 0)
    }

    private fun draw() {
        trouble?.let { (text, fix) ->
            page.head(getString(R.string.new_machine), null)
            return kit.trouble(page, text, fix)
        }
        page.body.removeAllViews()
        page.foot.removeAllViews()
        when (step) {
            Step.SOURCE -> source()
            Step.SETUP -> setup()
            Step.NETWORK -> part(R.string.part_network, parts().network(plan, proxySet = false, locked = false, ::change, ::copy))
            Step.DEVICES -> part(R.string.part_devices, parts().devices(plan, locked = false, ::change))
        }
    }

    private fun add(view: View, gap: Int = 14) = kit.run { page.body.add(view, gap) }

    private fun foot(title: String, on: Boolean = true, click: () -> Unit) {
        val button = kit.button(title, click = click)
        if (!on) kit.freeze(button)
        page.foot.addView(button)
    }

    private fun part(title: Int, views: List<View>) {
        page.head(getString(title), plan.name.trim().ifEmpty { null })
        views.forEach { add(it, if (it.isAccessibilityHeading) 20 else 10) }
        foot(getString(R.string.done)) { go(Step.SETUP) }
    }

    /** Поля и ползунки показывают новое сами, а сеть и устройства от перемены выглядят иначе. */
    private fun change(edit: (Plan) -> Plan) {
        plan = edit(plan)
        if (step != Step.DEVICES) draw()
    }

    private fun parts() = PlanParts(kit, version >= 2, vms.flatMap(PortPair::of))

    // ---- откуда система ----

    private fun source() {
        page.head(getString(R.string.new_machine), null)
        add(kit.segments(listOf(getString(R.string.source_download), getString(R.string.source_file)), if (ownFile) 1 else 0) {
            ownFile = it == 1
            draw()
        })
        if (ownFile) ownFile() else download()
    }

    private fun download() {
        add(kit.chooser(Release.entries.map { r ->
            kit.row(r.title, getString(r.note), kit.badge(r.os), kit.text(words.size(r.bytes), 14, R.color.note), bold = true)
        }, release.ordinal) {
            release = Release.entries[it]
            page.foot.removeAllViews()
            next()
        }, 20)
        add(kit.note(getString(R.string.source_note)))
        next()
    }

    /** Умеет ли служба ставить стол, известно, только когда она ответит. */
    private fun next() = foot(getString(R.string.next_with, release.title), version > 0) {
        val desktop = if (release.desktop && version >= 2) desktopFor(this) else VmCreateParams.DESKTOP_NONE
        begin(Source.IMAGE, release.os.title, release.os, desktop)
    }

    private fun ownFile() {
        val uri = uri
        val file = file
        val image = file?.getOrNull()
        if (uri == null) add(kit.button(getString(R.string.pick), icon = R.drawable.i_file) { choose() }, 20)
        else kit.run {
            val installer = image?.probe?.kind == ImageProbe.Kind.INSTALLER
            val again = button(getString(R.string.pick_another), Kit.Kind.OUTLINE) { choose() }
            this@NewActivity.add(card(row(image?.name ?: uri.lastPathSegment.orEmpty(), if (image == null) null else words.size(image.size),
                icon(if (installer) R.drawable.i_disc else R.drawable.i_disk)), inset(again)), 20)
            when {
                file == null -> this@NewActivity.add(meter(null))
                image == null -> this@NewActivity.add(alarm(getString(R.string.bad_image_title), HostClient.message(context, file.exceptionOrNull()!!)))
                else -> this@NewActivity.add(verdict(image))
            }
        }
        if (image == null) {
            add(kit.heading(getString(R.string.suits)), 20)
            add(kit.card(kit.row(getString(R.string.suits_disk), getString(R.string.suits_disk_note), kit.icon(R.drawable.i_disk)),
                kit.row(getString(R.string.suits_installer), getString(R.string.suits_installer_note), kit.icon(R.drawable.i_disc))), 8)
        }
        add(kit.card(kit.link(getString(R.string.empty_disk), getString(R.string.empty_disk_note), R.drawable.i_plus) {
            begin(Source.EMPTY, "Linux", Os.LINUX, VmCreateParams.DESKTOP_NONE)
        }), 20)
        if (image != null) foot(getString(R.string.next), image.problem == null) {
            val os = Os.of(image.name)
            val name = if (os != Os.LINUX) os.title else image.name.substringBeforeLast('.').ifBlank { os.title }
            begin(if (image.probe.kind == ImageProbe.Kind.INSTALLER) Source.INSTALLER else Source.IMAGE, name, os, VmCreateParams.DESKTOP_NONE)
        }
    }

    /** Кнопка внутри карточки. */
    private fun inset(button: View) = LinearLayout(this).apply {
        setPadding(kit.dp(16), kit.dp(4), kit.dp(16), kit.dp(14))
        gravity = Gravity.CENTER
        addView(button, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun verdict(image: ImageFile): View {
        val problem = image.problem
        val arm = image.probe.arch == ImageProbe.Arch.ARM
        return when {
            problem != null -> kit.alarm(getString(R.string.bad_image_title), getString(problem))
            image.probe.kind == ImageProbe.Kind.INSTALLER ->
                kit.good(getString(if (arm) R.string.good_installer_arm else R.string.good_installer), getString(R.string.good_installer_note))
            image.probe.kind == ImageProbe.Kind.DISK ->
                kit.good(getString(if (arm) R.string.good_disk_arm else R.string.good_disk), getString(R.string.good_disk_note))
            else -> kit.hint(getString(R.string.unknown_image))
        }
    }

    private fun choose() {
        chooseFile(ImageFile.CHOOSE, CHOSEN)
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        val chosen = data?.data
        if (request != CHOSEN || result != RESULT_OK || chosen == null) return
        read(chosen)
        draw()
    }

    private fun read(chosen: Uri) {
        uri = chosen
        file = null
        val files = applicationContext.contentResolver
        thread {
            val read = runCatching { ImageFile.read(files, chosen) }
            runOnUiThread {
                if (uri != chosen || isDestroyed) return@runOnUiThread
                file = read
                if (step == Step.SOURCE || step == Step.SETUP) draw()       // от файла зависят и размеры диска
            }
        }
    }

    // ---- какой быть машине ----

    /** Кто вернулся и выбрал то же самое, находит свои настройки на месте. */
    private fun begin(source: Source, title: String, os: Os, desktop: Int) {
        val what = if (source == Source.EMPTY) "empty" else if (ownFile) uri.toString() else release.name
        if (what != begun) {
            val fresh = freshPlan(this, title, os, desktop, vms, version)
            plan = when {
                source != Source.IMAGE -> fresh.copy(user = "")
                ownFile -> fresh.copy(diskGib = 0)
                else -> fresh
            }
        }
        begun = what
        this.source = source
        go(Step.SETUP)
    }

    private fun setup() {
        val parts = parts()
        page.head(when {
            source == Source.EMPTY -> getString(R.string.empty_disk)
            ownFile -> file?.getOrNull()?.name ?: getString(R.string.new_machine)
            else -> release.title
        }, null)
        val name = parts.name(plan) { plan = plan.copy(name = it) }
        add(kit.card(name.view))
        if (source == Source.IMAGE && !ownFile && release.desktop && version >= 2) desktops()
        add(kit.heading(getString(R.string.resources)), 20)
        add(kit.card(parts.cpus(plan) { plan = plan.copy(cpus = it) }, parts.memory(plan) { plan = plan.copy(memoryMib = it) }, disk()), 8)
        val user = kit.field(getString(R.string.guest_user_hint), plan.user, LOGIN) { plan = plan.copy(user = it) }
        if (source == Source.IMAGE) {
            add(kit.heading(getString(R.string.login)), 20)
            val key = getString(if (plan.sshKey.isBlank()) R.string.ssh_key_none else R.string.ssh_key_set)
            add(kit.card(user.view, kit.link(getString(R.string.ssh_key_hint), key, R.drawable.i_console) { askKey() }), 8)
        }
        add(kit.heading(getString(R.string.part_network_and_devices)), 20)
        add(kit.card(kit.link(getString(R.string.network), words.network(plan), R.drawable.i_globe) { go(Step.NETWORK) },
            kit.link(getString(R.string.part_devices), words.devices(plan.display, plan.speaker, plan.microphone, plan.sharedFolder, plan.usb),
                R.drawable.i_display) { go(Step.DEVICES) }), 8)
        val download = source == Source.IMAGE && !ownFile
        foot(getString(if (sending != null) R.string.creating else if (download) R.string.download_and_start else R.string.create), sending == null) {
            val bad = plan.errors()
            if (Field.NAME in bad) name.error(R.string.bad_name)
            if (Field.GUEST_USER in bad) user.error(R.string.bad_user)
            (if (Field.NAME in bad) name else user.takeIf { Field.GUEST_USER in bad })?.edit?.requestFocus()
            if (bad.isEmpty()) if (download) download(plan) else send(plan)
        }
    }

    private fun desktops() {
        val values = listOf(VmCreateParams.DESKTOP_PHOSH, VmCreateParams.DESKTOP_XFCE, VmCreateParams.DESKTOP_NONE)
        add(kit.heading(getString(R.string.desktop)), 20)
        val options = kit.options(listOf("Phosh" to getString(R.string.desktop_phosh_note), "Xfce" to getString(R.string.desktop_xfce_note),
            getString(R.string.desktop_none) to getString(R.string.desktop_none_note)), values.indexOf(plan.desktop)) { plan = plan.copy(desktop = values[it]) }
        add(options, 8)
        if (plan.desktopPossible) return
        kit.freeze(options)
        add(kit.note(getString(R.string.desktop_impossible)), 8)
    }

    /** У готового образа размер свой, меньше него диск не бывает; какой он, скажет только служба. */
    private fun disk(): View {
        val image = if (source == Source.IMAGE && ownFile) file?.getOrNull() else null
        val steps = (if (image != null) listOf(0) else emptyList()) +
            Steps.disk(image?.size ?: if (source == Source.IMAGE) 8L shl 30 else 4L shl 30)
        return kit.slider(getString(R.string.disk), steps.lastIndex, Steps.at(steps, plan.diskGib), getString(R.string.disk_note, words.size(filesDir.usableSpace)),
            { if (steps[it] == 0) getString(R.string.disk_as_is) else words.size(steps[it].toLong() shl 30) }) { plan = plan.copy(diskGib = steps[it]) }
    }

    /** Ключ без открытого порта ни к чему: порт SSH открывается вместе с ним. */
    private fun askKey() {
        val field = kit.field(getString(R.string.ssh_key_hint), plan.sshKey, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        parts().form(R.string.ssh_key_hint, listOf(field), R.string.save) {
            val next = plan.copy(sshKey = field.edit.text.toString().trim())
            val ok = Field.SSH_KEY !in next.errors()
            if (!ok) field.error(R.string.bad_key) else change { next.withSshPort(vms.flatMap(PortPair::of)) }
            ok
        }
    }

    // ---- создание ----

    /** Просьба ушла службе, а страницу за это время могла заменить новая: сменилась тема или язык. [page] — та, что сейчас. */
    private class Sending(var page: NewActivity?)

    override fun onRetainNonConfigurationInstance(): Any? = sending

    private fun download(plan: Plan) {
        if (isFinishing) return                                     // второе нажатие, пока страница закрывается
        OrderActivity.begin(this, plan, release)
        finish()
    }

    private fun send(plan: Plan) {
        val client = client ?: return
        if (sending != null) return
        val app = applicationContext
        val source = source
        val uri = uri
        val params = plan.params(Runtime.getRuntime().availableProcessors())
        val sending = Sending(this).also { sending = it }
        draw()
        client.run({ host ->
            if (source == Source.EMPTY || uri == null) host.createVm(params)
            else ImageFile.open(app.contentResolver, uri).use {
                if (source == Source.IMAGE) return@use host.importImage(params, it, it.statSize)
                params.installMediaFd = it
                params.installMediaSizeBytes = it.statSize
                host.createVm(params)
            }
        }) { result ->
            result.onSuccess { id ->
                Machines.keep(app, id, plan.os)
                Machines.keepUser(app, id, plan.user.trim().ifEmpty { null })
            }
            sending.page?.sent(result)
        }
    }

    private fun sent(result: Result<String>) {
        sending = null
        if (isDestroyed || isFinishing) return
        result.onSuccess {
            startActivity(Intent(this, VmActivity::class.java).putExtra(EXTRA_VM, it))
            finish()
        }.onFailure {
            draw()
            failed(it)
        }
    }

    companion object {
        const val EXTRA_OWN_FILE = "own_file"
        private const val CHOSEN = 2
        private const val RELEASE = "release"
        private const val SOURCE = "source"
        private const val BEGUN = "begun"
        private const val STEP = "step"
        private const val FILE = "file"
        private const val PLAN = "plan"
        private const val LOGIN = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS

        /** С чего начать новую машину рядом с машинами [vms] и теми, что ещё скачиваются. */
        fun freshPlan(context: Context, title: String, os: Os, desktop: Int, vms: List<VmInfo>, version: Int) = Plan.fresh(
            Plan.freeName(title, vms.map { it.name } + FetchJob.orders(context).all().map { it.plan.name }), os, desktop,
            Runtime.getRuntime().availableProcessors(), PlanParts.memoryMax(context), exact = version >= 2)

        /** Phosh — для пальца и узкого экрана, Xfce — для мыши. */
        fun desktopFor(context: Context) =
            if (context.resources.configuration.smallestScreenWidthDp < 600) VmCreateParams.DESKTOP_PHOSH else VmCreateParams.DESKTOP_XFCE
    }
}
