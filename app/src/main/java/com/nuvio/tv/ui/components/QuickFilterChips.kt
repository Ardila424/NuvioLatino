package com.nuvio.tv.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.FilterChip
import androidx.tv.material3.FilterChipDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.streams.NativeStreamBadgeDetector
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.screens.stream.StreamQuickFilter
import com.nuvio.tv.ui.theme.NuvioTheme

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

/**
 * Counts for [LATINO_VERIFIED, SPANISH, REMUX, UHD_4K, probed]. "probed" only covers streams whose
 * file was actually read, so the Latino chip does not imply every source was checked.
 */
internal fun computeQuickFilterCounts(streams: List<Stream>): List<Int> {
    var verifiedLatino = 0
    var spanish = 0
    var remux = 0
    var uhd = 0
    var probed = 0
    for (stream in streams) {
        if (stream.hasVerifiedLatinoBadge()) verifiedLatino++
        if (NativeStreamBadgeDetector.isSpanishOrLatino(stream)) spanish++
        if (NativeStreamBadgeDetector.isRemux(stream)) remux++
        if (NativeStreamBadgeDetector.is4K(stream)) uhd++
        if (stream.badges.any {
                (it.name.contains("LATINO (Verificado)") && it.tagStyle != "latino-name") ||
                    it.name.startsWith("🚫 Sin Latino")
            }
        ) probed++
    }
    return listOf(verifiedLatino, spanish, remux, uhd, probed)
}

data class QuickFilterOption(
    val filter: StreamQuickFilter,
    val icon: String,
    val labelRes: Int,
    val count: Int
)

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun QuickFilterChips(
    allStreams: List<Stream>,
    selectedFilter: StreamQuickFilter,
    onFilterSelected: (StreamQuickFilter) -> Unit,
    showLatinoFilters: Boolean = true,
    externalFocusRequesters: List<FocusRequester>? = null,
    onUpKey: (() -> Unit)? = null,
    onDownKey: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var filterCounts by remember {
        mutableStateOf(List(5) { 0 })
    }

    // Addons and probe badges update the list in bursts (hundreds of streams on a slow TV CPU).
    // Restarting the count on every change (LaunchedEffect(allStreams)) cancelled each pass before
    // it finished, so the chips stayed at 0 until the list stopped changing. Instead, let every pass
    // finish and always continue with the latest list (conflate), throttled to ~4 updates/s.
    val latestStreams by rememberUpdatedState(allStreams)
    LaunchedEffect(Unit) {
        snapshotFlow { latestStreams }
            .conflate()
            .collect { streams ->
                if (streams.isEmpty()) {
                    filterCounts = List(5) { 0 }
                    return@collect
                }
                filterCounts = withContext(Dispatchers.Default) { computeQuickFilterCounts(streams) }
                delay(250)
            }
    }

    val options = remember(allStreams.size, filterCounts, showLatinoFilters) {
        buildList {
            add(QuickFilterOption(StreamQuickFilter.ALL, "", R.string.stream_filter_all, allStreams.size))
            if (showLatinoFilters) {
                add(
                    QuickFilterOption(
                        StreamQuickFilter.LATINO_VERIFIED,
                        "🇲🇽 ",
                        R.string.stream_filter_latino_verified,
                        filterCounts.getOrElse(0) { 0 }
                    )
                )
                add(
                    QuickFilterOption(
                        StreamQuickFilter.SPANISH,
                        "🌎 ",
                        R.string.stream_filter_spanish,
                        filterCounts.getOrElse(1) { 0 }
                    )
                )
            }
            add(
                QuickFilterOption(
                    StreamQuickFilter.REMUX,
                    "💎 ",
                    R.string.stream_filter_remux,
                    filterCounts.getOrElse(2) { 0 }
                )
            )
            add(
                QuickFilterOption(
                    StreamQuickFilter.UHD_4K,
                    "📺 ",
                    R.string.stream_filter_4k,
                    filterCounts.getOrElse(3) { 0 }
                )
            )
        }
    }

    val internalRequesters = remember { List(5) { FocusRequester() } }
    val focusRequesters = externalFocusRequesters ?: internalRequesters
    val listState = rememberLazyListState()

    // Keep the selected chip fully visible: the row used to restore a stale
    // scroll offset that left the first/last chip clipped against the edge.
    LaunchedEffect(selectedFilter, options.size) {
        val index = options.indexOfFirst { it.filter == selectedFilter }
            .takeIf { it >= 0 }
            ?: 0
        listState.animateScrollToItem(index.coerceIn(0, options.lastIndex))
    }

    LazyRow(
        state = listState,
        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs),
        contentPadding = PaddingValues(horizontal = NuvioTheme.spacing.sm, vertical = NuvioTheme.spacing.xxs),
        modifier = modifier
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    Key.DirectionUp -> {
                        if (onUpKey != null) {
                            onUpKey()
                            true
                        } else false
                    }
                    Key.DirectionDown -> {
                        if (onDownKey != null) {
                            onDownKey()
                            true
                        } else false
                    }
                    else -> false
                }
            }
    ) {
        itemsIndexed(options) { index, option ->
            val isSelected = selectedFilter == option.filter
            val labelText = stringResource(option.labelRes)
            val displayText = "${option.icon}$labelText (${option.count})"

            var isFocused by remember { mutableStateOf(false) }
            val textColor = when {
                isFocused || isSelected -> NuvioTheme.colors.OnSecondary
                option.count == 0 -> NuvioTheme.colors.TextSecondary.copy(alpha = 0.5f)
                else -> NuvioTheme.colors.TextSecondary
            }

            FilterChip(
                selected = isSelected,
                onClick = { onFilterSelected(option.filter) },
                modifier = Modifier
                    .focusRequester(focusRequesters.getOrElse(option.filter.ordinal) { FocusRequester() })
                    .height(28.dp)
                    .onFocusChanged { isFocused = it.isFocused }
                    .onKeyEvent { event ->
                        // Left/right selects the neighbouring filter straight away, so the
                        // user does not need OK. The target is never the active filter, so
                        // this cannot toggle back to ALL.
                        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                        val step = when (event.key) {
                            Key.DirectionLeft -> -1
                            Key.DirectionRight -> 1
                            else -> return@onKeyEvent false
                        }
                        val target = options.getOrNull(index + step) ?: return@onKeyEvent false
                        onFilterSelected(target.filter)
                        focusRequesters.getOrNull(target.filter.ordinal)?.requestFocus()
                        true
                    },
                colors = FilterChipDefaults.colors(
                    containerColor = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.10f),
                    focusedContainerColor = NuvioTheme.colors.Secondary,
                    selectedContainerColor = NuvioTheme.colors.Secondary,
                    focusedSelectedContainerColor = NuvioTheme.colors.Secondary,
                    contentColor = textColor,
                    focusedContentColor = textColor,
                    selectedContentColor = textColor,
                    focusedSelectedContentColor = textColor
                ),
                border = FilterChipDefaults.border(
                    border = Border(
                        border = BorderStroke(
                            NuvioTheme.spacing.hairline,
                            androidx.compose.ui.graphics.Color.White.copy(alpha = 0.18f)
                        ),
                        shape = RoundedCornerShape(16.dp)
                    ),
                    focusedBorder = Border(
                        border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                        shape = RoundedCornerShape(16.dp)
                    ),
                    selectedBorder = Border(
                        border = BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Primary),
                        shape = RoundedCornerShape(16.dp)
                    ),
                    focusedSelectedBorder = Border(
                        border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                        shape = RoundedCornerShape(16.dp)
                    )
                ),
                shape = FilterChipDefaults.shape(shape = RoundedCornerShape(16.dp))
            ) {
                Text(
                    text = displayText,
                    style = MaterialTheme.typography.labelSmall,
                    color = textColor
                )
            }
        }
    }
}
