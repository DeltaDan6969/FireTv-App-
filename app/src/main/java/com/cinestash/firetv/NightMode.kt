package com.cinestash.firetv

import android.media.audiofx.DynamicsProcessing
import android.os.Build
import android.util.Log
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer

/**
 * Night mode: loud scenes are squashed and quiet dialogue lifted, so it can be watched quietly.
 * Uses Android's sound processing (Fire OS 7 and newer). Sound passed straight to a soundbar
 * (Dolby, DTS) can't be changed by the app, so it has no effect on that.
 */
class NightMode(private val player: ExoPlayer) {
  private var effect: DynamicsProcessing? = null
  private var session = C.AUDIO_SESSION_ID_UNSET

  fun attach(audioSession: Int, on: Boolean) {
    if (audioSession == session && effect != null) { set(on); return }
    release()
    session = audioSession
    if (audioSession == C.AUDIO_SESSION_ID_UNSET || Build.VERSION.SDK_INT < 28) return
    effect = try {
      val config = DynamicsProcessing.Config.Builder(
        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
        false, 0, false, 0, false, 0, true,
      ).build()
      DynamicsProcessing(0, audioSession, config).apply {
        // A strong limiter well below full scale, with the level made up afterwards.
        setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 2f, 120f, 8f, -26f, 12f))
        enabled = on
      }
    } catch (e: Throwable) {
      Log.w("Cinestash", "Night mode isn't available", e)
      null
    }
  }

  /** Turns it on or off; false if it can't work on this device. */
  fun set(on: Boolean): Boolean {
    if (effect == null && session == C.AUDIO_SESSION_ID_UNSET) attach(player.audioSessionId, on)
    val e = effect ?: return !on
    return try { e.enabled = on; true } catch (_: Throwable) { !on }
  }

  fun release() {
    try { effect?.release() } catch (_: Throwable) {}
    effect = null
  }
}
