package hvn.terminal

/** Запуск машины, который ждёт ответа о микрофоне, а после него — свежего списка машин. */
class PendingStart(var asking: Boolean = false) {
    private var wanted = false

    /** false — вопрос уже на экране. */
    fun ask(): Boolean = !asking.also { asking = true }

    fun answered(busy: Boolean) {
        asking = false
        wanted = !busy
    }

    /** Запускать ли сейчас; [state] — null, пока он неизвестен. Известный решает раз и навсегда: позже машина не включится сама. */
    fun take(state: Int?): Boolean {
        if (!wanted || state == null) return false
        wanted = false
        return Action.START in Action.of(state)
    }
}
