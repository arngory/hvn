package hvn.terminal

import com.google.common.truth.Truth.assertThat
import hvn.terminal.FetchException.Kind
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FetchTest {
    @get:Rule val folder = TemporaryFolder()

    private val image = ByteArray(300_000) { (it * 31 / 7).toByte() }
    private val sum = MessageDigest.getInstance("SHA-256").digest(image).joinToString("") { "%02x".format(it) }
    private val site = Site()
    private val fetch by lazy { Fetch(site, folder.root) { free } }
    private var free = 1L shl 40
    private var cancelled = false
    private val seen = ArrayList<Pair<Long, Long>>()

    /** Сайт и его зеркало. */
    private inner class Site : Http {
        val asked = ArrayList<Pair<String, Long>>()
        var list = "$sum  image.qcow2\n"
        var listCode = 200
        var listMoved: String? = null
        var range: (String) -> String = { it }
        var served = image
        var imageMoved: String? = "https://mirror.example/image.qcow2"
        var imageCode = 200
        var whole: String? = "bytes */${image.size}"
        var resumes = true
        var length: (Long) -> Long = { it }
        var breaksAfter = Int.MAX_VALUE
        var closed = 0

        override fun get(url: String, from: Long): Reply {
            asked += url to from
            return when (url) {
                SUMS -> listMoved?.let { reply(302, location = it) } ?: reply(listCode, list.toByteArray())
                IMAGE -> imageMoved?.let { reply(302, location = it) } ?: body(from)
                "https://mirror.example/image.qcow2" -> body(from)
                "https://site.example/new/SUMS" -> reply(200, list.toByteArray())
                else -> reply(404)
            }
        }

        private fun body(from: Long) = when {
            imageCode != 200 -> reply(imageCode)
            from == 0L || !resumes -> reply(200, served)
            from >= served.size -> reply(416, range = whole)
            else -> reply(206, served.copyOfRange(from.toInt(), served.size), range = range("bytes $from-${served.size - 1}/${served.size}"))
        }

        private fun reply(code: Int, body: ByteArray = ByteArray(0), location: String? = null, range: String? = null) = object : Reply {
            override val code = code
            override val location = location
            override val range = range
            override val length = length(body.size.toLong())
            override val body: InputStream = object : InputStream() {
                private val data = ByteArrayInputStream(body)
                private var left = breaksAfter
                override fun read() = throw UnsupportedOperationException()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (left == 0) throw IOException("reset")
                    return data.read(b, off, minOf(len, left, 10_000)).also { if (it > 0) left -= it }
                }
            }
            override fun close() {
                closed++
            }
        }
    }

    private fun download() = fetch.image(IMAGE, SUMS, { cancelled }) { done, total -> seen += done to total }

    private fun failure() = assertThrows(FetchException::class.java) { download() }.kind

    private fun files() = folder.root.list()!!.toList()

    @Test
    fun imageComesFromTheMirrorAndTheSumFromTheSite() {
        val file = download()
        assertThat(file.readBytes()).isEqualTo(image)
        assertThat(site.asked.map { it.first }).containsExactly(SUMS, IMAGE, "https://mirror.example/image.qcow2").inOrder()
        assertThat(seen.last()).isEqualTo(300_000L to 300_000L)
        assertThat(seen.map { it.first }).isInOrder()
        assertThat(site.closed).isEqualTo(site.asked.size)
    }

    @Test
    fun brokenDownloadContinues() {
        site.breaksAfter = 120_000
        assertThat(failure()).isEqualTo(Kind.NETWORK)
        site.breaksAfter = Int.MAX_VALUE
        assertThat(download().readBytes()).isEqualTo(image)
        assertThat(site.asked.last()).isEqualTo("https://mirror.example/image.qcow2" to 120_000L)
        assertThat(seen.last()).isEqualTo(300_000L to 300_000L)
    }

    @Test
    fun siteThatCannotContinueStartsAgain() {
        site.breaksAfter = 120_000
        failure()
        site.breaksAfter = Int.MAX_VALUE
        site.resumes = false
        assertThat(download().readBytes()).isEqualTo(image)
    }

    /** Место, которое займёт образ, начатый файл частью уже занял. */
    @Test
    fun startingAgainReusesTheSpace() {
        site.breaksAfter = 120_000
        failure()
        site.breaksAfter = Int.MAX_VALUE
        site.resumes = false
        free = NEED - 120_000 - 1
        assertThat(failure()).isEqualTo(Kind.SPACE)
        free++
        assertThat(download().readBytes()).isEqualTo(image)
    }

    /** Осталось скачать меньше, а копия и диск нужны целые. */
    @Test
    fun continuingNeedsSpaceForTheWholeDisk() {
        site.breaksAfter = 120_000
        failure()
        site.breaksAfter = Int.MAX_VALUE
        free = NEED - 120_000 - 1
        assertThat(failure()).isEqualTo(Kind.SPACE)
        free++
        assertThat(download().readBytes()).isEqualTo(image)
    }

    @Test
    fun anotherPieceIsRefused() {
        site.breaksAfter = 120_000
        failure()
        site.breaksAfter = Int.MAX_VALUE
        site.range = { "bytes 0-179999/300000" }
        assertThat(failure()).isEqualTo(Kind.SITE)
    }

    /** Начатое длиннее образа: докачать его нельзя, а в следующий раз скачается заново. */
    @Test
    fun startedFileThatIsTooLongIsDropped() {
        File(folder.root, sum.take(32)).writeBytes(ByteArray(400_000))
        assertThat(failure()).isEqualTo(Kind.NETWORK)
        assertThat(download().readBytes()).isEqualTo(image)
    }

    /** Всё скачано, но проверить не успели: процесс умер. */
    @Test
    fun wholeFileIsNotDownloadedAgain() {
        val file = download()
        site.asked.clear()
        assertThat(download()).isEqualTo(file)
        assertThat(site.asked.last().second).isEqualTo(300_000L)
        assertThat(file.readBytes()).isEqualTo(image)
        cancelled = true                                            // сверка образа в гигабайт тоже занимает время
        assertThat(failure()).isEqualTo(Kind.CANCELLED)
        assertThat(files()).hasSize(1)
    }

    @Test
    fun newImageOnTheSiteIsNotMixedWithTheOld() {
        site.breaksAfter = 120_000
        failure()
        site.breaksAfter = Int.MAX_VALUE
        site.served = image.reversedArray()
        site.list = "${MessageDigest.getInstance("SHA-256").digest(site.served).joinToString("") { "%02x".format(it) }}  image.qcow2"
        assertThat(download().readBytes()).isEqualTo(site.served)
        assertThat(files()).hasSize(1)
    }

    @Test
    fun wrongFileIsDeleted() {
        site.served = image.copyOf().also { it[1000]++ }
        assertThat(failure()).isEqualTo(Kind.CHECKSUM)
        assertThat(files()).isEmpty()
    }

    /** Иначе сумму подменил бы тот же, кто подменил образ. */
    @Test
    fun sumFromAnotherHostIsRefused() {
        site.listMoved = "https://mirror.example/SUMS"
        assertThat(failure()).isEqualTo(Kind.SITE)
        assertThat(site.asked).hasSize(1)
        site.listMoved = "new/SUMS"
        assertThat(download().readBytes()).isEqualTo(image)
    }

    @Test
    fun onlyHttps() {
        site.imageMoved = "http://mirror.example/image.qcow2"
        assertThat(failure()).isEqualTo(Kind.SITE)
        assertThat(site.asked.map { it.first }).containsExactly(SUMS, IMAGE)
    }

    @Test
    fun endlessRedirectEnds() {
        site.imageMoved = IMAGE
        assertThat(failure()).isEqualTo(Kind.SITE)
        assertThat(site.asked.size).isLessThan(10)
    }

    @Test
    fun withoutASumNothingIsDownloaded() {
        site.list = "$sum  other.qcow2"
        assertThat(failure()).isEqualTo(Kind.SITE)
        assertThat(site.asked).hasSize(1)
    }

    @Test
    fun hugeListOfSumsIsRefused() {
        site.list += "x".repeat(2 shl 20)
        assertThat(failure()).isEqualTo(Kind.SITE)
    }

    @Test
    fun sumsFromAnErrorPageAreRefused() {
        site.listCode = 404
        assertThat(failure()).isEqualTo(Kind.SITE)
        assertThat(site.asked).hasSize(1)
    }

    @Test
    fun missingImage() {
        site.imageMoved = "https://mirror.example/gone"
        assertThat(failure()).isEqualTo(Kind.SITE)
    }

    @Test
    fun noSpace() {
        free = NEED - 1
        assertThat(failure()).isEqualTo(Kind.SPACE)
        assertThat(files().map { File(folder.root, it).length() }.sum()).isEqualTo(0)
        free++
        assertThat(download().readBytes()).isEqualTo(image)
    }

    /** Длину называет зеркало: огромное число не должно переполниться и сойти за маленькое. */
    @Test
    fun absurdLengthDoesNotFit() {
        for (part in listOf(1, 2, 4, 5)) {
            site.length = { if (it == image.size.toLong()) Long.MAX_VALUE / part else it }
            assertThat(failure()).isEqualTo(Kind.SPACE)
            assertThat(seen).isEmpty()
        }
    }

    @Test
    fun absurdRestDoesNotFit() {
        site.breaksAfter = 120_000
        failure()
        site.breaksAfter = Int.MAX_VALUE
        seen.clear()
        for (part in listOf(1, 2, 4, 5)) {
            site.length = { if (it == image.size - 120_000L) Long.MAX_VALUE / part else it }
            assertThat(failure()).isEqualTo(Kind.SPACE)
            assertThat(seen).isEmpty()
        }
    }

    /** Место посчитано по обещанной длине, поэтому лишнего не пишем, а начатое уже не образ. */
    @Test
    fun answerLongerThanPromisedStops() {
        site.length = { if (it == image.size.toLong()) 50_000 else it }
        assertThat(failure()).isEqualTo(Kind.SITE)
        assertThat(seen.last()).isEqualTo(50_000L to 50_000L)
        assertThat(files()).isEmpty()
    }

    /** Место кончилось посреди скачивания: его занял кто-то ещё. */
    @Test
    fun diskThatCannotBeWrittenIsFull() {
        val full = Fetch(site, File(folder.newFile(), "image")) { free }
        val e = assertThrows(FetchException::class.java) { full.image(IMAGE, SUMS, { cancelled }) { _, _ -> } }
        assertThat(e.kind).isEqualTo(Kind.SPACE)

        val file = download()
        file.delete()
        Files.createSymbolicLink(file.toPath(), Path.of("/dev/full"))
        assertThat(failure()).isEqualTo(Kind.SPACE)
    }

    /** Сайт занят или чинится: это пройдёт само, а «такого нет» — не пройдёт. */
    @Test
    fun busySiteIsAskedAgain() {
        for ((code, kind) in listOf(429 to Kind.NETWORK, 408 to Kind.NETWORK, 500 to Kind.NETWORK, 503 to Kind.NETWORK, 404 to Kind.SITE, 403 to Kind.SITE)) {
            site.listCode = code
            site.imageCode = 200
            assertThat(failure()).isEqualTo(kind)
            site.listCode = 200
            site.imageCode = code
            assertThat(failure()).isEqualTo(kind)
        }
    }

    /** Не каждый сайт говорит, сколько байт в образе, если просить с конца: скачанное проверит сумма. */
    @Test
    fun wholeFileIsKeptWithoutTheHeader() {
        val file = download()
        site.whole = null
        assertThat(download()).isEqualTo(file)
        assertThat(file.readBytes()).isEqualTo(image)
    }

    @Test
    fun unknownLengthIsRefused() {
        site.length = { if (it == image.size.toLong()) -1 else it }
        assertThat(failure()).isEqualTo(Kind.SITE)
    }

    /** Другое зеркало длину назовёт, и начатое пригодится. */
    @Test
    fun unknownRestKeepsTheStartedFile() {
        site.breaksAfter = 120_000
        failure()
        site.breaksAfter = Int.MAX_VALUE
        site.length = { if (it == image.size - 120_000L) -1 else it }
        assertThat(failure()).isEqualTo(Kind.SITE)
        assertThat(File(folder.root, files().single()).length()).isEqualTo(120_000)
    }

    @Test
    fun shortAnswerIsABreak() {
        site.length = { if (it == image.size.toLong()) it + 1 else it }
        assertThat(failure()).isEqualTo(Kind.NETWORK)
        assertThat(files()).hasSize(1)
    }

    @Test
    fun cancelledKeepsNothingBusy() {
        val stop = Fetch(site, folder.root) { free }
        val e = assertThrows(FetchException::class.java) {
            stop.image(IMAGE, SUMS, { cancelled }) { done, _ -> cancelled = done > 50_000 }
        }
        assertThat(e.kind).isEqualTo(Kind.CANCELLED)
        assertThat(File(folder.root, files().single()).length()).isLessThan(100_000)
        assertThat(site.closed).isEqualTo(site.asked.size)
    }

    private companion object {
        const val SUMS = "https://site.example/SUMS"
        const val IMAGE = "https://site.example/image.qcow2"

        /** Скачать 300 000 байт, скопировать службе, развернуть диск втрое больше, и полгигабайта служба не трогает. */
        const val NEED = 5 * 300_000L + (512L shl 20)
    }
}
