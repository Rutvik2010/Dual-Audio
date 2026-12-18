package app.dualaudio.audio

import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lightweight local HTTP + RFC 6455 WebSocket server that streams 48 kHz 16-bit stereo PCM audio
 * to any browser on the same Wi-Fi network or mobile hotspot.
 *
 * This lets a second phone play the stream to a second Bluetooth headset simultaneously, working
 * around Android's single-A2DP hardware limit without requiring root or extra dongles.
 *
 * Listeners must present the session [pin].
 * shortcut: audio and PIN travel unencrypted, add TLS if the bridge must be safe on untrusted Wi-Fi.
 */
class WifiAudioBridgeServer(
    private val preferredPort: Int = DEFAULT_PORT,
    private val onClientCountChanged: (Int) -> Unit = {}
) {
    @Volatile
    private var isRunning = false

    /** New random 6-digit PIN for every bridge session. */
    internal val pin: String = "%06d".format(java.util.Locale.ROOT, SecureRandom().nextInt(1_000_000))
    private val wrongPins = AtomicInteger()

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var discoverySocket: DatagramSocket? = null
    private var discoveryThread: Thread? = null
    private val clients = CopyOnWriteArrayList<BridgeClient>()

    @Volatile
    var boundPort: Int = 0
        private set

    fun start(): String? {
        if (isRunning) return linkWithPin()

        val socket = try {
            ServerSocket(preferredPort)
        } catch (_: IOException) {
            try {
                ServerSocket(0)
            } catch (e: IOException) {
                Log.e("DualAudio", "Could not start Wi-Fi audio bridge server", e)
                return null
            }
        }

        serverSocket = socket
        boundPort = socket.localPort
        isRunning = true

        acceptThread = Thread({ acceptLoop(socket) }, "WifiBridgeAccept").apply {
            isDaemon = true
            start()
        }
        startDiscoveryResponder()
        Log.i("DualAudio", "WifiAudioBridgeServer listening at ${currentUrl()} (port=$boundPort)")
        return linkWithPin()
    }

    fun stop() {
        isRunning = false
        try {
            discoverySocket?.close()
        } catch (_: Exception) {
        }
        discoverySocket = null
        discoveryThread?.interrupt()
        try {
            discoveryThread?.join(300)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        discoveryThread = null

        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        boundPort = 0

        try {
            acceptThread?.join(400)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        acceptThread = null

        for (client in clients) {
            client.close()
        }
        clients.clear()
        onClientCountChanged(0)
    }

    fun clientCount(): Int = clients.size

    private fun linkWithPin(): String? = currentUrl()?.let { "$it/?pin=$pin" }

    /**
     * HTTP status for a listener asking for [path]: 101 accepted, 403 wrong PIN, 429 locked. The lock
     * lasts until the bridge restarts, so the PIN cannot be guessed by trying them all.
     */
    internal fun authorize(path: String): Int {
        if (wrongPins.get() >= MAX_WRONG_PINS) return 429
        if (WifiAudioBridgeClient.parsePin(path) == pin) return 101
        wrongPins.incrementAndGet()
        return 403
    }

    /** Address without the PIN: this is what discovery announces to the whole network. */
    fun currentUrl(): String? {
        if (!isRunning || boundPort <= 0) return null
        val ip = findLocalIpv4Address() ?: return null
        return "http://$ip:$boundPort"
    }

    /**
     * Queues a 48 kHz 16-bit stereo PCM chunk to all connected browser listeners.
     * Never blocks the real-time audio thread.
     */
    fun broadcastPcm(chunk: ByteArray) {
        if (!isRunning || clients.isEmpty() || chunk.isEmpty()) return
        for (client in clients) {
            client.enqueue(chunk)
        }
    }

    private fun startDiscoveryResponder() {
        discoveryThread = Thread({
            val sock = try {
                DatagramSocket(WifiBridgeDiscovery.DISCOVERY_PORT).apply {
                    reuseAddress = true
                }
            } catch (_: Exception) {
                return@Thread
            }
            discoverySocket = sock
            val buf = ByteArray(256)
            try {
                while (isRunning) {
                    val packet = DatagramPacket(buf, buf.size)
                    sock.receive(packet)
                    val msg = String(packet.data, packet.offset, packet.length, Charsets.UTF_8).trim()
                    if (msg == WifiBridgeDiscovery.PROBE_MSG) {
                        val url = currentUrl() ?: continue
                        val reply = (WifiBridgeDiscovery.BEACON_PREFIX + url).toByteArray(Charsets.UTF_8)
                        sock.send(DatagramPacket(reply, reply.size, packet.address, packet.port))
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    sock.close()
                } catch (_: Exception) {
                }
                if (discoverySocket === sock) discoverySocket = null
            }
        }, "WifiBridgeDiscoveryHost").apply {
            isDaemon = true
            start()
        }
    }

    private fun acceptLoop(server: ServerSocket) {
        while (isRunning) {
            val socket = try {
                server.accept()
            } catch (_: SocketException) {
                break
            } catch (e: IOException) {
                if (isRunning) Log.w("DualAudio", "Wi-Fi bridge accept failed", e)
                continue
            }

            Thread({ handleConnection(socket) }, "WifiBridgeHandshake").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun handleConnection(socket: Socket) {
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 4000
            val input = BufferedInputStream(socket.getInputStream())
            val headers = readHttpHeaders(input)
            if (headers == null) {
                socket.close()
                return
            }

            val wsKey = headers["sec-websocket-key"]
            val upgrade = headers["upgrade"]
            if (wsKey != null && upgrade.equals("websocket", ignoreCase = true)) {
                val out = socket.getOutputStream()
                val status = authorize(headers[REQUEST_PATH].orEmpty())
                if (status != 101) {
                    val refusal = "HTTP/1.1 $status Refused\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    out.write(refusal.toByteArray(Charsets.US_ASCII))
                    out.flush()
                    socket.close()
                    return
                }
                val acceptKey = computeWebSocketAccept(wsKey)
                val handshake = (
                    "HTTP/1.1 101 Switching Protocols\r\n" +
                        "Upgrade: websocket\r\n" +
                        "Connection: Upgrade\r\n" +
                        "Sec-WebSocket-Accept: $acceptKey\r\n\r\n"
                    ).toByteArray(Charsets.US_ASCII)
                out.write(handshake)
                out.flush()

                // Connected WebSocket listeners stay open indefinitely until client/server closes.
                socket.soTimeout = 0
                val client = BridgeClient(socket, input, out)
                clients.add(client)
                onClientCountChanged(clients.size)
                client.start()
            } else {
                val htmlBytes = RECEIVER_HTML.toByteArray(Charsets.UTF_8)
                val out = socket.getOutputStream()
                val responseHeader = (
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: text/html; charset=utf-8\r\n" +
                        "Content-Length: ${htmlBytes.size}\r\n" +
                        "Cache-Control: no-store\r\n" +
                        "Connection: close\r\n\r\n"
                    ).toByteArray(Charsets.US_ASCII)
                out.write(responseHeader)
                out.write(htmlBytes)
                out.flush()
                socket.close()
            }
        } catch (_: Exception) {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun readHttpHeaders(input: BufferedInputStream): Map<String, String>? {
        val buffer = ByteArrayOutputStream()
        var matched = 0
        while (buffer.size() < 8192) {
            val b = input.read()
            if (b == -1) return null
            buffer.write(b)
            matched = when {
                (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) break
        }
        val text = buffer.toString(Charsets.US_ASCII.name())
        val lines = text.split("\r\n")
        if (lines.isEmpty() || !lines[0].startsWith("GET ")) return null

        val map = HashMap<String, String>()
        map[REQUEST_PATH] = lines[0].split(' ')[1]
        for (i in 1 until lines.size) {
            val line = lines[i]
            val idx = line.indexOf(':')
            if (idx > 0) {
                val key = line.substring(0, idx).trim().lowercase()
                val value = line.substring(idx + 1).trim()
                map[key] = value
            }
        }
        return map
    }

    private fun computeWebSocketAccept(key: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
        val hash = digest.digest((key + WS_GUID).toByteArray(Charsets.US_ASCII))
        return Base64.getEncoder().encodeToString(hash)
    }

    private fun removeClient(client: BridgeClient) {
        if (clients.remove(client)) {
            onClientCountChanged(clients.size)
        }
    }

    private inner class BridgeClient(
        private val socket: Socket,
        private val input: BufferedInputStream,
        private val output: OutputStream
    ) {
        private val queue = ArrayBlockingQueue<ByteArray>(24)

        @Volatile
        private var active = true
        private var writeThread: Thread? = null
        private var readThread: Thread? = null

        fun start() {
            writeThread = Thread({ writeLoop() }, "WifiBridgeWriter").apply {
                isDaemon = true
                start()
            }
            // Drain client frames so WebSocket close/EOF removes disconnected browsers immediately.
            readThread = Thread({ readLoop() }, "WifiBridgeReader").apply {
                isDaemon = true
                start()
            }
        }

        fun enqueue(pcm: ByteArray) {
            if (!active) return
            if (!queue.offer(pcm)) {
                queue.poll()
                queue.offer(pcm)
            }
        }

        private fun writeLoop() {
            try {
                while (active && isRunning) {
                    val pcm = queue.poll(5, TimeUnit.SECONDS)
                    if (pcm != null) {
                        writeBinaryFrame(output, pcm)
                    } else {
                        // Nothing to play (paused or in a call): ping so the receiver does not time out.
                        output.write(byteArrayOf(0x89.toByte(), 0))
                        output.flush()
                    }
                }
            } catch (_: InterruptedException) {
            } catch (_: IOException) {
            } finally {
                close()
            }
        }

        private fun readLoop() {
            try {
                while (active && isRunning) {
                    if (skipFrame(input) == OPCODE_CLOSE) break
                }
            } catch (_: IOException) {
            } finally {
                close()
            }
        }

        fun close() {
            if (!active) return
            active = false
            writeThread?.interrupt()
            readThread?.interrupt()
            try {
                socket.close()
            } catch (_: Exception) {
            }
            removeClient(this)
        }
    }

    private fun writeBinaryFrame(out: OutputStream, payload: ByteArray) {
        val len = payload.size
        val header = when {
            len <= 125 -> byteArrayOf(0x82.toByte(), len.toByte())
            len <= 65535 -> byteArrayOf(
                0x82.toByte(),
                126.toByte(),
                ((len shr 8) and 0xFF).toByte(),
                (len and 0xFF).toByte()
            )
            else -> throw IOException("Frame too large: $len")
        }
        out.write(header)
        out.write(payload)
        out.flush()
    }

    companion object {
        const val DEFAULT_PORT = 8765
        internal const val MAX_WRONG_PINS = 20
        internal const val OPCODE_CLOSE = 0x08

        /** Reads past one whole WebSocket frame and returns its opcode. Throws when the stream ends. */
        internal fun skipFrame(input: InputStream): Int {
            val data = DataInputStream(input)
            val opcode = data.readUnsignedByte() and 0x0F
            val second = data.readUnsignedByte()
            var remaining = when (val length = second and 0x7F) {
                126 -> data.readUnsignedShort().toLong()
                127 -> data.readLong()
                else -> length.toLong()
            }
            if (second and 0x80 != 0) remaining += 4 // mask key
            while (remaining-- > 0) data.readUnsignedByte()
            return opcode
        }

        /** Key for the request path in the header map; a real header name cannot contain ':'. */
        private const val REQUEST_PATH = ":path"
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        /**
         * Returns the best local IPv4 address for Wi-Fi or mobile hotspot clients to reach this phone.
         */
        fun findLocalIpv4Address(): String? {
            var fallback: String? = null
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
                for (iface in interfaces) {
                    if (!iface.isUp || iface.isLoopback) continue
                    val name = iface.name.lowercase()
                    val preferred = name.startsWith("wlan") ||
                        name.startsWith("ap") ||
                        name.startsWith("swlan") ||
                        name.startsWith("softap")
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val host = addr.hostAddress ?: continue
                            if (preferred) return host
                            if (fallback == null) fallback = host
                        }
                    }
                }
            } catch (_: Exception) {
            }
            return fallback
        }

        private const val RECEIVER_HTML = """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Listen together</title>
<style>
  :root{color-scheme:light dark;--bg:#F2F3F5;--card:#fff;--line:#DCE0E4;--ink:#15181C;--on-ink:#fff;--muted:#565D66;--orange:#CF4417;--on-orange:#fff}
  @media(prefers-color-scheme:dark){:root{--bg:#0F1215;--card:#1A1E23;--line:#2C3239;--ink:#F1F3F5;--on-ink:#15181C;--muted:#A9B1BB;--orange:#FF7F4D;--on-orange:#1D0A02}}
  body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:var(--bg);color:var(--ink);font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif}
  .card{width:min(90vw,380px);background:var(--card);border:1px solid var(--line);border-radius:20px;padding:28px 24px;box-sizing:border-box}
  h1{margin:0 0 8px;font-size:28px;line-height:1.15;letter-spacing:-.02em}
  p{margin:0 0 24px;color:var(--muted);font-size:16px;line-height:1.45}
  button{width:100%;min-height:58px;border:0;border-radius:18px;background:var(--orange);color:var(--on-orange);font-family:inherit;font-size:17px;font-weight:600;cursor:pointer}
  button.stop{background:var(--ink);color:var(--on-ink)}
  label{display:block;margin-bottom:20px;font-size:14px;color:var(--muted)}
  input{display:block;width:100%;box-sizing:border-box;margin-top:6px;padding:12px;border:1px solid var(--muted);border-radius:12px;background:var(--bg);color:var(--ink);font-size:24px;letter-spacing:.2em;text-align:center}
  [hidden]{display:none}
</style>
</head>
<body>
<div class="card">
  <h1 id="title">Listen together</h1>
  <p id="status" role="status">Connect your headphones to this phone, then tap the button.</p>
  <label id="pinRow">6-digit code from the other phone
    <input id="pin" inputmode="numeric" autocomplete="off" maxlength="6" placeholder="6 digits">
  </label>
  <button id="btn">Start listening</button>
</div>
<script>
let ctx = null, ws = null, nextTime = 0, running = false;
const btn = document.getElementById("btn");
const title = document.getElementById("title");
const pinRow = document.getElementById("pinRow");
const statusEl = document.getElementById("status");
const pinEl = document.getElementById("pin");
pinEl.value = new URLSearchParams(location.search).get("pin") || "";
pinRow.hidden = /^[0-9]{6}$/.test(pinEl.value);

function setUi(live, msg) {
  title.textContent = live ? "You're listening" : "Listen together";
  btn.textContent = live ? "Stop" : "Start listening";
  btn.className = live ? "stop" : "";
  statusEl.textContent = msg;
}

function stopStream(msg) {
  running = false;
  if (ws) { try { ws.close(); } catch (e) {} ws = null; }
  if (ctx) { try { ctx.close(); } catch (e) {} ctx = null; }
  nextTime = 0;
  setUi(false, msg || "You're disconnected. Tap the button to listen again.");
}

btn.onclick = async () => {
  if (running) { stopStream(); return; }
  const pin = pinEl.value.trim();
  if (!/^[0-9]{6}$/.test(pin)) { pinRow.hidden = false; setUi(false, "Type the 6-digit code shown on the other phone."); pinEl.focus(); return; }
  let opened = false;
  const closed = () => { if (!running) return; if (!opened) pinRow.hidden = false; stopStream(opened ? "" : "Couldn't connect. Check the code and that the other phone is still sharing."); };
  const AudioCtx = window.AudioContext || window.webkitAudioContext;
  ctx = new AudioCtx({ sampleRate: 48000 });
  if (ctx.state === "suspended") await ctx.resume();
  nextTime = 0;
  running = true;
  setUi(true, "Connecting…");

  const proto = location.protocol === "https:" ? "wss://" : "ws://";
  ws = new WebSocket(proto + location.host + "/ws?pin=" + pin);
  ws.binaryType = "arraybuffer";

  ws.onopen = () => { opened = true; setUi(true, "Keep this page open. Use your volume buttons to turn it up or down."); };
  ws.onclose = closed;
  ws.onerror = closed;
  ws.onmessage = (ev) => {
    if (!ctx || !running) return;
    const pcm = new Int16Array(ev.data);
    const frames = pcm.length >> 1;
    if (frames <= 0) return;
    const buf = ctx.createBuffer(2, frames, 48000);
    const L = buf.getChannelData(0);
    const R = buf.getChannelData(1);
    for (let i = 0; i < frames; i++) {
      L[i] = pcm[i * 2] / 32768.0;
      R[i] = pcm[i * 2 + 1] / 32768.0;
    }
    const now = ctx.currentTime;
    if (nextTime < now + 0.015 || nextTime > now + 0.28) {
      nextTime = now + 0.06;
    }
    const src = ctx.createBufferSource();
    src.buffer = buf;
    src.connect(ctx.destination);
    src.start(nextTime);
    nextTime += frames / 48000.0;
  };
};
</script>
</body>
</html>"""
    }
}
