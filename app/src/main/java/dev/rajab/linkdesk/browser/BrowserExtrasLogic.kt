package dev.rajab.linkdesk.browser

import java.net.URLDecoder

/** Choosing a file name for a download, as browsers do. Pure, for tests. */
internal object DownloadNames {
    private const val FALLBACK = "download"
    private const val MAX_LENGTH = 120

    /**
     * The server's suggested name (Content-Disposition, RFC 6266 including filename*), else the
     * address's last path segment, else "download"; given an extension from [extensionFor] (the
     * content type's usual one) if it has none. Never contains path separators or control characters.
     */
    fun fileName(url: String, contentDisposition: String?, contentType: String?, extensionFor: (String) -> String?): String {
        val raw = fromDisposition(contentDisposition) ?: fromUrl(url) ?: FALLBACK
        val name = sanitize(raw).ifEmpty { FALLBACK }
        if ('.' in name.drop(1)) return name
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase()
        val extension = mime?.let(extensionFor)?.takeIf { it.isNotBlank() } ?: return name
        return "$name.$extension"
    }

    private fun fromDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        // filename*=UTF-8''na%C3%AFve.txt wins over filename="naive.txt".
        Regex("""filename\*\s*=\s*([^']*)'[^']*'([^;]+)""", RegexOption.IGNORE_CASE).find(header)?.let { match ->
            val charset = match.groupValues[1].ifBlank { "UTF-8" }
            runCatching { URLDecoder.decode(match.groupValues[2].trim().replace("+", "%2B"), charset) }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
        }
        val plain = Regex("""filename\s*=\s*("((?:[^"\\]|\\.)*)"|[^;]+)""", RegexOption.IGNORE_CASE).find(header) ?: return null
        val quoted = plain.groupValues[2]
        val value = if (plain.groupValues[1].startsWith('"')) quoted.replace(Regex("""\\(.)"""), "$1") else plain.groupValues[1].trim()
        return value.takeIf { it.isNotBlank() }
    }

    private fun fromUrl(url: String): String? {
        val path = url.substringBefore('#').substringBefore('?').substringAfter("://", "").substringAfter('/', "")
        val segment = path.substringAfterLast('/')
        if (segment.isBlank()) return null
        return runCatching { URLDecoder.decode(segment.replace("+", "%2B"), "UTF-8") }.getOrDefault(segment)
    }

    private fun sanitize(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = base.map { char -> if (char.isISOControl() || char in "<>:\"|?*") '_' else char }.joinToString("")
            .trim().trimStart('.')
        if (cleaned.length <= MAX_LENGTH) return cleaned
        // Keep the extension when shortening.
        val dot = cleaned.lastIndexOf('.')
        val extension = if (dot > 0 && cleaned.length - dot <= 10) cleaned.substring(dot) else ""
        return cleaned.take(MAX_LENGTH - extension.length) + extension
    }
}

/** Page zoom steps, as in Firefox. */
internal object ZoomLevels {
    val LEVELS = listOf(0.3f, 0.5f, 0.67f, 0.8f, 0.9f, 1f, 1.1f, 1.2f, 1.33f, 1.5f, 1.7f, 2f, 2.4f, 3f)

    /** The next level up ([direction] > 0) or down from [current], staying within the range. */
    fun step(current: Float, direction: Int): Float = if (direction > 0) {
        LEVELS.firstOrNull { it > current + 0.001f } ?: LEVELS.last()
    } else {
        LEVELS.lastOrNull { it < current - 0.001f } ?: LEVELS.first()
    }
}
