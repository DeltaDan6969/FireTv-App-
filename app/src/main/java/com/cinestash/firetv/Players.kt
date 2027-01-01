package com.cinestash.firetv

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import java.util.Locale

/** Cinestash Player: Media3 with the Fire TV's own decoders, and FFmpeg for the sound formats it can't decode. */
@OptIn(UnstableApi::class)
object Players {
  fun create(context: Context): ExoPlayer {
    // The Fire TV decodes what it can itself (and sends Dolby to a soundbar); FFmpeg decodes the
    // sound formats it can't, such as DTS and TrueHD on most sticks.
    val renderers = DefaultRenderersFactory(context)
      .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
      .setEnableDecoderFallback(true)
    val http = DefaultHttpDataSource.Factory()
      .setAllowCrossProtocolRedirects(true)
      .setConnectTimeoutMs(20_000)
      .setReadTimeoutMs(30_000)
      .setUserAgent("Cinestash")
    val sources = DefaultMediaSourceFactory(DefaultDataSource.Factory(context, CloudSource.Factory(http)), FilmReaders())
      .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(6))   // asks again through a short drop-out
    // The buffer is kept in the app's memory, and a small Fire TV Stick hasn't much: filling it makes films stutter.
    // A 4K disc copy uses 10 MB a second or more, so models with memory to spare hold more of it.
    val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val device = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }.totalMem
    val bytes = (manager.largeMemoryClass * 2 / 5).coerceIn(48, if (device > 1_700_000_000L) 192 else 112) * 1024 * 1024
    // A long buffer: cloud storage is often slower to start than it is to keep going.
    val load = DefaultLoadControl.Builder().setBufferDurationsMs(50_000, 120_000, 2_500, 5_000).setTargetBufferBytes(bytes).build()
    val player = ExoPlayer.Builder(context, renderers)
      .setMediaSourceFactory(sources)
      .setLoadControl(load)
      .setSeekBackIncrementMs(10_000)
      .setSeekForwardIncrementMs(30_000)
      .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
      .setHandleAudioBecomingNoisy(true)
      .setWakeMode(C.WAKE_MODE_NETWORK)          // keeps the Wi-Fi at full speed while a film plays
      .build()
    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
      .setPreferredAudioLanguage(Locale.getDefault().language)
      .build()
    return player
  }

  fun load(player: ExoPlayer, request: PlayRequest) {
    val subs = request.subs.map { s ->
      MediaItem.SubtitleConfiguration.Builder(Uri.parse(s.url))
        .setMimeType(when (s.ext.lowercase()) {
          "vtt" -> MimeTypes.TEXT_VTT
          "ass", "ssa" -> MimeTypes.TEXT_SSA
          else -> MimeTypes.APPLICATION_SUBRIP
        })
        .setLabel(s.name)
        .setLanguage(s.lang.ifEmpty { Regex("^[a-z]{2,3}\\b", RegexOption.IGNORE_CASE).find(s.name)?.value?.lowercase() })
        .build()
    }
    val item = MediaItem.Builder().setUri(request.url).setMediaId(request.key).setSubtitleConfigurations(subs).build()
    player.setMediaItem(item, request.resumeMs.coerceAtLeast(0))
    player.prepare()
    player.playWhenReady = true
  }

  /** Turns on the subtitles with this name. False if they aren't in the list (yet). */
  fun showText(player: Player, name: String): Boolean {
    val t = tracks(player, C.TRACK_TYPE_TEXT).firstOrNull { it.group.getTrackFormat(it.index).label == name } ?: return false
    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
      .setOverrideForType(TrackSelectionOverride(t.group.mediaTrackGroup, t.index)).build()
    return true
  }

  data class Track(val group: Tracks.Group, val index: Int, val label: String, val selected: Boolean)

  fun tracks(player: Player, type: Int): List<Track> =
    player.currentTracks.groups.filter { it.type == type }.flatMap { g ->
      (0 until g.length).filter { g.isTrackSupported(it) }.map { i -> Track(g, i, label(g.getTrackFormat(i), type), g.isTrackSelected(i)) }
    }

  /** Moves to the next sound track and says which one is playing. */
  fun nextAudio(player: Player): String {
    val list = tracks(player, C.TRACK_TYPE_AUDIO)
    if (list.isEmpty()) return "No sound tracks"
    val next = list[(list.indexOfFirst { it.selected } + 1) % list.size]
    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
      .setOverrideForType(TrackSelectionOverride(next.group.mediaTrackGroup, next.index)).build()
    return next.label
  }

  /** Moves to the next subtitles (Off, then each track) and says which are showing. */
  fun nextText(player: Player): String {
    val list = tracks(player, C.TRACK_TYPE_TEXT)
    val off = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
    val current = if (off) -1 else list.indexOfFirst { it.selected }
    val nextIndex = current + 1
    val params = player.trackSelectionParameters.buildUpon()
    return if (nextIndex >= list.size) {
      player.trackSelectionParameters = params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
      "Off"
    } else {
      val t = list[nextIndex]
      player.trackSelectionParameters = params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        .setOverrideForType(TrackSelectionOverride(t.group.mediaTrackGroup, t.index)).build()
      t.label
    }
  }

  fun currentLabel(player: Player, type: Int): String {
    if (type == C.TRACK_TYPE_TEXT && player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) return "Off"
    return tracks(player, type).firstOrNull { it.selected }?.label ?: if (type == C.TRACK_TYPE_TEXT) "Off" else "—"
  }

  fun label(f: Format, type: Int): String {
    val parts = ArrayList<String>()
    val lang = f.language?.takeIf { it.isNotEmpty() && it != "und" }?.let { Locale.forLanguageTag(it).getDisplayLanguage(Locale.getDefault()) }
    f.label?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
    if (lang != null && parts.none { it.contains(lang, ignoreCase = true) }) parts.add(0, lang)
    if (type == C.TRACK_TYPE_AUDIO) {
      when (f.sampleMimeType) {
        MimeTypes.AUDIO_AC3 -> "Dolby Digital"
        MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Digital Plus"
        MimeTypes.AUDIO_TRUEHD -> "Dolby TrueHD"
        MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS -> "DTS"
        MimeTypes.AUDIO_AAC -> "AAC"
        MimeTypes.AUDIO_FLAC -> "FLAC"
        MimeTypes.AUDIO_OPUS -> "Opus"
        else -> null
      }?.let { parts.add(it) }
      when (f.channelCount) {
        1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"
        else -> if (f.channelCount > 2) "${f.channelCount} ch" else null
      }?.let { parts.add(it) }
    }
    if (type == C.TRACK_TYPE_TEXT && (f.selectionFlags and C.SELECTION_FLAG_FORCED) != 0) parts.add("Forced")
    return parts.joinToString(" · ").ifEmpty { "Track" }
  }

  /** "Ends at 21:45" (or 9:45 PM, as the Fire TV's clock is set), allowing for the playback speed. Null if the length isn't known. */
  fun endsAt(context: Context, positionMs: Long, durationMs: Long, speed: Float, now: Long = System.currentTimeMillis()): String? {
    if (durationMs <= 0 || durationMs == C.TIME_UNSET || speed <= 0f) return null
    val end = now + ((durationMs - positionMs).coerceAtLeast(0) / speed).toLong()
    return "Ends at " + android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(end))
  }

  fun time(ms: Long): String {
    if (ms < 0 || ms == C.TIME_UNSET) return "0:00"
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
  }
}
