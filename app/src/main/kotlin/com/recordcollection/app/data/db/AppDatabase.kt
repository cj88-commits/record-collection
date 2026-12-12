package com.recordcollection.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.recordcollection.app.data.db.dao.AlbumDao
import com.recordcollection.app.data.db.dao.ArtistDao
import com.recordcollection.app.data.db.dao.PendingStarDao
import com.recordcollection.app.data.db.dao.PlaybackPositionDao
import com.recordcollection.app.data.db.dao.RecentlyPlayedDao
import com.recordcollection.app.data.db.dao.SongDao
import com.recordcollection.app.data.db.dao.SyncMetadataDao
import com.recordcollection.app.data.db.entity.AlbumEntity
import com.recordcollection.app.data.db.entity.ArtistEntity
import com.recordcollection.app.data.db.entity.PendingStarEntity
import com.recordcollection.app.data.db.entity.PlaybackPositionEntity
import com.recordcollection.app.data.db.entity.RecentlyPlayedEntity
import com.recordcollection.app.data.db.entity.SongEntity
import com.recordcollection.app.data.db.entity.SyncMetadataEntity

// Schema migrations: named migrations keep downloads; fallbackToDestructiveMigration() is the safety net.
// All data (artists, albums, songs) is re-synced from the Subsonic server on next launch,
// so dropping the database on a version bump is acceptable. If user-generated data (e.g.
// custom playlists) is added in future, named Migration objects will be required.

/** Adds what the server says about each file: bit depth, sample rate and size. Nothing is lost. */
private val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE songs ADD COLUMN bitDepth INTEGER")
        db.execSQL("ALTER TABLE songs ADD COLUMN samplingRate INTEGER")
        db.execSQL("ALTER TABLE songs ADD COLUMN sizeBytes INTEGER")
    }
}

@Database(
    entities = [
        ArtistEntity::class,
        AlbumEntity::class,
        SongEntity::class,
        RecentlyPlayedEntity::class,
        PlaybackPositionEntity::class,
        SyncMetadataEntity::class,
        PendingStarEntity::class,
    ],
    version = 4,
    exportSchema = false,
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun artistDao(): ArtistDao
    abstract fun albumDao(): AlbumDao
    abstract fun songDao(): SongDao
    abstract fun recentlyPlayedDao(): RecentlyPlayedDao
    abstract fun playbackPositionDao(): PlaybackPositionDao
    abstract fun syncMetadataDao(): SyncMetadataDao
    abstract fun pendingStarDao(): PendingStarDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "record_collection.db",
                )
                    .addMigrations(MIGRATION_3_4)
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
