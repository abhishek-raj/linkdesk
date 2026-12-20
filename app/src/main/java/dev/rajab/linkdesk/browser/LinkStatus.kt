package dev.rajab.linkdesk.browser

import java.net.IDN

/**
 * How the address of the link under the pointer is shown, so a fake one stands out: the
 * registrable part of the host (the site that owns the address, e.g. evil.net in
 * login.example.com.evil.net or in https://example.com@evil.net/) in bold, international hosts
 * in their xn-- form so look-alike letters show, and long addresses shortened in the middle,
 * never in that host.
 */
object LinkStatus {
    enum class Kind { SCHEME, USERINFO, SUBDOMAIN, DOMAIN, PORT, PATH, OTHER, ELLIPSIS }

    data class Part(val text: String, val kind: Kind)

    const val ELLIPSIS = "…"

    /** data: addresses show only this many characters: they can be huge, and are not addresses to read. */
    const val DATA_MAX = 48

    /** Path characters kept, at least, while the host part is shortened. */
    const val PATH_MIN = 12

    private val WEB = Regex("^(https?|ftp)://", RegexOption.IGNORE_CASE)

    // Two-label public suffixes where the registrable domain is the third label from the end:
    // country domains' second levels (co.uk, com.au, ...) and common hosting services.
    private val SECOND_LEVELS = setOf(
        "ac", "co", "com", "edu", "gob", "gov", "go", "gv", "ltd", "me", "mil", "ne", "net", "nic", "nom", "or", "org", "plc", "sch",
    )
    private val SHARED_SUFFIXES = setOf(
        "github.io", "gitlab.io", "blogspot.com", "appspot.com", "herokuapp.com", "netlify.app", "vercel.app",
        "pages.dev", "workers.dev", "web.app", "firebaseapp.com", "azurewebsites.net", "cloudfront.net",
        "wordpress.com", "tumblr.com", "glitch.me", "fly.dev", "onrender.com", "repl.co", "ngrok.io", "ngrok-free.app",
    )

    /** [url] in parts, for showing it. Addresses other than web ones (javascript:, mailto:, data:, file:) are one part. */
    fun parts(url: String): List<Part> {
        val clean = visible(url)
        val scheme = WEB.find(clean)?.value ?: return listOf(Part(other(clean), Kind.OTHER))
        val afterScheme = clean.substring(scheme.length)
        val authorityEnd = afterScheme.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) afterScheme.length else it }
        val authority = afterScheme.substring(0, authorityEnd)
        val rest = afterScheme.substring(authorityEnd)
        val at = authority.lastIndexOf('@')
        val userinfo = if (at >= 0) authority.substring(0, at + 1) else ""
        val hostPort = authority.substring(at + 1)
        val portStart = if (hostPort.startsWith("[")) {
            hostPort.indexOf("]:").let { if (it < 0) -1 else it + 1 }
        } else {
            hostPort.lastIndexOf(':')
        }
        val host = displayHost(if (portStart >= 0) hostPort.substring(0, portStart) else hostPort)
        val port = if (portStart >= 0) hostPort.substring(portStart) else ""
        val domain = registrableDomain(host)
        val subdomain = host.removeSuffix(domain)
        return listOf(
            Part(scheme.lowercase(), Kind.SCHEME),
            Part(userinfo, Kind.USERINFO),
            Part(subdomain, Kind.SUBDOMAIN),
            Part(domain, Kind.DOMAIN),
            Part(port, Kind.PORT),
            Part(rest, Kind.PATH),
        ).filter { it.text.isNotEmpty() }
    }

    /** [host] lower-cased, and in its xn-- (punycode) form if it has letters beyond ASCII. */
    fun displayHost(host: String): String {
        val lower = host.lowercase()
        if (lower.all { it.code < 0x80 }) return lower
        return try {
            IDN.toASCII(lower, IDN.ALLOW_UNASSIGNED)
        } catch (e: IllegalArgumentException) {
            lower
        }
    }

    /** The part of [host] a site registers: the last two labels, three after a shared suffix such as co.uk; an IP address whole. */
    fun registrableDomain(host: String): String {
        val name = host.trimEnd('.')
        if (name.startsWith("[") || name.all { it.isDigit() || it == '.' }) return host
        val labels = name.split('.')
        if (labels.size <= 2) return host
        val lastTwo = labels.takeLast(2)
        val shared = lastTwo.joinToString(".") in SHARED_SUFFIXES ||
            (lastTwo[1].length == 2 && lastTwo[0] in SECOND_LEVELS)
        val keep = if (shared) 3 else 2
        if (labels.size <= keep) return host
        return labels.takeLast(keep).joinToString(".") + host.substring(name.length)
    }

    /**
     * [parts] shortened to fit [maxWidth] as [measure] measures each part's text (bold for the
     * domain): first the middle of the path (keeping its end), then the start of the user
     * name and subdomains (keeping what is next to the domain), then the path down to its end.
     * The scheme and the domain always stay whole. Other addresses lose their middle.
     */
    fun fit(parts: List<Part>, maxWidth: Float, measure: (String, Boolean) -> Float): List<Part> {
        fun width(list: List<Part>) = list.sumOf { measure(it.text, it.kind == Kind.DOMAIN).toDouble() }.toFloat()
        if (width(parts) <= maxWidth) return parts
        if (parts.none { it.kind == Kind.DOMAIN }) {
            val text = parts.joinToString("") { it.text }
            val keep = largest(0, text.length) { measure(middle(text, it), false) <= maxWidth }
            return listOf(Part(middle(text, keep), Kind.OTHER))
        }
        val path = parts.filter { it.kind == Kind.PATH }.joinToString("") { it.text }
        val before = parts.filter { it.kind == Kind.USERINFO || it.kind == Kind.SUBDOMAIN }
        val beforeText = before.joinToString("") { it.text }
        fun build(pathKeep: Int, beforeKeep: Int): List<Part> = buildList {
            parts.firstOrNull { it.kind == Kind.SCHEME }?.let(::add)
            if (beforeKeep >= beforeText.length) {
                addAll(before)
            } else {
                add(Part(ELLIPSIS, Kind.ELLIPSIS))
                if (beforeKeep > 0) add(Part(beforeText.takeLast(beforeKeep), Kind.SUBDOMAIN))
            }
            addAll(parts.filter { it.kind == Kind.DOMAIN || it.kind == Kind.PORT })
            if (path.isNotEmpty()) add(Part(shortenPath(path, pathKeep), Kind.PATH))
        }
        val pathFloor = minOf(path.length, PATH_MIN)
        val pathKeep = largest(pathFloor, path.length) { width(build(it, beforeText.length)) <= maxWidth }
        if (width(build(pathKeep, beforeText.length)) <= maxWidth) return build(pathKeep, beforeText.length)
        val beforeKeep = largest(0, beforeText.length) { width(build(pathFloor, it)) <= maxWidth }
        if (width(build(pathFloor, beforeKeep)) <= maxWidth) return build(pathFloor, beforeKeep)
        val lastPathKeep = largest(0, pathFloor) { width(build(it, 0)) <= maxWidth }
        return build(lastPathKeep, 0)
    }

    /** [path] kept to [keep] characters around an ellipsis, more of its end than of its start. */
    fun shortenPath(path: String, keep: Int): String {
        if (keep >= path.length) return path
        if (keep <= 0) return ELLIPSIS
        val head = keep / 3
        return path.take(head) + ELLIPSIS + path.takeLast(keep - head)
    }

    /** [text] kept to [keep] characters, half from each end, around an ellipsis. */
    fun middle(text: String, keep: Int): String {
        if (keep >= text.length) return text
        val head = (keep + 1) / 2
        return text.take(head) + ELLIPSIS + text.takeLast(keep - head)
    }

    private fun other(url: String): String =
        if (url.startsWith("data:", ignoreCase = true) && url.length > DATA_MAX) url.take(DATA_MAX) + ELLIPSIS else url

    // Control and formatting characters (such as right-to-left overrides, which can reverse
    // how the rest reads) show as a replacement character.
    private fun visible(url: String): String = buildString(url.length) {
        url.codePoints().forEach { code ->
            val type = Character.getType(code)
            val hidden = type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt() ||
                type == Character.LINE_SEPARATOR.toInt() || type == Character.PARAGRAPH_SEPARATOR.toInt()
            if (hidden) append('\uFFFD') else appendCodePoint(code)
        }
    }

    /** The largest value in [low]..[high] for which [fits] holds ([fits] only gets harder as values grow); [low] if none. */
    private fun largest(low: Int, high: Int, fits: (Int) -> Boolean): Int {
        var lo = low
        var hi = high
        if (!fits(lo)) return lo
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (fits(mid)) lo = mid else hi = mid - 1
        }
        return lo
    }
}
