package hvn.terminal

import android.content.Context
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.os.SystemClock
import android.text.format.DateUtils
import app.hvn.terminal.R
import hvn.api.VmCreateParams
import hvn.api.VmInfo
import hvn.api.VmSnapshot
import java.util.Locale

/** Как назвать состояние и настройки машины одной строкой. */
class Words(private val context: Context) {
    private val res = context.resources
    val locale: Locale = res.configuration.locales[0]

    fun size(bytes: Long): String = Sizes.unit(bytes).let { res.getString(R.string.size, Sizes.number(bytes, it, locale), unit(it)) }

    /** «9,2 из 32 ГБ»: единица общая, по целому. */
    fun part(bytes: Long, whole: Long): String = Sizes.unit(whole).let {
        res.getString(R.string.size_part, Sizes.number(bytes, it, locale), Sizes.number(whole, it, locale), unit(it))
    }

    private fun unit(i: Int) = res.getStringArray(R.array.size_units)[i]

    fun memory(mib: Int) = size(mib.toLong() shl 20)

    fun cores(n: Int): String = res.getQuantityString(R.plurals.cores, n, n)

    fun list(vararg parts: String?) = parts.filterNotNull().joinToString(", ")

    /** «Вчера, 21:06». */
    fun date(time: Long): String = DateUtils.getRelativeDateTimeString(context, time, DateUtils.DAY_IN_MILLIS, 2 * DateUtils.DAY_IN_MILLIS, 0).toString()

    /** Служба считает занятое вместе со снимками, а их на странице видно отдельно. */
    fun disk(used: Long, snapshots: List<VmSnapshot>) = (used - snapshots.sumOf { it.usedBytes }).coerceAtLeast(0)

    fun disks(vm: VmInfo, snapshots: Int) = list(size(vm.diskSizeBytes),
        snapshots.takeIf { it > 0 }?.let { res.getQuantityString(R.plurals.snapshots, it, it) })

    /** Имена собственные: их не переводят. */
    fun desktop(desktop: Int) = if (desktop == VmCreateParams.DESKTOP_XFCE) "Xfce" else "Phosh"

    private fun lasted(ms: Long): String {
        val minutes = ms / 60_000
        val parts = when {
            minutes < 1 -> return res.getString(R.string.less_than_a_minute)
            minutes < 60 -> listOf(Measure(minutes, MeasureUnit.MINUTE))
            minutes < 24 * 60 -> listOf(Measure(minutes / 60, MeasureUnit.HOUR), Measure(minutes % 60, MeasureUnit.MINUTE))
            else -> listOf(Measure(minutes / 60 / 24, MeasureUnit.DAY), Measure(minutes / 60 % 24, MeasureUnit.HOUR))
        }.filter { it.number.toLong() > 0 }
        return MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.SHORT).formatMeasures(*parts.toTypedArray())
    }

    /** Что с машиной сейчас; [percent] — ход копирования, если он известен. */
    fun state(vm: VmInfo, percent: Int? = null): String {
        val text = res.getString(when (vm.state) {
            VmInfo.STATE_IMPORTING -> R.string.state_importing
            VmInfo.STATE_STOPPED -> R.string.state_stopped
            VmInfo.STATE_STARTING -> R.string.state_starting
            VmInfo.STATE_RUNNING -> R.string.state_running
            VmInfo.STATE_PAUSED -> R.string.state_paused
            VmInfo.STATE_STOPPING -> R.string.state_stopping
            VmInfo.STATE_ERROR -> R.string.state_error
            VmInfo.STATE_IMPORT_FAILED -> R.string.state_import_failed
            VmInfo.STATE_COPYING -> R.string.state_copying
            else -> R.string.state_unknown
        })
        return when {
            vm.state == VmInfo.STATE_RUNNING && vm.runningSinceMs > 0 ->
                res.getString(R.string.state_running_for, lasted(SystemClock.elapsedRealtime() - vm.runningSinceMs))
            percent != null && (vm.state == VmInfo.STATE_IMPORTING || vm.state == VmInfo.STATE_COPYING) -> list(text, percent(percent))
            else -> text
        }
    }

    fun percent(n: Int): String = res.getString(R.string.percent, n)

    /** У службы первой версии числа нет: только «один» и «все». */
    fun hardware(vm: VmInfo) = list(cores(cpus(vm)), memory(vm.memoryMib))

    fun network(mode: Int): String = res.getString(when (mode) {
        VmCreateParams.NETWORK_NONE -> R.string.network_none
        VmCreateParams.NETWORK_PROXY -> R.string.network_proxy
        else -> R.string.network_user
    })

    private fun network(mode: Int, ports: Int) = list(network(mode), ports.takeIf { it > 0 }?.let { res.getQuantityString(R.plurals.ports, it, it) })

    fun network(vm: VmInfo) = network(vm.networkMode, vm.ports.size)

    fun network(plan: Plan) = network(plan.network.mode, if (plan.network == Network.NONE) 0 else plan.ports.size)

    fun devices(display: Boolean, speaker: Boolean, microphone: Boolean, folder: Boolean, usb: Boolean): String {
        val names = listOf(display to R.string.device_display, speaker to R.string.device_speaker, microphone to R.string.device_microphone,
            folder to R.string.shared_folder, usb to R.string.device_usb).filter { it.first }.map { res.getString(it.second) }
        if (names.isEmpty()) return res.getString(R.string.device_nothing)
        return names.mapIndexed { i, s -> if (i == 0 || s.length > 1 && s[1].isUpperCase()) s else s.replaceFirstChar { it.lowercase(locale) } }.joinToString(", ")
    }

    fun devices(vm: VmInfo) = devices(vm.display, vm.speaker, vm.microphone, vm.sharedFolder, vm.usb)

    fun order(order: Order): String = when {
        order.error != null -> order.error
        order.broken -> res.getString(R.string.order_broken)
        order.step == Order.Step.WAIT -> res.getString(if (order.anyNetwork) R.string.order_wait else R.string.order_wait_wifi)
        order.step == Order.Step.DOWNLOAD -> list(res.getString(R.string.order_download), part(order.done, order.total))
        order.step == Order.Step.CHECK -> res.getString(R.string.order_check)
        else -> list(res.getString(R.string.state_importing), if (order.total > 0) percent(Sizes.percent(order.done, order.total)) else null)
    }

    companion object {
        fun cpus(vm: VmInfo) = when {
            vm.cpuMode == VmCreateParams.CPU_ALL -> Runtime.getRuntime().availableProcessors()
            else -> maxOf(vm.cpuCount, 1)
        }
    }
}
