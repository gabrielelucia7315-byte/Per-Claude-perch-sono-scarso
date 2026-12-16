package com.maxrave.simpmusic.connect

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.repository.ConnectRepository
import com.maxrave.logger.Logger
import com.maxrave.media3.waveform.PlaybackEnergyTap
import com.maxrave.simpmusic.expect.ui.CalibrationOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

private const val TAG = "ConnectCalibration"

/**
 * Measures how far another device's sound trails this phone's, by ear.
 *
 * The phone keeps playing along with the group but muted. Its decoder still runs, so
 * [PlaybackEnergyTap] records the loudness of every 5 ms of the track by media time; meanwhile the
 * microphone records the room, where only the other device sounds. Both are reduced to the same
 * onset curve (how sharply the loudness rises, so the room's echo and the mic's colouring matter
 * little) and slid against each other: the shift that lines them up best is the lag.
 */
internal object DelayCalibrator {
    private const val RATE = 48_000
    private const val SLOT_MS = 5
    private const val SLOT_SAMPLES = RATE * SLOT_MS / 1000
    private const val RECORD_MS = 6_000
    private const val WARMUP_MS = 1_500L
    private const val MAX_LAG_SLOTS = 400 // ±2 s
    private const val MIN_CORRELATION = 0.18
    private const val MIN_PEAK_RATIO = 1.15

    suspend fun measure(
        handler: MediaPlayerHandler,
        connect: ConnectRepository,
    ): CalibrationOutcome {
        val player = handler.player
        val (mediaId, playing, volume) =
            withContext(Dispatchers.Main) { Triple(handler.nowPlaying.value?.mediaId, player.isPlaying, player.volume) }
        if (mediaId == null || !playing) return CalibrationOutcome.NotPlaying
        connect.holdSync(true)
        PlaybackEnergyTap.clear()
        PlaybackEnergyTap.enabled = true
        try {
            withContext(Dispatchers.Main) { player.volume = 0f }
            // The decoder runs ahead of the speaker: let the tap fill past what is heard now.
            delay(WARMUP_MS)
            return coroutineScope {
                // Where the (muted) player is against the monotonic clock, sampled while recording.
                val offsets = ArrayList<Double>()
                val sampler =
                    launch(Dispatchers.Main) {
                        while (isActive) {
                            if (player.isPlaying) offsets += player.currentPosition - System.nanoTime() / 1e6
                            delay(20)
                        }
                    }
                val recording = record()
                sampler.cancelAndJoin()
                val sameTrack = withContext(Dispatchers.Main) { handler.nowPlaying.value?.mediaId == mediaId }
                if (recording == null || offsets.size < 20 || !sameTrack) {
                    CalibrationOutcome.Unsure
                } else {
                    offsets.sort()
                    val positionOffsetMs = offsets[offsets.size / 2]
                    correlate(mediaId, recording, positionOffsetMs)
                }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main) { player.volume = volume }
            PlaybackEnergyTap.enabled = false
            connect.holdSync(false)
        }
    }

    private class Recording(
        val pcm: ShortArray,
        /** Monotonic ms at which frame 0 was captured. */
        val firstFrameMs: Double,
    )

    // The button asks for RECORD_AUDIO before it gets here.
    @SuppressLint("MissingPermission")
    private suspend fun record(): Recording? =
        withContext(Dispatchers.IO) {
            val format = AudioFormat.ENCODING_PCM_16BIT
            val channel = AudioFormat.CHANNEL_IN_MONO
            val bufferSize = AudioRecord.getMinBufferSize(RATE, channel, format).coerceAtLeast(RATE / 10)
            // Voice recognition: no automatic gain, which would flatten the very loudness changes compared.
            val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, channel, format, bufferSize)
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                return@withContext null
            }
            val pcm = ShortArray(RATE * RECORD_MS / 1000)
            var filled = 0
            var firstFrameMs = Double.NaN
            val stamp = AudioTimestamp()
            try {
                recorder.startRecording()
                while (filled < pcm.size && isActive) {
                    val read = recorder.read(pcm, filled, minOf(bufferSize / 2, pcm.size - filled))
                    if (read < 0) return@withContext null
                    filled += read
                    if (firstFrameMs.isNaN() &&
                        recorder.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS &&
                        stamp.framePosition > 0
                    ) {
                        firstFrameMs = stamp.nanoTime / 1e6 - stamp.framePosition * 1000.0 / RATE
                    }
                }
                if (firstFrameMs.isNaN()) {
                    // No timestamp: the last frame read was captured about now.
                    firstFrameMs = System.nanoTime() / 1e6 - filled * 1000.0 / RATE
                }
            } finally {
                runCatching { recorder.stop() }
                recorder.release()
            }
            if (filled < pcm.size / 2) null else Recording(pcm.copyOf(filled), firstFrameMs)
        }

    private fun correlate(
        mediaId: String,
        recording: Recording,
        positionOffsetMs: Double,
    ): CalibrationOutcome {
        val micSlots = recording.pcm.size / SLOT_SAMPLES
        val mic =
            DoubleArray(micSlots) { k ->
                var sum = 0.0
                val from = k * SLOT_SAMPLES
                for (i in from until from + SLOT_SAMPLES) {
                    val v = recording.pcm[i] / 32768.0
                    sum += v * v
                }
                sum / SLOT_SAMPLES
            }
        // Media slot this phone was at when mic slot 0 was captured (its centre).
        val baseSlot = ((recording.firstFrameMs + SLOT_MS / 2.0 + positionOffsetMs) / SLOT_MS).roundToLong()
        val firstRef = baseSlot - MAX_LAG_SLOTS - 1
        val reference = PlaybackEnergyTap.read(mediaId, firstRef, micSlots + 2 * MAX_LAG_SLOTS + 2)
        val micOnset = onsets(mic)
        val refOnset = onsets(DoubleArray(reference.size) { reference[it].toDouble() })
        val loud = mic.count { it > 1e-7 }
        if (loud < micSlots / 3) {
            Logger.w(TAG, "Too quiet to calibrate")
            return CalibrationOutcome.Unsure
        }
        // Mic slot k heard the media slot baseSlot + k - lag.
        val scores = DoubleArray(2 * MAX_LAG_SLOTS + 1) { Double.NaN }
        for (lag in -MAX_LAG_SLOTS..MAX_LAG_SLOTS) {
            var n = 0
            var sx = 0.0
            var sy = 0.0
            var sxx = 0.0
            var syy = 0.0
            var sxy = 0.0
            for (k in 1 until micSlots) {
                val r = (baseSlot + k - lag - firstRef).toInt()
                if (r < 1 || r >= refOnset.size) continue
                val x = micOnset[k]
                val y = refOnset[r]
                if (x.isNaN() || y.isNaN()) continue
                n++
                sx += x
                sy += y
                sxx += x * x
                syy += y * y
                sxy += x * y
            }
            if (n < micSlots / 2) continue
            val cov = sxy - sx * sy / n
            val vx = sxx - sx * sx / n
            val vy = syy - sy * sy / n
            if (vx > 0 && vy > 0) scores[lag + MAX_LAG_SLOTS] = cov / sqrt(vx * vy)
        }
        val best = scores.indices.filter { !scores[it].isNaN() }.maxByOrNull { scores[it] } ?: return CalibrationOutcome.Unsure
        val bestScore = scores[best]
        // The strongest peak elsewhere: a beat repeats, so a clear winner must stand out from it.
        val runnerUp =
            scores.indices
                .filter { kotlin.math.abs(it - best) > 8 && !scores[it].isNaN() }
                .maxOfOrNull { scores[it] } ?: 0.0
        Logger.i(TAG, "Best lag ${(best - MAX_LAG_SLOTS) * SLOT_MS} ms, r=$bestScore, runner-up $runnerUp")
        if (bestScore < MIN_CORRELATION || (runnerUp > 0 && bestScore / runnerUp < MIN_PEAK_RATIO)) return CalibrationOutcome.Unsure
        // A parabola through the peak and its neighbours places it between slots.
        val left = scores.getOrNull(best - 1)?.takeUnless { it.isNaN() }
        val right = scores.getOrNull(best + 1)?.takeUnless { it.isNaN() }
        val shift =
            if (left != null && right != null) {
                val denominator = left - 2 * bestScore + right
                if (denominator < 0) (0.5 * (left - right) / denominator).coerceIn(-0.5, 0.5) else 0.0
            } else {
                0.0
            }
        val lagMs = ((best - MAX_LAG_SLOTS + shift) * SLOT_MS).roundToInt().toLong()
        return CalibrationOutcome.Lag(lagMs)
    }

    /** How sharply the loudness rises from one slot to the next, in decibels; NaN where unknown. */
    private fun onsets(power: DoubleArray): DoubleArray =
        DoubleArray(power.size) { k ->
            if (k == 0) return@DoubleArray Double.NaN
            val a = power[k - 1]
            val b = power[k]
            if (a.isNaN() || b.isNaN()) Double.NaN else (10 * (log10(b + 1e-10) - log10(a + 1e-10))).coerceAtLeast(0.0)
        }
}
