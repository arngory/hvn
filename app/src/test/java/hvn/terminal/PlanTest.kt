package hvn.terminal

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import hvn.api.VmCreateParams
import hvn.api.VmInfo
import hvn.api.VmPort
import java.util.Properties
import org.junit.Test

class PlanTest {
    private val good = Plan(name = "Debian", os = Os.DEBIAN, user = "user")
    private val ssh = PortPair(2222, 22)

    @Test fun goodPlan() = assertThat(good.errors()).isEmpty()

    @Test fun everyBrokenFieldIsNamed() {
        val proxy = good.copy(network = Network.PROXY, proxyHost = "h", proxyPort = "80")
        assertThat(proxy.errors()).isEmpty()
        for ((plan, field) in listOf(
            good.copy(name = " ") to Field.NAME, good.copy(name = "x".repeat(65)) to Field.NAME, good.copy(name = "a\nb") to Field.NAME,
            proxy.copy(proxyHost = "") to Field.PROXY_HOST, proxy.copy(proxyHost = "a b") to Field.PROXY_HOST,
            proxy.copy(proxyHost = "http://h") to Field.PROXY_HOST, proxy.copy(proxyPort = "0") to Field.PROXY_PORT,
            proxy.copy(proxyPort = "65536") to Field.PROXY_PORT, proxy.copy(proxyPort = "") to Field.PROXY_PORT,
            good.copy(user = "Root") to Field.GUEST_USER, good.copy(sshKey = "AAAA") to Field.SSH_KEY,
            good.copy(sshKey = "ssh-rsa A\nssh-rsa B") to Field.SSH_KEY,
            good.copy(ports = listOf(ssh, PortPair(2222, 80))) to Field.PORTS, good.copy(ports = listOf(PortPair(80, 80))) to Field.PORTS,
            good.copy(ports = List(9) { PortPair(3000 + it, 22) }) to Field.PORTS,
            good.copy(desktop = VmCreateParams.DESKTOP_PHOSH, user = "") to Field.GUEST_USER)) {
            assertWithMessage("$plan").that(plan.errors()).containsExactly(field)
        }
    }

    /** Скрытое поле не держит человека на странице, где ошибки не видно. */
    @Test fun hiddenFieldsAreNeitherCheckedNorSent() {
        val plan = good.copy(network = Network.NONE, proxyHost = "bad host", proxyPort = "x", ports = listOf(PortPair(1, 1)))
        assertThat(plan.errors()).isEmpty()
        val p = plan.params(cores = 9)
        assertThat(p.proxyHost).isNull()
        assertThat(p.proxyPort).isEqualTo(0)
        assertThat(p.ports).isEmpty()
    }

    /** Адрес прокси служба не выдаёт: у готовой машины пустые поля значат «как было». */
    @Test fun knownProxyMayStay() {
        val plan = good.copy(network = Network.PROXY)
        assertThat(plan.errors(proxyKnown = true)).isEmpty()
        assertThat(plan.errors()).containsExactly(Field.PROXY_HOST, Field.PROXY_PORT)
        assertThat(plan.copy(proxyPort = "80").errors(proxyKnown = true)).containsExactly(Field.PROXY_HOST)
    }

    @Test fun params() {
        val p = Plan(name = " Debian 13 ", cpus = 4, memoryMib = 3072, diskGib = 32, desktop = VmCreateParams.DESKTOP_PHOSH, user = " me ",
            sshKey = " ssh-ed25519 AAAA me \n", network = Network.USER, ports = listOf(ssh), microphone = true, usb = true).params(cores = 9)
        assertThat(p.name).isEqualTo("Debian 13")
        assertThat(listOf(p.cpuCount, p.cpuMode, p.memoryMib)).containsExactly(4, VmCreateParams.CPU_ONE, 3072).inOrder()
        assertThat(p.diskSizeBytes).isEqualTo(32L shl 30)
        assertThat(p.desktop).isEqualTo(VmCreateParams.DESKTOP_PHOSH)
        assertThat(listOf(p.guestUser, p.sshPublicKey, p.hostname)).containsExactly("me", "ssh-ed25519 AAAA me", "debian-13").inOrder()
        assertThat(p.networkMode).isEqualTo(VmCreateParams.NETWORK_USER_VPN)
        assertThat(p.ports.map { it.hostPort to it.guestPort }).containsExactly(2222 to 22)
        assertThat(listOf(p.display, p.speaker, p.microphone, p.sharedFolder, p.usb)).containsExactly(true, true, true, true, true)
        assertThat(good.copy(cpus = 9).params(cores = 9).cpuMode).isEqualTo(VmCreateParams.CPU_ALL)     // так понимает и первая служба
        assertThat(good.copy(user = "", sshKey = " ").params(9).run { guestUser ?: sshPublicKey }).isNull()
    }

    /** Без экрана или без сети стол не поставить: служба такую машину не примет. */
    @Test fun desktopNeedsAScreenAndANetwork() {
        val plan = good.copy(desktop = VmCreateParams.DESKTOP_XFCE, diskGib = 4)
        assertThat(plan.params(9).desktop).isEqualTo(VmCreateParams.DESKTOP_XFCE)
        assertThat(plan.params(9).diskSizeBytes).isEqualTo(8L shl 30)
        assertThat(plan.copy(display = false).params(9).desktop).isEqualTo(VmCreateParams.DESKTOP_NONE)
        assertThat(plan.copy(network = Network.PROXY, proxyHost = "h", proxyPort = "1").params(9).desktop).isEqualTo(VmCreateParams.DESKTOP_NONE)
        assertThat(plan.copy(display = false, user = "").errors()).isEmpty()
    }

    @Test fun hostname() {
        for ((name, host) in listOf("Debian" to "debian", "My  box!" to "my-box", "Прокси" to null, "Прокси 2" to "2", "-a-" to "a",
            "x".repeat(64) to "x".repeat(63), "a".repeat(62) + " b" to "a".repeat(62))) {
            assertWithMessage(name).that(good.copy(name = name).params(9).hostname).isEqualTo(host)
        }
    }

    @Test fun planSurvivesTheDisk() {
        val plan = Plan("Имя = #1\\", Os.FEDORA, 3, 1536, 64, 1, "me", "ssh-rsa A = b", Network.PROXY, "h", "80",
            listOf(ssh, PortPair(8080, 80)), display = false, speaker = false, microphone = true, sharedFolder = false, usb = true)
        assertThat(Plan.load(Properties().also(plan::save))).isEqualTo(plan)
        assertThat(Plan.load(Properties().also(good::save))).isEqualTo(good)
        assertThat(Plan.load(Properties())).isEqualTo(Plan())
        assertThat(Plan.load(Properties().apply { put("os", "BEOS"); put("memoryMib", "x"); put("network", "?"); put("ports", "1:") }))
            .isEqualTo(Plan())
    }

    private fun vm(change: VmInfo.() -> Unit = {}) = VmInfo().apply {
        name = "Debian"
        cpuMode = VmCreateParams.CPU_ONE
        cpuCount = 3
        memoryMib = 1536
        diskSizeBytes = 32L shl 30
        networkMode = VmCreateParams.NETWORK_PROXY
        ports = arrayOf(VmPort().apply { hostPort = 2222; guestPort = 22 })
        display = true
        microphone = true
        change()
    }

    @Test fun planOfAMachine() {
        assertThat(Plan.of(vm(), Os.DEBIAN)).isEqualTo(Plan("Debian", Os.DEBIAN, 3, 1536, 0, network = Network.PROXY, ports = listOf(ssh),
            display = true, speaker = false, microphone = true, sharedFolder = false, usb = false))
        assertThat(Plan.of(vm { networkMode = VmCreateParams.NETWORK_USER_VPN; usb = true; sharedFolder = true; speaker = true }, Os.LINUX)
            .run { listOf(network, usb, sharedFolder, speaker) }).containsExactly(Network.USER, true, true, true).inOrder()
        assertThat(Plan.of(vm { cpuCount = 0 }, Os.LINUX).cpus).isEqualTo(1)
        assertThat(Plan.of(vm { networkMode = 77 }, Os.LINUX).network).isEqualTo(Network.NONE)           // режим из будущей службы
    }

    /** Служба меняет готовую машину, только если неизменное пусто: имя гостя, пользователь, ключ, диск, стол. */
    @Test fun changesOfAMachine() {
        val p = Plan.of(vm(), Os.DEBIAN).copy(name = "Новое", cpus = 5).changes(cores = 9)
        assertThat(listOf(p.hostname, p.guestUser, p.sshPublicKey, p.proxyHost)).containsExactly(null, null, null, null)
        assertThat(listOf(p.diskSizeBytes, p.desktop, p.proxyPort)).containsExactly(0L, VmCreateParams.DESKTOP_NONE, 0).inOrder()
        assertThat(listOf(p.name, p.cpuCount, p.memoryMib, p.networkMode))
            .containsExactly("Новое", 5, 1536, VmCreateParams.NETWORK_PROXY).inOrder()
        assertThat(p.ports.map { it.hostPort to it.guestPort }).containsExactly(2222 to 22)
        assertThat(good.copy(sshKey = "ssh-rsa A").changes(9).run { listOf(hostname, guestUser, sshPublicKey) }).containsExactly(null, null, null)
    }

    /** Черновик страницы «Процессоры и память» мог пролежать долго: остальное за это время могли поменять в другом месте. */
    @Test fun draftChangesOnlyWhatItsPageShows() {
        val now = Plan.of(vm(), Os.DEBIAN)
        val draft = Plan("Новое", Os.ALPINE, 5, 4096, 64, network = Network.NONE, display = false, microphone = false, usb = true)
        assertThat(now.withHardware(draft)).isEqualTo(now.copy(name = "Новое", cpus = 5, memoryMib = 4096))
    }

    @Test fun freshPlan() {
        val phosh = Plan.fresh("Debian", Os.DEBIAN, VmCreateParams.DESKTOP_PHOSH, cores = 9, memoryMax = 3800)
        assertThat(phosh.errors()).isEmpty()
        assertThat(listOf(phosh.cpus, phosh.memoryMib, phosh.desktop)).containsExactly(4, 3072, VmCreateParams.DESKTOP_PHOSH).inOrder()
        assertThat(Plan.fresh("a", Os.ALPINE, VmCreateParams.DESKTOP_NONE, cores = 2, memoryMax = 3800).run { listOf(cpus, memoryMib) })
            .containsExactly(2, 2048).inOrder()
        assertThat(Plan.fresh("a", Os.ALPINE, VmCreateParams.DESKTOP_XFCE, cores = 2, memoryMax = 1500).memoryMib).isEqualTo(1500)
        // Служба первой версии вместо четырёх процессоров молча дала бы один.
        assertThat(Plan.fresh("a", Os.ALPINE, VmCreateParams.DESKTOP_NONE, cores = 9, memoryMax = 3800, exact = false).cpus).isEqualTo(9)
    }

    /** Стол обещают только тогда, когда он поставится. */
    @Test fun desktopThatWillBeThere() {
        val plan = good.copy(desktop = VmCreateParams.DESKTOP_XFCE, display = true, network = Network.USER)
        assertThat(plan.wantedDesktop).isEqualTo(VmCreateParams.DESKTOP_XFCE)
        assertThat(plan.copy(display = false).wantedDesktop).isEqualTo(VmCreateParams.DESKTOP_NONE)
        assertThat(plan.copy(network = Network.NONE).wantedDesktop).isEqualTo(VmCreateParams.DESKTOP_NONE)
    }

    @Test fun freeName() {
        assertThat(Plan.freeName("Debian", emptyList())).isEqualTo("Debian")
        assertThat(Plan.freeName("Debian", listOf("Debian", "Debian 2", "Debian 4"))).isEqualTo("Debian 3")
        val long = "x".repeat(70)
        assertThat(Plan.freeName(long, emptyList())).hasLength(64)
        val second = Plan.freeName(long, listOf("x".repeat(64)))
        assertThat(good.copy(name = second).errors()).isEmpty()
        assertThat(second).endsWith(" 2")
    }

    @Test fun portOnThePhone() {
        assertThat(listOf(22, 80, 443, 1023, 1024, 5900, 65535).map { PortPair.suggest(it, emptyList()) })
            .containsExactly(2222, 8080, 8443, 9023, 1024, 5900, 65535).inOrder()
        assertThat(PortPair.suggest(22, listOf(ssh, PortPair(2223, 80)))).isEqualTo(2224)
        assertThat(PortPair.suggest(65535, listOf(PortPair(65535, 1)))).isNull()
        assertThat(listOf(0, -1, 65536).map { PortPair.suggest(it, emptyList()) }).containsExactly(null, null, null)
    }

    /** Ключ без открытого порта ни к чему, а порт другой машины занят: вторая машина с ним не запустилась бы. */
    @Test fun sshKeyOpensAPort() {
        val keyed = good.copy(sshKey = "ssh-rsa A")
        assertThat(keyed.withSshPort(emptyList()).ports).containsExactly(ssh)
        assertThat(keyed.withSshPort(listOf(ssh)).ports).containsExactly(PortPair(2223, 22))
        assertThat(good.withSshPort(emptyList()).ports).isEmpty()
        val own = keyed.copy(ports = listOf(PortPair(3022, 22)))
        assertThat(own.withSshPort(emptyList())).isEqualTo(own)
        val full = keyed.copy(ports = List(8) { PortPair(3000 + it, 80) })
        assertThat(full.withSshPort(emptyList())).isEqualTo(full)
    }

    @Test fun portPairsAsText() {
        val two = listOf(ssh, PortPair(8080, 80))
        assertThat(PortPair.parse(two.joinToString(" "))).isEqualTo(two)
        assertThat(PortPair.parse("")).isEmpty()
        assertThat(PortPair.parse("1024:1 65535:65535")).hasSize(2)
        for (bad in listOf("22", "2222:", "a:22", "1023:22", "65536:22", "2222:0", "2222:65536", "2222:22 2222:80", "2222:22:1",
            "99999999999:22", List(9) { "${3000 + it}:22" }.joinToString(" "))) assertWithMessage(bad).that(PortPair.parse(bad)).isNull()
    }

    @Test fun processorsAreCountedOneByOne() {
        val c = Cpus(cores = 9, exact = true)
        assertThat(c.steps).isEqualTo(9)
        assertThat((1..9).map(c::count)).isEqualTo((1..9).toList())
        assertThat((1..9).map(c::step)).isEqualTo((1..9).toList())
        assertThat(c.step(12)).isEqualTo(9)                        // записано больше, чем ядер
        assertThat(Cpus(cores = 1, exact = true).steps).isEqualTo(1)
    }

    /** Служба первой версии знает только «один» и «все»: промежуточного деления у ползунка нет. */
    @Test fun oldServiceHasOnlyOneOrAllProcessors() {
        val c = Cpus(cores = 9, exact = false)
        assertThat((1..c.steps).map(c::count)).containsExactly(1, 9).inOrder()
        assertThat(listOf(1, 4, 9).map(c::step)).containsExactly(1, 1, 2).inOrder()
        assertThat(Cpus(cores = 1, exact = false).steps).isEqualTo(1)
    }

    @Test fun actionsFollowTheState() {
        assertThat((0..9).map { Action.of(it) }).containsExactly(
            setOf(Action.CANCEL_IMPORT),
            setOf(Action.START, Action.FILES, Action.SNAPSHOTS, Action.EDIT, Action.DELETE),
            setOf<Action>(),
            setOf(Action.SCREEN, Action.CONSOLE, Action.SHUT_DOWN, Action.POWER_OFF, Action.PAUSE, Action.FILES, Action.USB, Action.PORT),
            setOf(Action.SCREEN, Action.CONSOLE, Action.POWER_OFF, Action.RESUME, Action.FILES),
            setOf<Action>(),
            setOf(Action.START, Action.FILES, Action.SNAPSHOTS, Action.EDIT, Action.DELETE),
            setOf(Action.DELETE),
            setOf(Action.FILES, Action.CANCEL_COPY),
            setOf<Action>(),                                       // состояние из будущей версии службы
        ).inOrder()
    }

    @Test fun whyItStopped() {
        assertThat((0..7).map { Stop.of(it) }).containsExactly(Stop.FINE, Stop.KILLED, Stop.CRASH, Stop.FINE, Stop.CRASH, Stop.NO_SYSTEM,
            Stop.CRASH, Stop.CRASH).inOrder()
    }

    @Test fun memorySteps() {
        assertThat(Steps.memory(3800, 2048)).containsExactly(256, 512, 1024, 1536, 2048, 2560, 3072, 3584).inOrder()
        assertThat(Steps.memory(3800, 700)).containsExactly(256, 512, 700, 1024, 1536, 2048, 2560, 3072, 3584).inOrder()
        assertThat(Steps.memory(3800, 5000)).contains(5000)                       // машина перенесена с телефона побольше
        assertThat(Steps.memory(100, 256)).containsExactly(256)
        assertThat(Steps.memory(6000, 2048).takeLast(3)).containsExactly(3584, 4096, 5120).inOrder()
    }

    /** Диск только растёт. */
    @Test fun diskSteps() {
        assertThat(Steps.disk(from = 0)).containsExactly(4, 8, 16, 32, 64, 128, 256).inOrder()
        assertThat(Steps.disk(from = 5L shl 30)).containsExactly(8, 16, 32, 64, 128, 256).inOrder()
        assertThat(Steps.disk(from = 32L shl 30)).containsExactly(32, 64, 128, 256).inOrder()
        assertThat(Steps.disk(from = 256L shl 30)).containsExactly(256)
    }

    @Test fun nearestStep() {
        assertThat(Steps.at(listOf(256, 512, 1024), 512)).isEqualTo(1)
        assertThat(Steps.at(listOf(256, 512, 1024), 700)).isEqualTo(1)
        assertThat(Steps.at(listOf(256, 512, 1024), 1)).isEqualTo(0)
        assertThat(Steps.at(listOf(256, 512, 1024), 9999)).isEqualTo(2)
    }
}
