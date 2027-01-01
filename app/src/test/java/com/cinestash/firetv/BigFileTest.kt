package com.cinestash.firetv

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/** A pretend 93 GB MEGA file, read from all over the way a player does: every byte must be right. */
class BigFileTest {
  private val key = ByteArray(16) { (it * 7).toByte() }
  private val nonce = ByteArray(8) { (it + 1).toByte() }
  private val size = 93_123_456_789L

  private fun plain(from: Long, n: Int) = ByteArray(n) { i -> val p = from + i; ((p xor (p ushr 8) xor (p ushr 17) xor (p ushr 31)) * 31).toByte() }
  /** Locked block by block from AES itself, so it doesn't share the reader's own sums. */
  private fun locked(from: Long, n: Int): ByteArray {
    val ecb = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES")) }
    val first = from / 16; val blocks = ((from + n + 15) / 16 - first).toInt()
    val counters = ByteBuffer.allocate(blocks * 16)
    for (b in 0 until blocks) { counters.put(nonce); counters.putInt(((first + b) ushr 32).toInt()); counters.putInt((first + b).toInt()) }
    val stream = ecb.doFinal(counters.array()); val out = plain(from, n); val shift = (from % 16).toInt()
    for (i in out.indices) out[i] = (out[i].toInt() xor stream[i + shift].toInt()).toByte()
    return out
  }

  private fun server(ignoreEvery: Int = 0) = ServerSocket(0).also { server ->
    val asked = java.util.concurrent.atomic.AtomicInteger()
    thread(isDaemon = true) { try { while (true) { val s = server.accept(); thread(isDaemon = true) { try { s.use {
      val input = s.getInputStream().bufferedReader(); val out = s.getOutputStream()
      while (true) {
        val line = input.readLine() ?: return@use
        while (!input.readLine().isNullOrEmpty()) {}
        val (a, b) = Regex("/(\\d+)-(\\d+) ").find(line)!!.destructured
        var from = a.toLong(); val to = b.toLong()
        val wrong = ignoreEvery > 0 && asked.incrementAndGet() % ignoreEvery == 0
        if (wrong) from = 0          // sends the file from its start instead of the part asked for
        val total = if (wrong) size else to - from + 1
        out.write("HTTP/1.1 200 OK\r\nContent-Length: $total\r\n\r\n".toByteArray())
        var left = total
        while (left > 0) { val n = minOf(65_536L, left).toInt(); out.write(locked(from, n)); from += n; left -= n }
        out.flush()
      }
    } } catch (_: IOException) {} } } } catch (_: IOException) {} }
  }

  private fun jumpAround(server: ServerSocket, jumps: Int) {
    val r = java.util.Random(5)
    val places = listOf(0L, size - 1, size - 5_000_000, 4_294_967_296L - 40, 68_719_476_736L - 1_000_003, 2_147_483_647L) + List(jumps) { (r.nextDouble() * (size - 4_000_000)).toLong() }
    val buffer = ByteArray(70_000)
    for (start in places) {
      val m = MegaReader("http://127.0.0.1:${server.localPort}/f", key, nonce, size, start) { null }
      var at = start; val end = minOf(size, start + 100_000 + r.nextInt(5_000_000))
      while (at < end) {
        val n = m.read(buffer, 0, 1 + r.nextInt(buffer.size))
        if (n < 0) { assertEquals(size, at); break }
        val want = plain(at, n)
        for (i in 0 until n) if (buffer[i] != want[i]) throw AssertionError("wrong byte at ${at + i}, started at $start")
        at += n
      }
      m.close()
    }
  }

  @Test fun everyByteIsRight() = server().use { jumpAround(it, 25) }
  @Test fun wrongPartIsNotUsed() = server(6).use { jumpAround(it, 8) }
}
