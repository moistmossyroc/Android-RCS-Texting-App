package app.rcstext.utils

import java.io.File
import java.security.MessageDigest

/** Files with exactly the same content. [bytes] is what the [extra] ones take. */
data class FileCopies(val kept: String, val extra: List<String>, val bytes: Long)

/** Only reads files that share their size with another one. The oldest is kept. */
fun findCopies(files: List<File>): List<FileCopies> =
    files.groupBy { it.length() }.filter { (size, group) -> size > 0 && group.size > 1 }.flatMap { (size, group) ->
        group.groupBy(::fingerprint).values.filter { it.size > 1 }.map { same ->
            val names = same.sortedWith(compareBy({ it.lastModified() }, { it.name })).map { it.name }
            FileCopies(names.first(), names.drop(1), size * (names.size - 1))
        }
    }

private fun fingerprint(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(1 shl 16)
        generateSequence { input.read(buffer).takeIf { it >= 0 } }.forEach { digest.update(buffer, 0, it) }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
