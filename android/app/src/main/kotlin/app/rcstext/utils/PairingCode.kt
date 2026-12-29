package app.rcstext.utils

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private const val CODE_LETTERS = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
private const val CODE_LENGTH = 12

/** The code from the computer's screen however it was typed. Null when it can't be one. */
fun tidyCode(typed: String): String? = typed.uppercase()
    .filter { it.isLetterOrDigit() }
    .map { when (it) { 'O' -> '0'; 'I', 'L' -> '1'; else -> it } }
    .joinToString("")
    .takeIf { code -> code.length == CODE_LENGTH && code.all { it in CODE_LETTERS } }

/** Shows that [side] knows the code and sees this certificate. Has to match `proofOf` in pc/pairing.go. */
fun pairingProof(code: String, side: String, fingerprint: String): String {
    val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(code.toByteArray(), "HmacSHA256")) }
    return hexOf(mac.doFinal("$side:$fingerprint".toByteArray()))
}

/** What the computer's way in from outside asks for. Whoever runs the tunnel sees it, but it isn't the token. Has to match `doorKey` in pc/outside.go. */
fun doorKey(token: String): String {
    val tokenHash = hexOf(MessageDigest.getInstance("SHA-256").digest(token.toByteArray()))
    return hexOf(Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(tokenHash.toByteArray(), "HmacSHA256")) }.doFinal("door".toByteArray()))
}

fun fingerprintOf(certificate: ByteArray): String = hexOf(MessageDigest.getInstance("SHA-256").digest(certificate))

private fun hexOf(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
