package app.halostudio.capture.mirror

import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * The QR code a studio shows, so the game phone doesn't have to search for it:
 * sajilolive://send?a=192.168.1.5:47800,192.168.43.1:47800&n=name
 * It holds the studio's addresses on the local network and nothing else.
 */
data class PairCode(val addresses: List<Address>, val name: String) {
    data class Address(val host: String, val port: Int)

    fun text() = PREFIX + "a=" + addresses.joinToString(",") { "${it.host}:${it.port}" } + "&n=" + java.net.URLEncoder.encode(name, "UTF-8")

    /** The address on a network this phone is on too, otherwise the first one. [mine] = own address to prefix length. */
    fun best(mine: List<Pair<String, Int>>): Address? = addresses.firstOrNull { a ->
        val to = number(a.host) ?: return@firstOrNull false
        mine.any { (own, bits) ->
            val from = number(own)
            val mask = if (bits <= 0) 0 else -1 shl (32 - bits.coerceAtMost(32))
            from != null && (from and mask) == (to and mask)
        }
    } ?: addresses.firstOrNull()

    companion object {
        private const val PREFIX = "sajilolive://send?"

        /** null when the text isn't a Sajilo Live code. Only private, local addresses are accepted. */
        fun parse(text: String): PairCode? {
            if (!text.startsWith(PREFIX)) return null
            val parts = text.removePrefix(PREFIX).split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
            val list = parts["a"].orEmpty().split(',').mapNotNull { s ->
                val host = s.substringBefore(':'); val port = s.substringAfter(':', "").toIntOrNull()
                if (port != null && port in 1..65535 && isLocal(host)) Address(host, port) else null
            }
            if (list.isEmpty()) return null
            return PairCode(list, runCatching { java.net.URLDecoder.decode(parts["n"].orEmpty(), "UTF-8") }.getOrDefault("").take(40))
        }

        private fun number(host: String): Int? {
            val p = host.split('.').map { it.toIntOrNull() ?: return null }
            if (p.size != 4 || p.any { it !in 0..255 }) return null
            return (p[0] shl 24) or (p[1] shl 16) or (p[2] shl 8) or p[3]
        }

        private fun isLocal(host: String): Boolean {
            val n = number(host) ?: return false
            val a = n ushr 24; val b = n ushr 16 and 255
            return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
        }

        /** This phone's addresses on local networks, Wi-Fi first, with their prefix lengths. */
        fun mine(): List<Pair<String, Int>> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("ap")) 0 else 1 }
                .flatMap { it.interfaceAddresses }
                .filter { it.address is Inet4Address && it.address.isSiteLocalAddress }
                .map { it.address.hostAddress.orEmpty() to it.networkPrefixLength.toInt() }
        }.getOrDefault(emptyList())
    }
}
