package ua.megaopen.companion.cloud

import org.junit.Assert.assertEquals
import org.junit.Test
import ua.megaopen.companion.cloud.AppSync.Action
import ua.megaopen.companion.cloud.AppSync.Agreed

class AppSyncTest {
    private val a = Agreed(text = "A", sha = "sa")

    @Test fun theBoardWithoutAFileGetsOurs() {
        assertEquals(Action.Send, AppSync.decide("A", a, null))
        assertEquals(Action.Send, AppSync.decide("A", Agreed(), null))
    }

    @Test fun nothingChangedSendsNothing() = assertEquals(Action.Nothing, AppSync.decide("A", a, "sa"))

    @Test fun ourChangeGoesUp() = assertEquals(Action.Send, AppSync.decide("B", a, "sa"))

    @Test fun theBoardsChangeIsTaken() = assertEquals(Action.Take, AppSync.decide("A", a, "sb"))

    @Test fun bothChangedTheAppWins() = assertEquals(Action.Send, AppSync.decide("B", a, "sb"))

    @Test fun aFreshInstallTakesTheBoardsCopy() = assertEquals(Action.Take, AppSync.decide("defaults", Agreed(), "sb"))

    /** After a take the agreed text is the taken values' encoding: the store's change that follows sends nothing. */
    @Test fun aTakenCopyIsNotSentBack() {
        val after = Agreed(text = "taken", sha = "sb")
        assertEquals(Action.Nothing, AppSync.decide("taken", after, "sb"))
    }

    /** After a send the agreed sha is the sent bytes' sha, which the board then reports: no take of our own file. */
    @Test fun aSentCopyIsNotTakenBack() {
        val body = "{\n  \"v\": 1\n}".toByteArray()
        val after = Agreed(text = String(body), sha = AppSync.blobSha(body))
        assertEquals(Action.Nothing, AppSync.decide(String(body), after, AppSync.blobSha(body)))
    }

    @Test fun theShaIsGitsBlobSha() {
        assertEquals("e69de29bb2d1d6434b8b29ae775ad8c2e48c5391", AppSync.blobSha(ByteArray(0)))
        assertEquals("ce013625030ba8dba906f756967f9e9ca394464a", AppSync.blobSha("hello\n".toByteArray()))
    }
}
