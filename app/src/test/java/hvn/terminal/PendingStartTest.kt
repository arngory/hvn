package hvn.terminal

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/** Состояния — из hvn.api.VmInfo: 1 — остановлена, 2 — запускается, 6 — ошибка. */
@RunWith(JUnit4::class)
class PendingStartTest {
    private val start = PendingStart()

    @Test fun startsOnceAfterTheAnswer() {
        assertThat(start.ask()).isTrue()
        start.answered(busy = false)
        assertThat(start.take(1)).isTrue()
        assertThat(start.take(1)).isFalse()
    }

    @Test fun waitsForTheList() {
        start.ask()
        start.answered(busy = false)
        assertThat(start.take(null)).isFalse()
        assertThat(start.take(6)).isTrue()
    }

    /** Машину тем временем запустили: когда её выключат, сама она включиться не должна. */
    @Test fun isForgottenWhenTheMachineCannotStart() {
        start.ask()
        start.answered(busy = false)
        assertThat(start.take(2)).isFalse()
        assertThat(start.take(1)).isFalse()
    }

    @Test fun secondTapDoesNotAskAgain() {
        start.ask()
        assertThat(start.ask()).isFalse()
        start.answered(busy = false)
        assertThat(start.ask()).isTrue()
    }

    @Test fun answerDuringAnotherCommandStartsNothing() {
        start.ask()
        start.answered(busy = true)
        assertThat(start.take(1)).isFalse()
    }

    @Test fun nothingStartsWithoutAnAnswer() {
        start.ask()
        assertThat(start.take(1)).isFalse()
    }
}
