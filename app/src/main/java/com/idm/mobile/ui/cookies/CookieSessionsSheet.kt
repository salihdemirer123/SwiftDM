package com.idm.mobile.ui.cookies

import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Cookie
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.idm.mobile.cookies.CookieBridgeManager
import com.idm.mobile.cookies.SocialPlatform
import com.idm.mobile.ui.i18n.LocalAppStrings
import kotlinx.coroutines.launch

private val ActiveGreen = Color(0xFF22C55E)
private val InactiveDot = Color(0xFF64748B)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CookieSessionsBottomSheet(
    onDismiss: () -> Unit,
    onOpenPlatformLogin: (SocialPlatform) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val strings = LocalAppStrings.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val statuses by CookieBridgeManager.sessionStatuses.collectAsState()
    var isRefreshing by remember { mutableStateOf(true) }
    var clearingPlatform by remember { mutableStateOf<SocialPlatform?>(null) }

    LaunchedEffect(Unit) {
        isRefreshing = true
        CookieBridgeManager.refreshAllSessionStatuses(context)
        isRefreshing = false
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch {
                    isRefreshing = true
                    CookieBridgeManager.refreshAllSessionStatuses(context)
                    isRefreshing = false
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Cookie,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(26.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = strings.sessionsTitle,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (isRefreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = strings.sessionsSubtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(thickness = 0.5.dp)
            Spacer(modifier = Modifier.height(14.dp))

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SocialPlatform.entries.forEach { platform ->
                    val loggedIn = statuses[platform] == true
                    val isClearing = clearingPlatform == platform

                    PlatformSessionCard(
                        platform = platform,
                        isLoggedIn = loggedIn,
                        isClearing = isClearing,
                        onCardClick = {
                            onDismiss()
                            onOpenPlatformLogin(platform)
                        },
                        onClearClick = {
                            if (clearingPlatform != null) return@PlatformSessionCard
                            clearingPlatform = platform
                            scope.launch {
                                CookieBridgeManager.clearPlatformCookies(context, platform)
                                clearingPlatform = null
                                Toast.makeText(
                                    context,
                                    strings.sessionClearedToast(platform.displayName),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun PlatformSessionCard(
    platform: SocialPlatform,
    isLoggedIn: Boolean,
    isClearing: Boolean,
    onCardClick: () -> Unit,
    onClearClick: () -> Unit
) {
    val strings = LocalAppStrings.current

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onCardClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PlatformBrandLogo(
                platform = platform,
                modifier = Modifier.size(44.dp)
            )

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = platform.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(3.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier.size(10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isLoggedIn) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(ActiveGreen.copy(alpha = 0.28f))
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(6.5.dp)
                                .clip(CircleShape)
                                .background(if (isLoggedIn) ActiveGreen else InactiveDot.copy(alpha = 0.65f))
                        )
                    }
                    Text(
                        text = if (isLoggedIn) strings.signedIn else strings.notSignedIn,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (isLoggedIn) FontWeight.Medium else FontWeight.Normal,
                        color = if (isLoggedIn) ActiveGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            OutlinedButton(
                onClick = onClearClick,
                enabled = isLoggedIn && !isClearing,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                shape = RoundedCornerShape(10.dp)
            ) {
                if (isClearing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Logout,
                        contentDescription = strings.logoutClear,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = strings.logoutClear,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }
    }
}

@Composable
fun PlatformBrandLogo(
    platform: SocialPlatform,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier.clip(shape),
        contentAlignment = Alignment.Center
    ) {
        when (platform) {
            SocialPlatform.TIKTOK -> {
                Canvas(modifier = Modifier.matchParentSize()) {
                    drawRect(Color(0xFF0E0F12))
                    val w = size.width
                    val h = size.height

                    fun drawMusicNote(dx: Float, dy: Float, color: Color) {
                        val stroke = Stroke(width = w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                        val notePath = Path().apply {
                            // Stem + top flag curving right
                            moveTo(w * 0.56f + dx, h * 0.23f + dy)
                            lineTo(w * 0.56f + dx, h * 0.64f + dy)
                            // Bottom loop curving left
                            cubicTo(
                                w * 0.56f + dx, h * 0.78f + dy,
                                w * 0.31f + dx, h * 0.79f + dy,
                                w * 0.31f + dx, h * 0.64f + dy
                            )
                            cubicTo(
                                w * 0.31f + dx, h * 0.52f + dy,
                                w * 0.44f + dx, h * 0.50f + dy,
                                w * 0.49f + dx, h * 0.53f + dy
                            )
                        }
                        drawPath(notePath, color = color, style = stroke)

                        val flagPath = Path().apply {
                            moveTo(w * 0.56f + dx, h * 0.25f + dy)
                            cubicTo(
                                w * 0.58f + dx, h * 0.37f + dy,
                                w * 0.68f + dx, h * 0.41f + dy,
                                w * 0.75f + dx, h * 0.41f + dy
                            )
                        }
                        drawPath(flagPath, color = color, style = stroke)
                    }

                    // Signature TikTok cyan + pink chromatic offset + white core
                    drawMusicNote(-w * 0.035f, -h * 0.025f, Color(0xFF25F4EE))
                    drawMusicNote(w * 0.035f, h * 0.025f, Color(0xFFFE2C55))
                    drawMusicNote(0f, 0f, Color.White)
                }
            }

            SocialPlatform.INSTAGRAM -> {
                Canvas(modifier = Modifier.matchParentSize()) {
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color(0xFFF58529),
                                Color(0xFFDD2A7B),
                                Color(0xFF8134AF),
                                Color(0xFF515BD4)
                            ),
                            start = Offset(0f, size.height),
                            end = Offset(size.width, 0f)
                        )
                    )
                    val w = size.width
                    val h = size.height
                    val strokeW = w * 0.075f
                    drawRoundRect(
                        color = Color.White,
                        topLeft = Offset(w * 0.22f, h * 0.22f),
                        size = Size(w * 0.56f, h * 0.56f),
                        cornerRadius = CornerRadius(w * 0.16f, w * 0.16f),
                        style = Stroke(width = strokeW)
                    )
                    drawCircle(
                        color = Color.White,
                        radius = w * 0.145f,
                        center = Offset(w * 0.5f, h * 0.5f),
                        style = Stroke(width = strokeW)
                    )
                    drawCircle(
                        color = Color.White,
                        radius = w * 0.042f,
                        center = Offset(w * 0.66f, h * 0.34f)
                    )
                }
            }

            SocialPlatform.X_TWITTER -> {
                Canvas(modifier = Modifier.matchParentSize()) {
                    drawRect(Color(0xFF0A0A0D))
                    val w = size.width
                    val h = size.height
                    // Crisp X geometric glyph
                    val heavy = Path().apply {
                        moveTo(w * 0.24f, h * 0.22f)
                        lineTo(w * 0.38f, h * 0.22f)
                        lineTo(w * 0.76f, h * 0.78f)
                        lineTo(w * 0.62f, h * 0.78f)
                        close()
                    }
                    drawPath(heavy, color = Color.White)
                    drawLine(
                        color = Color.White,
                        start = Offset(w * 0.73f, h * 0.23f),
                        end = Offset(w * 0.26f, h * 0.77f),
                        strokeWidth = w * 0.075f,
                        cap = StrokeCap.Square
                    )
                }
            }

            SocialPlatform.YOUTUBE -> {
                Canvas(modifier = Modifier.matchParentSize()) {
                    drawRect(Color(0xFFFF0033))
                    val w = size.width
                    val h = size.height
                    val playPath = Path().apply {
                        moveTo(w * 0.39f, h * 0.30f)
                        lineTo(w * 0.71f, h * 0.50f)
                        lineTo(w * 0.39f, h * 0.70f)
                        close()
                    }
                    drawPath(playPath, color = Color.White)
                }
            }
        }
    }
}
