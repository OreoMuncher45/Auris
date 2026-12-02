package com.music.bitchord.dsp

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Minimal POSIX ustar reader/writer.
 *
 * Preset archives are exactly what RootlessJamesDSP writes with jtar: a flat
 * tar of `dsp_*.xml` entries, an optional `liveprog` script and a `metadata`
 * text file.  Entry names are short, so the 100-byte name field is enough and
 * no pax/GNU extensions are needed.  Reading still honours the ustar `prefix`
 * field so an archive written by another tool opens too.
 */
object TarArchive {
    private const val BLOCK = 512
    private const val NAME_LEN = 100
    private const val PREFIX_LEN = 155

    data class Entry(val name: String, val data: ByteArray)

    /** Reads every regular-file entry.  Directories and links are skipped. */
    fun read(input: InputStream): List<Entry> {
        val entries = ArrayList<Entry>()
        val header = ByteArray(BLOCK)
        while (true) {
            if (!readFully(input, header)) break
            if (header.all { it == 0.toByte() }) break

            val name = cString(header, 0, NAME_LEN)
            val prefix = cString(header, 345, PREFIX_LEN)
            val fullName = if (prefix.isNotEmpty()) "$prefix/$name" else name
            val size = octal(header, 124, 12)
            val type = header[156].toInt().toChar()

            if (size < 0 || size > MAX_ENTRY_SIZE) {
                throw IllegalArgumentException("Tar entry '$fullName' has invalid size $size")
            }

            val data = ByteArray(size)
            if (size > 0 && !readFully(input, data)) {
                throw IllegalArgumentException("Tar entry '$fullName' is truncated")
            }
            skipPadding(input, size)

            // '0' and NUL are regular files; '5' is a directory.
            if (type == '0' || type == 0.toChar()) {
                entries.add(Entry(fullName, data))
            }
        }
        return entries
    }

    /** Writes [entries] in order, then the two zero blocks that end a tar. */
    fun write(output: OutputStream, entries: List<Entry>) {
        entries.forEach { entry ->
            val nameBytes = entry.name.toByteArray(Charsets.UTF_8)
            require(nameBytes.size <= NAME_LEN) { "Tar entry name too long: ${entry.name}" }

            val header = ByteArray(BLOCK)
            System.arraycopy(nameBytes, 0, header, 0, nameBytes.size)
            putOctal(header, 100, 8, 0b110100100) // 0644
            putOctal(header, 108, 8, 0)
            putOctal(header, 116, 8, 0)
            putOctal(header, 124, 12, entry.data.size.toLong())
            putOctal(header, 136, 12, System.currentTimeMillis() / 1000)
            header[156] = '0'.code.toByte()
            "ustar".toByteArray(Charsets.US_ASCII).copyInto(header, 257)
            header[262] = 0
            "00".toByteArray(Charsets.US_ASCII).copyInto(header, 263)
            // Checksum is computed with the checksum field filled with spaces.
            for (i in 148 until 156) header[i] = ' '.code.toByte()
            var checksum = 0
            header.forEach { checksum += it.toInt() and 0xff }
            putOctal(header, 148, 7, checksum.toLong())
            header[155] = ' '.code.toByte()

            output.write(header)
            output.write(entry.data)
            val padding = (BLOCK - entry.data.size % BLOCK) % BLOCK
            if (padding > 0) output.write(ByteArray(padding))
        }
        output.write(ByteArray(BLOCK * 2))
        output.flush()
    }

    fun write(output: OutputStream, vararg entries: Entry) = write(output, entries.toList())

    private fun readFully(input: InputStream, buffer: ByteArray): Boolean {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) return offset != 0
            offset += read
        }
        return true
    }

    private fun skipPadding(input: InputStream, size: Int) {
        val padding = (BLOCK - size % BLOCK) % BLOCK
        var remaining = padding
        while (remaining > 0) {
            val skipped = input.skip(remaining.toLong())
            if (skipped <= 0) {
                if (input.read() < 0) return
                remaining--
            } else {
                remaining -= skipped.toInt()
            }
        }
    }

    private fun cString(buffer: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val limit = minOf(offset + length, buffer.size)
        while (end < limit && buffer[end] != 0.toByte()) end++
        return String(buffer, offset, end - offset, Charsets.UTF_8)
    }

    private fun octal(buffer: ByteArray, offset: Int, length: Int): Int {
        val text = cString(buffer, offset, length).trim()
        if (text.isEmpty()) return 0
        return text.toIntOrNull(8) ?: -1
    }

    private fun putOctal(buffer: ByteArray, offset: Int, length: Int, value: Long) {
        val text = value.toString(8).padStart(length - 1, '0')
        val bytes = text.toByteArray(Charsets.US_ASCII)
        System.arraycopy(bytes, 0, buffer, offset, minOf(bytes.size, length - 1))
        buffer[offset + length - 1] = 0
    }

    private const val MAX_ENTRY_SIZE = 32 * 1024 * 1024

    /** Convenience for callers that build an archive in memory. */
    fun compose(entries: List<Entry>): ByteArray =
        ByteArrayOutputStream().also { write(it, entries) }.toByteArray()
}
