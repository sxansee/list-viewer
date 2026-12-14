package app.fileviewer

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// The two parts that the players have in common and that give them their look: the seek bar and the big button. The player of the whole screen
// (NowPlaying.kt) and the audio screen of the viewer (Media.kt) are built from them.

/**
 * The big round button of the players: "play" while the music is stopped, "pause" while it plays. It is filled with the gradient of the theme and
 * has a soft glow of its colour, it gives a little under the finger and springs back, and the sign on it fades from one to the other.
 */
@Composable
fun PlayPauseButton(showPlay: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 72.dp) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.9f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "play-press"
    )
    val playText = stringResource(R.string.audio_play)
    val pauseText = stringResource(R.string.audio_pause)
    val glow = MaterialTheme.colorScheme.primary
    Box(
        modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(10.dp, CircleShape, ambientColor = glow, spotColor = glow)
            .background(themeGradient())
            .clickable(
                interactionSource = source,
                indication = null,
                onClickLabel = if (showPlay) playText else pauseText,
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Crossfade(targetState = showPlay, animationSpec = tween(160), label = "play-sign") { play ->
            Ico(
                if (play) R.drawable.ic_play else R.drawable.ic_pause,
                if (play) playText else pauseText,
                Modifier.size(size / 2),
                Color.White
            )
        }
    }
}

/**
 * The seek bar of the players: a thick round track filled with the gradient of the theme as far as the song has gone, and a round handle with a soft glow
 * that swells while it is held. A tap on the bar jumps to the place; dragging moves the handle, and the place is given up ([onFinish]) when the finger
 * lets go. [value] is how far the song has gone, from 0 to 1; [onChange] is told where the finger is. Without [enabled] (the length is not known)
 * the bar is only drawn.
 */
@Composable
fun SeekBar(
    value: Float,
    enabled: Boolean,
    dragging: Boolean,
    onChange: (Float) -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier
) {
    val gradient = themeGradient()
    val scheme = MaterialTheme.colorScheme
    val track = scheme.onSurface.copy(alpha = 0.14f)
    val glow = scheme.primary
    val handle by animateDpAsState(
        targetValue = if (dragging) 24.dp else 16.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "seek-handle"
    )
    var width by remember { mutableFloatStateOf(1f) }
    // The gestures below are set up once; they call whatever the screen gave last.
    val change by rememberUpdatedState(onChange)
    val finish by rememberUpdatedState(onFinish)
    Box(
        modifier
            .fillMaxWidth()
            .height(40.dp)
            .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(value.coerceIn(0f, 1f), 0f..1f)
                setProgress { target ->
                    change(target.coerceIn(0f, 1f))
                    finish()
                    true
                }
            }
            .pointerInput(enabled) {
                if (enabled) {
                    detectTapGestures { at ->
                        change((at.x / width).coerceIn(0f, 1f))
                        finish()
                    }
                }
            }
            .pointerInput(enabled) {
                if (enabled) {
                    detectHorizontalDragGestures(
                        onDragStart = { at -> change((at.x / width).coerceIn(0f, 1f)) },
                        onDragEnd = { finish() },
                        onDragCancel = { finish() },
                        onHorizontalDrag = { moved, _ ->
                            moved.consume()
                            change((moved.position.x / width).coerceIn(0f, 1f))
                        }
                    )
                }
            }
            .drawBehind {
                val thickness = 6.dp.toPx()
                val top = (size.height - thickness) / 2f
                val corner = CornerRadius(thickness / 2f, thickness / 2f)
                drawRoundRect(track, Offset(0f, top), Size(size.width, thickness), corner)
                if (!enabled) return@drawBehind
                val reach = size.width * value.coerceIn(0f, 1f)
                if (reach > 0f) {
                    drawRoundRect(gradient, Offset(0f, top), Size(maxOf(reach, thickness), thickness), corner)
                }
                val radius = handle.toPx() / 2f
                val centre = Offset(reach.coerceIn(radius, maxOf(radius, size.width - radius)), size.height / 2f)
                drawCircle(glow.copy(alpha = if (dragging) 0.30f else 0.18f), radius * 1.9f, centre)
                drawCircle(Color.White, radius, centre)
                drawCircle(glow, radius * 0.5f, centre)
            }
    )
}
