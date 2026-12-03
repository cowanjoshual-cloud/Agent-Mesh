package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.ConnectionMode
import com.example.model.TailscaleLinkState
import com.example.model.TransportStatus
import com.example.ui.theme.LocalTokyoTokens

@Composable
fun TelemetryHeader(
    tailscaleLink: TailscaleLinkState,
    connectionMode: ConnectionMode,
    transportStatus: TransportStatus,
    voiceEnabled: Boolean,
    jarvisSpeaking: Boolean,
    onToggleVoice: () -> Unit,
    onTailscaleBadgeClick: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalTokyoTokens.current

    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, tokens.border)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onOpenSettings)
                    .padding(vertical = 4.dp)
            ) {
                Text(
                    text = "Hermes",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                val (statusLabel, statusColor, pulsing) = when (transportStatus) {
                    TransportStatus.CONNECTED -> Triple("Connected", tokens.online, false)
                    TransportStatus.HOSTING -> Triple("Hosting", tokens.online, false)
                    TransportStatus.CONNECTING -> Triple("Linking…", tokens.working, true)
                    TransportStatus.ERROR -> Triple("Tap to fix", tokens.offline, false)
                    TransportStatus.DISCONNECTED -> Triple(
                        if (connectionMode == ConnectionMode.PHONE_HUB) "Standby" else "Setup",
                        MaterialTheme.colorScheme.onSurfaceVariant,
                        false
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(statusColor.copy(alpha = 0.12f))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    AnimatedStatusDot(color = statusColor, pulsing = pulsing || jarvisSpeaking)
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (jarvisSpeaking) "Jarvis" else statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                IconButton(
                    onClick = onToggleVoice,
                    modifier = Modifier.testTag("toggle_voice_button")
                ) {
                    Icon(
                        imageVector = if (voiceEnabled) {
                            Icons.AutoMirrored.Filled.VolumeUp
                        } else {
                            Icons.AutoMirrored.Filled.VolumeOff
                        },
                        contentDescription = if (voiceEnabled) "Mute Jarvis voice" else "Enable Jarvis voice",
                        tint = if (voiceEnabled) MaterialTheme.colorScheme.secondary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                val tsLinked = tailscaleLink.isVpnActive
                val pillBg by animateColorAsState(
                    targetValue = if (tsLinked) tokens.online.copy(alpha = 0.14f)
                    else tokens.working.copy(alpha = 0.14f),
                    label = "tailscalePillBg"
                )
                val pillFg = if (tsLinked) tokens.online else tokens.working

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .testTag("tailscale_status_pill")
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(999.dp))
                        .background(pillBg)
                        .clickable(onClick = onTailscaleBadgeClick)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = if (tsLinked) Icons.Filled.VpnLock else Icons.Outlined.WarningAmber,
                        contentDescription = if (tsLinked) "Tailscale connected" else "Tailscale off",
                        tint = pillFg,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = if (tsLinked) "Tailscale" else "Tailscale Off",
                        style = MaterialTheme.typography.labelSmall,
                        color = pillFg,
                        maxLines = 1
                    )
                }

                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.testTag("open_settings_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Tune,
                        contentDescription = "Mesh & Jarvis settings",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
fun AnimatedStatusDot(
    color: Color,
    pulsing: Boolean,
    modifier: Modifier = Modifier
) {
    val alpha = if (pulsing) {
        val transition = rememberInfiniteTransition(label = "pulse")
        val animated by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(750),
                repeatMode = RepeatMode.Reverse
            ),
            label = "pulseAlpha"
        )
        animated
    } else {
        1f
    }

    Box(
        modifier = modifier
            .size(8.dp)
            .alpha(alpha)
            .clip(CircleShape)
            .background(color)
    )
}
