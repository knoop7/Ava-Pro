package com.example.ava.esphome.voicesatellite

import com.google.protobuf.ByteString
import java.nio.ByteBuffer

/**
 * The last [capacityBytes] of the HA uplink signal (16 kHz mono PCM16), kept while Home
 * Assistant asks for wake word audio (`VOICE_ASSISTANT_SUBSCRIBE_WAKE_WORD_AUDIO`).
 *
 * The mic loop writes every frame it would stream, so a snapshot taken at the
 * detection frame ends exactly where the next streamed frame begins: HA gets the wake
 * phrase and the command as one gapless stream, as with ESPHome firmware.
 */
internal class WakeWordAudioBuffer(val capacityBytes: Int = DEFAULT_CAPACITY_BYTES) {
    init { require(capacityBytes >= 2 && capacityBytes % 2 == 0) }

    private val ring = ByteArray(capacityBytes)
    private var writePos = 0
    private var size = 0

    @Synchronized
    fun append(pcm: ByteBuffer) {
        val input = pcm.duplicate()
        // Whole samples only: an odd trailing byte would shift every later sample.
        val evenBytes = input.remaining() and 1.inv()
        if (evenBytes <= 0) return
        // Only the newest capacityBytes can survive; skip the rest up front.
        var remaining = minOf(evenBytes, capacityBytes)
        input.position(input.position() + evenBytes - remaining)
        while (remaining > 0) {
            val count = minOf(remaining, capacityBytes - writePos)
            input.get(ring, writePos, count)
            writePos = (writePos + count) % capacityBytes
            remaining -= count
        }
        size = minOf(capacityBytes, size + evenBytes)
    }

    /** Oldest to newest. Empty when nothing was buffered. */
    @Synchronized
    fun snapshot(): ByteString {
        if (size == 0) return ByteString.EMPTY
        val out = ByteArray(size)
        val start = (writePos - size + capacityBytes) % capacityBytes
        val first = minOf(size, capacityBytes - start)
        System.arraycopy(ring, start, out, 0, first)
        if (first < size) System.arraycopy(ring, 0, out, first, size - first)
        return ByteString.copyFrom(out)
    }

    @Synchronized
    fun clear() {
        writePos = 0
        size = 0
    }

    companion object {
        /** ESPHome's `wake_word_audio.buffer_duration` default. */
        const val DEFAULT_DURATION_MS = 1_500
        const val BYTES_PER_MS = 32
        const val DEFAULT_CAPACITY_BYTES = DEFAULT_DURATION_MS * BYTES_PER_MS
    }
}

/**
 * Wake word audio for the next start request, parked by [VoiceSatellite.onWakeDetected]
 * once the local gates passed and taken by the wake that opens the pipeline.
 */
internal data class WakeWordAudioRequest(
    val wakeWordId: String,
    val audio: ByteString,
    val probability: Float,
    val probabilityCutoff: Float,
    val parkedAtMs: Long,
) {
    fun isFresh(nowMs: Long): Boolean = nowMs - parkedAtMs in 0..MAX_AGE_MS

    companion object {
        /** Older audio no longer ends where the live stream begins. */
        const val MAX_AGE_MS = 3_000L
    }
}

/** [audio] in pieces of at most [maxChunkBytes], for the pending uplink queue. */
internal fun wakeWordAudioChunks(audio: ByteString, maxChunkBytes: Int = 4_096): List<ByteString> {
    require(maxChunkBytes >= 2 && maxChunkBytes % 2 == 0)
    return buildList {
        var offset = 0
        while (offset < audio.size()) {
            val end = minOf(offset + maxChunkBytes, audio.size())
            add(audio.substring(offset, end))
            offset = end
        }
    }
}

/**
 * The pre-roll (audio captured while the earcon held the uplink) for a run that streams
 * wake word audio: everything before the speech onset becomes silence, the speech stays.
 *
 * [speech] is the pre-roll's tail from the speech onset on ([WakePreRollBuffer.Snapshot.replay]).
 * The length stays [preRollBytes], so HA's timeline (it cuts the wake word at
 * `wake_word_audio_bytes` and counts the command from there) matches the room, while the
 * earcon's echo residual never reaches HA's VAD. Silence comes in pieces of at most
 * [maxChunkBytes].
 */
internal fun preRollWithSilence(
    preRollBytes: Int,
    speech: List<ByteString>,
    maxChunkBytes: Int = 4_096,
): List<ByteString> {
    require(maxChunkBytes >= 2 && maxChunkBytes % 2 == 0)
    val speechBytes = speech.sumOf { it.size() }
    var silenceLeft = (preRollBytes - speechBytes).coerceAtLeast(0) and 1.inv()
    return buildList {
        while (silenceLeft > 0) {
            val count = minOf(silenceLeft, maxChunkBytes)
            add(ByteString.copyFrom(ByteArray(count)))
            silenceLeft -= count
        }
        addAll(speech)
    }
}
