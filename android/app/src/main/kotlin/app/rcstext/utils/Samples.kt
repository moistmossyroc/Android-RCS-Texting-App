package app.rcstext.utils

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Sound as one channel at [rate], from [channels] mixed channels at [fromRate]. Enough for speech. */
fun toSpeechSamples(samples: ShortArray, channels: Int, fromRate: Int, rate: Int): ShortArray {
    val frames = samples.size / channels
    if (frames == 0) return ShortArray(0)
    val mono = FloatArray(frames) { frame -> (0 until channels).sumOf { samples[frame * channels + it].toInt() }.toFloat() / channels }
    val length = (frames.toLong() * rate / fromRate).toInt()
    val step = fromRate.toDouble() / rate
    return ShortArray(length) { index ->
        if (step > 1) { // several go into one, their middle keeps out most of the hiss
            val from = (index * step).toInt()
            val to = ((index + 1) * step).toInt().coerceIn(from + 1, frames)
            var sum = 0f
            for (at in from until to) sum += mono[at]
            (sum / (to - from)).toInt().toShort()
        } else {
            val at = index * step
            val left = at.toInt().coerceAtMost(frames - 1)
            val right = (left + 1).coerceAtMost(frames - 1)
            (mono[left] + (mono[right] - mono[left]) * (at - left)).toInt().toShort()
        }
    }
}

fun ShortArray.toBytes(): ByteArray = ByteBuffer.allocate(size * 2).order(ByteOrder.LITTLE_ENDIAN).also { it.asShortBuffer().put(this) }.array()

/** "1:05" */
fun clockTime(ms: Int): String = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)
