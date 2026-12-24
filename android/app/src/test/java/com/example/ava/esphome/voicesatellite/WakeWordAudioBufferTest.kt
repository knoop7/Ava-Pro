package com.example.ava.esphome.voicesatellite

import com.google.protobuf.ByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class WakeWordAudioBufferTest {
    private fun bytes(from: Int, count: Int) = ByteArray(count) { (from + it).toByte() }

    @Test
    fun emptyBufferSnapshotsNothing() {
        assertTrue(WakeWordAudioBuffer(capacityBytes = 8).snapshot().isEmpty)
    }

    @Test
    fun keepsEverythingBelowCapacityInOrder() {
        val buffer = WakeWordAudioBuffer(capacityBytes = 16)
        buffer.append(ByteBuffer.wrap(bytes(0, 4)))
        buffer.append(ByteBuffer.wrap(bytes(4, 6)))
        assertArrayEquals(bytes(0, 10), buffer.snapshot().toByteArray())
    }

    @Test
    fun keepsOnlyTheNewestBytesAcrossTheWrap() {
        val buffer = WakeWordAudioBuffer(capacityBytes = 8)
        buffer.append(ByteBuffer.wrap(bytes(0, 6)))
        buffer.append(ByteBuffer.wrap(bytes(6, 6)))
        assertArrayEquals(bytes(4, 8), buffer.snapshot().toByteArray())
    }

    @Test
    fun oneWriteLargerThanCapacityKeepsItsTail() {
        val buffer = WakeWordAudioBuffer(capacityBytes = 8)
        buffer.append(ByteBuffer.wrap(bytes(0, 20)))
        assertArrayEquals(bytes(12, 8), buffer.snapshot().toByteArray())
    }

    @Test
    fun appendDoesNotConsumeTheCallersBuffer() {
        val buffer = WakeWordAudioBuffer(capacityBytes = 8)
        val frame = ByteBuffer.wrap(bytes(0, 4))
        buffer.append(frame)
        assertEquals(0, frame.position())
        assertEquals(4, frame.remaining())
    }

    @Test
    fun anOddTrailingByteIsDroppedSoSamplesStayAligned() {
        val buffer = WakeWordAudioBuffer(capacityBytes = 8)
        buffer.append(ByteBuffer.wrap(bytes(0, 3)))
        buffer.append(ByteBuffer.wrap(bytes(10, 2)))
        assertArrayEquals(byteArrayOf(0, 1, 10, 11), buffer.snapshot().toByteArray())
    }

    @Test
    fun clearForgetsEverything() {
        val buffer = WakeWordAudioBuffer(capacityBytes = 8)
        buffer.append(ByteBuffer.wrap(bytes(0, 8)))
        buffer.clear()
        assertTrue(buffer.snapshot().isEmpty)
        buffer.append(ByteBuffer.wrap(bytes(20, 2)))
        assertArrayEquals(bytes(20, 2), buffer.snapshot().toByteArray())
    }

    @Test
    fun defaultCapacityIsOneAndAHalfSecondsOf16kHzMono() {
        assertEquals(48_000, WakeWordAudioBuffer().capacityBytes)
    }

    private fun List<ByteString>.joined() =
        fold(ByteString.EMPTY) { acc, piece -> acc.concat(piece) }.toByteArray()

    @Test
    fun wakeWordAudioIsChunkedInOrderWithoutLoss() {
        val audio = ByteString.copyFrom(bytes(0, 10))
        val chunks = wakeWordAudioChunks(audio, maxChunkBytes = 4)
        assertEquals(listOf(4, 4, 2), chunks.map { it.size() })
        assertArrayEquals(bytes(0, 10), chunks.joined())
        assertTrue(wakeWordAudioChunks(ByteString.EMPTY).isEmpty())
    }

    @Test
    fun preRollKeepsItsLengthAndSilencesTheEarcon() {
        val speech = listOf(ByteString.copyFrom(bytes(50, 4)), ByteString.copyFrom(bytes(60, 2)))
        val out = preRollWithSilence(preRollBytes = 12, speech = speech, maxChunkBytes = 4)
        val joined = out.joined()
        assertEquals(12, joined.size)
        assertArrayEquals(ByteArray(6), joined.copyOfRange(0, 6))
        assertArrayEquals(bytes(50, 4) + bytes(60, 2), joined.copyOfRange(6, 12))
        assertTrue(out.all { it.size() <= 4 })
    }

    @Test
    fun preRollWithoutSpeechIsAllSilence() {
        assertArrayEquals(ByteArray(8), preRollWithSilence(8, emptyList(), maxChunkBytes = 4).joined())
    }

    @Test
    fun preRollThatIsAllSpeechGetsNoSilence() {
        val speech = listOf(ByteString.copyFrom(bytes(9, 6)))
        assertArrayEquals(bytes(9, 6), preRollWithSilence(6, speech, maxChunkBytes = 4).joined())
    }

    @Test
    fun parkedAudioGoesStaleAfterThreeSeconds() {
        val parked = WakeWordAudioRequest("okay_nabu", ByteString.EMPTY, 0.99f, 0.97f, parkedAtMs = 1_000L)
        assertTrue(parked.isFresh(1_000L))
        assertTrue(parked.isFresh(4_000L))
        assertTrue(!parked.isFresh(4_001L))
        assertTrue(!parked.isFresh(999L))
    }
}
