package chaynik.mizu.ui.components.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousRoundedRectangle
import mizu.composeapp.generated.resources.Res
import mizu.composeapp.generated.resources.action_cancel_download
import mizu.composeapp.generated.resources.action_delete_download
import mizu.composeapp.generated.resources.action_download
import mizu.composeapp.generated.resources.action_share
import mizu.composeapp.generated.resources.info_click_to_retry
import mizu.composeapp.generated.resources.info_download_failed
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import chaynik.mizu.data.database.entities.DownloadStatus
import chaynik.mizu.domain.manager.SessionManager
import chaynik.mizu.icons.Icons
import chaynik.mizu.icons.outlined.Close
import chaynik.mizu.icons.outlined.Delete
import chaynik.mizu.icons.outlined.Download
import chaynik.mizu.icons.outlined.DownloadOff
import chaynik.mizu.icons.outlined.Share

internal data class QuickAction(
	val icon: ImageVector,
	val label: String,
	val hint: String? = null,
	val enabled: Boolean = true,
	val isError: Boolean = false,
	val onClick: () -> Unit
)

/** Share and download-related actions, shown together in one row. */
@Composable
internal fun rememberQuickActions(
	onShare: (() -> Unit)?,
	downloadStatus: DownloadStatus?,
	onDownload: (() -> Unit)?,
	onCancelDownload: (() -> Unit)?,
	onDeleteDownload: (() -> Unit)?,
	downloadEnabled: Boolean = true,
	onDismissRequest: () -> Unit
): List<QuickAction> {
	val supportsSharing = koinInject<SessionManager>().serverType.supportsSharing
	val shareLabel = stringResource(Res.string.action_share)
	val downloadLabel = stringResource(Res.string.action_download)
	val deleteDownloadLabel = stringResource(Res.string.action_delete_download)
	val cancelDownloadLabel = stringResource(Res.string.action_cancel_download)
	val failedLabel = stringResource(Res.string.info_download_failed)
	val retryLabel = stringResource(Res.string.info_click_to_retry)

	return buildList {
		if (supportsSharing && onShare != null) {
			add(
				QuickAction(Icons.Outlined.Share, shareLabel) {
					onShare()
					onDismissRequest()
				}
			)
		}

		if (downloadStatus != null) {
			when (downloadStatus) {
				DownloadStatus.DOWNLOADING -> add(
					QuickAction(Icons.Outlined.Close, cancelDownloadLabel) {
						onCancelDownload?.invoke()
						onDismissRequest()
					}
				)

				DownloadStatus.DOWNLOADED -> add(
					QuickAction(Icons.Outlined.Delete, deleteDownloadLabel) {
						onDeleteDownload?.invoke()
						onDismissRequest()
					}
				)

				DownloadStatus.FAILED -> add(
					QuickAction(Icons.Outlined.DownloadOff, failedLabel, hint = retryLabel, isError = true) {
						onDownload?.invoke()
						onDismissRequest()
					}
				)

				else -> add(
					QuickAction(Icons.Outlined.Download, downloadLabel) {
						onDownload?.invoke()
						onDismissRequest()
					}
				)
			}
		} else if (onDownload != null) {
			add(
				QuickAction(Icons.Outlined.Download, downloadLabel, enabled = downloadEnabled) {
					onDownload()
					onDismissRequest()
				}
			)
		}
	}
}

/** A single row of equally wide, rounded buttons. */
@Composable
internal fun QuickActionRow(actions: List<QuickAction>) {
	Row(
		modifier = Modifier
			.fillMaxWidth()
			.height(IntrinsicSize.Min)
			.padding(horizontal = 16.dp),
		horizontalArrangement = Arrangement.spacedBy(8.dp)
	) {
		actions.forEach { action ->
			val contentColor =
				if (action.isError) MaterialTheme.colorScheme.error
				else MaterialTheme.colorScheme.onSurface
			Column(
				modifier = Modifier
					.weight(1f)
					.fillMaxHeight()
					.clip(ContinuousRoundedRectangle(18.dp))
					.background(MaterialTheme.colorScheme.surfaceContainerHigh)
					.clickable(enabled = action.enabled, role = Role.Button, onClick = action.onClick)
					.padding(horizontal = 8.dp, vertical = 12.dp),
				horizontalAlignment = Alignment.CenterHorizontally,
				verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
			) {
				Icon(
					imageVector = action.icon,
					contentDescription = null,
					tint = contentColor.copy(alpha = if (action.enabled) 1f else 0.38f)
				)
				Text(
					text = action.label,
					style = MaterialTheme.typography.labelMedium,
					color = contentColor.copy(alpha = if (action.enabled) 1f else 0.38f),
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
					textAlign = TextAlign.Center
				)
				action.hint?.let { hint ->
					Text(
						text = hint,
						style = MaterialTheme.typography.labelSmall,
						color = contentColor,
						maxLines = 1,
						overflow = TextOverflow.Ellipsis,
						textAlign = TextAlign.Center
					)
				}
			}
		}
	}
}
