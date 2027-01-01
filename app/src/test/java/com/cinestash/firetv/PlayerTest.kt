package com.cinestash.firetv

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.media3.ui.PlayerView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Draws the player's controls, and checks Media3 finds the buttons in Cinestash's own layout. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = android.app.Application::class, sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class PlayerTest {
  private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

  @Test fun whenItEnds() {
    val app = org.robolectric.RuntimeEnvironment.getApplication()
    val zone = java.util.TimeZone.getDefault()
    java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
    try {
      android.provider.Settings.System.putString(app.contentResolver, android.provider.Settings.System.TIME_12_24, "24")
      val now = 20 * 3_600_000L                       // 20:00
      fun at(pos: Long, length: Long, speed: Float = 1f) = Players.endsAt(app, pos, length, speed, now)
      assertEquals("Ends at 21:45", at(0, 105 * 60_000L))
      assertEquals("resumed halfway", "Ends at 20:45", at(60 * 60_000L, 105 * 60_000L))
      assertEquals("at double speed", "Ends at 21:00", at(0, 120 * 60_000L, 2f))
      assertEquals("past midnight", "Ends at 01:00", at(0, 300 * 60_000L))
      assertNull(at(0, androidx.media3.common.C.TIME_UNSET))
      android.provider.Settings.System.putString(app.contentResolver, android.provider.Settings.System.TIME_12_24, "12")
      assertTrue(at(0, 105 * 60_000L)!!.contains("9:45"))
    } finally { java.util.TimeZone.setDefault(zone) }
  }

  @Test fun onlineSubtitles() {
    val found = OnlineSubs.parse("""{"results":[{"id":42,"language":"en","release":"Free.Guy.1080p","downloads":12345,"hearing":true}]}""").single()
    assertEquals("English · Free.Guy.1080p · SDH", found.name)
    assertEquals("English · 12,345 downloads · for the hard of hearing", found.detail)
    val sent = PlayRequest("k", "u", "t", "", 0, false, listOf(PlayRequest.SubFile("f42", found.name, "srt", "en")), onlineSearch = "s", onlineFile = "f")
    assertEquals(sent, PlayRequest.parse(sent.toJson()))
  }

  @Test fun controls() {
    val request = PlayRequest("k", "http://127.0.0.1:1/a.mkv", "Free Guy", "2021", 0, true, emptyList())
    val intent = Intent().putExtra(Playback.EXTRA_REQUEST, request.toJson())
    val activity = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup().get()
    val root = activity.findViewById<View>(android.R.id.content)
    val player = views(root).filterIsInstance<PlayerView>().single()
    player.controllerShowTimeoutMs = 0
    player.showController()
    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(600))
    views(root).filterIsInstance<TextView>().first { it.text.isEmpty() && (it.parent as View).width > 0 && it.textSize == 16f * activity.resources.displayMetrics.scaledDensity }.text = "Ends at 21:45"
    val b = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
    root.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
    root.layout(0, 0, 1920, 1080)
    root.draw(Canvas(b))
    File("build/screens").apply { mkdirs() }.resolve("player.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    for (id in listOf(androidx.media3.ui.R.id.exo_play_pause, androidx.media3.ui.R.id.exo_rew, androidx.media3.ui.R.id.exo_ffwd, androidx.media3.ui.R.id.exo_progress)) {
      val v = player.findViewById<View>(id)
      assertTrue(activity.resources.getResourceEntryName(id), v.isShown && v.width > 0)
    }
    assertTrue(views(root).filterIsInstance<TextView>().any { it.text == "CINESTASH PLAYER" })
    activity.finish()
  }
}
