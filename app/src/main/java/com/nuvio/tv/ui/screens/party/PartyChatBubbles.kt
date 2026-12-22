package com.nuvio.tv.ui.screens.party

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.party.PartyChatMessage
import com.nuvio.tv.core.party.PartyMember
import com.nuvio.tv.core.util.firstGraphemeOrNull

data class PartyChatBubbleEntry(
    val message: PartyChatMessage,
    val visible: Boolean = true,
)

internal const val PARTY_CHAT_MAX_BUBBLES = 3
internal const val PARTY_CHAT_BUBBLE_MS = 7_000L
internal const val PARTY_CHAT_BUBBLE_EXIT_MS = 240L

@Composable
fun PartyChatBubbles(
    bubbles: List<PartyChatBubbleEntry>,
    selfMemberId: String?,
    members: List<PartyMember>,
    modifier: Modifier = Modifier,
) {
    if (bubbles.isEmpty()) return
    Column(
        modifier = modifier.widthIn(max = 420.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
        horizontalAlignment = Alignment.Start,
    ) {
        bubbles.forEach { entry ->
            key(entry.message.id) {
                val transitionState = remember {
                    MutableTransitionState(false).apply { targetState = entry.visible }
                }
                LaunchedEffect(entry.visible) {
                    transitionState.targetState = entry.visible
                }
                AnimatedVisibility(
                    visibleState = transitionState,
                    enter = fadeIn(tween(220)) + slideInVertically(tween(240)) { it / 2 },
                    exit = fadeOut(tween(PARTY_CHAT_BUBBLE_EXIT_MS.toInt())) +
                        slideOutVertically(tween(PARTY_CHAT_BUBBLE_EXIT_MS.toInt())) { -it / 4 },
                ) {
                    val memberColor = members.firstOrNull { it.id == entry.message.memberId }?.avatarColor
                    val displayName = if (entry.message.memberId == selfMemberId) {
                        stringResource(R.string.party_you)
                    } else {
                        entry.message.name
                    }
                    PartyChatBubble(
                        memberId = entry.message.memberId,
                        avatarColorHex = memberColor,
                        initialSource = entry.message.name.ifBlank { displayName },
                        displayName = displayName,
                        text = entry.message.text,
                    )
                }
            }
        }
    }
}

@Composable
private fun PartyChatBubble(
    memberId: String,
    avatarColorHex: String?,
    initialSource: String,
    displayName: String,
    text: String,
) {
    val circleColor = remember(memberId, avatarColorHex) {
        resolveStableMemberColor(memberId, avatarColorHex)
    }
    val initial = remember(initialSource) {
        initialSource.firstGraphemeOrNull()?.uppercase() ?: "?"
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color.Black.copy(alpha = 0.72f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(circleColor),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initial,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 1,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = displayName,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.94f),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun resolveStableMemberColor(memberId: String, avatarColorHex: String?): Color {
    if (!avatarColorHex.isNullOrBlank()) {
        val parsed = runCatching { Color(android.graphics.Color.parseColor(avatarColorHex)) }.getOrNull()
        if (parsed != null) return parsed
    }
    val index = (memberId.hashCode() and 0x7FFFFFFF) % BUBBLE_PALETTE.size
    return BUBBLE_PALETTE[index]
}

private val BUBBLE_PALETTE = listOf(
    Color(0xFF3B82F6),
    Color(0xFF10B981),
    Color(0xFFF59E0B),
    Color(0xFFEC4899),
    Color(0xFF8B5CF6),
    Color(0xFF06B6D4),
    Color(0xFFEF4444),
    Color(0xFF84CC16),
)
