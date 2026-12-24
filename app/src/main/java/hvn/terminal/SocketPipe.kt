package hvn.terminal

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.FileInputStream
import java.io.FileOutputStream

class SocketPipe(private val fd: ParcelFileDescriptor) : Pipe {
    private val source = FileInputStream(fd.fileDescriptor)
    private val sink = FileOutputStream(fd.fileDescriptor)

    override fun read(buf: ByteArray) = source.read(buf)

    override fun write(bytes: ByteArray) = sink.write(bytes)

    /** Под одним замком с [close]: номер закрытого дескриптора мог бы уже достаться другому файлу. */
    @Synchronized override fun shutdown() {
        try {
            if (fd.fileDescriptor.valid()) Os.shutdown(fd.fileDescriptor, OsConstants.SHUT_RDWR)
        } catch (_: ErrnoException) {
            // другой конец уже закрыт
        }
    }

    @Synchronized override fun close() = fd.close()
}
