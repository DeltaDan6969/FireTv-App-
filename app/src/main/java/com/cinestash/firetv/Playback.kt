package com.cinestash.firetv

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

/** One video to play, as the Cinestash screens describe it. */
data class PlayRequest(
  val key: String,
  val url: String,
  val title: String,
  val subtitle: String,
  val resumeMs: Long,
  val hasNext: Boolean,
  val subs: List<SubFile>,
  /** The show's name, for remembering where its intro is; empty for films. */
  val show: String = "",
  /** "E5  The Title" for the Up next card. */
  val nextTitle: String = "",
  /** Searches opensubtitles.com for this video through the background service; empty without a key. */
  val onlineSearch: String = "",
  /** One online subtitle file: its number goes on the end. */
  val onlineFile: String = "",
) {
  data class SubFile(val url: String, val name: String, val ext: String, val lang: String = "")

  fun toJson(): String = JSONObject()
    .put("key", key).put("url", url).put("title", title).put("subtitle", subtitle)
    .put("resume", resumeMs / 1000.0).put("hasNext", hasNext).put("show", show).put("nextTitle", nextTitle)
    .put("onlineSearch", onlineSearch).put("onlineFile", onlineFile)
    .put("subs", JSONArray().apply { subs.forEach { put(JSONObject().put("url", it.url).put("name", it.name).put("ext", it.ext).put("lang", it.lang)) } })
    .toString()

  fun withResume(ms: Long) = copy(resumeMs = ms)

  companion object {
    fun parse(json: String): PlayRequest {
      val o = JSONObject(json)
      val subs = o.optJSONArray("subs") ?: JSONArray()
      return PlayRequest(
        key = o.getString("key"),
        url = o.getString("url"),
        title = o.optString("title"),
        subtitle = o.optString("subtitle"),
        resumeMs = (o.optDouble("resume", 0.0) * 1000).toLong(),
        hasNext = o.optBoolean("hasNext"),
        subs = (0 until subs.length()).map { i ->
          val s = subs.getJSONObject(i)
          SubFile(s.getString("url"), s.optString("name", "Subtitles"), s.optString("ext", "srt"), s.optString("lang"))
        },
        show = o.optString("show"),
        nextTitle = o.optString("nextTitle"),
        onlineSearch = o.optString("onlineSearch"),
        onlineFile = o.optString("onlineFile"),
      )
    }
  }
}

/** Opens videos in the full-screen player and reports back to the screens. */
object Playback {
  const val EXTRA_REQUEST = "request"

  fun open(context: Context, request: PlayRequest) {
    val intent = Intent(context, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
      .apply { if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    context.startActivity(intent.putExtra(EXTRA_REQUEST, request.toJson()))
  }

  /** Subtitles found online, for the screens to keep with the video. */
  fun reportSubtitles(key: String, sub: OnlineSubs.Found) = WebHost.playerEvent(JSONObject()
    .put("type", "subtitles").put("key", key)
    .put("sub", JSONObject().put("id", sub.id).put("language", sub.language).put("release", sub.release).put("hearing", sub.hearing)))

  /** progress, ended, next or closed, with the position and length in milliseconds. */
  fun report(type: String, key: String, positionMs: Long, durationMs: Long) {
    if (positionMs < 0 || durationMs <= 0) {
      if (type == "progress") return
    }
    WebHost.playerEvent(JSONObject()
      .put("type", type).put("key", key)
      .put("t", positionMs.coerceAtLeast(0) / 1000.0)
      .put("d", durationMs.coerceAtLeast(0) / 1000.0))
  }
}
