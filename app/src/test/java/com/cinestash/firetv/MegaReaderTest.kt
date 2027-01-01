package com.cinestash.firetv

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/** Against a pretend MEGA: slow connections, some that stop or break, and links that run out. */
class MegaReaderTest {
  private val key = ByteArray(16) { (it * 7).toByte() }
  private val nonce = ByteArray(8) { (it + 1).toByte() }
  private val plain = ByteArray(60 * 1024 * 1024 + 12345).also { java.util.Random(1).nextBytes(it) }
  private val locked = Cipher.getInstance("AES/CTR/NoPadding").run {
    init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(nonce + ByteArray(8))); doFinal(plain)
  }

  private inner class Mega(val perSecond: Int, val fault: (Int) -> String?) : AutoCloseable {
    val server = ServerSocket(0)
    val asked = AtomicInteger()
    val url = "http://127.0.0.1:${server.localPort}"
    init { thread(isDaemon = true) { try { while (true) { val s = server.accept(); thread(isDaemon = true) { try { serve(s) } catch (_: IOException) {} } } } catch (_: IOException) {} } }
    private fun serve(s: java.net.Socket) = s.use {
      val input = s.getInputStream().bufferedReader()
      val out = s.getOutputStream()
      while (true) {
        val line = input.readLine() ?: return@use
        while (!input.readLine().isNullOrEmpty()) {}
        val (from, to) = Regex("/(\\d+)-(\\d+) ").find(line)!!.destructured.let { it.component1().toInt() to it.component2().toInt() }
        val what = fault(asked.incrementAndGet())
        Thread.sleep(40)
        if (what == "gone" || "/old/" in line) { out.write("HTTP/1.1 403 No\r\nContent-Length: 0\r\n\r\n".toByteArray()); out.flush(); continue }
        if (what == "quota") { out.write("HTTP/1.1 509 No\r\nContent-Length: 0\r\n\r\n".toByteArray()); out.flush(); continue }
        out.write("HTTP/1.1 200 OK\r\nContent-Length: ${to - from + 1}\r\n\r\n".toByteArray())
        var at = from
        while (at <= to) {
          val n = minOf(perSecond / 20, to - at + 1)
          out.write(locked, at, n); out.flush(); at += n
          Thread.sleep(50)
          if (what == "drop" && at - from > 300_000) return@use
          if (what == "stall" && at - from > 300_000) Thread.sleep(60_000)
        }
      }
    }
    override fun close() = server.close()
  }

  private fun all(r: MegaReader, from: Int): Pair<ByteArray, Long> {
    val out = ByteArray(plain.size - from); val buf = ByteArray(50_000); var at = 0; var worst = 0L
    while (true) {
      val t = System.nanoTime()
      val n = r.read(buf, 0, buf.size)
      worst = maxOf(worst, (System.nanoTime() - t) / 1_000_000)
      if (n < 0) break
      System.arraycopy(buf, 0, out, at, n); at += n
    }
    assertEquals(out.size, at)
    return out to worst
  }

  @Test fun fastFromManySlowConnections() = Mega(3_000_000) { null }.use { m ->
    val from = 1_000_003
    val t = System.nanoTime()
    val r = MegaReader(m.url + "/f", key, nonce, plain.size.toLong(), from.toLong()) { null }
    val (got, worst) = all(r, from)
    val mbps = got.size * 8L / ((System.nanoTime() - t) / 1000)
    println("MEGA one connection 24 Mbps -> $mbps Mbps, longest wait $worst ms")
    assertArrayEquals(plain.copyOfRange(from, plain.size), got)
    assertTrue("$mbps", mbps > 90)
  }

  @Test fun carriesOnThroughFaults() = Mega(4_000_000) { n -> if (n % 9 == 4) "drop" else if (n == 7) "stall" else if (n == 12) "gone" else null }.use { m ->
    val r = MegaReader(m.url + "/f", key, nonce, plain.size.toLong(), 0) { m.url + "/g" }
    val (got, worst) = all(r, 0)
    println("with faults: longest wait $worst ms, ${m.asked.get()} requests")
    assertArrayEquals(plain, got)
    assertTrue("$worst", worst < 5_000)
  }

  @Test fun oldLinkIsRenewed() = Mega(40_000_000) { null }.use { m ->
    val (got, _) = all(MegaReader(m.url + "/old/f", key, nonce, plain.size.toLong(), 16) { m.url + "/new" }, 16)
    assertArrayEquals(plain.copyOfRange(16, plain.size), got)
  }

  @Test fun usedUpAllowanceStops() = Mega(4_000_000) { "quota" }.use { m ->
    val r = MegaReader(m.url + "/f", key, nonce, plain.size.toLong(), 0) { null }
    try { r.read(ByteArray(10), 0, 10); throw AssertionError("should stop") } catch (e: IOException) { assertTrue(e.message!!.contains("509")) }
    r.close()
  }

  @Test fun whatAFilmNeeds() {
    Speed.size = 93_000_000_000
    assertEquals(82, Speed.needs(150 * 60_000L))
    assertEquals(0, Speed.needs(-1))
  }
}
