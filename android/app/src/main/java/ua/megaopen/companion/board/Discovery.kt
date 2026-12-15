package ua.megaopen.companion.board

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicReference

/**
 * Finding the board on WiFi with no address typed in: every address of this
 * device's own /24s (the home network, a head unit's hotspot), the board's
 * own AP address among them. The board has no mDNS name.
 */
class Discovery {
    suspend fun find(): String? = scan()

    private suspend fun scan(): String? = withContext(Dispatchers.IO) {
        val hosts = LinkedHashSet<String>()
        hosts += AP_ADDRESS
        val ifs = try { NetworkInterface.getNetworkInterfaces()?.toList() } catch (e: Exception) { null }
        for (ni in ifs.orEmpty()) {
            if (!ni.isUp || ni.isLoopback) continue
            if (SKIP.any { (ni.name ?: "").startsWith(it) }) continue    // mobile data, VPN
            for (ia in ni.interfaceAddresses) {
                val a = ia.address as? Inet4Address ?: continue
                if (!a.isSiteLocalAddress) continue
                val b = a.address
                val net = "${b[0].toInt() and 255}.${b[1].toInt() and 255}.${b[2].toInt() and 255}."
                val self = b[3].toInt() and 255
                for (i in 1..254) if (i != self) hosts += net + i
            }
        }
        val gate = Semaphore(48)
        val hit = AtomicReference<String?>(null)
        coroutineScope {
            hosts.map { h ->
                async { gate.withPermit { if (hit.get() == null && WifiBoard(h).probe(700) != null) hit.compareAndSet(null, h) } }
            }.awaitAll()
        }
        hit.get()
    }

    private companion object {
        const val AP_ADDRESS = "192.168.4.1"     // the board's own access point
        val SKIP = listOf("rmnet", "ccmni", "pdp", "v4-", "tun", "ppp", "dummy", "ifb", "clat")
    }
}
