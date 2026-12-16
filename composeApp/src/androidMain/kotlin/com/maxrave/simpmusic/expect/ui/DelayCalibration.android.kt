package com.maxrave.simpmusic.expect.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.repository.ConnectRepository
import com.maxrave.simpmusic.connect.DelayCalibrator
import kotlinx.coroutines.CompletableDeferred
import org.koin.compose.koinInject

private class PermissionWait {
    var pending: CompletableDeferred<Boolean>? = null
}

@Composable
actual fun rememberDelayCalibration(): DelayCalibration? {
    val context = LocalContext.current
    // The local player, never the UI's: the calibration compares what THIS device plays.
    val handler = koinInject<MediaPlayerHandler>()
    val connect = koinInject<ConnectRepository>()
    val wait = remember { PermissionWait() }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            wait.pending?.complete(granted)
            wait.pending = null
        }
    return remember(handler, connect) {
        DelayCalibration {
            val granted =
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED ||
                    CompletableDeferred<Boolean>()
                        .also {
                            wait.pending = it
                            launcher.launch(Manifest.permission.RECORD_AUDIO)
                        }.await()
            if (!granted) CalibrationOutcome.NoPermission else DelayCalibrator.measure(handler, connect)
        }
    }
}
