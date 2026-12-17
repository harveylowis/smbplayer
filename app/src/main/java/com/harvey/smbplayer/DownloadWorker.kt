package com.harvey.smbplayer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream

/** Folder tujuan unduhan di HP. Kosong = bawaan (Movies/SMBPlayer). */
object DlPrefs {
    private fun p(c: Context) = c.getSharedPreferences("dl", Context.MODE_PRIVATE)

    fun tree(c: Context): String = p(c).getString("tree", "") ?: ""

    fun setTree(c: Context, v: String) {
        p(c).edit().putString("tree", v).apply()
    }

    fun label(c: Context): String {
        val t = tree(c)
        if (t.isEmpty()) return if (Build.VERSION.SDK_INT >= 29) Store.FOLDER else "Folder aplikasi"
        return try {
            DocumentsContract.getTreeDocumentId(Uri.parse(t)).replace("primary:", "Internal/")
        } catch (e: Exception) {
            t
        }
    }
}

/** Masukkan unduhan ke antrean. isDir = true: unduh semua video di folder itu (termasuk subfolder). */
fun enqueueDownload(ctx: Context, path: String, name: String, size: Long, isDir: Boolean) {
    val req = OneTimeWorkRequestBuilder<DownloadWorker>()
        .setInputData(
            workDataOf(
                "path" to path, "name" to name, "size" to size,
                "dir" to isDir, "dest" to DlPrefs.tree(ctx)
            )
        )
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
        .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        .addTag("dl")
        .addTag("n:$name")
        .build()
    WorkManager.getInstance(ctx).enqueue(req)
}

class DownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    private data class Entry(val path: String, val relDir: String, val name: String, val size: Long)

    private class Target(val out: OutputStream, val commit: () -> Unit, val abort: () -> Unit)

    private val fileName get() = inputData.getString("name") ?: "video"

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(0, "")

    private fun foregroundInfo(pct: Int, extra: String): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("dl", "Unduhan", NotificationManager.IMPORTANCE_LOW)
        )
        val n = NotificationCompat.Builder(applicationContext, "dl")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(fileName)
            .setContentText("$pct%  $extra".trim())
            .setProgress(100, pct, pct == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return ForegroundInfo(id.hashCode(), n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val path = inputData.getString("path") ?: return@withContext Result.failure()
        val size = inputData.getLong("size", 0L)
        val isDir = inputData.getBoolean("dir", false)
        val dest = inputData.getString("dest") ?: ""
        val cfg = Cfg.load(applicationContext)
        try {
            SmbSession(cfg).use { s ->
                val entries = mutableListOf<Entry>()
                if (isDir) collect(s, path, safe(fileName), entries)
                else entries += Entry(path, "", safe(fileName), size)
                if (entries.isEmpty()) throw IllegalStateException("Tidak ada video di folder ini")

                val total = maxOf(1L, entries.sumOf { it.size })
                var done = 0L
                var last = 0L
                for ((i, e) in entries.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    val extra = if (entries.size > 1) "(${i + 1}/${entries.size})" else ""
                    val t = openTarget(dest, e.relDir, e.name)
                    try {
                        s.openRead(e.path).use { f ->
                            f.inputStream.use { input ->
                                t.out.use { out ->
                                    val buf = ByteArray(1 shl 20)
                                    while (true) {
                                        currentCoroutineContext().ensureActive()
                                        val n = input.read(buf)
                                        if (n < 0) break
                                        out.write(buf, 0, n)
                                        done += n
                                        val now = SystemClock.elapsedRealtime()
                                        if (now - last > 1000) {
                                            last = now
                                            val pct = (done * 100 / total).toInt().coerceIn(0, 100)
                                            setProgress(workDataOf("p" to pct))
                                            setForeground(foregroundInfo(pct, extra))
                                        }
                                    }
                                }
                            }
                        }
                        t.commit()
                    } catch (ex: Throwable) {
                        t.abort()
                        throw ex
                    }
                }
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(workDataOf("err" to (e.message ?: e.toString())))
        }
    }

    /** Kumpulkan semua video di folder (rekursif), simpan struktur subfoldernya. */
    private fun collect(s: SmbSession, path: String, rel: String, out: MutableList<Entry>) {
        for (item in s.list(path)) {
            val p = if (path.isEmpty()) item.name else path + "\\" + item.name
            if (item.isDir) collect(s, p, rel + "/" + safe(item.name), out)
            else out += Entry(p, rel, safe(item.name), item.size)
        }
    }

    private fun safe(s: String) = s.replace(Regex("[\\\\/:*?\"<>|]"), "_")

    private fun openTarget(dest: String, relDir: String, name: String): Target {
        val ctx = applicationContext
        val resolver = ctx.contentResolver
        val ext = name.substringAfterLast('.', "").lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)

        // 1) Folder pilihan sendiri (Storage Access Framework)
        if (dest.isNotEmpty()) {
            val tree = Uri.parse(dest)
            var parent = DocumentsContract.getTreeDocumentId(tree)
            for (seg in relDir.split('/').filter { it.isNotEmpty() }) {
                parent = ensureDir(tree, parent, seg)
            }
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(tree, parent)
            val doc = DocumentsContract.createDocument(resolver, parentUri, mime ?: "application/octet-stream", name)
                ?: throw IOException("Tidak bisa membuat file di folder tujuan")
            val out = resolver.openOutputStream(doc) ?: throw IOException("Tidak bisa menulis ke folder tujuan")
            return Target(out, {}, { runCatching { DocumentsContract.deleteDocument(resolver, doc) } })
        }

        // 2) Bawaan Android 10+: Movies/SMBPlayer lewat MediaStore
        if (Build.VERSION.SDK_INT >= 29) {
            val rel = if (relDir.isEmpty()) Store.FOLDER else Store.FOLDER + "/" + relDir
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, mime ?: "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, rel)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values
            ) ?: throw IOException("Tidak bisa membuat file di HP")
            val out = resolver.openOutputStream(uri) ?: throw IOException("Tidak bisa menulis file di HP")
            return Target(
                out,
                {
                    val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                    resolver.update(uri, done, null, null)
                },
                { runCatching { resolver.delete(uri, null, null) } }
            )
        }

        // 3) Android 9 ke bawah: folder khusus aplikasi
        val dir = File(Store.legacyDir(ctx), relDir).apply { mkdirs() }
        val base = name.substringBeforeLast('.', name)
        val e2 = name.substringAfterLast('.', "")
        var target = File(dir, name)
        var i = 1
        while (target.exists()) {
            target = File(dir, if (e2.isEmpty()) "$base ($i)" else "$base ($i).$e2")
            i++
        }
        val temp = File(dir, target.name + ".part")
        val out = temp.outputStream().buffered(1 shl 16)
        val finalFile = target
        return Target(
            out,
            { if (!temp.renameTo(finalFile)) throw IOException("Gagal menyimpan file") },
            { temp.delete() }
        )
    }

    private fun ensureDir(tree: Uri, parentId: String, name: String): String {
        val resolver = applicationContext.contentResolver
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        resolver.query(
            children,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == name && c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    return c.getString(0)
                }
            }
        }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(tree, parentId)
        val created = DocumentsContract.createDocument(
            resolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, name
        ) ?: throw IOException("Tidak bisa membuat folder $name")
        return DocumentsContract.getDocumentId(created)
    }
}
