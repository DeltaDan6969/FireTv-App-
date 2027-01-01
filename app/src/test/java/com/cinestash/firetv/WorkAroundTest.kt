package com.cinestash.firetv

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.ui.PlayerView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.net.ServerSocket
import java.net.URLDecoder
import kotlin.concurrent.thread

/** Opens real films from a pretend service: good ones, and ones that arrive as nonsense the direct way. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkAroundTest {
  private val folder = File(System.getenv("CINESTASH_FILMS") ?: "none")
  private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

  private fun open(film: String, broken: Boolean, direct: Boolean = true): Pair<Long, String> = ServerSocket(0).use { server ->
    val good = File(folder, film).readBytes()
    val bad = good.copyOf().also { java.util.Arrays.fill(it, 200, it.size, 0) }
    thread(isDaemon = true) { try { while (true) { val s = server.accept(); thread(isDaemon = true) { try { s.use {
      val input = s.getInputStream().bufferedReader(); val path = URLDecoder.decode(input.readLine().split(" ")[1], "UTF-8")
      var from = 0
      while (true) { val h = input.readLine(); if (h.isNullOrEmpty()) break; Regex("(?i)range: bytes=(\\d+)-").find(h)?.let { from = it.groupValues[1].toInt() } }
      val out = s.getOutputStream()
      if (path.startsWith("/direct")) {
        val b = "{\"url\":\"http://127.0.0.1:${server.localPort}/cloud\",\"headers\":{}}".toByteArray()
        out.write((if (direct) "HTTP/1.1 200 OK" else "HTTP/1.1 502 No").plus("\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n").toByteArray()); out.write(b)
      } else {
        val data = if (broken && path.startsWith("/cloud")) bad else good
        out.write("HTTP/1.1 206 OK\r\nContent-Range: bytes $from-${data.size - 1}/${data.size}\r\nContent-Length: ${data.size - from}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(data, from, data.size - from)
      }
      out.flush()
    } } catch (_: Exception) {} } } } catch (_: Exception) {} }
    val request = PlayRequest("k$film$broken", "http://127.0.0.1:${server.localPort}/stream?source=s&path=/$film", film, "", 0, false, emptyList())
    val c = Robolectric.buildActivity(PlayerActivity::class.java, Intent().putExtra(Playback.EXTRA_REQUEST, request.toJson())).setup()
    val views = all(c.get().findViewById(android.R.id.content))
    val player = views.filterIsInstance<PlayerView>().single().player!!
    val end = System.currentTimeMillis() + 12_000
    while (System.currentTimeMillis() < end && player.duration == C.TIME_UNSET && views.none { it is TextView && it.isShown && "couldn't" in it.text }) {
      shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(15)
    }
    val said = views.filterIsInstance<TextView>().firstOrNull { it.isShown && "couldn't" in it.text }?.text.toString()
    val length = player.duration
    println("WORKAROUND $film broken=$broken length=$length route=${if (CloudSource.throughService) "service" else "direct"} said=${said.replace('\n', '|')}")
    c.destroy()
    length to said
  }

  @Test fun films() {
    org.junit.Assume.assumeTrue(folder.exists())
    for (film in listOf("hevc.mkv", "x-srt.mkv", "x-pgs.mkv", "film.mp4")) {
      assertTrue(film, open(film, false).first in 11_500..12_500)
      assertEquals(false, CloudSource.throughService)
      assertTrue("$film the other way", open(film, true).first in 11_500..12_500)
      assertEquals(true, CloudSource.throughService)
    }
  }
}
