package com.trackforge.core.export

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/** Minimal PNG encoder (no Android/ImageIO dependency): 16-bit grayscale, used for BeamNG heightmaps. */
object PngWriter {
    fun gray16(width: Int, height: Int, values: IntArray): ByteArray {
        require(values.size == width * height)
        val raw = ByteArray(height * (1 + width * 2))
        var p = 0
        for (y in 0 until height) {
            raw[p++] = 0   // filter: none
            for (x in 0 until width) { val v = values[y * width + x].coerceIn(0, 65535); raw[p++] = (v shr 8).toByte(); raw[p++] = v.toByte() }
        }
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        fun chunk(type: String, data: ByteArray) {
            val len = data.size
            out.write(byteArrayOf((len shr 24).toByte(), (len shr 16).toByte(), (len shr 8).toByte(), len.toByte()))
            val td = type.toByteArray(Charsets.US_ASCII) + data
            out.write(td)
            val crc = CRC32().apply { update(td) }.value
            out.write(byteArrayOf((crc shr 24).toByte(), (crc shr 16).toByte(), (crc shr 8).toByte(), crc.toByte()))
        }
        val ihdr = ByteArrayOutputStream().apply {
            write(byteArrayOf((width shr 24).toByte(), (width shr 16).toByte(), (width shr 8).toByte(), width.toByte()))
            write(byteArrayOf((height shr 24).toByte(), (height shr 16).toByte(), (height shr 8).toByte(), height.toByte()))
            write(byteArrayOf(16, 0, 0, 0, 0))   // depth 16, colour type 0 (gray), deflate, filter 0, no interlace
        }.toByteArray()
        chunk("IHDR", ihdr)
        val d = Deflater(6); d.setInput(raw); d.finish()
        val buf = ByteArray(65536); val z = ByteArrayOutputStream()
        while (!d.finished()) { val k = d.deflate(buf); z.write(buf, 0, k) }
        d.end()
        chunk("IDAT", z.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }
}
