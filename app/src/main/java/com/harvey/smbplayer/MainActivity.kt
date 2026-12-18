package com.harvey.smbplayer

import android.Manifest
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val notifPerm =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Color.Black, surface = Color.Black)) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { App() }
            }
        }
    }
    override fun onResume() {
        super.onResume()
        UiBus.tick++
    }
}

@Composable
fun App() {
    var tab by remember { mutableIntStateOf(0) }
    val labels = listOf("Unduhan", "Jaringan", "Lokal")
    val icons = listOf(Icons.Default.PlayArrow, Icons.Default.Search, Icons.Default.Home)
    Scaffold(bottomBar = {
        NavigationBar {
            labels.forEachIndexed { i, l ->
                NavigationBarItem(
                    selected = tab == i,
                    onClick = { tab = i },
                    icon = { Icon(icons[i], l) },
                    label = { Text(l) }
                )
            }
        }
    }) { pad ->
        Box(Modifier.padding(pad).statusBarsPadding()) {
            when (tab) {
                0 -> LibraryTab()
                1 -> NetworkTab()
                else -> LocalTab()
            }
        }
    }
}

@Composable
fun LibraryTab() {
    val ctx = LocalContext.current
    val wm = remember { WorkManager.getInstance(ctx) }
    val works by wm.getWorkInfosByTagFlow("dl").collectAsState(initial = emptyList())
    var files by remember { mutableStateOf(listOf<Local>()) }
    var reload by remember { mutableIntStateOf(0) }
    val doneCount = works.count { it.state == WorkInfo.State.SUCCEEDED }

    LaunchedEffect(doneCount, reload) {
        files = withContext(Dispatchers.IO) { Store.listLocal(ctx) }
    }

    val active = works.filter {
        it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED
    }
    val failed = works.filter { it.state == WorkInfo.State.FAILED }

    fun nameOf(w: WorkInfo): String =
        w.tags.firstOrNull { it.startsWith("n:") }?.removePrefix("n:") ?: "video"

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (active.isNotEmpty()) {
            item { Text("Sedang diunduh", style = MaterialTheme.typography.titleMedium) }
            items(active, key = { it.id.toString() }) { w ->
                Column {
                    val waiting = w.state != WorkInfo.State.RUNNING
                    Text(nameOf(w) + if (waiting) " (menunggu Wi-Fi)" else "", maxLines = 2)
                    val p = w.progress.getInt("p", 0)
                    LinearProgressIndicator(
                        progress = { p / 100f },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                    )
                    TextButton(onClick = { wm.cancelWorkById(w.id) }) { Text("Batal") }
                }
            }
        }
        if (failed.isNotEmpty()) {
            item {
                Column {
                    failed.forEach { w ->
                        Text("Gagal: ${nameOf(w)} — ${w.outputData.getString("err") ?: "?"}")
                    }
                    TextButton(onClick = { wm.pruneWork() }) { Text("Bersihkan") }
                }
            }
        }
        item { ContinueRow() }
        item { Text("Tersimpan di HP", style = MaterialTheme.typography.titleMedium) }
        if (files.isEmpty()) {
            item { Text("Belum ada video. Buka tab Jaringan untuk mengunduh dari PC.") }
        }
        items(files, key = { it.id }) { f ->
            Row(
                Modifier.fillMaxWidth().clickable { playUri(ctx, f.uri, f.name) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Thumb(f.uri)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(f.name, maxLines = 2)
                    Text(Store.formatSize(f.size), style = MaterialTheme.typography.bodySmall)
                    ResumeBar(f.uri)
                }
                IconButton(onClick = { ResumeStore.clear(ctx, f.uri); Store.delete(ctx, f); reload++ }) {
                    Icon(Icons.Default.Delete, "Hapus")
                }
            }
        }
    }
}

@Composable
fun Browser(cfg: Cfg, onChangeServer: () -> Unit) {
    val ctx = LocalContext.current
    var stack by remember { mutableStateOf(listOf<String>()) }
    var entries by remember { mutableStateOf(listOf<SmbItem>()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val path = stack.joinToString("\\")
    var destLabel by remember { mutableStateOf(DlPrefs.label(ctx)) }
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                ctx.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (e: Exception) {
            }
            DlPrefs.setTree(ctx, uri.toString())
            destLabel = DlPrefs.label(ctx)
        }
    }

    LaunchedEffect(path, retry) {
        loading = true
        error = null
        try {
            entries = withContext(Dispatchers.IO) { SmbSession(cfg).use { it.list(path) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e.toString()
            entries = emptyList()
        }
        loading = false
    }
    BackHandler(enabled = stack.isNotEmpty()) { stack = stack.dropLast(1) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (stack.isNotEmpty()) {
                TextButton(onClick = { stack = stack.dropLast(1) }) { Text("⬆ Naik") }
            }
            Text(
                "\\\\${cfg.host}\\${cfg.share}\\$path",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
                maxLines = 2
            )
            TextButton(onClick = { retry++ }) { Text("↻") }
            TextButton(onClick = onChangeServer) { Text("Ganti PC") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Simpan ke: $destLabel",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
                maxLines = 2
            )
            TextButton(onClick = { treePicker.launch(null) }) { Text("Ubah") }
            if (DlPrefs.tree(ctx).isNotEmpty()) {
                TextButton(onClick = {
                    DlPrefs.setTree(ctx, "")
                    destLabel = DlPrefs.label(ctx)
                }) { Text("Default") }
            }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text("Gagal terhubung: $it", color = MaterialTheme.colorScheme.error) }
        LazyColumn(Modifier.fillMaxSize()) {
            items(entries, key = { it.name }) { item ->
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = item.isDir) { stack = stack + item.name }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(if (item.isDir) "📁" else "🎬", Modifier.padding(end = 12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.name, maxLines = 2)
                        if (!item.isDir) Text(Store.formatSize(item.size), style = MaterialTheme.typography.bodySmall)
                    }
                    Button(onClick = {
                        val full = (stack + item.name).joinToString("\\")
                        enqueueDownload(ctx, full, item.name, item.size, item.isDir)
                        Toast.makeText(
                            ctx,
                            if (item.isDir) "Mulai mengunduh folder: ${item.name}" else "Mulai mengunduh: ${item.name}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }) { Text(if (item.isDir) "Unduh folder" else "Unduh") }
                }
            }
        }
    }
}

@Composable
fun SettingsTab(onSaved: () -> Unit) {
    val ctx = LocalContext.current
    val c = remember { Cfg.load(ctx) }
    var host by remember { mutableStateOf(c.host) }
    var share by remember { mutableStateOf(c.share) }
    var user by remember { mutableStateOf(c.user) }
    var pass by remember { mutableStateOf(c.pass) }
    var domain by remember { mutableStateOf(c.domain) }

    Column(
        Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Koneksi ke PC Windows 10", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            host, { host = it }, Modifier.fillMaxWidth(),
            label = { Text("IP PC (contoh 192.168.1.10)") }, singleLine = true
        )
        OutlinedTextField(
            share, { share = it }, Modifier.fillMaxWidth(),
            label = { Text("Nama folder share (contoh Video)") }, singleLine = true
        )
        OutlinedTextField(
            user, { user = it }, Modifier.fillMaxWidth(),
            label = { Text("Username Windows") }, singleLine = true
        )
        OutlinedTextField(
            pass, { pass = it }, Modifier.fillMaxWidth(),
            label = { Text("Password") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation()
        )
        OutlinedTextField(
            domain, { domain = it }, Modifier.fillMaxWidth(),
            label = { Text("Domain / workgroup (boleh kosong)") }, singleLine = true
        )
        Button(onClick = {
            Cfg(host.trim(), share.trim().trim('\\', '/'), user.trim(), pass, domain.trim()).save(ctx)
            onSaved()
        }) { Text("Simpan") }
    }
}

fun playUri(ctx: Context, uri: Uri, title: String? = null) {
    ctx.startActivity(
        Intent(ctx, PlayerActivity::class.java)
            .setData(uri)
            .putExtra("title", title)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    )
}

@Composable
fun VideoRow(v: Local, showFolder: Boolean, onDelete: (Local) -> Unit) {
    val ctx = LocalContext.current
    SwipeRevealRow(onDelete = { onDelete(v) }) {
        Row(
            Modifier.fillMaxWidth()
                .clickable { playUri(ctx, v.uri, v.name) }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Thumb(v.uri)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(v.name, maxLines = 2)
                val meta = (if (showFolder) "${v.folder} · " else "") +
                    "${Store.formatSize(v.size)} · ${Store.formatDuration(v.durationMs)}"
                Text(meta, style = MaterialTheme.typography.bodySmall)
                ResumeBar(v.uri)
            }
        }
    }
}

@Composable
fun LocalTab() {
    val ctx = LocalContext.current
    val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
    else Manifest.permission.READ_EXTERNAL_STORAGE
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED)
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) {
            }
            playUri(ctx, uri)
        }
    }
    var videos by remember { mutableStateOf(listOf<Local>()) }
    var query by remember { mutableStateOf("") }
    var stack by remember { mutableStateOf(listOf<String>()) }
    val cur = stack.joinToString("/")

    // ---- Hapus file (geser baris ke kiri) ----
    var pendingDelete by remember { mutableStateOf<Local?>(null) }
    fun removed(v: Local) {
        videos = videos.filterNot { it.id == v.id }
        ResumeStore.clear(ctx, v.uri)
        Toast.makeText(ctx, "Dihapus: ${v.name}", Toast.LENGTH_SHORT).show()
    }
    val deleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        val v = pendingDelete
        pendingDelete = null
        if (v != null && res.resultCode == Activity.RESULT_OK) {
            if (Build.VERSION.SDK_INT == 29) {
                try {
                    ctx.contentResolver.delete(v.uri, null, null)
                } catch (e: Exception) {
                }
            }
            removed(v)
        }
    }
    fun requestDelete(v: Local) {
        try {
            ctx.contentResolver.delete(v.uri, null, null) // file milik aplikasi sendiri: langsung terhapus
            removed(v)
        } catch (e: SecurityException) {
            // File milik aplikasi lain: Android meminta persetujuan Anda lewat dialog sistem
            val sender = try {
                if (Build.VERSION.SDK_INT >= 30) {
                    MediaStore.createDeleteRequest(ctx.contentResolver, listOf(v.uri)).intentSender
                } else if (Build.VERSION.SDK_INT == 29 && e is RecoverableSecurityException) {
                    e.userAction.actionIntent.intentSender
                } else null
            } catch (e2: Exception) {
                null
            }
            if (sender != null) {
                pendingDelete = v
                deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
            } else {
                Toast.makeText(ctx, "Tidak bisa menghapus file ini", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Toast.makeText(ctx, "Gagal menghapus: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(granted) {
        if (granted) videos = withContext(Dispatchers.IO) { Store.listAllVideos(ctx) }
    }
    BackHandler(enabled = stack.isNotEmpty() && query.isBlank()) { stack = stack.dropLast(1) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (granted) {
                OutlinedTextField(
                    query, { query = it }, Modifier.weight(1f),
                    label = { Text("Cari video / folder") }, singleLine = true
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            TextButton(onClick = { picker.launch(arrayOf("video/*")) }) { Text("Pilih file") }
        }
        if (!granted) {
            Text(
                "Beri izin supaya video di HP muncul di sini, atau pakai Pilih file untuk memilih satu per satu.",
                modifier = Modifier.padding(vertical = 8.dp)
            )
            Button(onClick = { permLauncher.launch(perm) }) { Text("Izinkan akses video") }
        } else if (query.isNotBlank()) {
            // Hasil pencarian: daftar datar dari semua folder
            val q = query.trim().lowercase()
            val found = remember(videos, query) {
                videos.filter { it.name.lowercase().contains(q) || it.dir.lowercase().contains(q) }
            }
            LazyColumn(Modifier.fillMaxSize()) {
                items(found, key = { it.id }) { v -> VideoRow(v, showFolder = true, onDelete = { requestDelete(it) }) }
            }
        } else {
            val (folders, files) = remember(videos, cur) {
                val prefix = if (cur.isEmpty()) "" else "$cur/"
                val counts = linkedMapOf<String, Int>()
                val fl = mutableListOf<Local>()
                for (v in videos) {
                    if (v.dir == cur) {
                        fl += v
                    } else if (cur.isEmpty() || v.dir.startsWith(prefix)) {
                        val rest = if (cur.isEmpty()) v.dir else v.dir.removePrefix(prefix)
                        val first = rest.substringBefore('/')
                        if (first.isNotEmpty()) counts[first] = (counts[first] ?: 0) + 1
                    }
                }
                counts.toList().sortedWith { a, b -> naturalCompare(a.first, b.first) } to
                    fl.sortedWith { a, b -> naturalCompare(a.name, b.name) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (stack.isNotEmpty()) {
                    TextButton(onClick = { stack = stack.dropLast(1) }) { Text("⬆ Naik") }
                }
                Text(
                    if (cur.isEmpty()) "Penyimpanan" else cur,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                    maxLines = 2
                )
            }
            if (videos.isEmpty()) Text("Tidak ada video ditemukan.", modifier = Modifier.padding(vertical = 8.dp))
            LazyColumn(Modifier.fillMaxSize()) {
                if (cur.isEmpty()) item { ContinueRow() }
                items(folders, key = { "d:" + it.first }) { f ->
                    Row(
                        Modifier.fillMaxWidth().clickable { stack = stack + f.first }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("📁", Modifier.padding(end = 12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.first, maxLines = 2)
                            Text("${f.second} video", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                items(files, key = { it.id }) { v -> VideoRow(v, showFolder = false, onDelete = { requestDelete(it) }) }
            }
        }
    }
}
