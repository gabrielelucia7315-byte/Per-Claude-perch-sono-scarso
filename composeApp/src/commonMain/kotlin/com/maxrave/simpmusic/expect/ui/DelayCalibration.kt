package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable

/** What a calibration found: see [DelayCalibration]. */
sealed interface CalibrationOutcome {
    /** The other device's sound reaches this one [ms] later than this device's own would (negative = sooner). */
    data class Lag(
        val ms: Long,
    ) : CalibrationOutcome

    data object NoPermission : CalibrationOutcome

    /** This device must be playing along for there to be something to compare with. */
    data object NotPlaying : CalibrationOutcome

    /** Too quiet, too noisy, or the music has too little rhythm to tell. */
    data object Unsure : CalibrationOutcome
}

/**
 * SimpMusic Connect's delay calibration: with this device muted, its microphone listens to the
 * other device of the group for a few seconds and compares what it hears with what this device
 * was about to play at the same moment.
 */
class DelayCalibration(
    val measure: suspend () -> CalibrationOutcome,
)

/** Null where there is no microphone to listen with (desktop, iOS). */
@Composable
expect fun rememberDelayCalibration(): DelayCalibration?
