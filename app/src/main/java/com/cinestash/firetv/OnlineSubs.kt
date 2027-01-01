package com.cinestash.firetv

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

/** Asks the background service for subtitles from opensubtitles.com. Answers arrive on the main thread. */
object OnlineSubs {
  data class Found(val id: Long, val language: String, val release: String, val downloads: Int, val hearing: Boolean) {
    private val languageName: String get() = Locale.forLanguageTag(language).getDisplayLanguage(Locale.ENGLISH).ifEmpty { language }
    /** The same name the screens give them. */
    val name: String get() = languageName + " · " + release + if (hearing) " · SDH" else ""
    val detail: String get() = listOfNotNull(languageName, "%,d downloads".format(downloads), if (hearing) "for the hard of hearing" else null).joinToString(" · ")
  }

  fun parse(json: String): List<Found> {
    val list = JSONObject(json).getJSONArray("results")
    return (0 until list.length()).map { i ->
      val o = list.getJSONObject(i)
      Found(o.getLong("id"), o.optString("language"), o.optString("release"), o.optInt("downloads"), o.optBoolean("hearing"))
    }
  }

  fun search(url: String, done: (List<Found>?, String?) -> Unit) = get(url) { text, error ->
    if (text == null) done(null, error)
    else try { done(parse(text), null) } catch (e: org.json.JSONException) { done(null, PROBLEM) }
  }

  /** Has the service download them, so the player finds them ready. done(null) when they are. */
  fun fetch(url: String, done: (String?) -> Unit) = get(url) { text, error -> done(if (text.isNullOrBlank()) error ?: PROBLEM else null) }

  private const val PROBLEM = "Couldn't get the subtitles"

  private fun get(url: String, done: (String?, String?) -> Unit) {
    val main = Handler(Looper.getMainLooper())
    thread(name = "online-subtitles") {
      var text: String? = null
      var error: String? = null
      try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 60_000
        if (c.responseCode == 200) text = c.inputStream.bufferedReader().readText()
        else error = try { JSONObject(c.errorStream.bufferedReader().readText()).getString("error") } catch (e: Exception) { PROBLEM }
        c.disconnect()
      } catch (e: Exception) { error = PROBLEM }
      main.post { done(text, error) }
    }
  }
}
