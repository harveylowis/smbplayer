package com.harvey.smbplayer

import android.content.Context
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.protocol.commons.EnumWithValue
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.share.DiskShare
import java.util.EnumSet
import java.util.concurrent.TimeUnit

data class Cfg(
    val host: String,
    val share: String,
    val user: String,
    val pass: String,
    val domain: String
) {
    fun isValid() = host.isNotBlank() && share.isNotBlank()

    fun save(c: Context) {
        c.getSharedPreferences("cfg", Context.MODE_PRIVATE).edit()
            .putString("host", host).putString("share", share)
            .putString("user", user).putString("pass", pass)
            .putString("domain", domain).apply()
    }

    companion object {
        fun load(c: Context): Cfg {
            val p = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)
            return Cfg(
                p.getString("host", "") ?: "",
                p.getString("share", "") ?: "",
                p.getString("user", "") ?: "",
                p.getString("pass", "") ?: "",
                p.getString("domain", "") ?: ""
            )
        }
    }
}

data class SmbItem(val name: String, val isDir: Boolean, val size: Long)

private val VIDEO_EXT = setOf(
    "mp4", "mkv", "avi", "mov", "wmv", "m4v", "ts", "webm", "flv", "mpg", "mpeg", "3gp"
)

fun isVideo(name: String) = name.substringAfterLast('.', "").lowercase() in VIDEO_EXT

class SmbSession(cfg: Cfg) : AutoCloseable {
    private val client: SMBClient
    private val connection: Connection
    val share: DiskShare

    init {
        val conf = SmbConfig.builder()
            .withTimeout(20, TimeUnit.SECONDS)
            .withSoTimeout(60, TimeUnit.SECONDS)
            .withReadBufferSize(1 shl 20)
            .build()
        client = SMBClient(conf)
        try {
            connection = client.connect(cfg.host)
            val auth = if (cfg.user.isBlank()) AuthenticationContext.guest()
            else AuthenticationContext(cfg.user, cfg.pass.toCharArray(), cfg.domain)
            share = connection.authenticate(auth).connectShare(cfg.share) as DiskShare
        } catch (e: Exception) {
            runCatching { client.close() }
            throw e
        }
    }

    fun list(path: String): List<SmbItem> {
        val hidden = FileAttributes.FILE_ATTRIBUTE_HIDDEN
        return share.list(path)
            .filter { it.fileName != "." && it.fileName != ".." }
            .filter { !EnumWithValue.EnumUtils.isSet(it.fileAttributes, hidden) }
            .map {
                SmbItem(
                    it.fileName,
                    EnumWithValue.EnumUtils.isSet(it.fileAttributes, FileAttributes.FILE_ATTRIBUTE_DIRECTORY),
                    it.endOfFile
                )
            }
            .filter { it.isDir || isVideo(it.name) }
            .sortedWith(compareByDescending<SmbItem> { it.isDir }.thenBy { it.name.lowercase() })
    }

    fun openRead(path: String): com.hierynomus.smbj.share.File =
        share.openFile(
            path,
            EnumSet.of(AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null
        )

    override fun close() {
        runCatching { share.close() }
        runCatching { connection.close() }
        runCatching { client.close() }
    }
}
