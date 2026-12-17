package com.harvey.smbplayer

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.rapid7.client.dcerpc.mssrvs.ServerService
import com.rapid7.client.dcerpc.transport.SMBTransportFactories
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

data class Host(val ip: String, val name: String)

/** Mencari PC/NAS di Wi-Fi yang sama: cek port SMB (445) di subnet, lalu ambil nama komputer lewat NetBIOS. */
object Discovery {

    private fun localIpv4(ctx: Context): Pair<Int, Int>? {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(net) ?: return null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        ) return null
        val lp = cm.getLinkProperties(net) ?: return null
        for (la in lp.linkAddresses) {
            val a = la.address
            if (a is Inet4Address && !a.isLoopbackAddress) {
                val b = a.address
                val ip = ((b[0].toInt() and 255) shl 24) or ((b[1].toInt() and 255) shl 16) or
                    ((b[2].toInt() and 255) shl 8) or (b[3].toInt() and 255)
                return ip to la.prefixLength
            }
        }
        return null
    }

    private fun ipString(i: Int) = "${(i ushr 24) and 255}.${(i ushr 16) and 255}.${(i ushr 8) and 255}.${i and 255}"

    /** @return false kalau HP tidak tersambung ke Wi-Fi/LAN. Host ditemukan dikirim lewat onFound (di thread pemanggil). */
    suspend fun scan(ctx: Context, onFound: (Host) -> Unit): Boolean {
        val me = localIpv4(ctx) ?: return false
        coroutineScope {
            val ch = Channel<Host>(Channel.UNLIMITED)
            val job = launch(Dispatchers.IO) {
                try {
                    probeAll(me.first, me.second) { ch.trySend(it) }
                } finally {
                    ch.close()
                }
            }
            for (h in ch) onFound(h)
            job.join()
        }
        return true
    }

    private suspend fun probeAll(ip: Int, prefix: Int, emit: (Host) -> Unit) = coroutineScope {
        val bits = prefix.coerceIn(24, 30) // maksimal 254 alamat supaya cepat dan hemat baterai
        val mask = -1 shl (32 - bits)
        val net = ip and mask
        val count = 1 shl (32 - bits)
        val sem = Semaphore(48)
        for (i in 1 until count - 1) {
            val target = net + i
            if (target == ip) continue
            launch { sem.withPermit { probe(target)?.let(emit) } }
        }
    }

    private fun probe(target: Int): Host? {
        val ip = ipString(target)
        try {
            Socket().use { it.connect(InetSocketAddress(ip, 445), 500) }
        } catch (e: Exception) {
            return null
        }
        return Host(ip, nbName(ip) ?: ip)
    }

    // ---- NetBIOS node status (UDP 137) untuk mendapatkan nama komputer Windows ----
    private fun nbName(ip: String): String? = try {
        DatagramSocket().use { s ->
            s.soTimeout = 700
            val q = nbstatQuery()
            s.send(DatagramPacket(q, q.size, InetAddress.getByName(ip), 137))
            val buf = ByteArray(1024)
            val p = DatagramPacket(buf, buf.size)
            s.receive(p)
            parseNbstat(buf, p.length)
        }
    } catch (e: Exception) {
        null
    }

    private fun nbstatQuery(): ByteArray {
        val b = ByteArrayOutputStream()
        b.write(byteArrayOf(0x13, 0x37, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        b.write(0x20)
        b.write("CK".toByteArray())
        repeat(15) { b.write("AA".toByteArray()) }
        b.write(0)
        b.write(byteArrayOf(0, 0x21, 0, 1))
        return b.toByteArray()
    }

    private fun parseNbstat(d: ByteArray, len: Int): String? {
        if (len < 57) return null
        val n = d[56].toInt() and 0xFF
        for (i in 0 until n) {
            val off = 57 + i * 18
            if (off + 18 > len) break
            val suffix = d[off + 15].toInt() and 0xFF
            val flags = ((d[off + 16].toInt() and 0xFF) shl 8) or (d[off + 17].toInt() and 0xFF)
            if (suffix == 0 && (flags and 0x8000) == 0) {
                return String(d, off, 15, Charsets.ISO_8859_1).trim()
            }
        }
        return null
    }
}

/** Mengambil daftar folder share (tanpa admin share seperti C$) dari server. */
object Shares {
    /** Melempar exception kalau login gagal. Daftar kosong = login berhasil tapi daftar tidak bisa dibaca. */
    fun list(host: String, user: String, pass: String): List<String> {
        val client = SMBClient(
            SmbConfig.builder()
                .withTimeout(15, TimeUnit.SECONDS)
                .withSoTimeout(30, TimeUnit.SECONDS)
                .build()
        )
        try {
            client.connect(host).use { conn ->
                val auth = if (user.isBlank()) AuthenticationContext.guest()
                else AuthenticationContext(user, pass.toCharArray(), "")
                val session = conn.authenticate(auth)
                return try {
                    val svc = ServerService(SMBTransportFactories.SRVSVC.getTransport(session))
                    svc.shares1
                        .filter { (it.type and 0xFFFF) == 0 && !it.netName.endsWith("$") }
                        .map { it.netName }
                        .sortedBy { it.lowercase() }
                } catch (e: Exception) {
                    emptyList()
                }
            }
        } finally {
            runCatching { client.close() }
        }
    }
}

@Composable
fun NetworkTab() {
    val ctx = LocalContext.current
    var cfg by remember { mutableStateOf(Cfg.load(ctx)) }
    var picking by remember { mutableStateOf(!cfg.isValid()) }
    if (!picking && cfg.isValid()) {
        Browser(cfg, onChangeServer = { picking = true })
    } else {
        ServerPicker(
            saved = cfg,
            onCancel = if (cfg.isValid()) ({ picking = false }) else null,
            onConnected = { c ->
                c.save(ctx)
                cfg = c
                picking = false
            }
        )
    }
}

@Composable
fun ServerPicker(saved: Cfg, onCancel: (() -> Unit)?, onConnected: (Cfg) -> Unit) {
    val ctx = LocalContext.current
    var hosts by remember { mutableStateOf(listOf<Host>()) }
    var scanning by remember { mutableStateOf(false) }
    var noWifi by remember { mutableStateOf(false) }
    var scanKey by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<Host?>(null) }

    LaunchedEffect(scanKey) {
        hosts = emptyList()
        noWifi = false
        scanning = true
        try {
            val ok = Discovery.scan(ctx) { h ->
                hosts = (hosts + h).distinctBy { it.ip }.sortedBy { it.name.lowercase() }
            }
            noWifi = !ok
        } finally {
            scanning = false
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Pilih PC di jaringan", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (scanning) "Mencari…" else "${hosts.size} perangkat ditemukan",
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall
            )
            TextButton(onClick = { scanKey++ }, enabled = !scanning) { Text("Cari ulang") }
        }
        if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (onCancel != null) {
            TextButton(onClick = onCancel) { Text("← Kembali ke \\\\${saved.host}\\${saved.share}") }
        }
        if (noWifi) {
            Text("HP belum tersambung ke Wi-Fi. Sambungkan ke Wi-Fi yang sama dengan PC, lalu tekan Cari ulang.")
        } else if (!scanning && hosts.isEmpty()) {
            Text(
                "Tidak ada PC ditemukan. Pastikan HP dan PC di Wi-Fi yang sama dan berbagi file Windows (SMB) aktif.",
            )
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(hosts, key = { it.ip }) { h ->
                Row(
                    Modifier.fillMaxWidth().clickable { selected = h }.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("🖥", Modifier.padding(end = 12.dp))
                    Column {
                        Text(h.name, maxLines = 1)
                        Text(h.ip, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }

    selected?.let { h ->
        ConnectDialog(
            host = h,
            saved = saved,
            onDismiss = { selected = null },
            onDone = { c -> selected = null; onConnected(c) }
        )
    }
}

@Composable
fun ConnectDialog(host: Host, saved: Cfg, onDismiss: () -> Unit, onDone: (Cfg) -> Unit) {
    val scope = rememberCoroutineScope()
    val same = saved.host == host.ip
    var user by remember { mutableStateOf(if (same) saved.user else "") }
    var pass by remember { mutableStateOf(if (same) saved.pass else "") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var shares by remember { mutableStateOf<List<String>?>(null) }
    var manualShare by remember { mutableStateOf("") }

    fun friendly(e: Exception): String {
        val m = e.message ?: e.toString()
        return if (m.contains("LOGON_FAILURE", true) || m.contains("ACCESS_DENIED", true))
            "Username atau password salah."
        else "Gagal terhubung: $m"
    }

    fun connect() {
        scope.launch {
            loading = true
            error = null
            try {
                shares = withContext(Dispatchers.IO) { Shares.list(host.ip, user.trim(), pass) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = friendly(e)
            }
            loading = false
        }
    }

    val list = shares
    AlertDialog(
        onDismissRequest = { if (!loading) onDismiss() },
        title = { Text(host.name) },
        text = {
            Column(
                Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (list == null) {
                    Text(host.ip, style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        user, { user = it }, Modifier.fillMaxWidth(),
                        label = { Text("Username Windows") }, singleLine = true
                    )
                    OutlinedTextField(
                        pass, { pass = it }, Modifier.fillMaxWidth(),
                        label = { Text("Password") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation()
                    )
                    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                } else if (list.isEmpty()) {
                    Text("Login berhasil, tapi daftar folder share tidak bisa dibaca otomatis. Ketik nama folder share:")
                    OutlinedTextField(
                        manualShare, { manualShare = it }, Modifier.fillMaxWidth(),
                        label = { Text("Nama share (contoh Video)") }, singleLine = true
                    )
                } else {
                    Text("Pilih folder share:")
                    list.forEach { name ->
                        Text(
                            "📁  $name",
                            Modifier.fillMaxWidth()
                                .clickable { onDone(Cfg(host.ip, name, user.trim(), pass, "")) }
                                .padding(vertical = 12.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (list == null) {
                Button(onClick = { connect() }, enabled = !loading) { Text("Hubungkan") }
            } else if (list.isEmpty()) {
                Button(
                    onClick = { onDone(Cfg(host.ip, manualShare.trim().trim('\\', '/'), user.trim(), pass, "")) },
                    enabled = manualShare.isNotBlank()
                ) { Text("Simpan") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !loading) { Text("Batal") } }
    )
}
