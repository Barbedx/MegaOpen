package ua.megaopen.companion.ui.shell

/**
 * Where the app is: one of the five sections, and inside Settings or Service one page
 * (docs/design/companion-architecture.md §3.10). One address format for everything that
 * leads somewhere: the overview's action line ([ua.megaopen.companion.ui.overview.Attention.dest]),
 * the car's ⚙ (MainActivity with the extra [EXTRA]), the service's notification, adb
 * (`am start … --es dest settings/updates`).
 *
 * Addresses: `overview`, `car`, `car/compare`, `car/map`, `game`, `settings`, `settings/<page>`, `service`,
 * `service/<page>`; the page ids are [SettingsPage.id] and [ServicePage.id], a sub-page's id has its
 * parent's in front (`settings/graphics/manual`). [path] writes one, [parse] reads it.
 * Pure: DestTest.
 */
sealed interface Dest {
    val section: Section
    /** The address, the inverse of [parse]. */
    val path: String

    data object Overview : Dest {
        override val section get() = Section.Overview
        override val path get() = Section.Overview.id
    }

    data object Car : Dest {
        override val section get() = Section.Car
        override val path get() = Section.Car.id
    }

    /** «Порівняти» from «Машинка»: A | B and the grid of scenes × presets. Back: the car. */
    data object CarCompare : Dest {
        override val section get() = Section.Car
        override val path get() = Section.Car.id + "/" + COMPARE
    }

    /** The street map, full screen (docs/design/street-map.md). Back: the car. */
    data object CarMap : Dest {
        override val section get() = Section.Car
        override val path get() = Section.Car.id + "/" + MAP
    }

    /** «Гра»: the race (docs/design/game.md). */
    data object Game : Dest {
        override val section get() = Section.Game
        override val path get() = Section.Game.id
    }

    /** Settings; [page] null: the list alone (portrait) or the list with no page open (landscape). */
    data class Settings(val page: SettingsPage? = null) : Dest {
        override val section get() = Section.Settings
        override val path get() = Section.Settings.id + (page?.let { "/" + it.id } ?: "")
    }

    /** Service; [page] null as for [Settings]. */
    data class Service(val page: ServicePage? = null) : Dest {
        override val section get() = Section.Service
        override val path get() = Section.Service.id + (page?.let { "/" + it.id } ?: "")
    }

    companion object {
        /** MainActivity's intent extra (a String address), in release builds too. */
        const val EXTRA = "dest"

        /** Where the app opens when nothing else is asked. */
        val START: Dest = Overview

        /** [CarCompare]'s page under `car`. */
        const val COMPARE = "compare"
        /** [CarMap]'s page under `car`. */
        const val MAP = "map"

        /**
         * An address to a [Dest]: case and surrounding blanks and slashes do not matter.
         * Null: blank or an unknown section. A known section with an unknown page is the
         * section itself (`settings/nope` → `Settings(null)`): the link still lands near; an unknown
         * sub-page is its parent (`settings/graphics/nope` → Graphics).
         */
        fun parse(s: String?): Dest? {
            val parts = s?.trim()?.trim('/')?.lowercase()?.split('/')?.filter { it.isNotBlank() } ?: return null
            if (parts.isEmpty()) return null
            val sub = parts.drop(1).take(2).joinToString("/")
            val page = parts.getOrNull(1)
            return when (parts[0]) {
                Section.Overview.id -> Overview
                Section.Car.id -> if (page == COMPARE) CarCompare else if (page == MAP) CarMap else Car
                Section.Game.id -> Game
                Section.Settings.id -> Settings(SettingsPage.entries.firstOrNull { it.id == sub } ?: SettingsPage.entries.firstOrNull { it.id == page })
                Section.Service.id -> Service(ServicePage.entries.firstOrNull { it.id == page })
                else -> null
            }
        }

        /** The section's own address as a [Dest] (its root). */
        fun of(section: Section): Dest = when (section) {
            Section.Overview -> Overview
            Section.Car -> Car
            Section.Game -> Game
            Section.Settings -> Settings()
            Section.Service -> Service()
        }
    }
}

/** The five sections, in the rail's and the bar's order. */
enum class Section(val id: String) {
    Overview("overview"),
    Car("car"),
    Game("game"),
    Settings("settings"),
    Service("service"),
}

/**
 * Settings' pages, in the list's order (architecture §3.8). The ids are part of the address and
 * never change. A page with a [parent] is a sub-page: not in the list, opened from its parent's
 * page, back leads to the parent; its id is the parent's id, "/" and its own.
 */
enum class SettingsPage(val id: String, val parent: SettingsPage? = null) {
    Connection("connection"),
    /** «Попередження й голос». */
    AlertsVoice("alerts"),
    Tyres("tyres"),
    /** «Машинка: вигляд»: the shell puts the scene beside it ([StageSlot]). */
    CarLook("car-look"),
    /** «Машинка: поведінка»: PiP, the launcher's slot, the door window. */
    CarBehaviour("car-behaviour"),
    /** «Графіка» (docs/design/companion-graphics.md §5): presets, Auto, scene, small windows; the scene beside it ([StageSlot]). */
    Graphics("graphics"),
    /** «Графіка › Ручні параметри»: every GfxParams key, «Скинути до пресета»; the scene beside it too. */
    GraphicsManual("graphics/manual", Graphics),
    /** «Яскравість екрана»: the head unit's screen by the light outside and the dash dimmer. */
    Screen("screen"),
    /** «Карта» (docs/design/street-map.md): the offline file, the round map over the car. */
    Map("map"),
    /** «Огляд»: which block sets and in which order. */
    OverviewSets("overview"),
    Updates("updates"),
    /** «Хмара»: what the app keeps on GitHub (ui/settings/pages/CloudPage). */
    Cloud("cloud"),
    /** «Маршрут з телефону» (docs/design/share-route.md): a route shared on the phone opens in the navigation app. */
    ShareRoute("share-route"),
    Permissions("permissions"),
    /** The board: its status, parts and settings (ui/settings/pages/BoardPage.kt). */
    Board("board"),
}

/** Service's pages, in the list's order (architecture §3.9). */
enum class ServicePage(val id: String) {
    /** «Журнал авто»: refuels, oil top-ups, services; the found ones to confirm (journal/). */
    Journal("journal"),
    Link("link"),
    Media("media"),
    /** «Ритм»: the Visualizer check. */
    Beat("beat"),
    Can("can"),
    /** «Фонове читання» (can-architecture.md §2.5): what the app reads from the car's blocks by itself, each with its switch and pace; the values taken with «Читати постійно». */
    Background("background"),
    /** «Діагностика» (renscan-in-companion.md): RenScan, the car's blocks, their faults and screens by pyren's database; «Читати постійно» on a value. */
    Diagnostics("diagnostics"),
    TestAlerts("test-alerts"),
    /** «Тест протитуманок» (diag/FogTest): the front fogs by the UPC's test command, and by the UCH's own frame. */
    FogTest("fog-test"),
    /**
     * «Машинка вручну»: listed only in developer mode (CarLook.dev; the list hides it, the
     * address still opens it). The shell puts the scene over it ([StageSlot]).
     */
    Manual("manual"),
    Snapshot("snapshot"),
    /** «Мікрофон і голос»: the microphone tests and the voice-assistant snapshot (voice/VoiceDiag). */
    Voice("voice"),
    /** «Тест графіки»: the demo drive through presets × scenes, gfx-report.json and pictures. */
    GfxTest("gfx-test"),
}
