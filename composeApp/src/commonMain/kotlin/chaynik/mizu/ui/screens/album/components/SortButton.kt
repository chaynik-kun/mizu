package chaynik.mizu.ui.screens.album.components

import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.collections.immutable.toImmutableList
import org.koin.compose.koinInject
import chaynik.mizu.domain.manager.SessionManager
import chaynik.mizu.domain.models.DomainAlbumListType
import chaynik.mizu.icons.Icons
import chaynik.mizu.icons.outlined.Sort
import chaynik.mizu.ui.components.layouts.TopBarButton
import chaynik.mizu.ui.components.sheets.SortSheet
import chaynik.mizu.util.core.label

@Composable
fun AlbumListScreenSortButton(
	nested: Boolean,
	selectedSorting: DomainAlbumListType,
	onSetSorting: (DomainAlbumListType) -> Unit,
	selectedReversed: Boolean,
	onSetReversed: (Boolean) -> Unit
) {
	val supportsRatings = koinInject<SessionManager>().serverType.supportsRatings
	val entries = remember(supportsRatings) {
		listOf(
			DomainAlbumListType.AlphabeticalByArtist,
			DomainAlbumListType.Frequent,
			DomainAlbumListType.Recent,
			DomainAlbumListType.Newest,
			DomainAlbumListType.Highest,
			DomainAlbumListType.Starred,
			DomainAlbumListType.Random,
			DomainAlbumListType.Year,
			DomainAlbumListType.Downloaded
		).filter { supportsRatings || it != DomainAlbumListType.Highest }.toImmutableList()
	}
	var expanded by remember { mutableStateOf(false) }
	if (!nested) {
		IconButton(onClick = {
			expanded = true
		}) {
			Icon(
				Icons.Outlined.Sort,
				contentDescription = null
			)
		}
	} else {
		TopBarButton({ expanded = true }) {
			Icon(
				Icons.Outlined.Sort,
				contentDescription = null
			)
		}
	}
	if (expanded) {
		SortSheet(
			entries = entries,
			selectedSorting = selectedSorting,
			selectedReversed = selectedReversed,
			label = { it.label() },
			onSetSorting = onSetSorting,
			onSetReversed = onSetReversed,
			onDismissRequest = { expanded = false }
		)
	}
}
