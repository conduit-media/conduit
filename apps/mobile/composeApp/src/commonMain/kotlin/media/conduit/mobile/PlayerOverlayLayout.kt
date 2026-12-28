package media.conduit.mobile

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

internal const val COMPACT_PLAYER_ACTION_BOTTOM_PADDING_DP = 132
internal const val TABLET_PLAYER_ACTION_BOTTOM_PADDING_DP = 132
internal const val PLAYER_ACTION_BOTTOM_PADDING_DP = 102
internal const val PLAYER_CONTROLS_BOTTOM_PADDING_DP = 14

internal data class CompactPlayerInsets(val horizontal: Dp, val bottom: Dp, val headerHorizontal: Dp)

@Composable
internal fun compactPlayerLandscapeInsets(enabled: Boolean): CompactPlayerInsets? {
    if (!enabled) return null
    val window = LocalWindowInfo.current.containerSize
    if (window.width <= window.height) return null
    val safe = WindowInsets.safeDrawing
    return with(LocalDensity.current) {
        // Use the same margin on both sides even when the display cutout is one-sided.
        val safeHorizontal = maxOf(
            safe.getLeft(this, LayoutDirection.Ltr),
            safe.getRight(this, LayoutDirection.Ltr),
        ).toDp()
        val width = window.width.toDp()
        CompactPlayerInsets(
            horizontal = maxOf((width * .075f).coerceIn(24.dp, 72.dp), safeHorizontal),
            bottom = maxOf(26.dp, safe.getBottom(this).toDp()),
            headerHorizontal = maxOf((width * .045f).coerceIn(18.dp, 44.dp), safeHorizontal),
        )
    }
}

/** Keeps action prompts in the slot above the transport controls. */
internal fun playerActionBottomPaddingDp(
    controlsVisible: Boolean,
    compactUpNext: Boolean,
    isTablet: Boolean = false,
): Int = when {
    compactUpNext -> COMPACT_PLAYER_ACTION_BOTTOM_PADDING_DP
    isTablet -> TABLET_PLAYER_ACTION_BOTTOM_PADDING_DP
    else -> PLAYER_ACTION_BOTTOM_PADDING_DP
}
