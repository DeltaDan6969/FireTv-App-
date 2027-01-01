package com.cinestash.firetv

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/**
 * Media3 refuses a whole MKV when one of its tracks is zlib-compressed, as subtitles often are. This
 * unpacks those tracks block by block before Media3 sees them. Tracks packed in a way nobody uses any
 * more (bzip2, LZO) are left out, and the rest of the film plays.
 */
@OptIn(UnstableApi::class)
class CompressedMkv(parsers: SubtitleParser.Factory, flags: Int) : MatroskaExtractor(parsers, flags) {
  private var number = 0L
  private var packing = NONE
  private val packed = HashMap<Long, Int>()      // track number -> how it's packed

  override fun startMasterElement(id: Int, contentPosition: Long, contentSize: Long) {
    if (id == TRACK_ENTRY) { number = 0; packing = NONE }
    if (id == COMPRESSION) packing = ZLIB        // what it means when the file doesn't say
    super.startMasterElement(id, contentPosition, contentSize)
  }

  override fun integerElement(id: Int, value: Long) {
    if (id == TRACK_NUMBER) number = value
    if (id == ALGORITHM) {
      packing = when (value) { 0L -> ZLIB; 3L -> NONE; else -> UNKNOWN }
      if (packing != NONE) return
    }
    super.integerElement(id, value)
  }

  override fun endMasterElement(id: Int) {
    if (id == TRACK_ENTRY) { if (packing == NONE) packed.remove(number) else packed[number] = packing }
    super.endMasterElement(id)
  }

  override fun binaryElement(id: Int, contentSize: Int, input: ExtractorInput) {
    if (packed.isEmpty() || (id != BLOCK && id != SIMPLE_BLOCK) || contentSize < 4) return super.binaryElement(id, contentSize, input)
    // Only looked at until all of it is here, so a dropped connection can start the block again.
    val start = ByteArray(minOf(contentSize, 8))
    input.peekFully(start, 0, start.size)
    input.resetPeekPosition()
    val length = Integer.numberOfLeadingZeros(start[0].toInt() and 0xFF) - 23      // of the track's number
    var track = (start[0].toInt() and (0xFF shr length)).toLong()
    for (i in 1 until minOf(length, start.size)) track = (track shl 8) or (start[i].toLong() and 0xFF)
    val how = packed[track] ?: return super.binaryElement(id, contentSize, input)
    val header = length + 3                      // its number, the time (2) and the flags (1)
    if (how == UNKNOWN || header > contentSize) return input.skipFully(contentSize)
    val block = ByteArray(contentSize)
    input.peekFully(block, 0, contentSize)
    input.skipFully(contentSize)
    val plain = unpack(block, header) ?: return  // a broken subtitle is no reason to stop the film
    var at = 0
    val reader = { b: ByteArray, offset: Int, n: Int ->
      val count = minOf(n, plain.size - at)
      if (count <= 0) C.RESULT_END_OF_INPUT else { System.arraycopy(plain, at, b, offset, count); at += count; count }
    }
    super.binaryElement(id, plain.size, DefaultExtractorInput(reader, 0, plain.size.toLong()))
  }

  companion object {
    private const val TRACK_ENTRY = 0xAE
    private const val TRACK_NUMBER = 0xD7
    private const val COMPRESSION = 0x5034
    private const val ALGORITHM = 0x4254
    private const val BLOCK = 0xA1
    private const val SIMPLE_BLOCK = 0xA3
    private const val NONE = 0
    private const val ZLIB = 1
    private const val UNKNOWN = 2
    private const val MOST = 64 * 1024 * 1024

    /** The block with each of its frames unpacked. Null if it can't be. */
    internal fun unpack(block: ByteArray, header: Int): ByteArray? {
      val lacing = (block[header - 1].toInt() and 0x06) shr 1
      if (lacing == 0) {
        val frame = inflate(block, header, block.size - header) ?: return null
        return block.copyOf(header) + frame
      }
      // Several frames in one block: unpack each, and write their new sizes the plain ("Xiph") way.
      var at = header
      fun byte() = block[at++].toInt() and 0xFF
      try {
        val count = byte() + 1
        val sizes = IntArray(count)
        when (lacing) {
          1 -> for (i in 0 until count - 1) { do { val b = byte(); sizes[i] += b } while (b == 255) }
          2 -> sizes.fill((block.size - at) / count)
          else -> for (i in 0 until count - 1) {
            val first = byte()
            val n = Integer.numberOfLeadingZeros(first) - 23
            var v = (first and (0xFF shr n)).toLong()
            for (k in 1 until n) v = (v shl 8) or byte().toLong()
            sizes[i] = (if (i == 0) v else sizes[i - 1] + v - ((1L shl (7 * n - 1)) - 1)).toInt()
          }
        }
        if (lacing != 2) sizes[count - 1] = block.size - at - sizes.sum()
        val frames = sizes.map { n -> inflate(block, at, n).also { at += n } ?: return null }
        val out = ByteArrayOutputStream()
        out.write(block, 0, header - 1)
        out.write((block[header - 1].toInt() and 0x06.inv()) or 0x02)
        out.write(count - 1)
        frames.dropLast(1).forEach { f -> repeat(f.size / 255) { out.write(255) }; out.write(f.size % 255) }
        frames.forEach { out.write(it) }
        return out.toByteArray()
      } catch (e: IndexOutOfBoundsException) { return null }
    }

    private fun inflate(data: ByteArray, from: Int, length: Int): ByteArray? {
      if (length <= 0 || from + length > data.size) return null
      val z = Inflater()
      try {
        z.setInput(data, from, length)
        val out = ByteArrayOutputStream(length * 3)
        val part = ByteArray(16 * 1024)
        while (!z.finished()) {
          val n = z.inflate(part)
          if (n == 0 && (z.needsInput() || z.needsDictionary())) return null
          out.write(part, 0, n)
          if (out.size() > MOST) return null
        }
        return out.toByteArray()
      } catch (e: java.util.zip.DataFormatException) { return null } finally { z.end() }
    }
  }
}

/** Media3's own readers, with [CompressedMkv] in place of the MKV one. */
@OptIn(UnstableApi::class)
class FilmReaders : ExtractorsFactory {
  private val usual = DefaultExtractorsFactory()
  private var parsers: SubtitleParser.Factory = DefaultSubtitleParserFactory()
  private var rawText = false

  override fun setSubtitleParserFactory(factory: SubtitleParser.Factory) = apply { parsers = factory; usual.setSubtitleParserFactory(factory) }
  @Suppress("DEPRECATION")
  @Deprecated("Media3 still calls it")
  override fun experimentalSetTextTrackTranscodingEnabled(enabled: Boolean) = apply { rawText = !enabled; usual.experimentalSetTextTrackTranscodingEnabled(enabled) }
  override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecs: Int) = apply { usual.experimentalSetCodecsToParseWithinGopSampleDependencies(codecs) }

  override fun createExtractors() = ours(usual.createExtractors())
  override fun createExtractors(uri: Uri, headers: Map<String, List<String>>) = ours(usual.createExtractors(uri, headers))

  private fun ours(list: Array<Extractor>): Array<Extractor> = Array(list.size) { i ->
    if (list[i] is MatroskaExtractor) CompressedMkv(parsers, if (rawText) MatroskaExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA else 0) else list[i]
  }
}
