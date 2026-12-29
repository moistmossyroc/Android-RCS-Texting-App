package app.rcstext.data

import app.rcstext.utils.EventLog
import app.rcstext.utils.fingerprintOf
import app.rcstext.utils.pairingProof
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.zip.GZIPOutputStream
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.X509TrustManager

private const val PORT = 47820
private const val QUESTION = "MMR-FIND-1"
private const val ANSWER = "MMR-HERE-1"
private const val LOOK_FOR_MS = 2500
private const val CONNECT_MS = 4000
private const val ANSWER_MS = 120_000 // the computer reads all messages before it says they are fine

/** A computer that answered on this network. Not trusted yet. */
data class FoundComputer(val name: String, val address: String, val port: Int = PORT)

/** The computer this phone is connected to. [token] opens it, and [fingerprint] is how we know it is the same one. [outside] is where it is from anywhere. */
data class HomeComputer(val name: String, val addresses: List<String>, val port: Int, val fingerprint: String, val token: String, val outside: String = "") {
    fun encode(): String = JSONObject().put("name", name).put("addresses", JSONArray(addresses)).put("port", port).put("fingerprint", fingerprint).put("token", token).put("outside", outside).toString()

    companion object {
        fun decode(text: String): HomeComputer = JSONObject(text).run {
            HomeComputer(getString("name"), getJSONArray("addresses").let { list -> List(list.length(), list::getString) }, getInt("port"), getString("fingerprint"), getString("token"), optString("outside"))
        }
    }
}

/** [computer] is null when the code wasn't right. */
class PairingResult(val computer: HomeComputer?)

/** The computer answered, but not with yes. */
class RefusedException(val status: Int) : IOException("the computer answered $status")

/** Asks the whole network. Slow, not for the main thread. */
fun findComputers(): List<FoundComputer> = runCatching {
    val found = LinkedHashMap<String, FoundComputer>()
    DatagramSocket().use { socket ->
        socket.broadcast = true
        val question = QUESTION.toByteArray()
        val everywhere = NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isLoopback }
            .flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast } + InetAddress.getByName("255.255.255.255")
        everywhere.forEach { runCatching { socket.send(DatagramPacket(question, question.size, it, PORT)) } }
        val until = System.nanoTime() / 1_000_000 + LOOK_FOR_MS
        val packet = DatagramPacket(ByteArray(512), 512)
        while (true) {
            val left = until - System.nanoTime() / 1_000_000
            if (left <= 0) break
            socket.soTimeout = left.toInt()
            packet.length = 512
            try { socket.receive(packet) } catch (_: SocketTimeoutException) { break }
            val address = packet.address.hostAddress ?: continue
            readFound(String(packet.data, 0, packet.length), address)?.let { found[address] = it }
        }
    }
    found.values.distinctBy { it.name }
}.onFailure { EventLog.addError("looking for the computer", it) }.getOrDefault(emptyList())

fun readFound(answer: String, address: String): FoundComputer? {
    val lines = answer.split('\n')
    val port = lines.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    return if (lines[0] == ANSWER) FoundComputer(lines.getOrElse(2) { address }.take(60), address, port) else null
}

/** Only accepts the certificate it expects, or while pairing the first one it sees. Then the code settles who that is. */
private class OnlyThatComputer(private var expected: String?) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        val seen = fingerprintOf(chain[0].encoded)
        if (seen != (expected ?: seen.also { expected = it })) throw CertificateException("another computer")
    }
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("not a server")
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/** The fingerprint says more than a name would. One object for all requests, or Android opens a new connection for each. */
private val ANY_NAME = object : HostnameVerifier { override fun verify(name: String?, session: SSLSession?) = true }

/** Encrypted requests to one computer. */
internal class ComputerLink(val address: String, val port: Int, fingerprint: String?, private val token: String = "") {
    private val base = "https://${if (':' in address) "[$address]" else address}:$port"
    private val sockets = SSLContext.getInstance("TLS").apply { init(null, arrayOf(OnlyThatComputer(fingerprint)), null) }.socketFactory

    fun open(method: String, path: String): HttpsURLConnection = (URL(base + path).openConnection() as HttpsURLConnection).apply {
        sslSocketFactory = sockets
        hostnameVerifier = ANY_NAME
        requestMethod = method
        connectTimeout = CONNECT_MS
        readTimeout = ANSWER_MS
        useCaches = false
        instanceFollowRedirects = false
        if (token.isNotEmpty()) setRequestProperty("X-Token", token)
    }

    fun <T> get(path: String, answerMs: Int = ANSWER_MS, read: (InputStream) -> T): T = open("GET", path).run { readTimeout = answerMs; check(this); inputStream.use(read) }

    fun put(path: String, file: File) = open("PUT", path).run {
        doOutput = true
        // A file can shrink or go while it is sent. Then the size doesn't fit and this fails, which is right.
        file.inputStream().use { input -> setFixedLengthStreamingMode(file.length()); outputStream.use { input.copyTo(it, 1 shl 16) } }
        check(this)
        inputStream.use { it.readBytes() }
    }

    fun post(path: String, content: ByteArray = ByteArray(0), isPacked: Boolean = false): String = open("POST", path).run {
        val sent = if (isPacked) ByteArrayOutputStream().also { packed -> GZIPOutputStream(packed).use { it.write(content) } }.toByteArray() else content
        if (isPacked) setRequestProperty("Content-Encoding", "gzip")
        doOutput = true
        setFixedLengthStreamingMode(sent.size)
        outputStream.use { it.write(sent) }
        check(this)
        inputStream.use { it.readBytes().decodeToString() }
    }

    private fun check(connection: HttpsURLConnection) {
        val status = connection.responseCode
        if (status == HttpURLConnection.HTTP_OK) return
        connection.errorStream?.use { it.readBytes() }
        throw RefusedException(status)
    }
}

fun inPath(name: String): String = URLEncoder.encode(name, "UTF-8")

/** Both sides show they know the code, and that they see the same certificate, before anything is trusted. */
fun pairWith(found: FoundComputer, code: String, phoneName: String): PairingResult {
    val connection = ComputerLink(found.address, found.port, null).open("POST", "/pair")
    connection.doOutput = true
    connection.connect()
    val fingerprint = fingerprintOf(connection.serverCertificates[0].encoded)
    connection.outputStream.use { it.write(JSONObject().put("proof", pairingProof(code, "phone", fingerprint)).put("name", phoneName).toString().toByteArray()) }
    if (connection.responseCode == HttpURLConnection.HTTP_FORBIDDEN) return PairingResult(null)
    if (connection.responseCode != HttpURLConnection.HTTP_OK) throw RefusedException(connection.responseCode)
    val answer = JSONObject(connection.inputStream.use { it.readBytes().decodeToString() })
    val isRealAnswer = MessageDigest.isEqual(answer.getString("proof").toByteArray(), pairingProof(code, "computer", fingerprint).toByteArray())
    if (!isRealAnswer) return PairingResult(null)
    val others = answer.getJSONArray("addresses").let { list -> List(list.length(), list::getString) }
    return PairingResult(HomeComputer(answer.getString("computer"), (listOf(found.address) + others).distinct(), found.port, fingerprint, answer.getString("token")))
}
