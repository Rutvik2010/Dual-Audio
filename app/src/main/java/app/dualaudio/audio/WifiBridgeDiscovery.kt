package app.dualaudio.audio

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Lightweight UDP probe discovery for Dual Audio Wi-Fi Bridge.
 *
 * Uses an ephemeral client port to send broadcast probes to [WifiAudioBridgeServer] on
 * [DISCOVERY_PORT], avoiding port collisions with the host responder and working over both
 * Wi-Fi routers and Android mobile hotspots using only the INTERNET permission.
 */
class WifiBridgeDiscovery(
    private val onHostChanged: (String?) -> Unit
) {
    @Volatile
    private var isRunning = false
    private var workerThread: Thread? = null
    private var socket: DatagramSocket? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    fun start() {
        if (isRunning) return
        isRunning = true
        workerThread = Thread({ discoveryLoop() }, "WifiBridgeDiscovery").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        isRunning = false
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        workerThread?.interrupt()
        try {
            workerThread?.join(300)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        workerThread = null
        postHost(null)
    }

    private fun postHost(url: String?) {
        mainHandler.post { onHostChanged(url) }
    }

    private fun discoveryLoop() {
        var currentHost: String? = null
        var lastSeenMs = 0L
        var lastProbeMs = 0L

        val sock = try {
            DatagramSocket().apply {
                broadcast = true
                soTimeout = 700
            }
        } catch (_: Exception) {
            isRunning = false
            return
        }
        socket = sock

        val recvBuf = ByteArray(512)
        val probeBytes = PROBE_MSG.toByteArray(Charsets.UTF_8)

        try {
            while (isRunning) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastProbeMs >= PROBE_INTERVAL_MS) {
                    lastProbeMs = now
                    sendProbes(sock, probeBytes)
                }

                try {
                    val packet = DatagramPacket(recvBuf, recvBuf.size)
                    sock.receive(packet)
                    val senderIp = packet.address?.hostAddress
                    if (senderIp != null && senderIp !in localIpv4Set()) {
                        val msg = String(packet.data, packet.offset, packet.length, Charsets.UTF_8).trim()
                        if (msg.startsWith(BEACON_PREFIX)) {
                            val url = msg.removePrefix(BEACON_PREFIX).trim()
                            if (url.startsWith("http://")) {
                                lastSeenMs = SystemClock.elapsedRealtime()
                                if (url != currentHost) {
                                    currentHost = url
                                    postHost(url)
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                    // SocketTimeoutException is expected while polling for replies.
                }

                if (currentHost != null && SystemClock.elapsedRealtime() - lastSeenMs > HOST_EXPIRY_MS) {
                    currentHost = null
                    postHost(null)
                }
            }
        } finally {
            try {
                sock.close()
            } catch (_: Exception) {
            }
            if (socket === sock) socket = null
        }
    }

    private fun sendProbes(sock: DatagramSocket, probeBytes: ByteArray) {
        for (addr in broadcastAddresses()) {
            try {
                sock.send(DatagramPacket(probeBytes, probeBytes.size, addr, DISCOVERY_PORT))
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        const val DISCOVERY_PORT = 8766
        const val PROBE_MSG = "DUALAUDIO_DISCOVER_V1"
        const val BEACON_PREFIX = "DUALAUDIO_HOST_V1|"

        private const val PROBE_INTERVAL_MS = 2_000L
        private const val HOST_EXPIRY_MS = 5_500L

        fun localIpv4Set(): Set<String> {
            val result = HashSet<String>()
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return result
                for (iface in interfaces) {
                    if (!iface.isUp || iface.isLoopback) continue
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            addr.hostAddress?.let { result.add(it) }
                        }
                    }
                }
            } catch (_: Exception) {
            }
            return result
        }

        fun broadcastAddresses(): List<InetAddress> {
            val result = LinkedHashSet<InetAddress>()
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces()
                if (interfaces != null) {
                    for (iface in interfaces) {
                        if (!iface.isUp || iface.isLoopback) continue
                        for (ifAddr in iface.interfaceAddresses) {
                            ifAddr.broadcast?.let { result.add(it) }
                        }
                    }
                }
            } catch (_: Exception) {
            }
            try {
                result.add(InetAddress.getByName("255.255.255.255"))
            } catch (_: Exception) {
            }
            return result.toList()
        }
    }
}
