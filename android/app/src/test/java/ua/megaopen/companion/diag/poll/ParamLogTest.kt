package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.Ddt
import ua.megaopen.companion.ddt.DdtAsset
import ua.megaopen.companion.ddt.DdtDecode
import ua.megaopen.companion.diag.DiagReply

/**
 * Every parameter in the rotations to the app's own log (#452): the engine's, the climate's and
 * the UCH's reads, decoded, one line per request (parts of at most 400), escaped, the identities
 * never. On the car's own replies (boot 2155's ring, `ring-2155-replies.txt`).
 */
class ParamLogTest {
    private val files = mapOf(
        "7E0" to DdtAsset.ecu("S3000_A791_Can_1_X84"),
        "744" to DdtAsset.ecu("Climatisation_regulee_Redesign_P0_X84_SERIE"),
        "745" to DdtAsset.ecu("UCH_84_J84_05_00"),
    )
    private val engine = files.getValue("7E0")

    /** (tx, the file's request, the reply) of every 21 xx the ring holds that its file knows. */
    private val ring: List<Triple<String, Ddt.Request, ByteArray>> by lazy {
        requireNotNull(javaClass.classLoader?.getResource("ring-2155-replies.txt")) { "the fixture is not on the test classpath" }.readText().lines().filter { it.isNotBlank() && !it.startsWith("#") }.mapNotNull { l ->
            val (tx, q, hex) = l.split(' ')
            val req = files[tx]?.requests?.firstOrNull { it.bytes == q } ?: return@mapNotNull null
            Triple(tx, req, DdtAsset.bytes(hex))
        }
    }

    @Test fun theCarsRepliesEachMakeLinesWithEveryValueBackAndNoneOver400() {
        assertTrue("${ring.size}", ring.size >= 12)
        for ((tx, q, reply) in ring) {
            val values = DdtDecode.decode(reply, q)
            val shown = values.filter { !it.missing && !ParamLog.isIdentity(it.item.name) }   // the identities off by default
            val lines = ParamLog(tx).lines(q.bytes, values, 0)
            assertTrue("$tx ${q.bytes}", lines.isNotEmpty())
            assertTrue("$tx ${q.bytes}: ${lines.maxOf { it.length }}", lines.all { it.length <= ParamLog.LINE_MAX })
            val back = lines.flatMap { ParamLog.pairs(it) }
            assertEquals("$tx ${q.bytes}", shown.map { it.item.name }, back.map { it.first })
            assertEquals("$tx ${q.bytes}", shown.map { it.text + if (it.unit.isNotEmpty()) " " + it.unit else "" }, back.map { it.second })
        }
    }

    @Test fun separatorsInNamesAndValuesAreEscaped() {
        for (s in listOf("a; b", "x=y", "back\\slash", "a;=;b\\"))
            assertEquals(s, ParamLog.pairs("e 21A0: " + ParamLog.esc(s) + "=" + ParamLog.esc(s)).single().let { (k, v) -> assertEquals(s, k); v })
    }

    @Test fun aFullLineThenOnlyWhatChangedAtMostEvery10s() {
        val (_, q, reply) = ring.first { it.second.bytes == "21A0" }
        val log = ParamLog()
        val first = log.lines("21A0", DdtDecode.decode(reply, q), 0)
        assertTrue("$first", first.all { it.startsWith("engine 21A0 (all) ") } && first.size == 2)   // 14 values: two parts of <= 400
        assertEquals(q.items.count { true }, first.flatMap { ParamLog.pairs(it) }.size + DdtDecode.decode(reply, q).count { it.missing })
        assertTrue(log.lines("21A0", DdtDecode.decode(reply, q), 5_000).isEmpty())       // too soon
        assertTrue(log.lines("21A0", DdtDecode.decode(reply, q), 12_000).isEmpty())      // nothing changed
        val revved = reply.copyOf().also { it[2] = 0xC0.toByte() }
        val next = log.lines("21A0", DdtDecode.decode(revved, q), 24_000).single()
        assertTrue(next, next.startsWith("engine 21A0: ") && ParamLog.pairs(next).size < q.items.size)
        assertTrue(log.lines("21A0", DdtDecode.decode(revved, q), 24_000 + ParamLog.FULL_MS).first().contains("(all)"))
    }

    /**
     * «Опитування блоків» › identities (Settings.ids, owner 2026-12-17): off by default, 2180 /
     * 2181 (VIN) / 2184 are neither read in the rotations nor written; on, both.
     */
    @Test fun theIdentitiesAreOffByDefaultAndFollowTheBlocksSwitch() {
        val vin = engine.requests.first { it.bytes == "2181" }
        val values = DdtDecode.decode(DdtAsset.bytes("6181" + "00".repeat(20)), vin)
        assertTrue(ParamLog("engine").lines("2181", values, 0).isEmpty())                       // off by default
        assertTrue(ParamLog("engine", readIds = { true }).lines("2181", values, 0).isNotEmpty())
        for (f in files.values) {
            val off = ReadRotation({ f.requests }, emptySet(), "x")
            val on = ReadRotation({ f.requests }, emptySet(), "x") { true }
            assertTrue((1..200).mapNotNull { off.next()?.bytes }.none { it in ParamLog.PRIVATE })
            assertTrue((1..200).mapNotNull { on.next()?.bytes }.any { it in ParamLog.PRIVATE })
        }
        val (askedOff, loggedOff) = rotation(120_000)
        assertTrue("$askedOff", askedOff.keys.none { it in ParamLog.PRIVATE } && loggedOff.keys.none { it in ParamLog.PRIVATE })
        val (askedOn, loggedOn) = rotation(120_000, readIds = true)
        assertTrue("$askedOn", askedOn.keys.containsAll(listOf("2180", "2181")) && loggedOn.keys.contains("2181"))
    }

    /**
     * By content, not only by request: the UCH's badge numbers and key ids in reads that are not
     * identity reads (2108, 2117, 2114's SkId) stay out with the identities off; its key badge's
     * memory (210B, 210C) is never asked nor written, even with them on.
     */
    @Test fun keyAndBadgeDataStayOutByContent() {
        val uch = files.getValue("745")
        for ((req, name) in listOf("2108" to "N°DuDernierBadgeAuthentifié", "2117" to "N°badge_UtiliséEnML", "2114" to "PPINJSkId",
                // the key's codes and the ids the UCH file holds outside 2180/2181/2184 (checked 2026-12-17)
                "2108" to "Code APV", "210A" to "Code APV", "2108" to "Code_IDE", "216F" to "Code apprentissage APV",
                "21A9" to "Ident dernier transpondeur", "21AA" to "Code verrou _84", "2161" to "Identity roue1"))
            assertTrue("$req $name", uch.requests.first { it.bytes == req }.items.any { it.name.contains(name) && ParamLog.isIdentity(it.name) })
        assertTrue(!ParamLog.isIdentity("Régime moteur") && !ParamLog.isIdentity("Température eau mesurée"))
        val q = uch.requests.first { it.bytes == "2108" }
        val values = DdtDecode.decode(byteArrayOf(0x61, 0x08) + ByteArray(40) { 7 }, q)
        val off = ParamLog("uch").lines("2108", values, 0).flatMap { ParamLog.pairs(it) }.map { it.first }
        val on = ParamLog("uch", readIds = { true }).lines("2108", values, 0).flatMap { ParamLog.pairs(it) }.map { it.first }
        assertTrue(off.none { ParamLog.isIdentity(it) } && on.any { ParamLog.isIdentity(it) })
        for (ids in listOf(false, true)) {
            val r = ReadRotation({ uch.requests }, emptySet(), "uch") { ids }
            assertTrue((1..300).mapNotNull { r.next()?.bytes }.none { it in ParamLog.SECRET })
            assertTrue(ParamLog("uch", readIds = { ids }).lines("210C", values, 0).isEmpty())
        }
    }

    /**
     * The APV code (owner's call 2026-12-17): `210A` «Code APV» and `216F` «SSPP Code
     * apprentissage APV» are never asked nor written, like the key badge, whatever the switches;
     * the other ids found (21A9, 21AA, 2161) follow the identities' switch.
     */
    @Test fun theApvCodeIsNeverRead() {
        val uch = files.getValue("745")
        assertTrue(uch.requests.map { it.bytes }.containsAll(listOf("210A", "216F", "21A9", "21AA", "2161")))
        assertTrue(ParamLog.isSecretItem("Code APV") && ParamLog.isSecretItem("SSPP Code apprentissage APV"))
        assertFalse(ParamLog.isSecretItem("VSC Code APV_Reconnu") || ParamLog.isSecretItem("VSC CodeAPVDisponible"))   // flags, not the code
        assertTrue(ParamLog.isSecretItem("VSC PSWTag") && ParamLog.isSecretItem("Code verrou _84"))
        assertFalse(ParamLog.isSecretItem("Code verrou mauvais") || ParamLog.isSecretItem("VSC Code_IDE"))
        // every secret named is in the UCH file as it is (a renamed item would slip through)
        val names = uch.requests.flatMap { r -> r.items.map { ParamLog.isSecretItem(it.name) to it.name } }.filter { it.first }.map { EngineWatchClient.fold(it.second) }.toSet()
        assertEquals(ParamLog.SECRET_ITEMS, names)
        for (ids in listOf(false, true)) {
            val r = ReadRotation({ uch.requests }, setOf("2114", "2115"), "uch") { ids }
            val asked = (1..300).mapNotNull { r.next()?.bytes }.toSet()
            assertTrue("$ids $asked", asked.none { it in setOf("210A", "216F", "210B", "210C") })
            assertTrue("$ids $asked", asked.containsAll(listOf("21A9", "21AA", "2161")))
            for (req in listOf("210A", "216f")) {
                val q = uch.requests.first { it.bytes.equals(req, ignoreCase = true) }
                val values = DdtDecode.decode(byteArrayOf(0x61, q.bytes.substring(2).toInt(16).toByte()) + ByteArray(40) { 7 }, q)
                assertTrue("$ids $req", ParamLog("uch", readIds = { ids }).lines(req, values, 0).isEmpty())
            }
        }
        // the switch still matters for the rest: 21A9's transponder id only with the identities on
        val q = uch.requests.first { it.bytes == "21A9" }
        val values = DdtDecode.decode(byteArrayOf(0x61, 0xA9.toByte()) + ByteArray(40) { 7 }, q)
        val off = ParamLog("uch").lines("21A9", values, 0).flatMap { ParamLog.pairs(it) }.map { it.first }
        val on = ParamLog("uch", readIds = { true }).lines("21A9", values, 0).flatMap { ParamLog.pairs(it) }.map { it.first }
        assertTrue("$off", off.none { it.contains("transpondeur") })
        // 21AA is asked; its lock code never written, its flags with the switch off too
        val qa = uch.requests.first { it.bytes == "21AA" }
        val va = DdtDecode.decode(byteArrayOf(0x61, 0xAA.toByte()) + ByteArray(40) { 7 }, qa)
        for (ids in listOf(false, true)) {
            val n = ParamLog("uch", readIds = { ids }).lines("21AA", va, 0).flatMap { ParamLog.pairs(it) }.map { it.first }
            assertTrue("$ids $n", n.isNotEmpty() && "Code verrou _84" !in n && n.any { it.contains("Position verrou") })
        }
        assertTrue("$on", on.any { it.contains("transpondeur") })
        // 2108 is asked, but its «Code APV» value is never written; its badge number follows the switch
        val q8 = uch.requests.first { it.bytes == "2108" }
        val v8 = DdtDecode.decode(byteArrayOf(0x61, 0x08) + ByteArray(40) { 7 }, q8)
        assertTrue(v8.any { !it.missing && it.item.name == "Code APV" })
        for (ids in listOf(false, true)) {
            val names = ParamLog("uch", readIds = { ids }).lines("2108", v8, 0).flatMap { ParamLog.pairs(it) }.map { it.first }
            assertTrue("$ids $names", names.isNotEmpty() && names.none { ParamLog.isSecretItem(it) } && "Code APV" !in names)
            assertEquals("$ids $names", ids, names.any { it.contains("DuDernierBadge") })
            assertTrue("$ids $names", names.none { it.contains("PSWTag") })                   // the transponder's password: never
            assertTrue("$ids $names", names.any { it.contains("NbTotalDeBadgeAppris") })   // counts stay
        }
        // and none of the engine's or the climate's other reads carry such a name
        for (tx in listOf("7E0", "744")) for (r in files.getValue(tx).requests.filter { it.bytes.startsWith("21") && it.bytes !in ParamLog.PRIVATE })
            assertTrue("$tx ${r.bytes}", r.items.none { ParamLog.isIdentity(it.name) })
    }

    /**
     * A refused read stays in the rotation, but its line is written when new, then at most every
     * 5 min (with the count), again at once after an answer or another word (review 2026-12-17:
     * a `refused` line every ~150 ms).
     */
    @Test fun aRefusalIsALineWhenNewThenEvery5Minutes() {
        val w = EngineWatchClient(EngineSession()) { engine.reads }.also { it.configure(true, 150L, 0, SigSink { _, _ -> }) }
        val lines = ArrayList<String>()
        w.onParams = { lines += it }
        val asked = HashMap<String, Int>()
        var t = 0L
        while (t < 11 * 60_000L) {
            val q = w.due(t)
            if (q == null) { t += 5; continue }
            t += 35
            val r = when {
                q === EngineSession.OPEN -> DiagReply.Ok(byteArrayOf(0x50, 0xC0.toByte()), 0x7E8)
                q === EngineSession.TP -> DiagReply.Ok(byteArrayOf(0x7E, 0x01), 0x7E8)
                q.hex == "21A1" -> { asked.merge(q.hex, 1, Int::plus); DiagReply.Negative(0x12) }
                else -> DiagReply.Ok(byteArrayOf(0x61, q.bytes[1]) + ByteArray(70), 0x7E8)
            }
            w.done(q, r, t, SigSink { _, _ -> })
        }
        val refused = lines.filter { it.startsWith("engine 21A1: refused") }
        assertTrue("asked ${asked["21A1"]}", asked.getValue("21A1") > 600)                 // still asked every cycle (~1.2/s)
        assertEquals("$refused", 3, refused.size)                                          // 0, 5, 10 min
        assertTrue(refused[1], refused[1].contains("more since the last line"))
        val log = ParamLog(noteMs = 1000)
        assertEquals(1, log.note("21b0", "x 21B0: refused (7F 12)", 0).size)
        assertTrue(log.note("21B0", "x 21B0: refused (7F 12)", 10).isEmpty())             // any case: the same read
        assertEquals(1, log.note("21B0", "x 21B0: no answer", 20).size)                   // another word: at once
        log.lines("21B0", emptyList(), 30)
        assertEquals(1, log.note("21B0", "x 21B0: no answer", 40).size)                   // answered since: new again
        val rot = ReadRotation({ files.getValue("744").requests }, emptySet(), "climate")
        val q = rot.next()!!
        assertEquals(1, (0 until 100).sumOf { rot.done(q, DiagReply.Timeout, it * 150L).size })
    }

    /** A file's or a caller's request in lower case is the same request: the switches hold (review 2026-12-17). */
    @Test fun lowerCaseRequestsAreMatchedLikeUpperCase() {
        fun lower(rs: List<Ddt.Request>) = rs.map { it.copy(bytes = it.bytes.lowercase()) }
        val uch = lower(files.getValue("745").requests)
        for (ids in listOf(false, true)) {
            val r = ReadRotation({ uch }, setOf("2114", "2115"), "uch") { ids }
            val asked = (1..300).mapNotNull { r.next()?.bytes?.uppercase() }
            assertTrue(asked.none { ParamLog.isSecret(it) || it in setOf("2114", "2115") })
            assertEquals(ids, asked.any { ParamLog.isPrivate(it) })
            assertTrue(ParamLog("uch", readIds = { ids }).lines("210c", emptyList(), 0).isEmpty())
        }
        val vin = engine.requests.first { it.bytes == "2181" }
        assertTrue(ParamLog().lines("2181".lowercase(), DdtDecode.decode(DdtAsset.bytes("6181" + "00".repeat(20)), vin), 0).isEmpty())
        // the engine watch: no 2180/2181 asked, A0/A1/A2 still head the cycle
        val low = lower(engine.reads)
        val w = EngineWatchClient(EngineSession()) { low }.also { it.configure(true, 150L, 0, SigSink { _, _ -> }) }
        val asked = ArrayList<String>()
        var t = 0L
        while (t < 60_000L) {
            val q = w.due(t) ?: run { t += 5; null } ?: continue
            t += 35
            val r = when {
                q === EngineSession.OPEN -> DiagReply.Ok(byteArrayOf(0x50, 0xC0.toByte()), 0x7E8)
                q === EngineSession.TP -> DiagReply.Ok(byteArrayOf(0x7E, 0x01), 0x7E8)
                else -> { asked += q.hex; DiagReply.Ok(byteArrayOf(0x61, q.bytes[1]) + ByteArray(70), 0x7E8) }
            }
            w.done(q, r, t, SigSink { _, _ -> })
        }
        assertTrue(asked.none { ParamLog.isPrivate(it) })
        assertEquals(listOf("21A0", "21A1", "21A2"), asked.take(3))
        assertTrue(asked.contains("21A6"))
    }

    /**
     * The engine watch's rotation on a virtual clock (deterministic): every read of the file but
     * the identities comes round and is logged; run 20 times, the same counts every time.
     */
    @Test fun everyEngineReadComesRoundTheSameEveryRun() {
        val want = engine.reads.filter { it.bytes.length == 4 && it.bytes.startsWith("21") && it.bytes !in ParamLog.PRIVATE }.map { it.bytes }.toSet()
        assertEquals(16, want.size)                                       // 18 less 2180, 2181: the identities are off by default
        val first = rotation(180_000)
        repeat(20) { i -> val again = rotation(180_000); assertEquals("run ${i + 2}: asked ${first.first} vs ${again.first}; logged ${first.second} vs ${again.second}", first, again) }
        val (asked, logged) = first
        assertEquals(want, asked.keys)
        assertEquals(want, logged.keys)
        // invariants: A0 every cycle (0.8-1.4/s at the 150 ms floor), A6 a third of it, the others round robin
        val a0 = asked.getValue("21A0")
        assertTrue("A0 $a0 in 180 s", a0 / 180.0 in 0.8..1.4)
        for (r in listOf("21A1", "21A2")) assertTrue("$r ${asked[r]} vs A0 $a0", kotlin.math.abs(asked.getValue(r) - a0) <= 1)   // a cycle cut at the end
        assertTrue("A6 ${asked["21A6"]}", kotlin.math.abs(asked.getValue("21A6") * 3 - a0) <= 3)
        val rest = asked.filterKeys { it !in setOf("21A0", "21A1", "21A2", "21A6") }
        assertTrue("$rest", rest.values.max() - rest.values.min() <= 1)    // each in turn
        assertTrue("$rest", kotlin.math.abs(rest.values.sum() - a0) <= 1)  // one of them a cycle
    }

    /** The engine watch for [ms] on the virtual clock: requests and logged lines by request. */
    private fun rotation(ms: Long, readIds: Boolean = false): Pair<Map<String, Int>, Map<String, Int>> {
        val w = EngineWatchClient(EngineSession()) { engine.reads }.also { it.readIds = { readIds }; it.configure(true, 150L, 0, SigSink { _, _ -> }) }
        val logged = sortedMapOf<String, Int>()
        w.onParams = { l -> logged.merge(l.substringAfter("engine ").substringBefore(' ').substringBefore(':'), 1, Int::plus) }
        val asked = sortedMapOf<String, Int>()
        var t = 0L
        while (t < ms) {
            val q = w.due(t)
            if (q == null) { t += 5; continue }
            t += 35
            val r = when {
                q === EngineSession.OPEN -> DiagReply.Ok(byteArrayOf(0x50, 0xC0.toByte()), 0x7E8)
                q === EngineSession.TP -> DiagReply.Ok(byteArrayOf(0x7E, 0x01), 0x7E8)
                // values that move (so the log has changes), but no misfire flag in 21 A6 (else it is read every cycle)
                else -> { asked.merge(q.hex, 1, Int::plus); DiagReply.Ok(byteArrayOf(0x61, q.bytes[1]) + ByteArray(70) { if (q.hex == "21A6") 0 else (t / 1000 + it).toByte() }, 0x7E8) }
            }
            w.done(q, r, t, SigSink { _, _ -> })
        }
        return asked to logged
    }

    /**
     * What ParamLog adds to HuLog in an hour of driving, from the car's own replies: idle (nothing
     * changes: a full line of each request every 5 min) and the worst case (every value of every
     * request changes at each read: a line of each every 10 s). HuLog takes 256 kB a piece, the
     * Outbox 256 MB.
     */
    @Test fun anHoursVolumeFitsHuLog() {
        val engineFull = ring.filter { it.first == "7E0" }.sumOf { (_, q, r) -> ParamLog().lines(q.bytes, DdtDecode.decode(r, q), 0).sumOf { it.length + 16 } }
        val idlePerHour = engineFull * (60 / 5)
        val worstPerHour = engineFull * 360                               // every request each 10 s
        assertTrue("idle ${idlePerHour / 1024} kB/h", idlePerHour < 300 * 1024)
        assertTrue("worst ${worstPerHour / 1024} kB/h", worstPerHour < 6 * 1024 * 1024)
        assertFalse(idlePerHour == 0)
        // HuLog hands a piece over every 15 min or at 256 kB: idle, a quarter of an hour is far under a piece
        assertTrue(idlePerHour / 4 < ua.megaopen.companion.cloud.HuLog.PART_MAX)
        println("ParamLog: engine full set $engineFull B; idle ${idlePerHour / 1024} kB/h, worst ${worstPerHour / 1024} kB/h")
    }
}
