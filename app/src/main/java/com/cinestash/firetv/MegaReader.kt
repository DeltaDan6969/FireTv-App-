package com.cinestash.firetv

import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Reads a MEGA file from [start]. MEGA limits how fast each connection goes, so the file comes in
 * parts over several connections at once. Each is decrypted as it arrives, on its own thread and with
 * the chip's own AES, and can be read before it has finished. A part that fails or crawls carries on over a new connection.
 */
class MegaReader(
  private var link: String,
  key: ByteArray,
  private val nonce: ByteArray,
  private val size: Long,
  start: Long,
  private val client: OkHttpClient = http,
  /** A new download link, for when MEGA refuses the old one. */
  private val renew: () -> String?,
) {
  private inner class Part(val from: Long, val length: Int, val data: ByteArray) {
    var filled = 0                 // decrypted bytes ready to read
    var error: IOException? = null
    var call: Call? = null
    var began = 0L                 // when this connection started, and from where
    var beganAt = 0
    var restarts = 0
  }

  private val secret = SecretKeySpec(key, "AES")
  private val lock = Object()
  private val parts = ArrayDeque<Part>()
  private val spare = ArrayList<ByteArray>()
  private var next = start - start % 16
  private var skip = (start % 16).toInt()
  private var taken = 0            // bytes read from the first part
  private var finished = 0         // parts read to the end
  private var closed = false

  init { synchronized(lock) { fill() } }

  /** Fetches few parts at first, as the player often looks at only a little before jumping elsewhere. */
  private fun fill() {
    val lanes = if (finished < 2) 3 else LANES
    while (!closed && parts.size < lanes && next < size) {
      val length = minOf(PART.toLong(), size - next).toInt()
      val p = Part(next, length, spare.removeLastOrNull() ?: ByteArray(PART))
      next += length
      parts.addLast(p)
      threads.execute { download(p) }
    }
  }

  private fun download(p: Part) {
    var tries = 0
    while (true) {
      val at: Int
      val used: String
      val call: Call
      synchronized(lock) {
        if (closed || p.filled == p.length) return
        at = p.filled - p.filled % 16
        used = link
        call = client.newCall(Request.Builder().url("$used/${p.from + at}-${p.from + p.length - 1}").header("Accept-Encoding", "identity").build())
        p.call = call
        p.began = System.nanoTime()
        p.beganAt = p.filled
      }
      var status = 0
      val before = p.filled
      val problem: IOException = try {
        call.execute().use { r ->
          status = r.code
          if (status >= 400) throw IOException("MEGA answered $status")
          // Anything but the exact part would be decrypted into nonsense.
          val sent = r.body!!.contentLength()
          if (sent >= 0 && sent != (p.length - at).toLong()) throw IOException("MEGA sent the wrong part")
          val body = r.body!!.byteStream()
          val cipher = cipherAt(p.from + at)
          val chunk = ByteArray(64 * 1024)
          val plain = ByteArray(chunk.size + 16)
          var pos = at
          while (pos < p.length) {
            val n = body.read(chunk, 0, minOf(chunk.size, p.length - pos))
            if (n < 0) throw IOException("MEGA closed the connection")
            val made = cipher.update(chunk, 0, n, plain, 0)
            Speed.add(n)
            synchronized(lock) {
              if (closed) return
              System.arraycopy(plain, 0, p.data, pos, made)
              pos += made
              if (pos > p.filled) p.filled = pos
              lock.notifyAll()
            }
          }
        }
        return
      } catch (e: IOException) { e }
      synchronized(lock) {
        if (closed) return
        if (p.filled > before) tries = 0
        // 509: the account's allowance is used up, so asking again won't help.
        if (status == 509 || ++tries >= TRIES) { p.error = problem; lock.notifyAll(); return }
      }
      try {
        if (status >= 400) newLink(used)
        Thread.sleep(if (tries <= 1) 50L else 300L * tries)
      } catch (_: InterruptedException) { return }
    }
  }

  private val renewing = Any()
  private fun newLink(old: String) = synchronized(renewing) {
    if (synchronized(lock) { link } != old) return@synchronized
    val fresh = renew() ?: return@synchronized
    synchronized(lock) { link = fresh }
  }

  private fun cipherAt(position: Long): Cipher {
    val iv = ByteBuffer.allocate(16).put(nonce, 0, 8).putLong(position / 16).array()
    return Cipher.getInstance("AES/CTR/NoPadding").apply { init(Cipher.DECRYPT_MODE, secret, IvParameterSpec(iv)) }
  }

  /** -1 at the end of the file. Waits for the first bytes, never for a whole part. */
  fun read(buffer: ByteArray, offset: Int, length: Int): Int {
    if (length == 0) return 0
    synchronized(lock) {
      while (true) {
        if (closed) throw IOException("Closed")
        val p = parts.firstOrNull() ?: return -1
        if (skip > 0 && p.filled >= skip) { taken = skip; skip = 0 }
        val ready = if (skip > 0) 0 else p.filled - taken
        if (ready > 0) {
          val n = minOf(ready, length)
          System.arraycopy(p.data, taken, buffer, offset, n)
          taken += n
          if (taken == p.length) {
            parts.removeFirst()
            if (spare.size < 2) spare.add(p.data)
            taken = 0
            finished++
            fill()
          }
          return n
        }
        p.error?.let { throw it }
        unstick(p)
        try { lock.wait(250) } catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw java.io.InterruptedIOException() }
      }
    }
  }

  /** The film is waiting for this part: if its connection is crawling, the rest of it comes over a new one. */
  private fun unstick(p: Part) {
    val call = p.call ?: return
    val ms = (System.nanoTime() - p.began) / 1_000_000
    if (ms < 2_500L * (p.restarts + 1)) return
    val left = p.length - p.filled
    val perMs = (p.filled - p.beganAt) / ms.toDouble()
    if (perMs > 0 && left / perMs < 1_500) return
    p.restarts++
    p.began = System.nanoTime()
    p.call = null
    threads.execute { call.cancel() }       // download() sees the failure and asks again from where it got to
  }

  fun close() {
    val calls: List<Call>
    synchronized(lock) {
      closed = true
      calls = parts.mapNotNull { it.call }
      parts.clear()
      spare.clear()
      lock.notifyAll()
    }
    threads.execute { calls.forEach { it.cancel() } }
  }

  companion object {
    const val PART = 2 * 1024 * 1024
    const val LANES = 8
    private const val TRIES = 6
    private val threads = Executors.newCachedThreadPool { r -> Thread(r, "cinestash-mega").apply { isDaemon = true } }
    /** HTTP/1.1, so that every part really has its own connection. */
    val http: OkHttpClient by lazy {
      OkHttpClient.Builder().protocols(listOf(Protocol.HTTP_1_1)).connectionPool(ConnectionPool(LANES + 2, 1, TimeUnit.MINUTES))
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
    }
  }
}

/** How fast the video is arriving, and how big it is. */
object Speed {
  private val seconds = LongArray(4)
  private val stamps = LongArray(4)
  @Volatile var size = 0L

  @Synchronized fun add(bytes: Int, now: Long = System.nanoTime() / 1_000_000_000) {
    val i = (now % 4).toInt()
    if (stamps[i] != now) { stamps[i] = now; seconds[i] = 0 }
    seconds[i] += bytes.toLong()
  }

  /** Megabits a second, over the last 3 whole seconds. */
  @Synchronized fun mbps(now: Long = System.nanoTime() / 1_000_000_000): Int =
    ((0..3).filter { now - stamps[it] in 1..3 }.sumOf { seconds[it] } * 8 / 3 / 1_000_000).toInt()

  /** What a film this size needs on average. 0 if that isn't known yet. */
  fun needs(durationMs: Long): Int = if (size <= 0 || durationMs < 60_000) 0 else (size * 8 / durationMs / 1000).toInt()
}
