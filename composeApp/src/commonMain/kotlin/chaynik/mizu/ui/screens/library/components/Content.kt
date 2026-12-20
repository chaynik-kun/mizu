package chaynik.mizu.ui.screens.library.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.plus
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.ImmutableList
import mizu.composeapp.generated.resources.Res
import mizu.composeapp.generated.resources.title_artists
import mizu.composeapp.generated.resources.title_genres
import mizu.composeapp.generated.resources.title_playlists
import mizu.composeapp.generated.resources.title_random_tracks
import mizu.composeapp.generated.resources.title_recently_added
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import chaynik.mizu.domain.models.DomainAlbum
import chaynik.mizu.domain.models.DomainAlbumListType
import chaynik.mizu.domain.models.DomainArtist
import chaynik.mizu.domain.models.DomainGenre
import chaynik.mizu.domain.models.DomainPlaylist
import chaynik.mizu.domain.models.DomainSong
import chaynik.mizu.domain.models.DomainSongListType
import chaynik.mizu.domain.models.DomainArtistListType
import chaynik.mizu.data.database.dao.RadioDao
import chaynik.mizu.data.database.mappers.toDomainModel
import chaynik.mizu.shared.MediaPlayerViewModel
import chaynik.mizu.ui.screens.radio.components.RadioListScreenCard
import mizu.composeapp.generated.resources.title_radios
import chaynik.mizu.domain.manager.PreferenceManager
import chaynik.mizu.domain.manager.SessionManager
import chaynik.mizu.domain.models.settings.HomeSection
import chaynik.mizu.ui.components.layouts.horizontalSection
import chaynik.mizu.ui.components.layouts.header
import chaynik.mizu.ui.components.common.CoverArt
import chaynik.mizu.ui.core.UiState
import chaynik.mizu.ui.navigation.Screen
import chaynik.mizu.ui.screens.album.components.AlbumListScreenItem
import chaynik.mizu.ui.screens.artist.ArtistsScreenItem
import chaynik.mizu.ui.screens.genre.components.GenreListScreenCard
import chaynik.mizu.ui.screens.playlist.components.PlaylistListScreenItem
import chaynik.mizu.util.ui.withoutTop
import org.koin.compose.koinInject
import chaynik.mizu.LocalNavStack
import chaynik.mizu.LocalPlatformContext


internal data class HomeRandomTracks<T>(val preview: List<T>, val playbackQueue: List<T>)

internal fun <T> homeRandomTracks(items: List<T>, previewLimit: Int = 15) =
	HomeRandomTracks(preview = items.take(previewLimit), playbackQueue = items)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LibraryScreenContent(
	scrollBehavior: TopAppBarScrollBehavior,
	innerPadding: PaddingValues,
	onSetShareId: (String) -> Unit,
	randomSongsState: UiState<ImmutableList<DomainSong>>,
	onPlayRandomSongs: (List<DomainSong>, Int) -> Unit,
	recentAlbumsState: UiState<ImmutableList<DomainAlbum>>,
	randomAlbumsState: UiState<ImmutableList<DomainAlbum>>,
	frequentAlbumsState: UiState<ImmutableList<DomainAlbum>>,
	favoriteAlbumsState: UiState<ImmutableList<DomainAlbum>>,
	releaseAlbumsState: UiState<ImmutableList<DomainAlbum>>,

	// albums
	albumsState: UiState<ImmutableList<DomainAlbum>>,
	selectedAlbum: DomainAlbum?,
	selectedAlbumIsStarred: Boolean,
	selectedAlbumRating: Int,
	onSelectAlbum: (DomainAlbum) -> Unit,
	onClearAlbumSelection: () -> Unit,
	onStarSelectedAlbum: (Boolean) -> Unit,
	onRateSelectedAlbum: (Int) -> Unit,
	onPlayAlbumNext: () -> Unit,
	onAddAlbumToQueue: () -> Unit,

	// artists
	artistsState: UiState<ImmutableList<DomainArtist>>,
	selectedArtist: DomainArtist?,
	selectedArtistAlbums: ImmutableList<DomainAlbum>?,
	selectedArtistIsStarred: Boolean,
	onSelectArtist: (DomainArtist) -> Unit,
	onClearArtistSelection: () -> Unit,
	onStarSelectedArtist: (Boolean) -> Unit,
	onPlayArtistNext: () -> Unit,
	onAddArtistToQueue: () -> Unit,

	// playlists
	playlistsState: UiState<ImmutableList<DomainPlaylist>>,
	selectedPlaylist: DomainPlaylist?,
	onSelectPlaylist: (DomainPlaylist) -> Unit,
	onClearPlaylistSelection: () -> Unit,
	onDeletePlaylist: (String) -> Unit,
	onPlayPlaylistNext: () -> Unit,
	onAddPlaylistToQueue: () -> Unit,

	// genres
	genresState: UiState<ImmutableList<DomainGenre>>
) {
	val preferences = koinInject<PreferenceManager>()
	val radioDao = koinInject<RadioDao>()
	val player = koinInject<MediaPlayerViewModel>()
	val radioEntities by remember(radioDao) { radioDao.getRadiosFlow() }
		.collectAsState(emptyList())
	val radios = remember(radioEntities) { radioEntities.map { it.toDomainModel() } }
	val hiddenSections = preferences.homeHiddenSections.split(',').toSet()
	val supportsRadio = koinInject<SessionManager>().serverType.supportsRadio
	val homeSections = HomeSection.decode(preferences.homeSectionOrder)
		.filter { it.name !in hiddenSections && (supportsRadio || it != HomeSection.Stations) }
	val platformContext = LocalPlatformContext.current
	val adaptive = platformContext.sizeClass.widthSizeClass > WindowWidthSizeClass.Compact
	val gridItemSize = preferences.artGridItemSize
	val cardWidth: Dp = if (adaptive && gridItemSize.dp > 150.dp) gridItemSize.dp else 150.dp
	val radioCardWidth: Dp = if (adaptive) cardWidth + 20.dp else 200.dp
	val albumSectionLimit = if (adaptive) 20 else 10
	val randomTracks = homeRandomTracks(randomSongsState.data.orEmpty())
	val albumSelection = HomeAlbumSelection(
		selectedAlbum = selectedAlbum,
		starred = selectedAlbumIsStarred,
		rating = selectedAlbumRating,
		onSelect = onSelectAlbum,
		onDeselect = onClearAlbumSelection,
		onSetStarred = onStarSelectedAlbum,
		onSetRating = onRateSelectedAlbum,
		onSetShareId = onSetShareId,
		onPlayNext = onPlayAlbumNext,
		onAddToQueue = onAddAlbumToQueue
	)
	LazyVerticalGrid(
		modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
		columns = if (adaptive) GridCells.Adaptive(gridItemSize.dp) else GridCells.Fixed(2),
		contentPadding = innerPadding.withoutTop() + PaddingValues(top = 8.dp),
		verticalArrangement = Arrangement.spacedBy(5.dp),
		horizontalArrangement = Arrangement.spacedBy(5.dp),
	) {
		homeSections.forEach { section ->
			when (section) {
				HomeSection.RandomTracks -> {
		header(
			title = Res.string.title_random_tracks,
			destination = Screen.SongList(true, DomainSongListType.Random),
			active = true,
			sectionKey = section.name
		)
		item(key = "${section.name}:content", span = { GridItemSpan(maxLineSpan) }) {
			BoxWithConstraints {
				val songCardWidth = if (maxWidth < 480.dp) maxWidth else maxWidth / 2 - 4.dp
				LazyHorizontalGrid(
					rows = GridCells.Fixed(3),
					modifier = Modifier.fillMaxWidth().height(216.dp),
					contentPadding = PaddingValues(horizontal = 8.dp),
					horizontalArrangement = Arrangement.spacedBy(8.dp)
				) {
					items(
						items = randomTracks.preview,
						key = { it.id }
					) { song ->
							ListItem(
							modifier = Modifier.width(songCardWidth),
							onClick = {
								onPlayRandomSongs(randomTracks.playbackQueue, randomTracks.playbackQueue.indexOf(song))
							},
							leadingContent = {
								CoverArt(
									coverArtId = song.coverArtId,
									modifier = Modifier.size(54.dp)
								)
							},
							content = { Text(song.title, maxLines = 1) },
							supportingContent = { Text(song.artistName, maxLines = 1) }
						)
					}
				}
			}
		}
				}
				HomeSection.RecentlyAdded -> {
		horizontalSection(
			sectionKey = section.name,
			title = Res.string.title_recently_added,
			destination = Screen.AlbumList(true, DomainAlbumListType.Newest),
			state = albumsState,
			key = { it.id },
			seeAll = true,
			cardWidth = cardWidth
		) { album ->
			AlbumListScreenItem(
				modifier = Modifier.animateItem().width(cardWidth),
				tab = "library",
				album = album,
				selected = album == selectedAlbum,
				starred = selectedAlbumIsStarred,
				onSelect = { onSelectAlbum(album) },
				onDeselect = { onClearAlbumSelection() },
				onSetStarred = { onStarSelectedAlbum(it) },
				onSetShareId = { onSetShareId(it) },
				onPlayNext = onPlayAlbumNext,
				onAddToQueue = onAddAlbumToQueue,
				rating = selectedAlbumRating,
				onSetRating = onRateSelectedAlbum
			)
		}
				}
				HomeSection.NewReleases -> homeAlbumSection(section.title, DomainAlbumListType.Year, releaseAlbumsState, cardWidth, albumSectionLimit, albumSelection)
				HomeSection.RecentlyPlayed -> homeAlbumSection(section.title, DomainAlbumListType.Recent, recentAlbumsState, cardWidth, albumSectionLimit, albumSelection)
				HomeSection.RandomAlbums -> homeAlbumSection(section.title, DomainAlbumListType.Random, randomAlbumsState, cardWidth, albumSectionLimit, albumSelection)
				HomeSection.FrequentlyPlayed -> homeAlbumSection(section.title, DomainAlbumListType.Frequent, frequentAlbumsState, cardWidth, albumSectionLimit, albumSelection)
				HomeSection.FavoriteAlbums -> homeAlbumSection(section.title, DomainAlbumListType.Starred, favoriteAlbumsState, cardWidth, albumSectionLimit, albumSelection)
				HomeSection.FavoriteArtists -> homeDestinationRow(
					section.title,
					Screen.ArtistList(true, DomainArtistListType.Starred)
				)
				HomeSection.Stations -> {
					header(
						title = Res.string.title_radios,
						destination = Screen.RadioList(true),
						active = true,
						sectionKey = section.name
					)
					item(key = "${section.name}:content", span = { GridItemSpan(maxLineSpan) }) {
						LazyRow(
							modifier = Modifier.fillMaxWidth(),
							contentPadding = PaddingValues(horizontal = 8.dp),
							horizontalArrangement = Arrangement.spacedBy(12.dp)
						) {
							items(radios, key = { it.id }) { radio ->
								RadioListScreenCard(
									modifier = Modifier.width(radioCardWidth),
									radio = radio,
									onPlayClick = { player.playRadio(radio) }
								)
							}
						}
					}
				}
				HomeSection.Playlists -> {
		horizontalSection(
			sectionKey = section.name,
			title = Res.string.title_playlists,
			destination = Screen.PlaylistList(true),
			state = playlistsState,
			key = { it.id },
			seeAll = true,
			cardWidth = cardWidth
		) { playlist ->
			PlaylistListScreenItem(
				modifier = Modifier.animateItem().width(cardWidth),
				tab = "library",
				playlist = playlist,
				selected = playlist == selectedPlaylist,
				onSelect = { onSelectPlaylist(playlist) },
				onDeselect = { onClearPlaylistSelection() },
				onSetDeletionId = { onDeletePlaylist(it) },
				onSetShareId = { onSetShareId(it) },
				onPlayNext = onPlayPlaylistNext,
				onAddToQueue = onAddPlaylistToQueue
			)
		}
				}
				HomeSection.Artists -> {
		horizontalSection(
			sectionKey = section.name,
			title = Res.string.title_artists,
			destination = Screen.ArtistList(true),
			state = artistsState,
			key = { it.id },
			seeAll = true,
			cardWidth = cardWidth
		) { artist ->
			ArtistsScreenItem(
				modifier = Modifier.animateItem().width(cardWidth),
				tab = "library",
				artist = artist,
				selected = artist == selectedArtist,
				selectedArtistAlbums = selectedArtistAlbums,
				starred = selectedArtistIsStarred,
				onSelect = { onSelectArtist(artist) },
				onDeselect = { onClearArtistSelection() },
				onSetStarred = { onStarSelectedArtist(it) },
				onPlayNext = onPlayArtistNext,
				onAddToQueue = onAddArtistToQueue
			)
		}
				}
				HomeSection.Genres -> {
		horizontalSection(
			sectionKey = section.name,
			title = Res.string.title_genres,
			destination = Screen.GenreList(true),
			state = genresState,
			key = { it.name },
			seeAll = true
		) { genreWithAlbums ->
			GenreListScreenCard(genre = genreWithAlbums)
		}
				}
			}
		}
	}
}

private class HomeAlbumSelection(
	val selectedAlbum: DomainAlbum?,
	val starred: Boolean,
	val rating: Int,
	val onSelect: (DomainAlbum) -> Unit,
	val onDeselect: () -> Unit,
	val onSetStarred: (Boolean) -> Unit,
	val onSetRating: (Int) -> Unit,
	val onSetShareId: (String) -> Unit,
	val onPlayNext: () -> Unit,
	val onAddToQueue: () -> Unit
)

private fun androidx.compose.foundation.lazy.grid.LazyGridScope.homeAlbumSection(
	title: StringResource,
	listType: DomainAlbumListType,
	state: UiState<ImmutableList<DomainAlbum>>,
	cardWidth: Dp = 150.dp,
	limit: Int = 10,
	selection: HomeAlbumSelection
) {
	header(title, destination = Screen.AlbumList(true, listType), active = true, sectionKey = listType)
	item(key = "$listType:content", span = { GridItemSpan(maxLineSpan) }) {
		LazyRow(
			contentPadding = PaddingValues(horizontal = 16.dp),
			horizontalArrangement = Arrangement.spacedBy(12.dp)
		) {
			items(state.data.orEmpty().take(limit), key = { it.id }) { album ->
				AlbumListScreenItem(
					modifier = Modifier.width(cardWidth),
					tab = "home",
					album = album,
					selected = album == selection.selectedAlbum,
					starred = selection.starred,
					rating = selection.rating,
					onSelect = { selection.onSelect(album) },
					onDeselect = selection.onDeselect,
					onSetStarred = selection.onSetStarred,
					onSetShareId = selection.onSetShareId,
					onPlayNext = selection.onPlayNext,
					onAddToQueue = selection.onAddToQueue,
					onSetRating = selection.onSetRating
				)
			}
		}
	}
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun androidx.compose.foundation.lazy.grid.LazyGridScope.homeDestinationRow(
	title: StringResource,
	destination: Screen
) {
	item(key = "${destination}:content", span = { GridItemSpan(maxLineSpan) }) {
		val backStack = LocalNavStack.current
		ListItem(
			modifier = Modifier.padding(horizontal = 8.dp),
			onClick = {
				if (backStack.lastOrNull() != destination) backStack.add(destination)
			},
			content = { Text(stringResource(title)) }
		)
	}
}
