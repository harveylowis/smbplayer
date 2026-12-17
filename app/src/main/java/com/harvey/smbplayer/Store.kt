package com.harvey.smbplayer

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

data class Local(
    val id: Long,
    val uri: Uri,
    val name: String,
    val size: Long,
    val folder: String = "",
    val durationMs: Long = 0L,
    val dir: String = ""
)

object Store {
    const val FOLDER = "Movies/SMBPlayer"

    /** Android 9 ke bawah (tanpa MediaStore RELATIVE_PATH): simpan di folder khusus aplikasi. */
    fun legacyDir(c: Context): File {
        val base = c.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: c.filesDir
        return File(base, "SMBPlayer").apply { mkdirs() }
    }

    private fun collection(): Uri =
        MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    fun listLocal(c: Context): List<Local> =
        if (Build.VERSION.SDK_INT >= 29) listMediaStore(c) else listLegacy(c)

    private fun listLegacy(c: Context): List<Local> =
        legacyDir(c).listFiles()
            ?.filter { it.isFile && isVideo(it.name) }
            ?.sortedByDescending { it.lastModified() }
            ?.map { Local(it.absolutePath.hashCode().toLong(), Uri.fromFile(it), it.name, it.length()) }
            ?: emptyList()

    private fun listMediaStore(c: Context): List<Local> {
        val out = mutableListOf<Local>()
        val col = collection()
        c.contentResolver.query(
            col,
            arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE
            ),
            "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?",
            arrayOf("$FOLDER%"),
            "${MediaStore.Video.Media.DATE_ADDED} DESC"
        )?.use { cur ->
            while (cur.moveToNext()) {
                val id = cur.getLong(0)
                out += Local(id, ContentUris.withAppendedId(col, id), cur.getString(1) ?: "video", cur.getLong(2))
            }
        }
        return out
    }

    /** Semua video di HP (butuh izin baca video). */
    fun listAllVideos(c: Context): List<Local> {
        val out = mutableListOf<Local>()
        val col = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        c.contentResolver.query(
            col,
            arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.DATA
            ),
            null, null,
            "${MediaStore.Video.Media.DATE_ADDED} DESC"
        )?.use { cur ->
            while (cur.moveToNext()) {
                val id = cur.getLong(0)
                out += Local(
                    id, ContentUris.withAppendedId(col, id),
                    cur.getString(1) ?: "video", cur.getLong(2),
                    cur.getString(3) ?: "", cur.getLong(4), dirOf(cur.getString(5))
                )
            }
        }
        return out
    }

    /** Folder relatif dari path file, mis. "DCIM/Camera". */
    fun dirOf(data: String?): String {
        if (data.isNullOrEmpty()) return ""
        val rel = if (data.startsWith("/storage/emulated/0/")) data.removePrefix("/storage/emulated/0/")
        else data.removePrefix("/storage/")
        return rel.substringBeforeLast('/', "")
    }

    fun formatDuration(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, sec) else String.format("%d:%02d", m, sec)
    }

    fun delete(c: Context, l: Local) {
        if (Build.VERSION.SDK_INT >= 29) c.contentResolver.delete(l.uri, null, null)
        else l.uri.path?.let { File(it).delete() }
    }

    fun formatSize(b: Long): String = when {
        b >= 1L shl 30 -> String.format("%.2f GB", b / (1L shl 30).toDouble())
        b >= 1L shl 20 -> String.format("%.1f MB", b / (1L shl 20).toDouble())
        else -> String.format("%d KB", b / 1024)
    }
}
