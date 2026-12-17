package com.harvey.smbplayer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** Dinaikkan tiap aplikasi kembali ke layar, supaya daftar menyegarkan progres tonton. */
object UiBus {
    var tick by mutableIntStateOf(0)
}

data class Resume(val uri: Uri, val name: String, val pos: Long, val dur: Long, val last: Long)

/** Posisi terakhir tonton. Ditulis oleh PlayerActivity (prefs "pos"). */
object ResumeStore {
    private fun prefs(c: Context) = c.getSharedPreferences("pos", Context.MODE_PRIVATE)

    private fun partial(pos: Long, dur: Long) = dur > 0 && pos >= 10_000 && pos < dur * 95 / 100

    fun fraction(c: Context, uri: Uri): Float {
        val p = prefs(c)
        val key = uri.toString()
        val pos = p.getLong(key, 0L)
        val dur = p.getLong("dur:$key", 0L)
        return if (partial(pos, dur)) pos.toFloat() / dur else 0f
    }

    fun list(c: Context): List<Resume> {
        val p = prefs(c)
        val out = mutableListOf<Resume>()
        for (k in p.all.keys.toList()) {
            if (!k.startsWith("last:")) continue
            val key = k.removePrefix("last:")
            val pos = p.getLong(key, 0L)
            val dur = p.getLong("dur:$key", 0L)
            if (!partial(pos, dur)) continue
            val uri = Uri.parse(key)
            out += Resume(uri, p.getString("name:$key", null) ?: uri.lastPathSegment ?: "video", pos, dur, p.getLong(k, 0L))
        }
        return out.sortedByDescending { it.last }.take(15)
    }

    fun exists(c: Context, uri: Uri): Boolean = try {
        if (uri.scheme == "file") File(uri.path ?: "").exists()
        else c.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
    } catch (e: Exception) {
        false
    }

    fun clear(c: Context, uri: Uri) {
        val key = uri.toString()
        prefs(c).edit().remove(key).remove("dur:$key").remove("last:$key").remove("name:$key").apply()
    }
}

/** Thumbnail dengan cache memori + cache disk, supaya frame video tidak di-decode berulang (hemat baterai). */
object Thumbs {
    private val mem = LruCache<String, Bitmap>(60)

    fun load(ctx: Context, uri: Uri): Bitmap? {
        val key = uri.toString()
        mem.get(key)?.let { return it }
        val f = diskFile(ctx, key)
        val bmp = (if (f.exists()) BitmapFactory.decodeFile(f.path) else null)
            ?: generate(ctx, uri)?.also { b ->
                try {
                    FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.JPEG, 80, it) }
                } catch (e: Exception) {
                }
            }
        if (bmp != null) mem.put(key, bmp)
        return bmp
    }

    private fun diskFile(ctx: Context, key: String): File {
        val dir = File(ctx.cacheDir, "thumbs").apply { mkdirs() }
        return File(dir, UUID.nameUUIDFromBytes(key.toByteArray()).toString() + ".jpg")
    }

    private fun generate(ctx: Context, uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                return ctx.contentResolver.loadThumbnail(uri, Size(320, 180), null)
            } catch (e: Exception) {
            }
        }
        val r = MediaMetadataRetriever()
        return try {
            if (uri.scheme == "file") r.setDataSource(uri.path) else r.setDataSource(ctx, uri)
            val durMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val frame = r.getFrameAtTime(durMs * 100, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            frame?.let { Bitmap.createScaledBitmap(it, 320, maxOf(1, 320 * it.height / it.width), true) }
        } catch (e: Exception) {
            null
        } finally {
            runCatching { r.release() }
        }
    }
}

@Composable
fun Thumb(uri: Uri, modifier: Modifier = Modifier.size(112.dp, 63.dp)) {
    val ctx = LocalContext.current
    val bmp by produceState<Bitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) { Thumbs.load(ctx, uri) }
    }
    Box(modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFF1C1C1C))) {
        bmp?.let {
            Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

@Composable
fun ResumeBar(uri: Uri) {
    val ctx = LocalContext.current
    val tick = UiBus.tick
    val frac = remember(tick, uri) { ResumeStore.fraction(ctx, uri) }
    if (frac > 0f) {
        LinearProgressIndicator(
            progress = { frac },
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp)
        )
    }
}

@Composable
fun ContinueRow() {
    val ctx = LocalContext.current
    val tick = UiBus.tick
    var list by remember { mutableStateOf(listOf<Resume>()) }
    LaunchedEffect(tick) {
        list = withContext(Dispatchers.IO) {
            ResumeStore.list(ctx).filter { ResumeStore.exists(ctx, it.uri) }
        }
    }
    if (list.isNotEmpty()) {
        Column {
            Text("Lanjut nonton", style = MaterialTheme.typography.titleMedium)
            LazyRow(
                modifier = Modifier.padding(top = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(list, key = { it.uri.toString() }) { r ->
                    Column(Modifier.width(160.dp).clickable { playUri(ctx, r.uri, r.name) }) {
                        Thumb(r.uri, Modifier.fillMaxWidth().height(90.dp))
                        LinearProgressIndicator(
                            progress = { r.pos.toFloat() / r.dur },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp)
                        )
                        Text(
                            r.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }
}

private val chunkRe = Regex("\\d+|\\D+")

/** Urutan nama "alami": Episode 2 sebelum Episode 10. */
fun naturalCompare(a: String, b: String): Int {
    val x = chunkRe.findAll(a.lowercase()).map { it.value }.toList()
    val y = chunkRe.findAll(b.lowercase()).map { it.value }.toList()
    for (i in 0 until minOf(x.size, y.size)) {
        val p = x[i]
        val q = y[i]
        val c = if (p[0].isDigit() && q[0].isDigit()) {
            val pn = p.trimStart('0')
            val qn = q.trimStart('0')
            if (pn.length != qn.length) pn.length.compareTo(qn.length) else pn.compareTo(qn)
        } else p.compareTo(q)
        if (c != 0) return c
    }
    return x.size.compareTo(y.size)
}
