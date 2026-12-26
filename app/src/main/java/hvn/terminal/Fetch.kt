package hvn.terminal

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLConnection
import java.security.MessageDigest

/** Ответ сайта. [length] — сколько байт в [body], -1 — не сказано; [range] — заголовок Content-Range. */
interface Reply : Closeable {
    val code: Int
    val location: String?
    val length: Long
    val range: String?
    val body: InputStream
}

/** Один запрос без перенаправлений, с байта [from]. */
fun interface Http {
    fun get(url: String, from: Long): Reply
}

class FetchException(val kind: Kind, message: String, cause: Throwable? = null) : IOException(message, cause) {
    /** NETWORK — стоит повторить позже; SITE — сайт ответил не то, что нужно; CHECKSUM — скачалось не то, что обещал сайт. */
    enum class Kind { NETWORK, SITE, SPACE, CHECKSUM, CANCELLED }
}

/** Скачивает образы в [dir]. Начатый файл назван по своей сумме: образ на сайте сменился — старое начало не подойдёт к новому. */
class Fetch(private val http: Http, private val dir: File, private val freeSpace: () -> Long) {

    /** Образ [url], сверенный со списком сумм [sums]. Начатое раньше докачивается. */
    fun image(url: String, sums: String, cancelled: () -> Boolean, progress: (Long, Long) -> Unit): File {
        val name = url.substringAfterLast('/')
        val sum = Checksum.find(list(sums), name) ?: site("no checksum for $name")
        val file = File(dir, sum.hex.take(32))
        dir.listFiles()?.filter { it != file }?.forEach { it.delete() }
        download(url, file, cancelled, progress)
        if (hash(file, sum.algorithm, cancelled) != sum.hex) {
            file.delete()
            throw FetchException(FetchException.Kind.CHECKSUM, name)
        }
        return file
    }

    /** Только с самого сайта: зеркало, которое подменит образ, подменило бы и сумму. */
    private fun list(url: String): String = open(url, 0, sameHost = true).use { reply ->
        if (reply.code != HttpURLConnection.HTTP_OK) refused(url, reply.code)
        val bytes = network { reply.body.readNBytes(MAX_LIST + 1) }
        if (bytes.size > MAX_LIST) site("$url is too long")
        bytes.decodeToString()
    }

    private fun download(url: String, file: File, cancelled: () -> Boolean, progress: (Long, Long) -> Unit) {
        val have = file.length()
        open(url, have, sameHost = false).use { reply ->
            val start = when {
                reply.code == HttpURLConnection.HTTP_OK -> 0
                reply.code == HttpURLConnection.HTTP_PARTIAL && reply.range?.startsWith("bytes $have-") == true -> have
                have > 0 && reply.code == RANGE_NOT_SATISFIABLE -> {
                    // Длины могли и не назвать: то, что скачано, покажет сумма.
                    if (reply.range == null || reply.range == "bytes */$have") return progress(have, have)
                    file.delete()
                    throw FetchException(FetchException.Kind.NETWORK, "$url: the size has changed")
                }
                else -> refused(url, reply.code)
            }
            if (reply.length < 1) site("$url: unknown length")
            // Длину называет зеркало: вычитать и делить, иначе огромное число переполнится и сойдёт за маленькое.
            val room = freeSpace() + have - start
            if (reply.length > room || start + reply.length > (room - RESERVE - reply.length) / COPIES) {
                throw FetchException(FetchException.Kind.SPACE, "$start + ${reply.length}")
            }
            val total = start + reply.length
            disk { FileOutputStream(file, start > 0) }.use { out ->
                val buffer = ByteArray(1 shl 16)
                var done = start
                while (true) {
                    if (cancelled()) throw FetchException(FetchException.Kind.CANCELLED, url)
                    val n = network { reply.body.read(buffer) }
                    if (n < 0) break
                    // Место посчитано по обещанной длине. Начатое длиннее образа, докачивать его незачем.
                    if (n > total - done) {
                        file.delete()
                        site("$url is longer than $total")
                    }
                    disk { out.write(buffer, 0, n) }
                    done += n
                    progress(done, total)
                }
                if (done != total) throw FetchException(FetchException.Kind.NETWORK, "$done of $total")
            }
        }
    }

    private fun open(url: String, from: Long, sameHost: Boolean): Reply {
        var at = URI(url)
        repeat(MAX_REDIRECTS) {
            if (at.scheme != "https" || sameHost && at.host != URI(url).host) site("$url leads to $at")
            val reply = network { http.get(at.toString(), from) }
            if (reply.code !in REDIRECTS) return reply
            val next = reply.use { it.location } ?: site("$at: no location")
            at = runCatching { at.resolve(next) }.getOrElse { site("$at: $next") }
        }
        site("$url: too many redirects")
    }

    private fun hash(file: File, algorithm: String, cancelled: () -> Boolean): String {
        val digest = MessageDigest.getInstance(algorithm)
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                if (cancelled()) throw FetchException(FetchException.Kind.CANCELLED, file.name)
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().toHexString()
    }

    private fun site(message: String): Nothing = throw FetchException(FetchException.Kind.SITE, message)

    /** «Занят» и «сломался» проходят сами, остальные отказы — нет. */
    private fun refused(url: String, code: Int): Nothing =
        throw FetchException(if (code == 408 || code == 429 || code >= 500) FetchException.Kind.NETWORK else FetchException.Kind.SITE, "$url: $code")

    private fun <T> network(block: () -> T): T = failing(FetchException.Kind.NETWORK, block)

    /** Свой каталог не записать только тогда, когда место заняли, пока шло скачивание. */
    private fun <T> disk(block: () -> T): T = failing(FetchException.Kind.SPACE, block)

    private fun <T> failing(kind: FetchException.Kind, block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw FetchException(kind, e.toString(), e)
    }

    companion object {
        private const val MAX_LIST = 1 shl 20
        private const val MAX_REDIRECTS = 5
        private const val RANGE_NOT_SATISFIABLE = 416
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)

        /** Рядом со скачанным образом служба кладёт свою копию и разворачивает из неё диск, а он бывает втрое больше образа. */
        private const val COPIES = 4

        /** Этого места служба не трогает. */
        private const val RESERVE = 512L shl 20

        /**
         * [agent] — имя программы для сайта, без сведений о телефоне: их назвал бы обычный User-Agent. [open] — соединение по той
         * сети, которую разрешил человек: сеть по умолчанию могла уже смениться на мобильную.
         */
        fun http(agent: String, open: (URL) -> URLConnection) = Http { url, from ->
            val c = open(URL(url)) as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", agent)
            c.setRequestProperty("Accept-Encoding", "identity")
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            object : Reply {
                override val code = c.responseCode
                override val location: String? = c.getHeaderField("Location")
                override val length = c.contentLengthLong
                override val range: String? = c.getHeaderField("Content-Range")
                override val body: InputStream get() = c.inputStream
                override fun close() = c.disconnect()
            }
        }
    }
}
