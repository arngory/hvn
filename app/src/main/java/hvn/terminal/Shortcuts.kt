package hvn.terminal

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import app.hvn.terminal.R
import hvn.api.VmInfo

/** Значки машин на главном экране. */
object Shortcuts {
    private const val SIZE = 432                                    // адаптивный значок, 108 dp при 4x

    private fun manager(context: Context) = context.getSystemService(ShortcutManager::class.java)

    fun possible(context: Context) = manager(context).isRequestPinShortcutSupported

    fun pin(context: Context, vm: VmInfo) {
        val open = Intent(Intent.ACTION_VIEW, null, context, VmActivity::class.java).putExtra(HostActivity.EXTRA_VM, vm.vmId)
        manager(context).requestPinShortcut(ShortcutInfo.Builder(context, vm.vmId).setShortLabel(vm.name)
            .setIcon(Icon.createWithAdaptiveBitmap(picture(context, Machines.os(context, vm.vmId, vm.name)))).setIntent(open).build(), null)
    }

    /** Значки удалённых машин гаснут: убрать их с главного экрана приложение не может. [ids] — все машины, какие есть. */
    fun disableOthers(context: Context, ids: Set<String>) {
        val gone = manager(context).pinnedShortcuts.filter { it.isEnabled && it.id !in ids }.map { it.id }
        if (gone.isNotEmpty()) manager(context).disableShortcuts(gone, context.getString(R.string.err_not_found))
    }

    private fun picture(context: Context, os: Os): Bitmap {
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(os.tint)
        val inside = SIZE * 3 / 10
        context.getDrawable(os.icon)!!.mutate().run {
            setTint(os.ink)
            setBounds(inside, inside, SIZE - inside, SIZE - inside)
            draw(canvas)
        }
        return bitmap
    }
}
