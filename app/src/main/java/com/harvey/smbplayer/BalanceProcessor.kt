package com.harvey.smbplayer

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer

/**
 * Pengatur level kiri/kanan. 1.0 = 100%. Dipasang di jalur audio ExoPlayer,
 * jadi bekerja untuk semua file dan semua output (speaker, earphone, bluetooth).
 */
class BalanceProcessor : BaseAudioProcessor() {
    @Volatile var left = 1f
    @Volatile var right = 1f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        return if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT && inputAudioFormat.channelCount >= 2) {
            inputAudioFormat
        } else {
            AudioProcessor.AudioFormat.NOT_SET // processor non-aktif untuk format lain
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val out = replaceOutputBuffer(size)
        val l = left
        val r = right
        if (l == 1f && r == 1f) {
            out.put(inputBuffer)
        } else {
            val ch = inputAudioFormat.channelCount
            var c = 0
            while (inputBuffer.remaining() >= 2) {
                val s = inputBuffer.getShort().toInt()
                out.putShort((s * gain(c, l, r)).toInt().coerceIn(-32768, 32767).toShort())
                c = if (c + 1 == ch) 0 else c + 1
            }
            while (inputBuffer.hasRemaining()) out.put(inputBuffer.get())
        }
        out.flip()
    }

    // Urutan kanal Android: FL, FR, FC, LFE, BL, BR, SL, SR
    private fun gain(c: Int, l: Float, r: Float): Float = when {
        c == 0 -> l
        c == 1 -> r
        c >= 4 -> if (c % 2 == 0) l else r
        else -> 1f
    }
}
