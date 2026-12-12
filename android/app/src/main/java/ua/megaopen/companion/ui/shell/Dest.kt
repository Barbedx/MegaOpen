package ua.megaopen.companion.ui.shell

/**
 * Where the app is: one of the four sections, and inside Settings or Service one page
 * (docs/design/companion-architecture.md §3.10). One address format for everything that
 * leads somewhere: the overview's action line ([ua.megaopen.companion.ui.overview.Attention.dest]),
 * the car's ⚙ (MainActivity with the extra [EXTRA]), the service's notification, adb
 * (`am start … --es dest settings/updates`).
 *
 * Addresses: `overview`, `car`, `settings`, `settings/<page>`, `service`, `service/<page>`;
 * the page ids are [SettingsPage.id] and [ServicePage.id]. [path] writes one, [parse] reads it.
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

        /**
         * An address to a [Dest]: case and surrounding blanks and slashes do not matter.
         * Null: blank or an unknown section. A known section with an unknown page is the
         * section itself (`settings/nope` → `Settings(null)`): the link still lands near.
         */
        fun parse(s: String?): Dest? {
            val parts = s?.trim()?.trim('/')?.lowercase()?.split('/')?.filter { it.isNotBlank() } ?: return null
            if (parts.isEmpty()) return null
            val page = parts.getOrNull(1)
            return when (parts[0]) {
                Section.Overview.id -> Overview
                Section.Car.id -> Car
                Section.Settings.id -> Settings(SettingsPage.entries.firstOrNull { it.id == page })
                Section.Service.id -> Service(ServicePage.entries.firstOrNull { it.id == page })
                else -> null
            }
        }

        /** The section's own address as a [Dest] (its root). */
        fun of(section: Section): Dest = when (section) {
            Section.Overview -> Overview
            Section.Car -> Car
            Section.Settings -> Settings()
            Section.Service -> Service()
        }
    }
}

/** The four sections, in the rail's and the bar's order. */
enum class Section(val id: String) {
    Overview("overview"),
    Car("car"),
    Settings("settings"),
    Service("service"),
}

/** Settings' pages, in the list's order (architecture §3.8). The ids are part of the address and never change. */
enum class SettingsPage(val id: String) {
    Connection("connection"),
    /** «Попередження й голос». */
    AlertsVoice("alerts"),
    Tyres("tyres"),
    /** «Машинка: вигляд»: the shell puts the scene beside it ([StageSlot]). */
    CarLook("car-look"),
    /** «Машинка: поведінка»: PiP, the launcher's slot, the door window. */
    CarBehaviour("car-behaviour"),
    /** «Огляд»: which block sets and in which order. */
    OverviewSets("overview"),
    Updates("updates"),
    Permissions("permissions"),
    /** The board's own web page. */
    Board("board"),
}

/** Service's pages, in the list's order (architecture §3.9). */
enum class ServicePage(val id: String) {
    Link("link"),
    Media("media"),
    /** «Ритм»: the Visualizer check. */
    Beat("beat"),
    Can("can"),
    TestAlerts("test-alerts"),
    /**
     * «Машинка вручну»: listed only in developer mode (CarLook.dev; the list hides it, the
     * address still opens it). The shell puts the scene over it ([StageSlot]).
     */
    Manual("manual"),
    Snapshot("snapshot"),
}
