package hvn.terminal

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import hvn.api.VmCreateParams
import hvn.api.VmInfo
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Что приложение помнит о машинах само: служба хранит только то, что нужно ей для запуска. */
object Machines {
    private fun prefs(context: Context): SharedPreferences = context.getSharedPreferences("machines", Context.MODE_PRIVATE)

    /** Значок машины: выбранный, а если не выбран — по её имени. */
    fun os(context: Context, vmId: String, name: String): Os =
        prefs(context).getString("os.$vmId", null)?.let { saved -> Os.entries.find { it.name == saved } } ?: Os.of(name)

    fun keep(context: Context, vmId: String, os: Os) = prefs(context).edit().putString("os.$vmId", os.name).apply()

    /** Имя пользователя гостя: служба его не сообщает, а без него не подсказать, как войти по SSH. */
    fun user(context: Context, vmId: String): String? = prefs(context).getString("user.$vmId", null)

    fun keepUser(context: Context, vmId: String, user: String?) = prefs(context).edit().putString("user.$vmId", user).apply()

    /** Разрешение гостя следует за окном, а не остаётся таким, как при запуске. Пока не выбрано — так у рабочих столов. */
    fun fit(context: Context, vm: VmInfo) = prefs(context).getBoolean("fit.${vm.vmId}", vm.desktop != VmCreateParams.DESKTOP_NONE)

    fun keepFit(context: Context, vmId: String, on: Boolean) = prefs(context).edit().putBoolean("fit.$vmId", on).apply()

    /** Разрешение, с которым машину запустили. */
    fun size(context: Context, vmId: String) = Picture.parse(prefs(context).getString("size.$vmId", null))

    fun keepSize(context: Context, vmId: String, size: Picture) = prefs(context).edit().putString("size.$vmId", size.toString()).apply()

    /** Палец двигает мышь, а не касается экрана. */
    fun touchpad(context: Context, vmId: String) = prefs(context).getBoolean("touchpad.$vmId", false)

    fun keepTouchpad(context: Context, vmId: String, on: Boolean) = prefs(context).edit().putBoolean("touchpad.$vmId", on).apply()

    /** Просьба, которая ждёт подходящего состояния машины. */
    enum class Wish {
        /** Запустить, как только человек её увидит: в фоне машина осталась бы без микрофона и звука. */
        START,

        /** Извлечь установочный диск, когда она выключится. */
        EJECT,

        /** Про установочный диск больше не спрашивать. */
        KEEP_DISC,
    }

    fun wish(context: Context, vmId: String, wish: Wish) = prefs(context).edit().putBoolean("$wish.$vmId", true).apply()

    fun wants(context: Context, vmId: String, wish: Wish) = prefs(context).getBoolean("$wish.$vmId", false)

    fun drop(context: Context, vmId: String, wish: Wish) = prefs(context).edit().remove("$wish.$vmId").apply()

    // ---- последний кадр экрана ----

    private fun frames(context: Context) = File(context.cacheDir, "frames").apply { mkdirs() }

    private val shown = HashMap<String, Pair<Long, Bitmap>>()

    /** Пока файл прежний, и картинка та же самая: по ней страницы узнают, что перерисовывать нечего. */
    fun frame(context: Context, vmId: String): Bitmap? = synchronized(shown) {
        val file = File(frames(context), vmId)
        val time = file.lastModified()
        shown[vmId]?.takeIf { it.first == time }?.let { return it.second }
        val frame = BitmapFactory.decodeFile(file.path)
        if (frame == null) shown -= vmId else shown[vmId] = time to frame
        frame
    }

    fun keepFrame(context: Context, vmId: String, frame: Bitmap) {
        val next = File(frames(context), "$vmId.new")
        next.outputStream().use { frame.compress(Bitmap.CompressFormat.WEBP_LOSSY, 85, it) }
        if (next.renameTo(File(frames(context), vmId))) frameSaved.forEach { it() }
    }

    /** Кадр сохраняется, когда страница машины уже открыта. Из любого потока. */
    val frameSaved = CopyOnWriteArrayList<() -> Unit>()

    // ---- удалённые машины ----

    /** Машины, о которых здесь что-то записано. */
    fun known(context: Context): Set<String> = prefs(context).all.keys.map { it.substringAfter('.') }.toSet() +
        frames(context).list().orEmpty().map { it.substringBefore('.') }

    fun forget(context: Context, ids: Set<String>) {
        if (ids.isEmpty()) return
        val prefs = prefs(context)
        prefs.edit().apply { prefs.all.keys.filter { it.substringAfter('.') in ids }.forEach(::remove) }.apply()
        frames(context).listFiles()?.filter { it.name.substringBefore('.') in ids }?.forEach { it.delete() }
    }
}
