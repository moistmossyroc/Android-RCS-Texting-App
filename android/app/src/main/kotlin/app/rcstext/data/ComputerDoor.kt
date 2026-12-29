package app.rcstext.data

import app.rcstext.utils.EventLog
import app.rcstext.utils.doorKey
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

private const val CONNECT_MS = 10_000
private const val SILENCE_MS = 200_000 // the computer says something at least every 80 seconds
private const val FRAME = 32 * 1024
private const val WEBSOCKET_ID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

/** Where a tunnel to the home computer starts. */
data class OutsideAddress(val host: String, val port: Int, val isEncrypted: Boolean) {
    companion object {
        /** However it was typed. Null when it can't be one. "http://" is for a tunnel of one's own: our encryption is inside either way. */
        fun of(typed: String): OutsideAddress? {
            val text = typed.trim().let { if ("://" in it) it else "https://$it" }
            val address = runCatching { URI(text) }.getOrNull() ?: return null
            val host = address.host ?: return null
            if (address.scheme !in listOf("http", "https") || '.' !in host || address.path.orEmpty().trim('/').isNotEmpty()) return null
            val isEncrypted = address.scheme == "https"
            return OutsideAddress(host.lowercase(), if (address.port > 0) address.port else if (isEncrypted) 443 else 80, isEncrypted)
        }
    }
}

/**
 * A way to the home computer from anywhere. It is a port on this phone, and what goes in there comes out at the computer, as if
 * a cable was between them: our own encryption and token go through it untouched, so the tunnel can't read or change anything.
 */
class ComputerDoor private constructor(private val address: OutsideAddress, private val key: String) {
    private val entrance = ServerSocket(0, 8, InetAddress.getByName(LOOPBACK))
    val port: Int get() = entrance.localPort

    init {
        thread(isDaemon = true, name = "computer door") {
            while (true) {
                val inside = try { entrance.accept() } catch (_: IOException) { break }
                thread(isDaemon = true, name = "computer door way") { runCatching { bringThrough(inside) }; inside.closeQuietly() }
            }
        }
    }

    private fun bringThrough(inside: Socket) {
        val outside = connect()
        try {
            val way = WebSocketWay(outside)
            way.shakeHands(address.host, key)
            outside.soTimeout = SILENCE_MS
            thread(isDaemon = true, name = "computer door out") {
                runCatching { way.sendAll(inside.getInputStream()) }
                outside.closeQuietly()
                inside.closeQuietly()
            }
            way.receiveAll(inside.getOutputStream())
        } finally { outside.closeQuietly() }
    }

    private fun connect(): Socket {
        val plain = Socket()
        try {
            plain.tcpNoDelay = true
            plain.connect(InetSocketAddress(address.host, address.port), CONNECT_MS)
            plain.soTimeout = CONNECT_MS
            if (!address.isEncrypted) return plain
            val secure = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, address.host, address.port, true) as SSLSocket
            secure.sslParameters = secure.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            secure.startHandshake()
            return secure
        } catch (error: Exception) { plain.closeQuietly(); throw error }
    }

    companion object {
        const val LOOPBACK = "127.0.0.1"
        private val open = ConcurrentHashMap<Pair<OutsideAddress, String>, ComputerDoor>()

        /** One for as long as the app runs, so connections are used again. Null without an address. */
        fun to(computer: HomeComputer): ComputerDoor? {
            val address = OutsideAddress.of(computer.outside.ifEmpty { return null }) ?: return null
            return runCatching { open.getOrPut(address to computer.token) { ComputerDoor(address, doorKey(computer.token)) } }
                .onFailure { EventLog.addError("opening the way to the computer", it) }.getOrNull()
        }
    }
}

private fun Closeable.closeQuietly() { runCatching { close() } }

/** Just enough of a WebSocket (RFC 6455) to carry bytes both ways. */
internal class WebSocketWay(socket: Socket) {
    private val input = DataInputStream(socket.getInputStream().buffered(FRAME))
    private val output: OutputStream = socket.getOutputStream()
    private val random = SecureRandom()

    fun shakeHands(host: String, key: String) {
        val nonce = Base64.getEncoder().encodeToString(ByteArray(16).also(random::nextBytes))
        output.write(("GET /door HTTP/1.1\r\nHost: $host\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\n" +
            "Sec-WebSocket-Key: $nonce\r\nX-Door: $key\r\nUser-Agent: MMR\r\n\r\n").toByteArray())
        output.flush()
        val status = readLine()
        val headers = generateSequence { readLine().ifEmpty { null } }.associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        if (status.split(' ').getOrNull(1) != "101") throw IOException("the tunnel answered ${status.split(' ').getOrNull(1)}")
        val expected = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((nonce + WEBSOCKET_ID).toByteArray()))
        if (headers["sec-websocket-accept"] != expected) throw IOException("not a WebSocket")
    }

    private fun readLine(): String {
        val line = StringBuilder()
        while (true) {
            val next = input.readUnsignedByte().toChar()
            if (next == '\n') return line.toString().trimEnd('\r')
            if (line.length > 8_000) throw IOException("line too long")
            line.append(next)
        }
    }

    fun sendAll(source: InputStream) {
        val buffer = ByteArray(FRAME)
        while (true) {
            val length = source.read(buffer)
            if (length < 0) return send(CLOSE, ByteArray(0), 0)
            send(BINARY, buffer, length)
        }
    }

    @Synchronized private fun send(kind: Int, content: ByteArray, length: Int) {
        val mask = ByteArray(4).also(random::nextBytes)
        val head = when {
            length < 126 -> byteArrayOf((0x80 or kind).toByte(), (0x80 or length).toByte())
            length < 65_536 -> byteArrayOf((0x80 or kind).toByte(), (0x80 or 126).toByte(), (length shr 8).toByte(), length.toByte())
            else -> throw IOException("frame too long")
        }
        val frame = ByteArray(head.size + 4 + length)
        head.copyInto(frame)
        mask.copyInto(frame, head.size)
        val start = head.size + 4
        for (index in 0 until length) frame[start + index] = (content[index].toInt() xor mask[index and 3].toInt()).toByte()
        output.write(frame)
        output.flush()
    }

    /** Until the other side is done. */
    fun receiveAll(target: OutputStream) {
        val buffer = ByteArray(FRAME)
        while (true) {
            val kind = input.readUnsignedByte() and 0x0F
            val second = input.readUnsignedByte()
            if (second and 0x80 != 0) throw IOException("masked by the computer")
            var left = when (val short = second and 0x7F) { 126 -> input.readUnsignedShort().toLong(); 127 -> input.readLong(); else -> short.toLong() }
            when (kind) {
                MORE, TEXT, BINARY -> {
                    while (left > 0) {
                        val length = input.read(buffer, 0, minOf(left, FRAME.toLong()).toInt())
                        if (length < 0) throw IOException("broke off")
                        target.write(buffer, 0, length)
                        left -= length
                    }
                    target.flush()
                }
                else -> { // these are short
                    if (left < 0 || left > 125) throw IOException("control frame too long")
                    val content = ByteArray(left.toInt()).also(input::readFully)
                    if (kind == CLOSE) return
                    if (kind == PING) send(PONG, content, content.size)
                }
            }
        }
    }

    private companion object { const val MORE = 0; const val TEXT = 1; const val BINARY = 2; const val CLOSE = 8; const val PING = 9; const val PONG = 10 }
}
