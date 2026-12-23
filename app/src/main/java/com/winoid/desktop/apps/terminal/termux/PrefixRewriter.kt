package com.winoid.desktop.apps.terminal.termux

/** Binary-safe package relocation. Full equal-length paths retain ELF offsets. */
object PrefixRewriter {
    private val sources = listOf("data/data/com.termux", "data/data/com.linbox")
    const val DESTINATION = "data/data/com.winoid"

    fun rewrite(raw: ByteArray): Pair<ByteArray, Int> {
        val replacement = DESTINATION.toByteArray(Charsets.US_ASCII)
        var count = 0
        for (source in sources) {
            val pattern = source.toByteArray(Charsets.US_ASCII)
            check(pattern.size == replacement.size) { "Binary relocation must be byte-for-byte equal length" }
            var i = 0
            while (i <= raw.size - pattern.size) {
                if (pattern.indices.all { raw[i + it] == pattern[it] }) {
                    replacement.copyInto(raw, i)
                    count++
                    i += pattern.size
                } else i++
            }
        }
        return raw to count
    }
}
