package com.harvey.smbplayer

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

data class Local(val id: Long, val uri: Uri, val name: String, val size: Long)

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
