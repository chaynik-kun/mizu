package chaynik.mizu.data.database

import androidx.room3.migration.Migration
import androidx.sqlite.execSQL
import chaynik.mizu.data.database.dao.LEGACY_DOWNLOAD_NAMESPACE

internal fun scopeLegacyDownloads(from: Int) = Migration(from, 4) { connection ->
	connection.execSQL("ALTER TABLE `DownloadEntity` RENAME TO `LegacyDownloadEntity`")
	connection.execSQL(
		"""
		CREATE TABLE `DownloadEntity` (
			`songId` TEXT NOT NULL,
			`status` TEXT NOT NULL,
			`progress` REAL NOT NULL,
			`filePath` TEXT,
			`namespace` TEXT NOT NULL,
			PRIMARY KEY (`namespace`, `songId`)
		)
		""".trimIndent()
	)
	// 旧下载无法证明归属，不能自动交给当前账号
	connection.execSQL(
		"""
		INSERT INTO `DownloadEntity` (`songId`, `status`, `progress`, `filePath`, `namespace`)
		SELECT `songId`, `status`, `progress`, `filePath`, '$LEGACY_DOWNLOAD_NAMESPACE' FROM `LegacyDownloadEntity`
		""".trimIndent()
	)
	connection.execSQL("DROP TABLE `LegacyDownloadEntity`")
}