package com.cinestash.firetv

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Deflater

/** Films made by mkvmerge with packed tracks must come out exactly like the same films unpacked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CompressedMkvTest {
  private val folder = File(System.getenv("CINESTASH_FILMS") ?: "none")

  private class Track : TrackOutput {
    val data = ByteArrayOutputStream(); val times = ArrayList<Long>(); var format: Format? = null
    override fun format(format: Format) { this.format = format }
    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, part: Int): Int {
      val b = ByteArray(length); val n = input.read(b, 0, length); if (n > 0) data.write(b, 0, n); return n }
    override fun sampleData(d: ParsableByteArray, length: Int, part: Int) { val b = ByteArray(length); d.readBytes(b, 0, length); data.write(b) }
    override fun sampleMetadata(time: Long, flags: Int, size: Int, offset: Int, crypto: TrackOutput.CryptoData?) { times.add(time) }
  }

  /** dropAt: the connection breaks there once, and the player carries on from where it was. */
  private fun read(name: String, e: Extractor, dropAt: Int = -1): List<Track> {
    val file = File(folder, name).readBytes(); val tracks = sortedMapOf<Int, Track>()
    e.init(object : ExtractorOutput {
      override fun track(id: Int, type: Int) = tracks.getOrPut(id) { Track() }
      override fun endTracks() {}
      override fun seekMap(map: SeekMap) {}
    })
    var at = 0; var drop = dropAt
    val reader = DataReader { b, o, n -> if (drop in 0..at) { drop = -1; throw java.io.IOException("dropped") }
      val c = minOf(n, file.size - at, 1500); if (c <= 0) C.RESULT_END_OF_INPUT else { System.arraycopy(file, at, b, o, c); at += c; c } }
    var input = DefaultExtractorInput(reader, 0, file.size.toLong()); val seek = PositionHolder()
    while (true) {
      val r = try { e.read(input, seek) } catch (x: java.io.IOException) { if (x.message != "dropped") throw x
        at = input.position.toInt(); input = DefaultExtractorInput(reader, input.position, file.size.toLong()); continue }
      if (r == Extractor.RESULT_END_OF_INPUT) break
      if (r == Extractor.RESULT_SEEK) { at = seek.position.toInt(); input = DefaultExtractorInput(reader, seek.position, file.size.toLong()) }
    }
    return tracks.values.toList()
  }
  private fun ours(flags: Int = 0) = CompressedMkv(DefaultSubtitleParserFactory(), flags)
  private fun same(a: List<Track>, b: List<Track>) {
    assertEquals(a.size, b.size)
    a.zip(b).forEach { (x, y) -> assertEquals(x.times, y.times); assertArrayEquals(x.data.toByteArray(), y.data.toByteArray()); assertEquals(x.format?.sampleMimeType, y.format?.sampleMimeType) }
  }

  @Test fun packedIsTheSameAsUnpacked() {
    org.junit.Assume.assumeTrue(folder.exists())
    val failure = runCatching { read("x-srt.mkv", MatroskaExtractor(DefaultSubtitleParserFactory())) }.exceptionOrNull()
    println("COMPRESSED before: ${failure?.message}")
    assertTrue(failure!!.message!!.contains("ContentCompAlgo 0 not supported"))      // the fault in the photo
    for (flags in listOf(0, MatroskaExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA)) {
      val srt = read("z-none.mkv", MatroskaExtractor(DefaultSubtitleParserFactory(), flags))
      assertEquals(3, srt.size); assertEquals(10, srt[2].times.size)
      same(srt, read("z-srt.mkv", ours(flags)))
      same(srt, read("z-none.mkv", ours(flags)))
      same(srt, read("z-all.mkv", ours(flags)))
      for (n in listOf("x-srt.mkv", "x-all.mkv")) same(srt, read(n, ours(flags)))
      val pgs = read("n-pgs.mkv", MatroskaExtractor(DefaultSubtitleParserFactory(), flags))
      assertTrue(pgs[2].times.size >= 9); assertTrue(pgs[2].data.size() > 1000)
      same(pgs, read("z-pgs.mkv", ours(flags)))
      same(pgs, read("x-pgs.mkv", ours(flags)))
      println("COMPRESSED flags=$flags subtitles ${srt[2].times.size} text, ${pgs[2].times.size} picture, ${read("z-ass.mkv", ours(flags))[2].times.size} ass")
    }
    val whole = read("z-all.mkv", ours())
    val r = java.util.Random(3); val length = File(folder, "z-all.mkv").length().toInt()
    repeat(40) { same(whole, read("z-all.mkv", ours(), r.nextInt(length))) }
  }

  private fun zip(b: ByteArray) = Deflater().run { setInput(b); finish(); val o = ByteArray(5000); val n = deflate(o); end(); o.copyOf(n) }
  @Test fun severalFramesInABlock() {
    val frames = listOf(ByteArray(700) { 1 }, ByteArray(255) { 2 }, ByteArray(3) { 3 }); val z = frames.map { zip(it) }
    val want = byteArrayOf(0x81.toByte(), 0, 5, 0x02, 2) + byteArrayOf(-1, -1, (700 - 510).toByte(), -1, 0) + frames.reduce { a, b -> a + b }
    val head = byteArrayOf(0x81.toByte(), 0, 5)
    assertArrayEquals(want, CompressedMkv.unpack(head + byteArrayOf(0x02, 2, z[0].size.toByte(), z[1].size.toByte()) + z.reduce { a, b -> a + b }, 4))
    val diff = z[1].size - z[0].size + 63
    assertArrayEquals(want, CompressedMkv.unpack(head + byteArrayOf(0x06, 2, (0x80 or z[0].size).toByte(), (0x80 or diff).toByte()) + z.reduce { a, b -> a + b }, 4))
    assertEquals(null, CompressedMkv.unpack(head + byteArrayOf(0, 9, 9, 9, 9), 4))
  }
}
