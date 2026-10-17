package chaynik.mizu.ui.components.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * Wraps a long-press callback so that it gives haptic feedback before
 * running. Returns `null` when [onLongClick] is `null`, so it can be
 * passed straight to `combinedClickable` and friends.
 */
@Composable
fun rememberHapticLongClick(onLongClick: (() -> Unit)?): (() -> Unit)? {
	val haptic = LocalHapticFeedback.current
	return remember(onLongClick, haptic) {
		onLongClick?.let { action ->
			{
				haptic.performHapticFeedback(HapticFeedbackType.LongPress)
				action()
			}
		}
	}
}
