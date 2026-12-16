package ua.megaopen.companion.latest

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The board's USB landing page (owner, 2026-12-16, #449): the car's LATEST.md with a token for
 * a private repository and the logs on, the project's page otherwise; never the token itself.
 */
class UsbPageTest {
    private val repo = "owner/megaopen-logs"

    @Test fun withATokenForAPrivateRepositoryItIsTheCarsPage() {
        assertEquals("https://github.com/owner/megaopen-logs/blob/HEAD/mo-4580/LATEST.md",
            UsbPagePublisher.url(repo, "mo-4580", hasToken = true, logsOn = true, private = true))
    }

    @Test fun otherwiseTheProjectsPage() {
        assertEquals("", UsbPagePublisher.url(repo, "mo-4580", hasToken = false, logsOn = true, private = true))
        assertEquals("", UsbPagePublisher.url(repo, "mo-4580", hasToken = true, logsOn = false, private = true))
        assertEquals("", UsbPagePublisher.url(repo, "mo-4580", hasToken = true, logsOn = true, private = false))
        assertEquals("", UsbPagePublisher.url(repo, "mo-4580", hasToken = true, logsOn = true, private = null))
        assertEquals("", UsbPagePublisher.url(repo, "", hasToken = true, logsOn = true, private = true))
        assertEquals("", UsbPagePublisher.url("not a repo", "mo-4580", hasToken = true, logsOn = true, private = true))
    }

    @Test fun itFitsTheBoardsSetting() {
        // src/link/UsbPage.h: MAX 120, https://github.com/ and printable, no space or quote
        val longest = UsbPagePublisher.url("a".repeat(39) + "/" + "b".repeat(30), "mo-FFFF", true, true, true)
        assertEquals(true, longest.length <= 120)
        assertEquals("", UsbPagePublisher.url("a".repeat(39) + "/" + "b".repeat(90), "mo-FFFF", true, true, true))   // too long: the project's
        assertEquals(true, longest.startsWith("https://github.com/") && longest.none { it == ' ' || it == '"' })
    }
}
