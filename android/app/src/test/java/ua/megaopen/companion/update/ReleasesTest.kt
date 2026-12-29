package ua.megaopen.companion.update

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleasesTest {
    private fun rel(tag: String, pre: Boolean = false, apk: Boolean = true, draft: Boolean = false): JSONObject {
        val assets = JSONArray()
        if (apk) assets.put(JSONObject().put("name", "megaopen-companion-${tag.removePrefix("v").substringBefore("-rc")}.apk")
            .put("browser_download_url", "https://github.com/x/$tag.apk"))
        assets.put(JSONObject().put("name", "SHA256SUMS").put("browser_download_url", "https://github.com/x/$tag/SHA256SUMS"))
        return JSONObject().put("tag_name", tag).put("prerelease", pre).put("draft", draft).put("assets", assets)
    }

    @Test fun orderPutsAFinalAfterItsRcs() {
        val rc2 = Releases.order("v1.6.0-rc2")!!
        val fin = Releases.order("v1.6.0")!!
        assertTrue(Releases.compare(fin, rc2) > 0)
        assertTrue(Releases.compare(Releases.order("v1.6.0-rc10")!!, rc2) > 0)
        assertTrue(Releases.compare(Releases.order("1.10.0")!!, Releases.order("v1.9.9")!!) > 0)
        assertNull(Releases.order("latest"))
        assertNull(Releases.order("v1.6"))
    }

    @Test fun newestSkipsRcsDraftsAndReleasesWithoutTheApp() {
        val list = JSONArray().put(rel("v1.6.0-rc1", pre = true)).put(rel("v1.5.4", apk = false))
            .put(rel("v1.5.9", draft = true)).put(rel("v1.5.3"))
        assertEquals("v1.5.3", Releases.newest(list, pre = false)!!.tag)
        assertEquals("v1.6.0-rc1", Releases.newest(list, pre = true)!!.tag)
        assertNull(Releases.newest(JSONArray().put(rel("v1.5.4", apk = false)), pre = true))
    }

    @Test fun anRcInstallSeesItsFinalAndTheNextRcAsNewer() {
        val mine = Releases.mine("1.6.0", "v1.6.0-rc1")
        assertTrue(Releases.isNewer(Releases.parse(rel("v1.6.0-rc2", pre = true))!!, mine))
        assertTrue(Releases.isNewer(Releases.parse(rel("v1.6.0"))!!, mine))
        assertFalse(Releases.isNewer(Releases.parse(rel("v1.6.0-rc1", pre = true))!!, mine))
    }

    @Test fun anApkPutOnByHandKnowsItsRcFromTheBuild() {
        // No tag remembered (installed outside the app): the built-in one counts.
        val mine = Releases.mine("1.6.0", "", "v1.6.0-rc5")
        assertTrue(Releases.isNewer(Releases.parse(rel("v1.6.0-rc6", pre = true))!!, mine))
        assertTrue(Releases.isNewer(Releases.parse(rel("v1.6.0"))!!, mine))
        assertFalse(Releases.isNewer(Releases.parse(rel("v1.6.0-rc5", pre = true))!!, mine))
        // A remembered tag wins over the built-in one.
        val upd = Releases.mine("1.6.0", "v1.6.0", "v1.6.0-rc6")
        assertFalse(Releases.isNewer(Releases.parse(rel("v1.6.0"))!!, upd))
    }

    /** 2.0.19 updated itself (its tag is remembered), then 2.1.0-rc1 was put on from a file. */
    @Test fun anRcPutOnByHandOverAReleaseIsStillAnRc() {
        val stable = fwRel("v2.0.19", false, "megaopen-companion-2.0.19.apk", "SHA256SUMS")
        val rc1 = fwRel("v2.1.0-rc1", true, "megaopen-companion-2.1.0.apk", "SHA256SUMS")
        val mine = Releases.mine("2.1.0", "v2.0.19", "v2.1.0-rc1")
        assertEquals(Releases.order("v2.1.0-rc1"), mine)
        assertEquals("v2.1.0-rc1", Releases.tagOf("2.1.0", "v2.0.19", "v2.1.0-rc1"))
        for (pre in listOf(false, true)) {
            // never back to 2.0.19, nothing for the board
            assertTrue(Releases.plan(JSONArray().put(rc1).put(stable), pre, mine, "t2can", "v2.0.15")!!.nothing)
            // the final is offered, and once it is on, nothing more: its own build or the rc's file published again
            val out = JSONArray().put(fwRel("v2.1.0", false, "megaopen-companion-2.1.0.apk", "SHA256SUMS")).put(rc1).put(stable)
            assertEquals("v2.1.0", Releases.plan(out, pre, mine, "t2can", "v2.0.15")!!.app!!.tag)
            assertTrue(Releases.plan(out, pre, Releases.mine("2.1.0", "v2.1.0", "v2.1.0-rc1"), "t2can", "v2.0.15")!!.nothing)
            assertTrue(Releases.plan(out, pre, Releases.mine("2.1.0", "v2.1.0-rc1", "v2.1.0"), "t2can", "v2.0.15")!!.nothing)
        }
        // 2.0.19 does not take the rc unless asked for test versions
        assertTrue(Releases.plan(JSONArray().put(rc1).put(stable), false, Releases.mine("2.0.19", "v2.0.19"), "t2can", "v2.0.15")!!.nothing)
    }

    /** The street map's file has a release of its own in the same list: never an update. */
    @Test fun theMapsReleaseIsNoUpdate() {
        val map = fwRel("map-20261214", false, "megaopen-map-mazowieckie-20261214.pmtiles")
        val list = JSONArray().put(map).put(fwRel("v2.0.19", false, "megaopen-companion-2.0.19.apk", "SHA256SUMS"))
        for (pre in listOf(false, true)) {
            assertEquals("v2.0.19", Releases.newest(list, pre)!!.tag)
            assertTrue(Releases.plan(list, pre, Releases.mine("2.0.19", "v2.0.19"), "t2can", "v2.0.15")!!.nothing)
        }
        assertNull(Releases.plan(JSONArray().put(map), false, Releases.mine("2.0.19", "v2.0.19"), "t2can", "v2.0.15"))
    }

    @Test fun aDevBuildIsItsVersionsFinalAndNotOfferedTheSameRelease() {
        // 2026-12-15: the emulator's 2.0.1-dev was offered v2.0.1
        val mine = Releases.mine("2.0.1-dev", "")
        assertEquals(listOf(2, 0, 1, Int.MAX_VALUE), mine)
        assertFalse(Releases.isNewer(Releases.parse(rel("v2.0.1"))!!, mine))
        assertFalse(Releases.isNewer(Releases.parse(rel("v2.0.1-rc2", pre = true))!!, mine))
        assertTrue(Releases.isNewer(Releases.parse(rel("v2.0.2"))!!, mine))
        assertNull(Releases.plan(JSONArray().put(rel("v2.0.1")), false, mine, "", null)!!.app)   // no offer
        // a dev build of an rc's version knows its rc from the build's tag
        assertTrue(Releases.isNewer(Releases.parse(rel("v2.0.2"))!!, Releases.mine("2.0.2-dev", "", "v2.0.2-rc1")))
    }

    @Test fun aStaleTagIsIgnored() {
        // Put on by hand since: the tag is of another version, the version wins.
        val mine = Releases.mine("1.6.1", "v1.6.0-rc1")
        assertFalse(Releases.isNewer(Releases.parse(rel("v1.6.0"))!!, mine))
        assertTrue(Releases.isNewer(Releases.parse(rel("v1.6.2"))!!, mine))
    }

    private fun fwRel(tag: String, pre: Boolean, vararg names: String): JSONObject {
        val assets = JSONArray()
        for (n in names) assets.put(JSONObject().put("name", n).put("browser_download_url", "https://github.com/x/$tag/$n"))
        return JSONObject().put("tag_name", tag).put("prerelease", pre).put("assets", assets)
    }

    @Test fun theBoardsFirmwareComparesByItsFullTag() {
        fun fw(tag: String) = Releases.Firmware(tag, tag.removePrefix("v").substringBefore("-rc"), "u", "n", "s")
        assertTrue(Releases.isNewerFirmware(fw("v1.12.16-rc3"), "v1.12.16-rc2"))
        assertTrue(Releases.isNewerFirmware(fw("v1.12.16"), "v1.12.16-rc2"))
        assertFalse(Releases.isNewerFirmware(fw("v1.12.16-rc2"), "v1.12.16-rc2"))
        assertFalse(Releases.isNewerFirmware(fw("v1.12.16-rc3"), "v1.12.16"))
        assertTrue(Releases.isNewerFirmware(fw("v1.12.16-rc3"), ""))          // a build with no tag: offered
    }

    @Test fun onePressTakesAppAndBoardFromOneRelease() {
        val list = JSONArray()
            .put(fwRel("v1.12.6-rc1", true, "megaopen-companion-1.12.6.apk", "megaopen-t2can-1.12.6.bin",
                "megaopen-t2can-1.12.6-factory.bin", "megaopen-t2can_usbhid-1.12.6.bin", "SHA256SUMS"))
            .put(fwRel("v1.11.0", false, "megaopen-companion-1.11.0.apk", "megaopen-t2can-1.11.0.bin", "SHA256SUMS"))
            .put(fwRel("v1.12.9", true, "megaopen-t2can-1.12.9.bin"))               // no APK: not a release for us
        val old = Releases.mine("1.10.0", "")
        val rc = Releases.plan(list, pre = true, appMine = old, env = "t2can", boardTag = "v1.11.0")!!
        assertEquals("v1.12.6-rc1", rc.tag)
        assertEquals("v1.12.6-rc1", rc.app!!.tag)
        assertEquals("megaopen-t2can-1.12.6.bin", rc.board!!.name)
        assertEquals("1.12.6", rc.board!!.version)
        assertEquals("https://github.com/x/v1.12.6-rc1/SHA256SUMS", rc.board!!.sumsUrl)
        val fin = Releases.plan(list, pre = false, appMine = old, env = "t2can", boardTag = "v1.11.0")!!
        assertEquals("v1.11.0", fin.tag)
        assertNull(fin.board)                                                    // the board is on it already
        assertEquals("megaopen-t2can_usbhid-1.12.6.bin",
            Releases.plan(list, true, old, "t2can_usbhid", "v1.11.0")!!.board!!.name)
        assertNull(Releases.plan(list, true, old, "direct", "v1.11.0")!!.board)   // no image for that build
        val noBoard = Releases.plan(list, true, Releases.mine("1.12.6", "v1.12.6-rc1"), "", null)!!
        assertTrue(noBoard.nothing)
    }

    /** 2.1.2 is Companion only: the board on 2.1.1, which had an image of its own, is up to date. */
    @Test fun theBoardOf211StaysWith212() {
        val list = JSONArray()
            .put(fwRel("v2.1.2", false, "megaopen-companion-2.1.2.apk", "SHA256SUMS"))
            .put(fwRel("v2.1.1", false, "megaopen-companion-2.1.1.apk", "megaopen-t2can-2.1.1.bin", "SHA256SUMS"))
        val before = Releases.plan(list, false, Releases.mine("2.1.1", "v2.1.1"), "t2can", "v2.1.1")!!
        assertEquals("v2.1.2", before.app!!.tag); assertNull(before.board)
        assertTrue(Releases.plan(list, false, Releases.mine("2.1.2", "v2.1.2"), "t2can", "v2.1.1")!!.nothing)
    }

    /** 2.0.19 is Companion only, as 2.0.16 to 2.0.18 were: a board on 2.0.15 is up to date, before the app's update and after it. */
    @Test fun aCompanionOnlyReleaseLeavesTheBoardAlone() {
        val list = JSONArray()
            .put(fwRel("v2.0.19", false, "megaopen-companion-2.0.19.apk", "SHA256SUMS"))
            .put(fwRel("v2.0.18", false, "megaopen-companion-2.0.18.apk", "SHA256SUMS"))
            .put(fwRel("v2.0.17", false, "megaopen-companion-2.0.17.apk", "SHA256SUMS"))
            .put(fwRel("v2.0.16", false, "megaopen-companion-2.0.16.apk", "SHA256SUMS"))
            .put(fwRel("v2.0.15", false, "megaopen-companion-2.0.15.apk", "megaopen-t2can-2.0.15.bin", "SHA256SUMS"))
        val before = Releases.plan(list, false, Releases.mine("2.0.15", "v2.0.15"), "t2can", "v2.0.15")!!
        assertEquals("v2.0.19", before.app!!.tag); assertNull(before.board)
        val after = Releases.plan(list, false, Releases.mine("2.0.19", "v2.0.19"), "t2can", "v2.0.15")!!
        assertTrue(after.nothing)
    }

    @Test fun theAppsLineNamesAMissingOne() {
        assertEquals("tablet apps: com.syu.ms 1.0 (190000000), com.syu.canbus absent",
            ua.megaopen.companion.board.DeviceInfo.apps(listOf("com.syu.ms" to "1.0 (190000000)", "com.syu.canbus" to null)))
    }

    @Test fun theInfoLineGoesAsAForm() {
        assertEquals("msg=tablet%3A+a+%26+b", String(ua.megaopen.companion.board.BoardLog.form("tablet: a & b")))
    }

    @Test fun sumLine() {
        val sums = "aa11  megaopen-t2can-1.6.0.bin\nBB22  megaopen-companion-1.6.0.apk\n"
        assertEquals("bb22", Releases.sumFor(sums, "megaopen-companion-1.6.0.apk"))
        assertNull(Releases.sumFor(sums, "megaopen-companion-1.6.1.apk"))
    }
}
