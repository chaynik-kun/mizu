package chaynik.mizu.ui.screens.settings.viewmodels

import chaynik.mizu.data.database.entities.AlbumEntity
import chaynik.mizu.data.database.entities.DownloadEntity
import chaynik.mizu.data.database.entities.DownloadStatus
import chaynik.mizu.data.database.entities.SongEntity
import chaynik.mizu.domain.models.DomainExplicitStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class DownloadOverviewTest {
	private fun song(id: String, title: String = id, albumId: String? = null) = SongEntity(
		songId = id,
		title = title,
		artistName = "Artist",
		artistId = "artist",
		albumTitle = null,
		belongsToAlbumId = albumId,
		parentId = null,
		comment = null,
		trackNumber = null,
		discNumber = null,
		isrc = emptyList(),
		year = null,
		genre = null,
		genres = emptyList(),
		moods = emptyList(),
		duration = 60.seconds,
		bpm = null,
		contributors = emptyList(),
		userRating = null,
		averageRating = null,
		bitRate = null,
		bitDepth = null,
		sampleRate = null,
		audioChannelCount = null,
		replayGain = null,
		fileSize = 0L,
		fileExtension = "mp3",
		mimeType = "audio/mpeg",
		filePath = null,
		starredAt = null,
		coverArtId = "cover-$id",
		musicBrainzId = null,
		explicitStatus = DomainExplicitStatus.Unknown
	)

	private fun album(id: String, name: String = id, songCount: Int) = AlbumEntity(
		albumId = id,
		name = name,
		artistName = "Album Artist",
		artistId = "artist",
		year = null,
		coverArtId = "cover-$id",
		genre = null,
		genres = emptyList(),
		songCount = songCount,
		duration = null,
		createdAt = Instant.DISTANT_PAST,
		starredAt = null,
		lastPlayedAt = null,
		userRating = null,
		version = null,
		musicBrainzId = null
	)

	private fun download(
		id: String,
		status: DownloadStatus = DownloadStatus.DOWNLOADED,
		path: String? = "/downloads/$id.mp3"
	) = DownloadEntity(songId = id, status = status, filePath = path)

	private val sizes = mapOf(
		"/downloads/a1.mp3" to 100L,
		"/downloads/a2.mp3" to 250L,
		"/downloads/b1.mp3" to 40L,
		"/downloads/single.mp3" to 7L
	)

	private fun build(
		downloads: List<DownloadEntity>,
		songs: List<SongEntity>,
		albums: List<AlbumEntity>
	) = buildDownloadOverview(downloads, songs, albums) { sizes[it] ?: 0L }

	@Test
	fun onlyCompletedDownloadsWithAFileAreCounted() {
		val overview = build(
			downloads = listOf(
				download("a1"),
				download("a2", status = DownloadStatus.DOWNLOADING),
				download("b1", status = DownloadStatus.FAILED),
				download("single", path = null)
			),
			songs = listOf(song("a1"), song("a2"), song("b1"), song("single")),
			albums = emptyList()
		)

		assertEquals(listOf("a1"), overview.songs.map { it.songId })
		assertEquals(100L, overview.usedBytes)
	}

	@Test
	fun songsMissingFromTheLibraryAreSkipped() {
		val overview = build(
			downloads = listOf(download("a1"), download("a2")),
			songs = listOf(song("a1")),
			albums = emptyList()
		)

		assertEquals(listOf("a1"), overview.songs.map { it.songId })
		assertEquals(100L, overview.usedBytes)
	}

	@Test
	fun songsAreGroupedIntoAlbumsWithSummedSize() {
		val overview = build(
			downloads = listOf(download("a1"), download("a2"), download("b1")),
			songs = listOf(
				song("a1", albumId = "albumA"),
				song("a2", albumId = "albumA"),
				song("b1", albumId = "albumB")
			),
			albums = listOf(
				album("albumA", songCount = 10),
				album("albumB", songCount = 1)
			)
		)

		val albumA = overview.albums.single { it.albumId == "albumA" }
		assertEquals(setOf("a1", "a2"), albumA.songIds.toSet())
		assertEquals(350L, albumA.sizeBytes)
		assertEquals(10, albumA.totalSongCount)
		assertEquals(40L, overview.albums.single { it.albumId == "albumB" }.sizeBytes)
		assertEquals(390L, overview.usedBytes)
	}

	@Test
	fun albumTotalNeverDropsBelowTheDownloadedCount() {
		// stale library data: album claims fewer songs than we hold downloaded
		val overview = build(
			downloads = listOf(download("a1"), download("a2")),
			songs = listOf(song("a1", albumId = "albumA"), song("a2", albumId = "albumA")),
			albums = listOf(album("albumA", songCount = 1))
		)

		assertEquals(2, overview.albums.single().totalSongCount)
	}

	@Test
	fun songsWithoutAnAlbumStayOutOfTheAlbumList() {
		val overview = build(
			downloads = listOf(download("single"), download("a1")),
			songs = listOf(song("single"), song("a1", albumId = "albumA")),
			albums = listOf(album("albumA", songCount = 1))
		)

		assertEquals(listOf("albumA"), overview.albums.map { it.albumId })
		assertEquals(2, overview.songs.size)
	}

	@Test
	fun songsOfAnUnsyncedAlbumStayOnlyInTheSongList() {
		val overview = build(
			downloads = listOf(download("a1")),
			songs = listOf(song("a1", albumId = "unknownAlbum")),
			albums = emptyList()
		)

		assertTrue(overview.albums.isEmpty())
		assertEquals(listOf("a1"), overview.songs.map { it.songId })
	}

	@Test
	fun listsAreSortedCaseInsensitively() {
		val overview = build(
			downloads = listOf(download("a1"), download("a2"), download("b1")),
			songs = listOf(
				song("a1", title = "banana", albumId = "x"),
				song("a2", title = "Apple", albumId = "y"),
				song("b1", title = "cherry", albumId = "z")
			),
			albums = listOf(
				album("x", name = "beta", songCount = 1),
				album("y", name = "Alpha", songCount = 1),
				album("z", name = "gamma", songCount = 1)
			)
		)

		assertEquals(listOf("Apple", "banana", "cherry"), overview.songs.map { it.title })
		assertEquals(listOf("Alpha", "beta", "gamma"), overview.albums.map { it.name })
	}

	@Test
	fun nothingDownloadedGivesAnEmptyOverview() {
		val overview = build(emptyList(), emptyList(), emptyList())

		assertTrue(overview.albums.isEmpty())
		assertTrue(overview.songs.isEmpty())
		assertEquals(0L, overview.usedBytes)
	}
}
