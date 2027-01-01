package com.cinestash.firetv

import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Fetches videos straight from the storage. The background service only says where they are: passing a
 * big film through it is too slow, as it runs on one thread and decrypts without the chip's help.
 * Anything else (subtitles), and a video it can't place, still comes through the service.
 */
@OptIn(UnstableApi::class)
class CloudSource(private val http: DefaultHttpDataSource) : BaseDataSource(true) {
  class Factory(private val http: DefaultHttpDataSource.Factory) : DataSource.Factory {
    override fun createDataSource() = CloudSource(http.createDataSource())
  }

  private class Place(val json: JSONObject, val at: Long = System.currentTimeMillis())

  private var uri: Uri? = null
  private var mega: MegaReader? = null
  private var left = 0L
  private var started = false
  private var video = false

  override fun open(dataSpec: DataSpec): Long {
    uri = dataSpec.uri
    video = dataSpec.uri.path == "/stream" && dataSpec.uri.host == "127.0.0.1" && !isSubtitle(dataSpec.uri)
    val place = if (video && !throughService) try { place(dataSpec.uri) } catch (e: Exception) { Log.w(TAG, "Using the service", e); null } else null
    if (place == null) return openHttp(dataSpec)
    if (place.has("url")) {
      val headers = HashMap(dataSpec.httpRequestHeaders)
      place.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> headers[k] = h.getString(k) } }
      try {
        return openHttp(dataSpec.buildUpon().setUri(place.getString("url")).setHttpRequestHeaders(headers).build())
      } catch (e: IOException) { places.remove(dataSpec.uri.toString()); throw e }
    }
    transferInitializing(dataSpec)
    val size = place.getLong("size")
    Speed.size = size
    if (dataSpec.position > size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
    left = if (dataSpec.length == C.LENGTH_UNSET.toLong()) size - dataSpec.position else minOf(dataSpec.length, size - dataSpec.position)
    mega = MegaReader(place.getString("mega"), bytes(place, "key"), bytes(place, "nonce"), size, dataSpec.position) {
      try { places.remove(dataSpec.uri.toString()); place(dataSpec.uri).getString("mega") } catch (e: Exception) { null }
    }
    started = true
    transferStarted(dataSpec)
    return left
  }

  private fun openHttp(spec: DataSpec): Long {
    transferInitializing(spec)
    val length = http.open(spec)
    if (video && length > 0) Speed.size = spec.position + length
    started = true
    transferStarted(spec)
    return length
  }

  override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
    if (length == 0) return 0
    val m = mega
    val n = if (m == null) http.read(buffer, offset, length) else {
      if (left == 0L) return C.RESULT_END_OF_INPUT
      try { m.read(buffer, offset, minOf(length.toLong(), left).toInt()) }
      catch (e: java.io.InterruptedIOException) { throw e }
      catch (e: IOException) { uri?.let { places.remove(it.toString()) }; throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) }
    }
    if (n > 0) {
      left -= n
      if (m == null && video) Speed.add(n)
      bytesTransferred(n)
    }
    return n
  }

  override fun getUri(): Uri? = uri

  override fun close() {
    uri = null
    try { mega?.close(); mega = null; http.close() } finally { if (started) { started = false; transferEnded() } }
  }

  private fun bytes(o: JSONObject, name: String) = Base64.decode(o.getString(name), Base64.DEFAULT)

  companion object {
    private const val TAG = "CinestashCloud"
    private const val KEEP_MS = 10 * 60_000L
    private val places = ConcurrentHashMap<String, Place>()

    /** The older, slower way, for a film that can't be read the direct way. */
    @Volatile var throughService = false

    private fun isSubtitle(uri: Uri) = Regex("\\.(srt|vtt|ass|ssa|sub)$", RegexOption.IGNORE_CASE).containsMatchIn(uri.getQueryParameter("path").orEmpty())

    /** Forgets the links, so that they're asked for again. */
    fun forget() = places.clear()

    private fun place(stream: Uri): JSONObject {
      val key = stream.toString()
      places[key]?.takeIf { System.currentTimeMillis() - it.at < KEEP_MS }?.let { return it.json }
      val c = URL(stream.buildUpon().path("/direct").build().toString()).openConnection() as HttpURLConnection
      c.connectTimeout = 5_000
      c.readTimeout = 30_000
      try {
        if (c.responseCode != 200) throw IOException("The service answered ${c.responseCode}")
        val json = JSONObject(c.inputStream.bufferedReader().readText())
        if (!json.has("mega") && !json.has("url")) throw IOException("No link")
        places[key] = Place(json)
        return json
      } finally { c.disconnect() }
    }
  }
}
