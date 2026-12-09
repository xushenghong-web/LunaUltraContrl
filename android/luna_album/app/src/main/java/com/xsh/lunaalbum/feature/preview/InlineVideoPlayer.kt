// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.feature.preview

import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.xsh.lunaalbum.R
import com.xsh.lunaalbum.core.log.L
import com.xsh.lunaalbum.core.media.CameraFile
import com.xsh.lunaalbum.core.ui.TestTags
import com.xsh.lunaalbum.core.ui.theme.OnPrimary
import com.xsh.lunaalbum.core.ui.theme.Primary
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * Inline Media3 ExoPlayer video viewer with custom dark-camera control bar
 * (FR-011 P3).
 *
 * Source priority (R1.4 consensus):
 * 1. Local MediaStore URI when already downloaded (`LOCAL`).
 * 2. Camera 720p `.lrv` proxy over HTTP (`PROXY_720P`) for instant startup.
 * 3. Automatic seamless fallback to raw `.mp4` (`CAMERA_RAW`) if proxy fails.
 */
@Composable
internal fun InlineVideoPlayer(
    file: CameraFile,
    localUri: Uri?,
    isActivePage: Boolean,
    isMock: Boolean,
    poster: Bitmap?,
    onStreamKindChange: (VideoStreamKind) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (isMock) {
        MockVideoPlayer(file, localUri, poster, onStreamKindChange, modifier)
        return
    }
    RealVideoPlayer(file, localUri, isActivePage, poster, onStreamKindChange, modifier)
}

@Composable
private fun RealVideoPlayer(
    file: CameraFile,
    localUri: Uri?,
    isActivePage: Boolean,
    poster: Bitmap?,
    onStreamKindChange: (VideoStreamKind) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val reportStreamKind by rememberUpdatedState(onStreamKindChange)
    val state = remember(file.id, localUri) { PlaybackHolder() }
    val (targetUri, streamKind) = remember(file.id, localUri, state.fellBackToRaw) {
        resolveVideoSource(file, localUri, state.fellBackToRaw)
    }

    LaunchedEffect(streamKind) { reportStreamKind(streamKind) }

    val player = remember(file.id) { ExoPlayer.Builder(context).build() }
    BindExoPlayerSource(
        player = player,
        targetUri = targetUri,
        streamKind = streamKind,
        fileId = file.id,
        isActivePage = isActivePage,
        state = state,
    )
    ManagePlayerLifecycle(
        player = player,
        isActivePage = isActivePage,
        failed = state.failed,
        onTick = { pos, dur ->
            state.positionMs = pos
            if (dur > 0L) state.durationMs = dur
        },
    )

    Column(modifier.fillMaxSize()) {
        VideoSurfaceStage(
            player = player,
            fileId = file.id,
            poster = poster,
            hasFirstFrame = state.hasFirstFrame,
            isBuffering = state.isBuffering,
            failed = state.failed,
            modifier = Modifier
                .weight(WEIGHT_FILL)
                .fillMaxWidth(),
        )
        VideoControlBar(
            isPlaying = state.isPlaying,
            positionMs = state.positionMs,
            durationMs = state.durationMs,
            fallbackDurationLabel = file.duration,
            onTogglePlay = { togglePlayback(player) },
            onSeekRatio = { ratio -> state.positionMs = seekPlayer(player, state.durationMs, ratio) },
        )
    }
}

private class PlaybackHolder {
    var fellBackToRaw by mutableStateOf(false)
    var isPlaying by mutableStateOf(false)
    var isBuffering by mutableStateOf(true)
    var hasFirstFrame by mutableStateOf(false)
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
    var failed by mutableStateOf(false)
}

private fun resolveVideoSource(
    file: CameraFile,
    localUri: Uri?,
    fellBackToRaw: Boolean,
): Pair<Uri, VideoStreamKind> = when {
    localUri != null -> localUri to VideoStreamKind.LOCAL
    !fellBackToRaw && file.proxyHttpUrl() != null ->
        Uri.parse(file.proxyHttpUrl()) to VideoStreamKind.PROXY_720P
    else -> Uri.parse(file.httpUrl()) to VideoStreamKind.CAMERA_RAW
}

@Composable
private fun ManagePlayerLifecycle(
    player: ExoPlayer,
    isActivePage: Boolean,
    failed: Boolean,
    onTick: (Long, Long) -> Unit,
) {
    val cbTick by rememberUpdatedState(onTick)
    DisposableEffect(player) { onDispose { player.release() } }
    LaunchedEffect(isActivePage) {
        if (!isActivePage) player.pause() else if (!failed) player.play()
    }
    LaunchedEffect(player, isActivePage) {
        while (isActive && isActivePage) {
            cbTick(player.currentPosition.coerceAtLeast(0L), player.duration)
            delay(POLL_MS)
        }
    }
}

@Composable
private fun BindExoPlayerSource(
    player: ExoPlayer,
    targetUri: Uri,
    streamKind: VideoStreamKind,
    fileId: String,
    isActivePage: Boolean,
    state: PlaybackHolder,
) {
    DisposableEffect(player, targetUri) {
        state.isBuffering = true
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                state.isPlaying = playing
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                state.isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    state.durationMs = player.duration.coerceAtLeast(0L)
                }
            }

            override fun onRenderedFirstFrame() {
                state.hasFirstFrame = true
                state.isBuffering = false
            }

            override fun onPlayerError(error: PlaybackException) {
                L.w(TAG, "playback error (${streamKind.name}) for $fileId: ${error.message}")
                if (streamKind == VideoStreamKind.PROXY_720P && !state.fellBackToRaw) {
                    L.i(TAG, "falling back to raw MP4 for $fileId")
                    state.fellBackToRaw = true
                } else {
                    state.isBuffering = false
                    state.failed = true
                }
            }
        }
        player.addListener(listener)
        player.setMediaItem(MediaItem.fromUri(targetUri))
        player.prepare()
        player.playWhenReady = isActivePage
        onDispose { player.removeListener(listener) }
    }
}

@Composable
private fun VideoSurfaceStage(
    player: ExoPlayer,
    fileId: String,
    poster: Bitmap?,
    hasFirstFrame: Boolean,
    isBuffering: Boolean,
    failed: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(contentAlignment = Alignment.Center, modifier = modifier) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    this.player = player
                }
            },
            update = { view -> view.player = player },
            modifier = Modifier.fillMaxSize(),
        )
        if (!hasFirstFrame && poster != null) {
            Image(
                bitmap = poster.asImageBitmap(),
                contentDescription = fileId,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (isBuffering && !failed) CircularProgressIndicator(color = Primary)
        if (failed) {
            Text(
                text = stringResource(R.string.preview_load_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun togglePlayback(player: ExoPlayer) {
    if (player.isPlaying) {
        player.pause()
    } else {
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
        player.play()
    }
}

private fun seekPlayer(player: ExoPlayer, cachedDurationMs: Long, ratio: Float): Long {
    val dur = player.duration.coerceAtLeast(cachedDurationMs)
    if (dur <= 0L) return 0L
    val target = (dur * ratio).toLong().coerceIn(0L, dur)
    player.seekTo(target)
    return target
}

@Composable
private fun MockVideoPlayer(
    file: CameraFile,
    localUri: Uri?,
    poster: Bitmap?,
    onStreamKindChange: (VideoStreamKind) -> Unit,
    modifier: Modifier = Modifier,
) {
    val reportStreamKind by rememberUpdatedState(onStreamKindChange)
    var playing by remember(file.id) { mutableStateOf(true) }
    var positionMs by remember(file.id) { mutableLongStateOf(MOCK_INITIAL_POS_MS) }
    val totalMs = MOCK_TOTAL_MS
    LaunchedEffect(localUri) {
        reportStreamKind(if (localUri != null) VideoStreamKind.LOCAL else VideoStreamKind.PROXY_720P)
    }
    Column(modifier.fillMaxSize()) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .weight(WEIGHT_FILL)
                .fillMaxWidth(),
        ) {
            if (poster != null) {
                Image(
                    bitmap = poster.asImageBitmap(),
                    contentDescription = file.id,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        VideoControlBar(
            isPlaying = playing,
            positionMs = positionMs,
            durationMs = totalMs,
            fallbackDurationLabel = file.duration,
            onTogglePlay = { playing = !playing },
            onSeekRatio = { ratio -> positionMs = (totalMs * ratio).toLong() },
        )
    }
}

/** UI-SPEC pv-controls (R1.4): play/pause circle + time + 4dp thin-track dot slider + duration. */
@Composable
private fun VideoControlBar(
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    fallbackDurationLabel: String,
    onTogglePlay: () -> Unit,
    onSeekRatio: (Float) -> Unit,
) {
    val ratio = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
    val durText = if (durationMs > 0L) formatTimeMs(durationMs) else fallbackDurationLabel.ifEmpty { "00:00" }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .background(CONTROL_BAR_BG)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag(TestTags.PREVIEW_CONTROLS),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .background(Primary, CircleShape)
                .clickable(onClick = onTogglePlay)
                .testTag(TestTags.BTN_PLAY_TOGGLE),
        ) {
            Text(
                text = if (isPlaying) "❚❚" else "▶",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = OnPrimary,
            )
        }
        Text(
            text = formatTimeMs(positionMs),
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(TestTags.PREVIEW_CUR_TIME),
        )
        ThinDotSlider(
            ratio = ratio,
            onSeekRatio = onSeekRatio,
            modifier = Modifier
                .weight(WEIGHT_FILL)
                .testTag(TestTags.PREVIEW_SEEK),
        )
        Text(
            text = durText,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(TestTags.PREVIEW_DUR_TIME),
        )
    }
}

/** Spec-locked 4dp thin track + 14dp circular dot thumb (avoids M3 1.3+ thick bar drift). */
@Composable
private fun ThinDotSlider(
    ratio: Float,
    onSeekRatio: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var widthPx by remember { mutableLongStateOf(1L) }
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .height(24.dp)
            .onSizeChanged { widthPx = it.width.toLong().coerceAtLeast(1L) }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    onSeekRatio((offset.x / widthPx.toFloat()).coerceIn(0f, 1f))
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    onSeekRatio((change.position.x / widthPx.toFloat()).coerceIn(0f, 1f))
                }
            },
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(4.dp)
                .background(MaterialTheme.colorScheme.outline, RoundedCornerShape(2.dp)),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(ratio)
                    .height(4.dp)
                    .background(Primary, RoundedCornerShape(2.dp)),
            )
        }
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val knobX = (size.width * ratio).coerceIn(7.dp.toPx(), size.width - 7.dp.toPx())
            drawCircle(
                color = Primary,
                radius = 7.dp.toPx(),
                center = androidx.compose.ui.geometry.Offset(knobX, size.height / 2f),
            )
        }
    }
}

internal fun formatTimeMs(ms: Long): String {
    val totalSeconds = (ms / MS_PER_SEC).coerceAtLeast(0L)
    val mins = totalSeconds / SECS_PER_MIN
    val secs = totalSeconds % SECS_PER_MIN
    return "%02d:%02d".format(mins, secs)
}

private const val TAG = "InlineVideoPlayer"
private const val WEIGHT_FILL = 1f
private const val POLL_MS = 250L
private const val MS_PER_SEC = 1_000L
private const val SECS_PER_MIN = 60L
private const val MOCK_INITIAL_POS_MS = 12_000L
private const val MOCK_TOTAL_MS = 754_000L
private val CONTROL_BAR_BG = Color(0xE60E141B)
