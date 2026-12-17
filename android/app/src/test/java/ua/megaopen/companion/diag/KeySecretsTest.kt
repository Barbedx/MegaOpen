package ua.megaopen.companion.diag

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.DdtAsset
import ua.megaopen.companion.diag.poll.EngineWatchClient

class KeySecretsTest {
    /** The secrets by their DDT item names (folded): «Code APV», «VSC PSWTag», «Code verrou _84», «SSPP Code apprentissage APV». */
    private val SECRET_ITEMS = setOf("code apv", "vsc pswtag", "code verrou _84", "sspp code apprentissage apv")

    private fun req(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** Every read of every UCH file that holds a key secret by its DDT name is in [KeySecrets.READS]. */
    @Test fun everyUchReadWithASecretIsListed() {
        val uchs = DdtAsset.store.heads().filter { it.tx.toInt(16) == KeySecrets.UCH_TX }.map { DdtAsset.ecu(it.file) }
        assertTrue(uchs.isNotEmpty())
        val holding = uchs.flatMap { f ->
            f.requests.filter { r -> r.items.any { EngineWatchClient.fold(it.name).let { n -> n in SECRET_ITEMS || n.startsWith("badge page") } } }.map { it.bytes.uppercase() }
        }.toSet()
        assertTrue("$holding", holding.isNotEmpty() && KeySecrets.READS.containsAll(holding))
        assertTrue(holding.containsAll(listOf("2108", "21AA")))
    }

    @Test fun onlyTheUchsReadsAreSecret() {
        assertTrue(KeySecrets.read(0x745, req("2108")) && KeySecrets.read(0x745, req("21AA")) && KeySecrets.read(0x745, req("210a")))
        assertFalse(KeySecrets.read(0x7E0, req("21AA")))   // the engine's throttle curve
        assertFalse(KeySecrets.read(0x744, req("210A")))   // the climate's configuration
        assertFalse(KeySecrets.read(0x745, req("2114")) || KeySecrets.read(0x745, req("21")) || KeySecrets.read(0x745, req("3B08")))
        assertTrue(KeySecrets.read("uch", "21aa") && !KeySecrets.read("engine", "21AA"))
    }

    /** The port refuses them before anything reaches the link: no session is even asked for. */
    @Test fun thePortNeverSendsThem() = runBlocking {
        var asked = 0
        val port = MoDiagPort { asked++; null }
        for (r in KeySecrets.READS) {
            val reply = port.request(DiagReq(0x745, req(r)))
            assertEquals(DiagReply.Refused(0, KeySecrets.REFUSED), reply)
        }
        assertEquals(0, asked)
        assertEquals(DiagReply.Lost("no_link"), port.request(DiagReq(0x745, req("2114"))))
        assertEquals(1, asked)
    }
}
