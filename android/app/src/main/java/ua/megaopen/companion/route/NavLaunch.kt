package ua.megaopen.companion.route

import java.net.URLEncoder

/**
 * The navigation apps a route can open in (the owner's choice, Settings key `routeApp`). [Geo]
 * is any app that takes a `geo:` link; [Auto] the first installed of Waze, Google Maps, then [Geo].
 */
enum class NavApp(val key: String, val pkg: String?) {
    Auto("auto", null),
    Google("google", NavLaunch.GMAPS),
    Waze("waze", NavLaunch.WAZE),
    Geo("geo", null);

    companion object {
        fun of(key: String?): NavApp = entries.firstOrNull { it.key == key } ?: Auto
    }
}

/** One way to open a destination: a VIEW intent's [uri], sent to [pkg] when it is not null. */
data class LaunchSpec(val app: NavApp, val uri: String, val pkg: String?)

/**
 * Which intents to try, in order, for a [Destination] (docs/design/share-route.md §3). Pure:
 * the Android side (route/ShareRoute.kt) only builds the Intent, resolves and starts it.
 *
 * The rule: the chosen app first when it is installed; then, with [NavApp.Auto] or the chosen
 * app missing, Waze, then Google Maps (the owner, 2026-12-15, task #410: Waze first), each only
 * when installed; last a `geo:` intent to whoever takes it (the head unit's NaviFilter, com.syu,
 * may be the one). [NavApp.Geo] chosen: `geo:` alone. The named apps go by explicit package so
 * NaviFilter cannot step between. Waze gets its official deep link (`https://waze.com/ul?ll=…
 * &navigate=yes`, which the app claims). [skipped] says which named apps were passed over as
 * not installed, for the log. Tests: NavLaunchTest.
 */
object NavLaunch {
    const val GMAPS = "com.google.android.apps.maps"
    const val WAZE = "com.waze"
    /** The packages whose presence decides the order (the manifest's <queries> lists them). */
    val KNOWN = listOf(WAZE, GMAPS)
    /** The named apps in the order [NavApp.Auto] tries them. */
    private val ORDER = listOf(NavApp.Waze, NavApp.Google)

    fun plan(choice: NavApp, installed: Set<String>, d: Destination): List<LaunchSpec> {
        val apps = buildList {
            if (choice != NavApp.Geo) {
                if (choice.pkg != null && choice.pkg in installed) add(choice)
                for (a in ORDER) if (a.pkg in installed && a !in this) add(a)
            }
            add(NavApp.Geo)
        }
        return apps.map { LaunchSpec(it, uri(it, d), it.pkg) }
    }

    /**
     * The named apps [plan] passed over because they are not installed, in the order it would have
     * tried them (the chosen one first): empty with [NavApp.Geo] chosen.
     */
    fun skipped(choice: NavApp, installed: Set<String>): List<NavApp> {
        if (choice == NavApp.Geo) return emptyList()
        val order = if (choice.pkg != null) listOf(choice) + ORDER.filter { it != choice } else ORDER
        return order.filter { it.pkg !in installed }
    }

    /** [d] as [app]'s link: the point when there is one, else the query. */
    fun uri(app: NavApp, d: Destination): String {
        val pt = if (d.hasPoint) RouteLink.fmt(d.lat!!) + "," + RouteLink.fmt(d.lng!!) else null
        val q = enc(d.query ?: "")
        return when (app) {
            NavApp.Google -> "google.navigation:q=" + (pt ?: q)
            NavApp.Waze -> if (pt != null) "https://waze.com/ul?ll=$pt&navigate=yes" else "https://waze.com/ul?q=$q&navigate=yes"
            NavApp.Geo, NavApp.Auto -> if (pt != null) "geo:$pt?q=$pt" + (d.query?.let { "(" + enc(it) + ")" } ?: "") else "geo:0,0?q=$q"
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
