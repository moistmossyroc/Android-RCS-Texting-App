package app.rcstext

import app.rcstext.data.ComputerResult
import app.rcstext.data.HomeComputer
import app.rcstext.data.OutsideAddress
import app.rcstext.data.WebSocketWay
import app.rcstext.data.differencesOf
import app.rcstext.data.readFound
import app.rcstext.notify.ComputerBackupJob
import app.rcstext.notify.ComputerLineService
import app.rcstext.utils.doorKey
import app.rcstext.utils.pairingProof
import app.rcstext.utils.tidyCode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import kotlin.concurrent.thread

class HomeComputerTest {
    @Test fun codesAreReadHoweverTheyAreTyped() {
        assertEquals("K7QM2XPD9FTA", tidyCode("k7qm-2xpd 9fta"))
        assertEquals("0011AAAA2222", tidyCode("oOil-aaaa-2222"))
        assertNull(tidyCode("K7QM-2XPD"))
        assertNull(tidyCode("UUUU-UUUU-UUUU"))
    }

    /** The same example is in pc/backup_test.go. */
    @Test fun theProofMatchesTheComputers() =
        assertEquals("f4aedcd3fd1a28cb4e39432fad6679a08b8354eef74d752cf729352f9123d6de", pairingProof("K7QM2XPD9FTA", "phone", "abc"))

    @Test fun aComputerIsKeptWhole() {
        val computer = HomeComputer("Desk", listOf("192.0.2.1", "198.51.100.2"), 47820, "ab", "cd")
        assertEquals(computer, HomeComputer.decode(computer.encode()))
    }

    /** The same example is in pc/outside_test.go. */
    @Test fun theDoorKeyMatchesTheComputers() = assertEquals("00e3cde3fc35c57b79d688bef0651fbdb58a7e9c542b8daf6ef6373173d86819", doorKey("cd"))

    @Test fun computersFromBeforeHadNoOutside() =
        assertEquals("", HomeComputer.decode("""{"name":"Desk","addresses":["192.0.2.1"],"port":47820,"fingerprint":"ab","token":"cd"}""").outside)

    @Test fun tunnelAddressesAreReadHoweverTheyAreTyped() {
        val address = OutsideAddress("messages.example.com", 443, isEncrypted = true)
        listOf("messages.example.com", " https://Messages.example.com/ ", "messages.example.com:443").forEach { assertEquals(address, OutsideAddress.of(it)) }
        assertEquals(OutsideAddress("192.0.2.1", 8080, isEncrypted = false), OutsideAddress.of("http://192.0.2.1:8080"))
        listOf("", "messages", "ftp://a.b", "a.b/path", "two words.com").forEach { assertNull(it, OutsideAddress.of(it)) }
    }

    @Test fun onlyWhatChangedIsSent() {
        val differences = differencesOf(mapOf("same" to 1, "other" to 1, "gone" to 1), mapOf("same" to 1, "other" to 2, "new" to 1))
        assertEquals(setOf("other", "new"), differences.changed)
        assertEquals(setOf("gone"), differences.gone)
    }

    @Test fun triesLessOftenAfterAWhile() {
        assertEquals(2_000L, ComputerLineService.waitAfter(0))
        assertEquals(300_000L, ComputerLineService.waitAfter(1000))
    }

    /** The other side of the WebSocket, by hand: bytes have to come through whole, both ways, with a ping in between. */
    @Test fun bytesComeThroughTheTunnelWhole() {
        val sent = ByteArray(200_000) { (it * 31).toByte() }
        val received = ByteArrayOutputStream()
        val back = ByteArrayOutputStream()
        ServerSocket(0).use { server ->
            val other = thread {
                server.accept().use { socket ->
                    val input = DataInputStream(socket.getInputStream().buffered())
                    val lines = generateSequence { input.readRequestLine().ifEmpty { null } }.toList()
                    val key = lines.first { it.startsWith("Sec-WebSocket-Key: ") }.substringAfter(": ")
                    val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
                    val output = DataOutputStream(socket.getOutputStream())
                    output.writeBytes("HTTP/1.1 101 Switching Protocols\r\nSec-WebSocket-Accept: $accept\r\n\r\n")
                    output.write(byteArrayOf(0x89.toByte(), 2, 7, 8))
                    output.write(byteArrayOf(0x02, 3, 1, 2, 3)); output.write(0x80); output.write(127); output.writeLong(70_000); output.write(ByteArray(70_000) { 5 })
                    var pongs = 0
                    while (true) {
                        val kind = input.readUnsignedByte() and 0x0F
                        val short = input.readUnsignedByte() and 0x7F
                        val length = if (short == 126) input.readUnsignedShort() else short
                        val mask = ByteArray(4).also(input::readFully)
                        val content = ByteArray(length).also(input::readFully).mapIndexed { index, byte -> (byte.toInt() xor mask[index and 3].toInt()).toByte() }.toByteArray()
                        if (kind == 10) { pongs++; assertArrayEquals(byteArrayOf(7, 8), content) }
                        if (kind == 2) received.write(content)
                        if (kind == 8) break
                    }
                    assertEquals(1, pongs)
                    output.write(byteArrayOf(0x88.toByte(), 0))
                }
            }
            Socket("127.0.0.1", server.localPort).use { socket ->
                val way = WebSocketWay(socket)
                way.shakeHands("example.com", "key")
                val receiving = thread { way.receiveAll(back) }
                while (back.size() < 70_003) Thread.sleep(5) // so the ping was answered
                way.sendAll(sent.inputStream())
                receiving.join(5_000)
            }
            other.join(5_000)
        }
        assertArrayEquals(sent, received.toByteArray())
        assertEquals(70_003, back.size())
    }

    private fun DataInputStream.readRequestLine(): String = buildString { while (true) { val next = readUnsignedByte().toChar(); if (next == '\n') break; if (next != '\r') append(next) } }

    @Test fun onlyRealAnswersCount() {
        assertEquals("Desk", readFound("MMR-HERE-1\n47820\nDesk", "192.0.2.1")?.name)
        assertNull(readFound("SOMETHING\n47820\nDesk", "192.0.2.1"))
        assertNull(readFound("MMR-HERE-1\n99999\nDesk", "192.0.2.1"))
        assertNull(readFound("", "192.0.2.1"))
    }

    @Test fun beingAwayIsNoProblemAtFirst() {
        val day = 86_400_000L
        assertFalse(ComputerBackupJob.isWorthTelling(ComputerResult.NOT_FOUND, 10 * day, 11 * day))
        assertTrue(ComputerBackupJob.isWorthTelling(ComputerResult.NOT_FOUND, 10 * day, 14 * day))
        assertTrue(ComputerBackupJob.isWorthTelling(ComputerResult.FULL, 10 * day, 10 * day))
        assertFalse(ComputerBackupJob.isWorthTelling(ComputerResult.STOPPED, 0, 10 * day))
    }
}
