package hvn.terminal

/** Что можно сделать с машиной; состояния — из hvn.api.VmInfo. */
enum class Action {
    /** SHUT_DOWN просит гостя, POWER_OFF — выдёргивает шнур. */
    START, SCREEN, CONSOLE, SHUT_DOWN, POWER_OFF, PAUSE, RESUME, FILES, USB, SNAPSHOTS, PORT, EDIT, DELETE, CANCEL_IMPORT, CANCEL_COPY;

    companion object {
        fun of(state: Int): Set<Action> = when (state) {
            0 -> setOf(CANCEL_IMPORT)
            1, 6 -> setOf(START, FILES, SNAPSHOTS, EDIT, DELETE)
            3 -> setOf(SCREEN, CONSOLE, SHUT_DOWN, POWER_OFF, PAUSE, FILES, USB, PORT)
            4 -> setOf(SCREEN, CONSOLE, POWER_OFF, RESUME, FILES)
            7 -> setOf(DELETE)
            8 -> setOf(FILES, CANCEL_COPY)
            else -> emptySet()
        }
    }
}
