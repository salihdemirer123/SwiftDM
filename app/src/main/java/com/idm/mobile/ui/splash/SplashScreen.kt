package com.idm.mobile.ui.splash

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.idm.mobile.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private val SplashBg = Color(0xFF0D0F12)
private val SplashGlowCyan = Color(0xFF00E5FF)
private val SplashGlowRed = Color(0xFFFF2E55)
private val ProgressTrackColor = Color(0xFF1D222A)
private val ProgressCyan = Color(0xFF00E5FF)
private val ProgressMid = Color(0xFF5D9BFF)
private val ProgressRed = Color(0xFFFF3358)

@Composable
fun SplashScreen(
    isPageReady: Boolean,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val contentAlpha = remember { Animatable(0f) }
    val contentScale = remember { Animatable(0.94f) }
    val barProgress = remember { Animatable(0f) }
    val latestPageReady by rememberUpdatedState(isPageReady)

    LaunchedEffect(Unit) {
        val entranceJob = launch {
            contentAlpha.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing)
            )
        }
        val scaleJob = launch {
            contentScale.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 620, easing = FastOutSlowInEasing)
            )
        }

        // Phase 1: Glide smoothly to 84% over 1.25s while GeckoView loads Google underneath
        barProgress.animateTo(
            targetValue = 0.84f,
            animationSpec = tween(
                durationMillis = 1250,
                easing = CubicBezierEasing(0.22f, 0.61f, 0.36f, 1.0f)
            )
        )

        // Phase 2: If Google hasn't painted yet (cold start / slower mobile data), creep gently
        // up to 95% until GeckoView reports First Contentful Paint / PageStop (hard cap 3.25s)
        if (!latestPageReady) {
            val creepJob = launch {
                barProgress.animateTo(
                    targetValue = 0.95f,
                    animationSpec = tween(durationMillis = 3250, easing = LinearEasing)
                )
            }
            withTimeoutOrNull(3250L) {
                snapshotFlow { latestPageReady }.first { it }
            }
            creepJob.cancel()
        }

        // Phase 3: Finish smoothly to 100% (~350ms if already ready -> ~1.6s total, ~240ms if waited)
        val finishDuration = if (barProgress.value <= 0.85f) 350 else 240
        barProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = finishDuration, easing = FastOutSlowInEasing)
        )

        entranceJob.join()
        scaleJob.join()
        delay(60)
        onFinished()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(SplashBg)
            .pointerInput(Unit) {
                // Consume all touches while splash is on screen
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent()
                    }
                }
            }
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Spacer(modifier = Modifier.height(24.dp))

            // Mascot with subtle cyan-red radial glow behind her
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .graphicsLayer {
                        alpha = contentAlpha.value
                        scaleX = contentScale.value
                        scaleY = contentScale.value
                    },
                contentAlignment = Alignment.Center
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                ) {
                    val centerX = size.width / 2f
                    val centerY = size.height * 0.48f
                    val glowRadius = size.minDimension * 0.62f

                    // Subtle cyan rim glow (left-shifted to harmonize with cyan hair highlights)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                SplashGlowCyan.copy(alpha = 0.16f),
                                SplashGlowCyan.copy(alpha = 0.05f),
                                Color.Transparent
                            ),
                            center = Offset(centerX - glowRadius * 0.24f, centerY - glowRadius * 0.06f),
                            radius = glowRadius
                        ),
                        radius = glowRadius,
                        center = Offset(centerX - glowRadius * 0.24f, centerY - glowRadius * 0.06f)
                    )

                    // Subtle crimson-red rim glow (right-shifted to harmonize with red hair highlights)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                SplashGlowRed.copy(alpha = 0.14f),
                                SplashGlowRed.copy(alpha = 0.04f),
                                Color.Transparent
                            ),
                            center = Offset(centerX + glowRadius * 0.24f, centerY - glowRadius * 0.04f),
                            radius = glowRadius
                        ),
                        radius = glowRadius,
                        center = Offset(centerX + glowRadius * 0.24f, centerY - glowRadius * 0.04f)
                    )
                }

                Image(
                    painter = painterResource(id = R.drawable.splash_mascot),
                    contentDescription = stringResource(id = R.string.app_full_name),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth(0.78f)
                        .height(340.dp)
                )
            }

            // Bottom area: Full app name directly above the thin gradient progress bar
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 44.dp)
                    .graphicsLayer {
                        alpha = contentAlpha.value
                        scaleX = 0.97f + (0.03f * contentAlpha.value)
                        scaleY = 0.97f + (0.03f * contentAlpha.value)
                    },
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = stringResource(id = R.string.app_full_name),
                    color = Color(0xFFF2F5F9),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(16.dp))

                Canvas(
                    modifier = Modifier
                        .widthIn(max = 260.dp)
                        .fillMaxWidth(0.72f)
                        .height(4.dp)
                        .clip(RoundedCornerShape(50))
                ) {
                    val corner = CornerRadius(size.height / 2f, size.height / 2f)
                    // Background track
                    drawRoundRect(
                        color = ProgressTrackColor,
                        size = size,
                        cornerRadius = corner
                    )

                    val fillWidth = (size.width * barProgress.value).coerceIn(0f, size.width)
                    if (fillWidth > 0.5f) {
                        drawRoundRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(ProgressCyan, ProgressMid, ProgressRed),
                                startX = 0f,
                                endX = size.width
                            ),
                            size = Size(fillWidth, size.height),
                            cornerRadius = corner
                        )
                    }
                }
            }
        }
    }
}
