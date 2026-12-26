package hvn.terminal

/** Контрольная сумма файла: [algorithm] — имя для MessageDigest, [hex] — строчными. */
data class Checksum(val algorithm: String, val hex: String) {
    companion object {
        private const val HEX = "[0-9a-fA-F]{64}|[0-9a-fA-F]{128}"
        private val LIST = Regex("($HEX) [ *](.+)")
        private val TAGGED = Regex("SHA(?:256|512) \\((.+)\\) = ($HEX)")
        private val ALONE = Regex(HEX)

        /** Сумма файла [name] из списка, как его публикуют дистрибутивы; null — её там нет или их там несколько разных. */
        fun find(text: String, name: String): Checksum? {
            val lines = text.lines().map { it.trim() }
            val named = lines.mapNotNull { line ->
                LIST.matchEntire(line)?.destructured?.let { (sum, file) -> file to sum }
                    ?: TAGGED.matchEntire(line)?.destructured?.let { (file, sum) -> file to sum }
            }
            // Сумма без имени — когда у каждого файла свой список из одной строки.
            val sums = if (named.isEmpty()) lines.filter(ALONE::matches) else named.filter { it.first == name }.map { it.second }
            val sum = sums.map { it.lowercase() }.distinct().singleOrNull() ?: return null
            return Checksum(if (sum.length == 64) "SHA-256" else "SHA-512", sum)
        }
    }
}
