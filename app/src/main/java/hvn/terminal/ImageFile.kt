package hvn.terminal

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import app.hvn.terminal.R
import java.io.FileInputStream
import java.io.FileNotFoundException

/** Файл системы, который выбрал человек. */
class ImageFile(val uri: Uri, val name: String, val size: Long, val probe: ImageProbe) {
    /** Почему он не подходит. */
    val problem: Int? get() = when {
        size <= 0 -> R.string.bad_file                              // не файл, а поток из облака: службе нужен известный размер
        probe.arch == ImageProbe.Arch.X86 -> R.string.wrong_arch
        probe.kind == ImageProbe.Kind.PACKED -> R.string.packed_image
        else -> null
    }

    companion object {
        val CHOOSE: Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")

        fun open(files: ContentResolver, uri: Uri, mode: String = "r"): ParcelFileDescriptor =
            files.openFileDescriptor(uri, mode) ?: throw FileNotFoundException(uri.toString())

        /** Не в главном потоке. */
        fun read(files: ContentResolver, uri: Uri): ImageFile {
            val name = files.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: uri.lastPathSegment.orEmpty()
            open(files, uri).use { fd ->
                val size = fd.statSize
                val probe = if (size <= 0) ImageProbe(ImageProbe.Kind.UNKNOWN, ImageProbe.Arch.UNKNOWN)
                else FileInputStream(fd.fileDescriptor).use { ImageProbe.of(name, it.channel) }
                return ImageFile(uri, name, size, probe)
            }
        }
    }
}

/** Отказ, который приложение объясняет само. */
class Problem(val text: Int) : Exception()
