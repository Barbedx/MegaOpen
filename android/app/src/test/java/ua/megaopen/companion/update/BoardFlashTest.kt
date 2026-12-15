package ua.megaopen.companion.update

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.Mo
import java.io.IOException

/** The update through recovery (mo-protocol-2.0.md §4-6) on a made-up board, in virtual time. */
class BoardFlashTest {
    private val image = ByteArray(50_000) { (it * 31 + 7).toByte() }

    private fun kotlinx.coroutines.test.TestScope.board(image: String = Mo.IMAGE_MAIN) =
        FakeMoBoard(backgroundScope, "1.99.0", image).apply { newFw = "2.0.0" }

    @Test fun mainToRecoveryChunksAndBackToTheNewMain() = runTest {
        val b = board()
        val phases = ArrayList<BoardFlash.Phase>()
        val pcts = ArrayList<Int>()
        val r = BoardFlash.flash(b, image, "2.0.0", phase = { phases += it }, pct = { pcts += it })
        assertEquals(BoardFlash.Result.Ok, r)
        assertEquals(BoardFlash.Phase.entries.toList(), phases)
        assertArrayEquals(image, b.written)
        assertEquals(Frames.REBOOT, b.asked.first())
        assertEquals(Frames.OTA_END, b.asked.last())
        assertEquals(Mo.IMAGE_MAIN, b.image)
        assertEquals("2.0.0", b.fw)
        // the window: 8 chunks out, never more
        assertEquals(Mo.OTA_WINDOW, b.maxInFlight)
        assertEquals((image.size + Mo.OTA_CHUNK_MAX - 1) / Mo.OTA_CHUNK_MAX, b.chunks)
        assertEquals(100, pcts.last())
        assertEquals(pcts.sorted(), pcts)
    }

    @Test fun aBoardInRecoveryIsNotRebooted() = runTest {
        val b = board(Mo.IMAGE_RECOVERY).apply { why = "crashes"; mainValid = false }
        assertEquals(BoardFlash.Result.Ok, BoardFlash.flash(b, image, "2.0.0"))
        assertFalse(Frames.REBOOT in b.asked)
        assertArrayEquals(image, b.written)
    }

    @Test fun aLostChunkAndAMissedOneAreSentAgain() = runTest {
        val b = board()
        b.lose += 5 * Mo.OTA_CHUNK_MAX
        b.refuse[20 * Mo.OTA_CHUNK_MAX] = Mo.OTA_OFFSET     // garbled: its RESULT says "not this offset"
        assertEquals(BoardFlash.Result.Ok, BoardFlash.flash(b, image, "2.0.0"))
        assertArrayEquals(image, b.written)
        assertTrue(b.chunks > (image.size + Mo.OTA_CHUNK_MAX - 1) / Mo.OTA_CHUNK_MAX)
    }

    @Test fun chunksReachTheBoardInOrderWhateverEachWriteTakes() = runTest {
        // 2026-12-15, AVD + bridge: the chunks, each sent from its own coroutine, reached the
        // recovery out of order (3060 before 2040); every restart reordered again and the
        // window gave up at "chunk: 33 resends". Writes that take varying times must not matter.
        val b = board(Mo.IMAGE_RECOVERY).apply { writeJitter = true }
        assertEquals(BoardFlash.Result.Ok, BoardFlash.flash(b, image, "2.0.0"))
        assertArrayEquals(image, b.written)
        val pieces = (image.size + Mo.OTA_CHUNK_MAX - 1) / Mo.OTA_CHUNK_MAX
        assertEquals((0 until pieces).map { it * Mo.OTA_CHUNK_MAX }, b.arrivals)
        assertEquals(0, b.outOfOrder)
        assertEquals(Mo.OTA_WINDOW, b.maxInFlight)          // the window is still used
    }

    @Test fun aLostChunkRestartsInOrderFromWhatTheBoardHas() = runTest {
        val b = board(Mo.IMAGE_RECOVERY).apply { writeJitter = true; lose += 7 * Mo.OTA_CHUNK_MAX }
        assertEquals(BoardFlash.Result.Ok, BoardFlash.flash(b, image, "2.0.0"))
        assertArrayEquals(image, b.written)
        // after the lost piece: the rest of that window (refused, stale), then 7 again and on, in order
        val again = b.arrivals.lastIndexOf(7 * Mo.OTA_CHUNK_MAX)
        assertTrue(again > 7)
        val tail = b.arrivals.drop(again)
        assertEquals(tail.indices.map { (7 + it) * Mo.OTA_CHUNK_MAX }, tail)
    }

    @Test fun anOpenTransferIsAbortedAndBegunAgain() = runTest {
        val b = board(Mo.IMAGE_RECOVERY)
        b.result(Frames.OTA_BEGIN, Mo.otaBegin(10, ByteArray(32)), 1000)      // an earlier try left it open
        b.beginBusyOnce = true
        b.asked.clear()
        assertEquals(BoardFlash.Result.Ok, BoardFlash.flash(b, image, "2.0.0"))
        assertEquals(listOf(Frames.OTA_BEGIN, Frames.OTA_ABORT, Frames.OTA_BEGIN), b.asked.take(3))
    }

    @Test fun aRestartWhoseAnswerWasLostIsJudgedByWhatComesBack() = runTest {
        // A busy host missed main's RESULT; the board went all the same (bench 2026-12-16).
        val b = board().apply { loseRebootAnswer = true }
        val log = ArrayList<String>()
        assertEquals(BoardFlash.Result.Ok, BoardFlash.flash(b, image, "2.0.0", log = { log += it }))
        assertArrayEquals(image, b.written)
        assertTrue(log.single().startsWith("flash: no answer to the restart into recovery"))
    }

    @Test fun aTransferTheLinkBrokeStartsAgainAndSaysSo() = runTest {
        // `Pipe error` on a chunk (bench 2026-12-15/16): the recovery restarts itself, the app
        // waits for it and begins again from OTA_BEGIN.
        val b = board().apply { breakAt += 12 * Mo.OTA_CHUNK_MAX }
        val log = ArrayList<String>()
        val pcts = ArrayList<Int>()
        assertEquals(BoardFlash.Result.Ok, BoardFlash.flash(b, image, "2.0.0", pct = { pcts += it }, log = { log += it }))
        assertArrayEquals(image, b.written)
        assertEquals(1, b.breaks)
        assertEquals(1, log.size)
        assertTrue(log[0], log[0].startsWith("flash: RETRY 1: the transfer broke (link gone)"))
        assertEquals(2, b.asked.count { it == Frames.OTA_BEGIN })
        assertEquals(100, pcts.last())
    }

    @Test fun aLinkThatBreaksEveryTryEndsTheFlash() = runTest {
        val b = board(Mo.IMAGE_RECOVERY).apply { breakAt += listOf(3, 5, 7).map { it * Mo.OTA_CHUNK_MAX } }
        val log = ArrayList<String>()
        try {
            BoardFlash.flash(b, image, "2.0.0", log = { log += it })
            fail("flashed over a link that always breaks")
        } catch (e: IOException) {
            assertEquals("the transfer broke ${BoardFlash.TRIES} times; last: link gone", e.message)
        }
        assertEquals(BoardFlash.TRIES - 1, log.size)
        assertEquals(BoardFlash.TRIES, b.breaks)
    }

    @Test fun theNewMainThatDoesNotStartLeavesTheBoardInRecovery() = runTest {
        val b = board().apply { after = FakeMoBoard.After.DoesNotStart }
        assertEquals(BoardFlash.Result.StayedInRecovery("crashes", true), BoardFlash.flash(b, image, "2.0.0"))
    }

    @Test fun anotherVersionAndNoBoardAtAllAreSaid() = runTest {
        val b = board().apply { after = FakeMoBoard.After.OtherVersion }
        assertEquals(BoardFlash.Result.OtherVersion("1.99.0"), BoardFlash.flash(b, image, "2.0.0"))
        val c = board().apply { after = FakeMoBoard.After.NeverBack }
        assertEquals(BoardFlash.Result.Late, BoardFlash.flash(c, image, "2.0.0"))
    }

    @Test fun anRcIsToldFromItsFinalAndFromTheOtherRcByItsTag() = runTest {
        // rc1 and rc2 both say fw 2.0.0: the tag tells whether the new image runs.
        val stays = board().apply { fw = "2.0.0"; tag = "v2.0.0-rc1"; after = FakeMoBoard.After.OtherVersion }
        assertEquals(BoardFlash.Result.OtherVersion("v2.0.0-rc1"), BoardFlash.flash(stays, image, "2.0.0", "v2.0.0-rc2"))
        val takes = board().apply { fw = "2.0.0"; tag = "v2.0.0-rc1"; newTag = "v2.0.0-rc2" }
        assertEquals(BoardFlash.Result.Ok, BoardFlash.flash(takes, image, "2.0.0", "v2.0.0-rc2"))
        // the board on rc1 reads as rc1, not as the final: rc2 is newer
        assertEquals("v2.0.0-rc1", Updater.boardIs(stays.hello()).tag)
        assertEquals("v1.99.0", Updater.boardIs(board().hello()).tag)            // a local build: no tag, its fw
        assertEquals("", Updater.boardIs(board(Mo.IMAGE_RECOVERY).hello()).tag)
    }

    @Test fun aNewMainOnANewerProtocolIsTheReleaseTaken() = runTest {
        // The release bumped the link protocol: this app closes the new main's session, but its
        // HELLO said the release's version, so the flash took and the app is updated next.
        val b = board().apply { after = FakeMoBoard.After.NewProto }
        assertEquals(BoardFlash.Result.Ok, BoardFlash.flash(b, image, "2.0.0"))
    }

    @Test fun theBoardsRefusalsAreCodeWords() = runTest {
        suspend fun refused(b: FakeMoBoard, data: ByteArray = image): BoardFlash.Refused {
            try {
                BoardFlash.flash(b, data, "2.0.0")
            } catch (e: BoardFlash.Refused) {
                return e
            }
            fail("not refused")
            throw IllegalStateException()
        }
        assertEquals("reboot: state", refused(board().apply { rebootCode = Mo.STATE }).message)
        assertEquals("begin: ota_size (slot 1000 B)", refused(FakeMoBoard(backgroundScope, "1.99.0", slot = 1000)).message)
        assertEquals("end: ota_sha", refused(board().apply { badShaAtEnd = true }).message)
        val e = refused(board().apply { refuse[3 * Mo.OTA_CHUNK_MAX] = Mo.FLASH })
        assertEquals(Frames.OTA_CHUNK, e.type)
        assertEquals("chunk: flash", e.message)
    }

    @Test fun noLinkIsAnIoError() = runTest {
        val gone = object : BoardFlash.Port {
            override fun current(): Pair<Any, Mo.Hello>? = null
            override suspend fun result(type: Int, payload: ByteArray, timeoutMs: Long): Mo.Result = throw IOException("no link")
            override suspend fun post(type: Int, payload: ByteArray, timeoutMs: Long): BoardFlash.Sent = throw IOException("no link")
        }
        try {
            BoardFlash.flash(gone, image, "2.0.0")
            fail("flashed without a board")
        } catch (e: IOException) {
            assertEquals("no link", e.message)
        }
    }
}
