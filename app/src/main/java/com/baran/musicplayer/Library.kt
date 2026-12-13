package com.baran.musicplayer

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

data class Track(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val albumId: Long,
    val uri: Uri,
    val dateAdded: Long = 0L
) {
    val mediaId: String get() = id.toString()
}

object MusicLibrary {
    /** All music files on the phone (voice notes and very short clips are left out). */
    fun load(context: Context): List<Track> {
        val collection = if (Build.VERSION.SDK_INT >= 29) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DATE_ADDED
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= 10000"
        val out = ArrayList<Track>()
        try {
            context.contentResolver.query(
                collection, projection, selection, null, null
            )?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val iTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val iArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val iAlbum = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val iDur = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val iAlbumId = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val iAdded = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                while (c.moveToNext()) {
                    val id = c.getLong(iId)
                    val artist = c.getString(iArtist).orEmpty()
                    out += Track(
                        id = id,
                        title = c.getString(iTitle).orEmpty().ifBlank { "بدون نام" },
                        artist = if (artist == "<unknown>") "" else artist,
                        album = c.getString(iAlbum).orEmpty(),
                        durationMs = c.getLong(iDur),
                        albumId = c.getLong(iAlbumId),
                        uri = ContentUris.withAppendedId(collection, id),
                        dateAdded = c.getLong(iAdded)
                    )
                }
            }
        } catch (e: Exception) {
            // permission taken back or the media database refused the query: show what we have
        }
        // newest first (by the time the file was added to the phone); sorted here because newer
        // Android versions reject some sort tokens in the query. Same-time files keep a stable A-Z order.
        val collator = java.text.Collator.getInstance(java.util.Locale("fa"))
        out.sortWith { a, b ->
            val byDate = b.dateAdded.compareTo(a.dateAdded)
            if (byDate != 0) byDate else collator.compare(a.title, b.title)
        }
        return out
    }
}
