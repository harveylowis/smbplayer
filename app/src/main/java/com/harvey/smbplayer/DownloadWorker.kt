package com.harvey.smbplayer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream

class DownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    private val fileName get() = inputData.getString("name") ?: "video"

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(0)

    private fun foregroundInfo(pct: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("dl", "Unduhan", NotificationManager.IMPORTANCE_LOW)
        )
        val n = NotificationCompat.Builder(applicationContext, "dl")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(fileName)
            .setContentText("$pct%")
            .setProgress(100, pct, pct == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return ForegroundInfo(id.hashCode(), n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val path = inputData.getString("path") ?: return@withContext Result.failure()
        val size = inputData.getLong("size", 0L)
        val cfg = Cfg.load(applicationContext)
        try {
            if (Build.VERSION.SDK_INT >= 29) saveToMediaStore(cfg, path, size)
            else saveToFile(cfg, path, size)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(workDataOf("err" to (e.message ?: e.toString())))
        }
    }

    // Android 10+ : simpan ke Movies/SMBPlayer lewat MediaStore (tanpa izin storage)
    private suspend fun saveToMediaStore(cfg: Cfg, path: String, size: Long) {
        val resolver = applicationContext.contentResolver
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "video/mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, mime)
            put(MediaStore.Video.Media.RELATIVE_PATH, Store.FOLDER)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values
        ) ?: throw IllegalStateException("Tidak bisa membuat file di HP")
        try {
            resolver.openOutputStream(uri)!!.use { out -> copy(cfg, path, size, out) }
            val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        } catch (e: Throwable) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    // Android 9 ke bawah : simpan di folder khusus aplikasi
    private suspend fun saveToFile(cfg: Cfg, path: String, size: Long) {
        val dir = Store.legacyDir(applicationContext)
        val base = fileName.substringBeforeLast('.', fileName)
        val ext = fileName.substringAfterLast('.', "")
        var target = File(dir, fileName)
        var i = 1
        while (target.exists()) {
            target = File(dir, if (ext.isEmpty()) "$base ($i)" else "$base ($i).$ext")
            i++
        }
        val temp = File(dir, target.name + ".part")
        try {
            temp.outputStream().buffered(1 shl 16).use { out -> copy(cfg, path, size, out) }
            if (!temp.renameTo(target)) throw IllegalStateException("Gagal menyimpan file")
        } catch (e: Throwable) {
            temp.delete()
            throw e
        }
    }

    private suspend fun copy(cfg: Cfg, path: String, size: Long, out: OutputStream) {
        SmbSession(cfg).use { s ->
            s.openRead(path).use { f ->
                f.inputStream.use { input ->
                    val buf = ByteArray(1 shl 20)
                    var done = 0L
                    var last = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = SystemClock.elapsedRealtime()
                        if (now - last > 1000) {
                            last = now
                            val pct = if (size > 0) (done * 100 / size).toInt() else 0
                            setProgress(workDataOf("p" to pct))
                            setForeground(foregroundInfo(pct))
                        }
                    }
                }
            }
        }
    }
}
