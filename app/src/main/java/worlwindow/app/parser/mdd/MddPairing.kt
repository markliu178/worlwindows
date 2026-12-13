package worlwindow.app.parser.mdd

import java.util.Locale

/** MDX 与 base/.1/.2… MDD 分卷同名配对。 */
object MddPairing {

    fun mdxBaseName(fileName: String): String? {
        if (!fileName.endsWith(".mdx", ignoreCase = true)) return null
        return fileName.dropLast(4).ifBlank { null }
    }

    fun <T> pair(
        mdxFileName: String,
        candidates: Iterable<T>,
        displayName: (T) -> String,
    ): List<T> {
        val baseName = mdxBaseName(mdxFileName) ?: return emptyList()
        return candidates.mapNotNull { candidate ->
            val name = displayName(candidate)
            val parsed = parseMddName(name) ?: return@mapNotNull null
            if (!parsed.baseName.equals(baseName, ignoreCase = true)) return@mapNotNull null
            PairedCandidate(candidate, name, parsed.volume)
        }
            .sortedWith(compareBy<PairedCandidate<T>> { it.volume }.thenBy { it.name.lowercase(Locale.ROOT) })
            .map { it.value }
    }

    private fun parseMddName(fileName: String): MddName? {
        if (!fileName.endsWith(".mdd", ignoreCase = true)) return null
        val withoutExtension = fileName.dropLast(4)
        val volumeMarker = Regex("^(.*)\\.(\\d+)$").matchEntire(withoutExtension)
        val baseName = volumeMarker?.groupValues?.get(1) ?: withoutExtension
        if (baseName.isBlank()) return null
        val volume = volumeMarker?.groupValues?.get(2)?.toIntOrNull() ?: 0
        return MddName(baseName, volume)
    }

    private data class MddName(val baseName: String, val volume: Int)
    private data class PairedCandidate<T>(val value: T, val name: String, val volume: Int)
}
