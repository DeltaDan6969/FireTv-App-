package com.cinestash.firetv

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout

/** The player settings, kept between videos (like the iPhone app). Intro positions are kept per show. */
@OptIn(UnstableApi::class)
class PlayerPrefs(context: Context) {
  private val p = context.getSharedPreferences("player", Context.MODE_PRIVATE)

  enum class SubSize(val title: String, val scale: Float) { SMALL("Small", 0.8f), MEDIUM("Medium", 1f), LARGE("Large", 1.25f), HUGE("Extra large", 1.55f) }
  enum class SubColour(val title: String, val argb: Int) {
    WHITE("White", Color.WHITE), YELLOW("Yellow", 0xFFFFE633.toInt()), CYAN("Cyan", 0xFF66E6FF.toInt()),
    GREEN("Green", 0xFF7CFF8A.toInt()), PINK("Pink", 0xFFFF8AD8.toInt())
  }
  enum class SubBackdrop(val title: String) { SHADOW("Shadow"), OUTLINE("Outline"), BOX("Dark box") }
  enum class SubFont(val title: String, val family: Typeface) {
    STANDARD("Standard", Typeface.SANS_SERIF), SERIF("Serif", Typeface.SERIF), TYPEWRITER("Typewriter", Typeface.MONOSPACE)
  }
  enum class SubLift(val title: String, val fraction: Float) { LOW("Low", 0.04f), NORMAL("Normal", 0.08f), HIGH("High", 0.16f), HIGHER("Higher", 0.26f) }
  enum class Zoom(val title: String, val mode: Int) {
    FIT("Fit to screen", AspectRatioFrameLayout.RESIZE_MODE_FIT),
    ZOOM("Zoom to fill", AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
    STRETCH("Stretch", AspectRatioFrameLayout.RESIZE_MODE_FILL)
  }

  data class Span(val startMs: Long, val endMs: Long)

  private inline fun <reified E : Enum<E>> enumOf(key: String, default: E): E =
    p.getString(key, null)?.let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: default

  var subSize: SubSize get() = enumOf("subSize", SubSize.MEDIUM); set(v) = p.edit().putString("subSize", v.name).apply()
  var subColour: SubColour get() = enumOf("subColour", SubColour.WHITE); set(v) = p.edit().putString("subColour", v.name).apply()
  var subBackdrop: SubBackdrop get() = enumOf("subBackdrop", SubBackdrop.SHADOW); set(v) = p.edit().putString("subBackdrop", v.name).apply()
  var subFont: SubFont get() = enumOf("subFont", SubFont.STANDARD); set(v) = p.edit().putString("subFont", v.name).apply()
  var subLift: SubLift get() = enumOf("subLift", SubLift.NORMAL); set(v) = p.edit().putString("subLift", v.name).apply()
  var subBold: Boolean get() = p.getBoolean("subBold", false); set(v) = p.edit().putBoolean("subBold", v).apply()
  var zoom: Zoom get() = enumOf("zoom", Zoom.FIT); set(v) = p.edit().putString("zoom", v.name).apply()
  var speed: Float get() = p.getFloat("speed", 1f); set(v) = p.edit().putFloat("speed", v).apply()
  var night: Boolean get() = p.getBoolean("night", false); set(v) = p.edit().putBoolean("night", v).apply()
  var subtitlesOn: Boolean get() = p.getBoolean("subtitlesOn", false); set(v) = p.edit().putBoolean("subtitlesOn", v).apply()
  var subtitleLanguage: String? get() = p.getString("subtitleLanguage", null); set(v) = p.edit().putString("subtitleLanguage", v).apply()

  fun resetSubtitleStyle() = p.edit().remove("subSize").remove("subColour").remove("subBackdrop").remove("subFont")
    .remove("subLift").remove("subBold").apply()

  fun intro(show: String): Span? = p.getString("intro:$show", null)?.split(",")?.mapNotNull { it.toLongOrNull() }
    ?.takeIf { it.size == 2 }?.let { Span(it[0], it[1]) }

  fun setIntro(show: String, span: Span?) {
    if (span == null) p.edit().remove("intro:$show").apply() else p.edit().putString("intro:$show", "${span.startMs},${span.endMs}").apply()
  }
}
