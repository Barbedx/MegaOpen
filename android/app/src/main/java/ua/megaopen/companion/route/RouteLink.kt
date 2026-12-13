package ua.megaopen.companion.route

import java.net.URLDecoder
import java.util.Locale

/**
 * Where a shared route goes (docs/design/share-route.md §2): a point ([lat], [lng]) and/or a
 * [query] (a place's name or an address), and which kind of link it came from. With both, the
 * point is the destination and the query its label.
 */
data class Destination(val lat: Double?, val lng: Double?, val query: String?, val source: Source) {
    val hasPoint get() = lat != null && lng != null

    /** For the log and the page: `50.450100,30.523400 "Name"`, or the query alone. */
    fun text(): String = listOfNotNull(
        if (hasPoint) RouteLink.fmt(lat!!) + "," + RouteLink.fmt(lng!!) else null,
        query?.let { "\"$it\"" },
    ).joinToString(" ")
}

/** The kind of link a [Destination] came from. */
enum class Source(val id: String) { Google("google"), Waze("waze"), Apple("apple"), Geo("geo"), Coords("coords") }

/** What [RouteLink] made of a message. */
sealed interface Parsed {
    data class Ok(val dest: Destination) : Parsed
    /** A short link: its target is one HTTP redirect away ([RouteLink.read] with a [Resolver]). */
    data class Short(val url: String) : Parsed
    /** Not understood; [detail] is a host or a short URL, never the whole message. */
    data class Unknown(val why: Why, val detail: String = "") : Parsed
}

/** Why a message was not understood. */
enum class Why(val id: String) {
    /** Nothing but blanks. */
    Empty("empty"),
    /** No link, no `geo:`, no coordinates. */
    NotALink("not a link"),
    /** A link to a site that is not a map. */
    UnknownSite("unknown site"),
    /** A map link without a place in it (a map's home page, a place id only). */
    NoPlace("no place in the link"),
    /** A short link whose redirect did not come (no network, timeout, no Location). */
    ResolveFailed("short link did not resolve"),
}

/**
 * A short link's one redirect: the `Location` it answers with (absolute), or null. Blocking:
 * called off the main thread with a timeout (route/HttpResolver.kt); tests pass a map.
 */
fun interface Resolver {
    fun location(url: String): String?
}

/**
 * A shared link or text → a [Destination]. Pure (no Android, no network): [parse] says
 * [Parsed.Short] for a short link; [read] follows it with a [Resolver].
 *
 * Understood: Google Maps (`maps.google.<tld>/maps?q=|daddr=`, `google.<tld>/maps/place/…/@lat,lng`,
 * `/maps/dir/…`, `/maps/search/…`, `?api=1&destination=|query=`, `goo.gl/maps/…`,
 * `maps.app.goo.gl/…`, the EU consent page's `continue=`), Waze (`waze.com/ul?ll=|q=`,
 * `/ul/h<geohash>`, `/live-map/directions?to=ll.…`, `waze://`), Apple Maps
 * (`maps.apple.com/?daddr=|destination=|ll=|coordinate=|address=|q=|name=`, `maps.apple/p/…` short),
 * `geo:` URIs, and plain `lat,lng` text. A message may carry text around the link (Apple Maps
 * shares "Name\nAddress\nhttps://…"): the first link that gives a place wins. Tests: RouteLinkTest.
 */
object RouteLink {
    /** Redirects [read] follows at most (a short link usually needs one). */
    const val MAX_HOPS = 3

    /** [text] with its short links followed through [resolver]. Blocking. */
    fun read(text: String, resolver: Resolver): Parsed {
        var r = parse(text)
        var hops = 0
        while (r is Parsed.Short) {
            if (hops++ >= MAX_HOPS) return Parsed.Unknown(Why.ResolveFailed, r.url)
            val loc = try { resolver.location(r.url) } catch (_: Exception) { null }
                ?: return Parsed.Unknown(Why.ResolveFailed, r.url)
            r = parseLink(loc) ?: Parsed.Unknown(Why.UnknownSite, hostOf(loc))
        }
        return r
    }

    /** [text] without the network. */
    fun parse(text: String): Parsed {
        val t = text.trim()
        if (t.isEmpty()) return Parsed.Unknown(Why.Empty)
        var first: Parsed.Unknown? = null
        for (m in LINK.findAll(t)) {
            val u = tidy(m.value)
            when (val r = parseLink(u)) {
                is Parsed.Ok, is Parsed.Short -> return r
                is Parsed.Unknown -> if (first == null) first = r
                null -> if (first == null) first = Parsed.Unknown(Why.UnknownSite, hostOf(u))
            }
        }
        if (first != null) return first
        PLAIN.find(t)?.let { m ->
            point(m.groupValues[1], m.groupValues[2])?.let { (la, ln) -> return Parsed.Ok(Destination(la, ln, null, Source.Coords)) }
        }
        return Parsed.Unknown(Why.NotALink)
    }

    // One link; null: not a site this knows.
    private fun parseLink(u: String): Parsed? {
        val lower = u.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("geo:") -> geo(u.substring(4))
            lower.startsWith("waze://") -> waze("", params(u.substringAfter('?', "")))
            lower.startsWith("comgooglemaps://") -> google("", params(u.substringAfter('?', "")))
            lower.startsWith("http://") || lower.startsWith("https://") -> web(u)
            else -> null
        }
    }

    private fun web(u: String): Parsed? {
        val rest = u.substringAfter("://")
        val hostPort = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        val host = hostPort.substringBefore(':').lowercase(Locale.ROOT).removePrefix("www.")
        val afterHost = rest.substring(hostPort.length)
        val path = afterHost.substringBefore('?').substringBefore('#')
        val p = params(afterHost.substringAfter('?', "").substringBefore('#'))
        return when {
            // the EU's cookie page in front of Google Maps: the link is in `continue`
            host.startsWith("consent.google.") -> p["continue"]?.let { parseLink(it) } ?: Parsed.Unknown(Why.NoPlace, host)
            host == "maps.app.goo.gl" -> Parsed.Short(u)
            host == "goo.gl" && path.startsWith("/maps") -> Parsed.Short(u)
            host == "maps.apple" -> Parsed.Short(u)
            GOOGLE.matches(host) && (host.startsWith("maps.") || path.startsWith("/maps")) -> google(path, p)
            host == "waze.com" || host == "ul.waze.com" -> waze(path, p)
            host == "maps.apple.com" -> apple(p)
            else -> null
        }
    }

    private fun google(rawPath: String, p: Map<String, String>): Parsed {
        target(p["daddr"]?.substringAfterLast("to:"), Source.Google)?.let { return it }
        target(p["destination"], Source.Google)?.let { return it }
        val path = decode(rawPath)
        val segs = path.split('/').filter { it.isNotBlank() }
        val at = AT.find(path)?.let { point(it.groupValues[1], it.groupValues[2]) }
        val mark = MARK.find(path)?.let { point(it.groupValues[1], it.groupValues[2]) }
        val i = segs.indexOf("maps").let { if (it < 0) -1 else it }
        val kind = segs.getOrNull(i + 1)
        // the words after the kind, until the viewport (`@…`) or the data (`data=…`)
        val words = segs.drop(i + 2).takeWhile { !it.startsWith("@") && !it.startsWith("data=") }
        when (kind) {
            "place" -> words.firstOrNull()?.let { name ->
                val pt = mark ?: point(name) ?: at
                return ok(pt, if (point(name) != null) null else name, Source.Google)
            }
            "dir" -> words.lastOrNull()?.let { dest ->
                // the route's last waypoint: its own point (`!1d<lng>!2d<lat>`), never the viewport
                val wp = WAYPOINT.findAll(path).lastOrNull()?.let { point(it.groupValues[2], it.groupValues[1]) }
                val pt = point(dest) ?: wp
                return ok(pt, if (point(dest) != null) null else dest, Source.Google)
            }
            "search" -> words.firstOrNull()?.let { return target(it, Source.Google) ?: ok(at, it, Source.Google) }
        }
        target(p["q"], Source.Google)?.let { return it }
        target(p["query"], Source.Google)?.let { return it }
        (p["ll"] ?: p["center"])?.let { point(it) }?.let { return ok(it, null, Source.Google) }
        if (kind == null || kind.startsWith("@")) at?.let { return ok(it, null, Source.Google) }
        return Parsed.Unknown(Why.NoPlace, "google")
    }

    private fun waze(path: String, p: Map<String, String>): Parsed {
        val q = p["q"]?.takeIf { it.isNotBlank() }
        p["ll"]?.let { point(it) }?.let { return ok(it, q, Source.Waze) }
        p["to"]?.takeIf { it.startsWith("ll.") }?.let { point(it.removePrefix("ll.")) }?.let { return ok(it, q, Source.Waze) }
        GEOHASH_PATH.find(path)?.let { m -> geohash(m.groupValues[1])?.let { return ok(it, q, Source.Waze) } }
        if (q != null) return target(q, Source.Waze)!!
        return Parsed.Unknown(Why.NoPlace, "waze")
    }

    private fun apple(p: Map<String, String>): Parsed {
        target(p["daddr"], Source.Apple)?.let { return it }
        target(p["destination"], Source.Apple)?.let { return it }
        val label = listOf("q", "name", "address").firstNotNullOfOrNull { k -> p[k]?.takeIf { it.isNotBlank() && point(it) == null } }
        (p["ll"] ?: p["coordinate"])?.let { point(it) }?.let { return ok(it, label, Source.Apple) }
        p["q"]?.let { point(it) }?.let { return ok(it, null, Source.Apple) }
        p["address"]?.takeIf { it.isNotBlank() }?.let { return ok(null, it, Source.Apple) }
        if (label != null) return ok(null, label, Source.Apple)
        return Parsed.Unknown(Why.NoPlace, "apple")
    }

    // geo:lat,lng[;u=…][?q=…]; `geo:0,0?q=…` is a search, `q=lat,lng(label)` a point.
    private fun geo(rest: String): Parsed {
        val r = rest.removePrefix("//")
        val at = point(r.substringBefore('?').substringBefore(';'))
        val q = params(r.substringAfter('?', ""))["q"]?.trim()?.takeIf { it.isNotEmpty() }
        if (q != null) {
            val m = LABELLED.find(q)
            point(m?.groupValues?.get(1) ?: q)?.let { pt ->
                return ok(pt, m?.groupValues?.get(2)?.trim()?.takeIf { it.isNotEmpty() }, Source.Geo)
            }
            return ok(null, q, Source.Geo)
        }
        return at?.let { ok(it, null, Source.Geo) } ?: Parsed.Unknown(Why.NoPlace, "geo")
    }

    // A parameter that is either coordinates or a place's words.
    private fun target(v: String?, src: Source): Parsed? {
        val s = v?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return point(s)?.let { ok(it, null, src) } ?: ok(null, s, src)
    }

    private fun ok(pt: Pair<Double, Double>?, q: String?, src: Source) =
        Parsed.Ok(Destination(pt?.first, pt?.second, q?.trim()?.takeIf { it.isNotEmpty() }, src))

    /** `lat,lng` (also `loc:lat,lng`, blanks around the comma, a `(label)` after): in range and not 0,0. */
    internal fun point(s: String): Pair<Double, Double>? {
        val m = COORDS.matchEntire(s.trim()) ?: return null
        return point(m.groupValues[1], m.groupValues[2])
    }

    private fun point(a: String, b: String): Pair<Double, Double>? {
        val la = a.toDoubleOrNull() ?: return null
        val ln = b.toDoubleOrNull() ?: return null
        if (la !in -90.0..90.0 || ln !in -180.0..180.0 || (la == 0.0 && ln == 0.0)) return null
        return la to ln
    }

    /** A geohash's cell centre (Waze's `/ul/h<hash>`); null for a bad character or fewer than 4. */
    internal fun geohash(h: String): Pair<Double, Double>? {
        if (h.length < 4) return null
        var lat = -90.0 to 90.0
        var lng = -180.0 to 180.0
        var even = true
        for (c in h.lowercase(Locale.ROOT)) {
            val v = B32.indexOf(c)
            if (v < 0) return null
            for (bit in 4 downTo 0) {
                val on = (v shr bit) and 1 == 1
                if (even) { val mid = (lng.first + lng.second) / 2; lng = if (on) mid to lng.second else lng.first to mid }
                else { val mid = (lat.first + lat.second) / 2; lat = if (on) mid to lat.second else lat.first to mid }
                even = !even
            }
        }
        return point(((lat.first + lat.second) / 2).toString(), ((lng.first + lng.second) / 2).toString())
    }

    /** A query string's parameters, decoded (`+` is a blank); the first of a repeated key wins. */
    internal fun params(q: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (pair in q.split('&')) {
            if (pair.isEmpty()) continue
            val k = decode(pair.substringBefore('=')).lowercase(Locale.ROOT)
            if (k !in out) out[k] = decode(pair.substringAfter('=', ""))
        }
        return out
    }

    private fun decode(s: String): String = try {
        URLDecoder.decode(s.replace("%(?![0-9a-fA-F]{2})".toRegex(), "%25"), "UTF-8")
    } catch (_: Exception) { s }

    /** A link's host for the log, never its path or query. */
    fun hostOf(u: String): String = u.substringAfter("://").substringBefore('/').substringBefore('?').lowercase(Locale.ROOT).take(40)

    /** A coordinate as the logs and the intents write it: up to 6 decimals, dot. */
    fun fmt(d: Double): String = String.format(Locale.US, "%.6f", d).trimEnd('0').trimEnd('.')

    /**
     * A link found in text without the punctuation after it ("(see https://…)."); a `)` stays when
     * it closes a `(` of the link's own (`geo:0,0?q=…(Name)`).
     */
    private fun tidy(s: String): String {
        var u = s
        while (u.isNotEmpty() && u.last() in ").,;>\"']") {
            if (u.last() == ')' && u.count { it == '(' } >= u.count { it == ')' }) break
            u = u.dropLast(1)
        }
        return u
    }

    // links in text: up to a blank, except a geo: URI's query, whose label may have blanks (to the line's end)
    private val LINK = Regex("""(?i)(?:https?://|waze://|comgooglemaps://)\S+|geo:[^\s?]+(?:\?[^\n]*)?""")
    // plain text: both numbers with decimals ("10,5" in a sentence is not a place)
    private val PLAIN = Regex("""(?<![\d.])(-?\d{1,2}\.\d+)(?:\s*[,;]\s*|\s+)(-?\d{1,3}\.\d+)(?![\d.])""")
    private val COORDS = Regex("""(?:loc:\s*)?(-?\d{1,3}(?:\.\d+)?)\s*,\s*(-?\d{1,3}(?:\.\d+)?)(?:\s*\(.*\))?""")
    private val LABELLED = Regex("""^([^()]+)\((.*)\)$""")
    private val GOOGLE = Regex("""^(maps\.)?google\.[a-z.]{2,8}$""")
    private val AT = Regex("""@(-?\d{1,2}\.\d+),(-?\d{1,3}\.\d+)""")
    private val MARK = Regex("""!3d(-?\d{1,2}\.\d+)!4d(-?\d{1,3}\.\d+)""")
    private val WAYPOINT = Regex("""!1d(-?\d{1,3}\.\d+)!2d(-?\d{1,2}\.\d+)""")
    private val GEOHASH_PATH = Regex("""/ul/h([0-9a-zA-Z]+)""")
    private const val B32 = "0123456789bcdefghjkmnpqrstuvwxyz"
}
