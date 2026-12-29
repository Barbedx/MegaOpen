package ua.megaopen.companion.diag

/**
 * The UCH's (0x745) reads that carry the key's and the immobiliser's secrets (owner, 2026-12-17:
 * never in a log, whatever the switches). By DDT, every UCH_84P2_85 file of the app's X84 subset
 * (assets/ddt) and UCH_84_J84_05_00:
 *  - `2108` «Status général des opérations badges Octets»: «Code APV», «VSC PSWTag» (the
 *    transponder's password), «VSC Code_IDE»;
 *  - `210A` «LECTURE CODE APV»: «Code APV»;
 *  - `210B` the badge's write status, `210C` its memory («Badge Page N Block M»);
 *  - `216F` «SSPP Code apprentissage APV»;
 *  - `21AA` «Trame AA: CAN UCH et Verrou colonne»: «Code verrou _84» (the steering lock's code).
 *
 * The app never asks them: a request's raw reply crosses the car's bus, so it lands in the
 * board's CAN ring, the tablet's copy of it and the cloud, and no filter on the text helps
 * there. [MoDiagPort] refuses them for every caller (the poller, «Діагностика»,
 * RenScan). The same bytes to another ECU are other reads (the engine's `21AA` is its throttle
 * curve, the climate's `210A`-`210C` its configuration) and go. One exception (owner, 2026-12-29):
 * the steering lock's signs of `21AA`, cut out in the port ([LockSigns]). Pure: KeySecretsTest.
 */
object KeySecrets {
    const val UCH_TX = 0x745
    /** The poller's name for the UCH (PollConfig, ReadRotation's ecu). */
    const val UCH = "uch"
    val READS = setOf("2108", "210A", "210B", "210C", "216F", "21AA")
    /** The refusal's name ([DiagReply.Refused]). */
    const val REFUSED = "key_secret"

    /** [bytes] (SID first) to [tx] is one of the [READS]. */
    fun read(tx: Int, bytes: ByteArray): Boolean =
        tx == UCH_TX && bytes.size >= 2 && bytes[0].toInt() and 0xFF == 0x21 &&
            "21%02X".format(bytes[1].toInt() and 0xFF) in READS

    /** Request [req] (hex, any case) of the poller's block [ecu] is one of the [READS]. */
    fun read(ecu: String, req: String): Boolean = ecu == UCH && req.uppercase() in READS
}
