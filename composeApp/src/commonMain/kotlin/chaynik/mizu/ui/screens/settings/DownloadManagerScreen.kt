package chaynik.mizu.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import mizu.composeapp.generated.resources.Res
import mizu.composeapp.generated.resources.action_cancel
import mizu.composeapp.generated.resources.action_delete
import mizu.composeapp.generated.resources.info_action_is_permanent
import mizu.composeapp.generated.resources.info_album_downloaded_progress
import mizu.composeapp.generated.resources.info_delete_download_description
import mizu.composeapp.generated.resources.info_hold_to_delete
import mizu.composeapp.generated.resources.info_no_downloads
import mizu.composeapp.generated.resources.info_status_calculating
import mizu.composeapp.generated.resources.info_storage_free
import mizu.composeapp.generated.resources.info_storage_total
import mizu.composeapp.generated.resources.info_storage_used_by_downloads
import mizu.composeapp.generated.resources.notice_deleted_download
import mizu.composeapp.generated.resources.title_delete_download
import mizu.composeapp.generated.resources.title_delete_downloaded_album
import mizu.composeapp.generated.resources.title_download_manager
import mizu.composeapp.generated.resources.title_downloaded_albums
import mizu.composeapp.generated.resources.title_downloaded_songs
import mizu.composeapp.generated.resources.title_storage_usage
import com.kyant.capsule.ContinuousRoundedRectangle
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import chaynik.mizu.domain.manager.SnackBarManager
import chaynik.mizu.icons.Icons
import chaynik.mizu.icons.outlined.Delete
import chaynik.mizu.ui.components.common.CoverArt
import chaynik.mizu.ui.components.common.FormButton
import chaynik.mizu.ui.components.common.FormRow
import chaynik.mizu.ui.components.common.FormTitle
import chaynik.mizu.ui.components.dialogs.FormDialog
import chaynik.mizu.ui.components.layouts.NestedTopBar
import chaynik.mizu.ui.screens.settings.viewmodels.DownloadOverview
import chaynik.mizu.ui.screens.settings.viewmodels.DownloadedAlbumItem
import chaynik.mizu.ui.screens.settings.viewmodels.DownloadedSongItem
import chaynik.mizu.ui.screens.settings.viewmodels.SettingsDownloadManagerViewModel
import chaynik.mizu.util.core.toFileSize

private sealed interface PendingDeletion {
	val name: String

	data class Album(val item: DownloadedAlbumItem) : PendingDeletion {
		override val name get() = item.name
	}

	data class Song(val item: DownloadedSongItem) : PendingDeletion {
		override val name get() = item.title
	}
}

@Composable
fun SettingsDownloadManagerScreen() {
	val viewModel = koinViewModel<SettingsDownloadManagerViewModel>()
	val snackBarManager = koinInject<SnackBarManager>()
	val overview by viewModel.overview.collectAsStateWithLifecycle()
	var pending by remember { mutableStateOf<PendingDeletion?>(null) }

	Scaffold(
		topBar = { NestedTopBar({ Text(stringResource(Res.string.title_download_manager)) }) },
		contentWindowInsets = WindowInsets.statusBars
	) { innerPadding ->
		val data = overview
		LazyColumn(
			modifier = Modifier.padding(innerPadding),
			contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 24.dp),
			verticalArrangement = Arrangement.spacedBy(3.dp)
		) {
			item(key = "storage") {
				FormTitle(stringResource(Res.string.title_storage_usage))
				StorageSummary(data)
				Spacer24()
			}

			if (data != null && data.albums.isEmpty() && data.songs.isEmpty()) {
				item(key = "empty") {
					Text(
						text = stringResource(Res.string.info_no_downloads),
						style = MaterialTheme.typography.bodyLarge,
						color = MaterialTheme.colorScheme.onSurfaceVariant,
						modifier = Modifier
							.fillMaxWidth()
							.padding(vertical = 24.dp)
					)
				}
			}

			if (data != null && data.albums.isNotEmpty()) {
				item(key = "albums-title") {
					FormTitle(stringResource(Res.string.title_downloaded_albums))
					Text(
						text = stringResource(Res.string.info_hold_to_delete),
						style = MaterialTheme.typography.bodySmall,
						color = MaterialTheme.colorScheme.onSurfaceVariant,
						modifier = Modifier.padding(start = 12.dp, bottom = 6.dp)
					)
				}
				itemsIndexed(data.albums, key = { _, it -> "album-${it.albumId}" }) { index, album ->
					DownloadRow(
						shape = groupShape(index, data.albums.size, outer = 18.dp, inner = 5.dp),
						coverArtId = album.coverArtId,
						title = album.name,
						subtitle = album.artistName,
						trailing = stringResource(
							Res.string.info_album_downloaded_progress,
							album.songIds.size,
							album.totalSongCount,
							album.sizeBytes.toFileSize()
						),
						onLongClick = {
							pending = PendingDeletion.Album(album)
						}
					)
				}
				item(key = "albums-spacer") { Spacer24() }
			}

			if (data != null && data.songs.isNotEmpty()) {
				item(key = "songs-title") {
					FormTitle(stringResource(Res.string.title_downloaded_songs))
					if (data.albums.isEmpty()) {
						Text(
							text = stringResource(Res.string.info_hold_to_delete),
							style = MaterialTheme.typography.bodySmall,
							color = MaterialTheme.colorScheme.onSurfaceVariant,
							modifier = Modifier.padding(start = 12.dp, bottom = 6.dp)
						)
					}
				}
				itemsIndexed(data.songs, key = { _, it -> "song-${it.songId}" }) { index, song ->
					DownloadRow(
						shape = groupShape(index, data.songs.size, outer = 18.dp, inner = 5.dp),
						coverArtId = song.coverArtId,
						title = song.title,
						subtitle = song.artistName,
						trailing = song.sizeBytes.toFileSize(),
						onLongClick = {
							pending = PendingDeletion.Song(song)
						}
					)
				}
			}
		}
	}

	pending?.let { target ->
		FormDialog(
			onDismissRequest = { pending = null },
			icon = { Icon(Icons.Outlined.Delete, null) },
			title = {
				Text(
					stringResource(
						if (target is PendingDeletion.Album) Res.string.title_delete_downloaded_album
						else Res.string.title_delete_download
					)
				)
			},
			buttons = {
				FormButton(
					onClick = {
						when (target) {
							is PendingDeletion.Album -> viewModel.deleteAlbum(target.item)
							is PendingDeletion.Song -> viewModel.deleteSong(target.item.songId)
						}
						snackBarManager.notify(Res.string.notice_deleted_download)
						pending = null
					},
					color = MaterialTheme.colorScheme.error
				) {
					Text(stringResource(Res.string.action_delete))
				}
				FormButton(onClick = { pending = null }) {
					Text(stringResource(Res.string.action_cancel))
				}
			}
		) {
			Text(stringResource(Res.string.info_delete_download_description, target.name))
			Text(
				text = stringResource(Res.string.info_action_is_permanent),
				style = MaterialTheme.typography.bodyMedium,
				color = MaterialTheme.colorScheme.onSurfaceVariant
			)
		}
	}
}

/** Outer corners are large, corners between neighbouring rows are small. */
private fun groupShape(
	index: Int,
	count: Int,
	outer: androidx.compose.ui.unit.Dp,
	inner: androidx.compose.ui.unit.Dp
): Shape {
	val top = if (index == 0) outer else inner
	val bottom = if (index == count - 1) outer else inner
	return ContinuousRoundedRectangle(
		topStart = top,
		topEnd = top,
		bottomStart = bottom,
		bottomEnd = bottom
	)
}

@Composable
private fun Spacer24() {
	Box(Modifier.height(21.dp))
}

@Composable
private fun StorageSummary(data: DownloadOverview?) {
	FormRow(
		horizontalArrangement = Arrangement.Start,
		shape = groupShape(0, 1, outer = 18.dp, inner = 5.dp)
	) {
		Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
			if (data == null) {
				Text(stringResource(Res.string.info_status_calculating))
				return@Column
			}
			val total = data.totalBytes.coerceAtLeast(1L).toFloat()
			val downloadsFraction = (data.usedBytes / total).coerceIn(0f, 1f)
			val freeFraction = (data.freeBytes / total).coerceIn(0f, 1f)
			val otherFraction = (1f - downloadsFraction - freeFraction).coerceIn(0f, 1f)
			StorageBar(downloadsFraction, otherFraction)

			Text(stringResource(Res.string.info_storage_used_by_downloads, data.usedBytes.toFileSize()))
			Text(
				text = stringResource(Res.string.info_storage_free, data.freeBytes.toFileSize()),
				style = MaterialTheme.typography.bodyMedium,
				color = MaterialTheme.colorScheme.onSurfaceVariant
			)
			Text(
				text = stringResource(Res.string.info_storage_total, data.totalBytes.toFileSize()),
				style = MaterialTheme.typography.bodyMedium,
				color = MaterialTheme.colorScheme.onSurfaceVariant
			)
		}
	}
}

/** Two-segment bar: downloads, then other used space; the remainder is free. */
@Composable
private fun StorageBar(downloadsFraction: Float, otherFraction: Float) {
	Row(
		Modifier
			.fillMaxWidth()
			.height(8.dp)
			.clip(RoundedCornerShape(4.dp))
			.background(MaterialTheme.colorScheme.surfaceContainerHighest)
	) {
		// Keep a minimum visible sliver so tiny downloads are still noticeable
		val shown = if (downloadsFraction > 0f) downloadsFraction.coerceAtLeast(0.01f) else 0f
		if (shown > 0f) {
			Box(
				Modifier
					.weight(shown)
					.height(8.dp)
					.background(MaterialTheme.colorScheme.primary)
			)
		}
		if (otherFraction > 0f) {
			Box(
				Modifier
					.weight(otherFraction)
					.height(8.dp)
					.background(MaterialTheme.colorScheme.outline)
			)
		}
		val rest = 1f - shown - otherFraction
		if (rest > 0.0001f) Box(Modifier.weight(rest).height(8.dp))
	}
}

@Composable
private fun DownloadRow(
	shape: Shape,
	coverArtId: String?,
	title: String,
	subtitle: String,
	trailing: String,
	onLongClick: () -> Unit
) {
	FormRow(
		onClick = {},
		onLongClick = onLongClick,
		shape = shape,
		horizontalArrangement = Arrangement.spacedBy(12.dp),
		contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
	) {
		CoverArt(
			modifier = Modifier.size(48.dp),
			coverArtId = coverArtId
		)
		Column(Modifier.weight(1f)) {
			Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
			Text(
				text = subtitle,
				style = MaterialTheme.typography.bodyMedium,
				color = MaterialTheme.colorScheme.onSurfaceVariant,
				maxLines = 1,
				overflow = TextOverflow.Ellipsis
			)
			Text(
				text = trailing,
				style = MaterialTheme.typography.bodySmall,
				color = MaterialTheme.colorScheme.onSurfaceVariant,
				maxLines = 1,
				overflow = TextOverflow.Ellipsis
			)
		}
	}
}
