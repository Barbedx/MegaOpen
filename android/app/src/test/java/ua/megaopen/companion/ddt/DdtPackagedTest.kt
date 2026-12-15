package ua.megaopen.companion.ddt

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The DDT asset as the APK holds it: the build's merged assets (app/build.gradle.kts passes
 * their folder as `mo.packagedAssets`), opened by the name the app opens ([Ddt.ASSET]) through
 * a [DdtStore] as AppGraph builds it. Fails when the build renames or drops the file (a `.gz`
 * asset is unpacked and loses its extension: the app died on its first poll, 2026-12-14).
 */
class DdtPackagedTest {
    private val dir = File(requireNotNull(System.getProperty("mo.packagedAssets")) {
        "mo.packagedAssets not set: run the unit tests through gradle (app/build.gradle.kts)"
    })

    @Test fun theAppsAssetIsPackaged() {
        val f = File(dir, Ddt.ASSET)
        assertTrue("${Ddt.ASSET} is not in the packaged assets ($dir: ${dir.walk().filter { it.isFile }.map { it.relativeTo(dir).path }.toList()})",
            f.isFile)
        val store = DdtStore { f.inputStream() }
        val heads = store.heads()
        assertTrue("no ECU files in the packaged asset", heads.isNotEmpty())
        assertNotNull(store.ecu(heads.first().file))
    }

    @Test fun theSourceAssetIsTheOnePackaged() {
        // the checked-in file (DdtAsset, the other tests) and the packaged one are the same bytes
        val src = DdtAsset.file
        assertTrue("$src missing", src.isFile)
        assertTrue("the packaged ${Ddt.ASSET} differs from $src", src.readBytes().contentEquals(File(dir, Ddt.ASSET).readBytes()))
    }
}
