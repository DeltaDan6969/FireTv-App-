package com.cinestash.firetv

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView

/**
 * Plays a video full screen with the Fire TV remote. The same features as the iPhone player:
 * sound and subtitle tracks, subtitle size, colour, background and height, playback speed, night
 * mode, a sleep timer, picture zoom, Skip Intro, an Up next countdown and format badges.
 * Menu (☰) or the Options button opens the settings.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
  private lateinit var player: ExoPlayer
  private lateinit var view: PlayerView
  private lateinit var top: LinearLayout
  private lateinit var title: TextView
  private lateinit var subtitle: TextView
  private lateinit var badges: TextView
  private lateinit var ends: TextView
  private var endsShown = false            // told once, when the film starts
  private lateinit var nextButton: Button
  private lateinit var optionsButton: Button
  private lateinit var message: TextView
  private lateinit var skipButton: Button
  private lateinit var panel: LinearLayout
  private lateinit var panelBox: ScrollView
  private lateinit var upNext: LinearLayout
  private lateinit var upNextLabel: TextView
  private lateinit var upNextTitle: TextView
  private lateinit var toast: TextView
  private lateinit var night: NightMode
  private lateinit var prefs: PlayerPrefs

  private var request: PlayRequest? = null
  private val handler = Handler(Looper.getMainLooper())
  private var sleepAt = 0L                 // when the sleep timer pauses (elapsed ms), 0 = off
  private var sleepAfterEpisode = false
  private var upNextCount = 0
  private var intro: PlayerPrefs.Span? = null
  private var skipFrom = -1L              // a forward jump starting here, to learn the intro

  private val tick = object : Runnable {
    override fun run() { report("progress"); handler.postDelayed(this, 10_000) }
  }
  private val watch = object : Runnable {
    override fun run() {
      updateSkip()
      checkMoving()
      updateEnds()
      updateLoading()
      if (sleepAt > 0 && android.os.SystemClock.elapsedRealtime() >= sleepAt) {
        sleepAt = 0
        player.pause()
        showToast("Sleep timer: paused")
      }
      handler.postDelayed(this, 500)
    }
  }
  private val upNextTick = object : Runnable {
    override fun run() {
      if (upNextCount <= 0) { playNext(); return }
      upNextLabel.text = "Starts in $upNextCount s"
      upNextCount--
      handler.postDelayed(this, 1000)
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    prefs = PlayerPrefs(this)
    player = Players.create(this)
    night = NightMode(player)
    night.attach(player.audioSessionId, prefs.night)
    player.addListener(object : Player.Listener {
      override fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_READY) message.visibility = View.GONE
        if (state == Player.STATE_BUFFERING && player.currentPosition > 0) message.visibility = View.GONE
        loadingSince = if (state == Player.STATE_BUFFERING) android.os.SystemClock.elapsedRealtime() else 0
        if (state == Player.STATE_ENDED) ended()
      }
      override fun onPlayerError(error: PlaybackException) {
        if (unreadable(error)) { if (workAround(error)) return } else if (recover(error)) return
        val detail = if (unreadable(error)) "\n\n" + reason(error) else ""
        message.text = "This video couldn't play (${error.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')}).\nPress Play to try again.$detail"
        message.visibility = View.VISIBLE
      }
      override fun onTracksChanged(tracks: Tracks) {
        badges.text = formatBadges(tracks)
        wantedSubs?.let { if (Players.showText(player, it)) { wantedSubs = null; showToast("Subtitles on") } }
      }
      override fun onAudioSessionIdChanged(audioSessionId: Int) { night.attach(audioSessionId, prefs.night) }
      override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) learnIntro(old.positionMs, new.positionMs)
      }
    })

    view = PlayerView(this).apply {
      player = this@PlayerActivity.player
      setShowSubtitleButton(false)       // in Options instead, with the style settings
      setShowNextButton(false)
      setShowPreviousButton(false)
      setShowFastForwardButton(true)
      setShowRewindButton(true)
      controllerShowTimeoutMs = 4000
      keepScreenOn = true
      setBackgroundColor(Color.BLACK)
    }
    applySubtitleStyle()
    view.resizeMode = prefs.zoom.mode

    title = TextView(this).apply { setTextColor(Color.WHITE); textSize = 22f; paint.isFakeBoldText = true; maxLines = 1 }
    subtitle = TextView(this).apply { setTextColor(0xB3FFFFFF.toInt()); textSize = 15f; maxLines = 1 }
    ends = TextView(this).apply { setTextColor(Color.WHITE); textSize = 16f; maxLines = 1 }
    val brand = TextView(this).apply { text = "CINESTASH PLAYER"; setTextColor(0xFFFF6A3D.toInt()); textSize = 11f; letterSpacing = 0.14f; paint.isFakeBoldText = true }
    badges = TextView(this).apply { setTextColor(0xFFFF9A6B.toInt()); textSize = 13f; maxLines = 1; letterSpacing = 0.05f }
    nextButton = pill("Next episode") { report("next") }
    optionsButton = pill("Options") { openOptions() }
    top = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(dp(36), dp(22), dp(36), dp(36))
      background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xCC000000.toInt(), 0x00000000))
      addView(LinearLayout(this@PlayerActivity).apply {
        orientation = LinearLayout.VERTICAL
        addView(brand, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(6) })
        addView(subtitle)
        addView(title)
        addView(badges, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
      }, LinearLayout.LayoutParams(0, -2, 1f))
      addView(ends, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(20) })
      addView(nextButton)
      addView(optionsButton, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(12) })
    }
    view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { top.visibility = it })

    message = TextView(this).apply {
      setTextColor(Color.WHITE); textSize = 18f; gravity = Gravity.CENTER; visibility = View.GONE
      setPadding(dp(40), dp(20), dp(40), dp(20))
    }
    skipButton = pill("Skip Intro  ›") { skipIntro() }.apply { visibility = View.GONE; textSize = 17f }
    toast = TextView(this).apply {
      setTextColor(Color.WHITE); textSize = 16f; visibility = View.GONE
      setPadding(dp(22), dp(10), dp(22), dp(10))
      background = GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(0xCC1C1C1E.toInt()) }
    }

    panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(24), dp(20), dp(24)) }
    panelBox = ScrollView(this).apply {
      addView(panel)
      visibility = View.GONE
      isFillViewport = true
      background = GradientDrawable().apply { setColor(0xF0141416.toInt()) }
    }

    upNextLabel = TextView(this).apply { setTextColor(0xB3FFFFFF.toInt()); textSize = 15f }
    upNextTitle = TextView(this).apply { setTextColor(Color.WHITE); textSize = 22f; paint.isFakeBoldText = true; maxLines = 2 }
    upNext = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      visibility = View.GONE
      setPadding(dp(28), dp(22), dp(28), dp(22))
      background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(0xEE1C1C1E.toInt()) }
      addView(TextView(this@PlayerActivity).apply { text = "UP NEXT"; setTextColor(0xFFFF6A3D.toInt()); textSize = 13f; letterSpacing = 0.1f; paint.isFakeBoldText = true })
      addView(upNextTitle, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
      addView(upNextLabel, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) })
      addView(LinearLayout(this@PlayerActivity).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(pill("Play now") { playNext() })
        addView(pill("Back to show") { finish() }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(12) })
      }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(16) })
    }

    setContentView(FrameLayout(this).apply {
      setBackgroundColor(Color.BLACK)
      addView(view, FrameLayout.LayoutParams(-1, -1))
      addView(this@PlayerActivity.top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
      addView(message, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
      addView(skipButton, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(48), dp(120)) })
      addView(upNext, FrameLayout.LayoutParams(dp(420), -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(48), dp(60)) })
      addView(toast, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(40) })
      addView(panelBox, FrameLayout.LayoutParams(dp(380), -1, Gravity.END))
    })

    // Back closes Options, then the Up next card, then the controls, then the player.
    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
      override fun handleOnBackPressed() {
        when {
          panelBox.visibility == View.VISIBLE -> backInPanel()
          upNext.visibility == View.VISIBLE -> finish()
          view.isControllerFullyVisible -> view.hideController()
          else -> finish()
        }
      }
    })
    load(intent)
  }

  override fun dispatchKeyEvent(event: KeyEvent): Boolean {
    if (event.action == KeyEvent.ACTION_DOWN) {
      if (event.keyCode == KeyEvent.KEYCODE_MENU) {
        if (panelBox.visibility == View.VISIBLE) closeOptions() else openOptions()
        return true
      }
      if (player.playerError != null && event.keyCode in listOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER) &&
        panelBox.visibility != View.VISIBLE) {
        recoveries = 0
        workArounds = 0
        if (message.text != "Reconnecting…") recover(null)
        return true
      }
      val busy = panelBox.visibility == View.VISIBLE || upNext.visibility == View.VISIBLE
      if (!busy && !view.isControllerFullyVisible) {
        when (event.keyCode) {
          // With the controls hidden, Left and Right skip straight away (10 s back, 30 s on).
          KeyEvent.KEYCODE_DPAD_LEFT -> { player.seekBack(); flashTime(); return true }
          KeyEvent.KEYCODE_DPAD_RIGHT -> { player.seekForward(); flashTime(); return true }
          KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER ->
            if (skipButton.visibility == View.VISIBLE) { skipIntro(); return true }
        }
      }
    }
    return super.dispatchKeyEvent(event)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    load(intent)
  }

  private fun load(intent: Intent) {
    val json = intent.getStringExtra(Playback.EXTRA_REQUEST) ?: return finish()
    val next = PlayRequest.parse(json)
    if (request != null && request?.key != next.key) report("progress")
    request = next
    wantedSubs = null
    recoveries = 0
    workArounds = 0
    CloudSource.throughService = false
    endsShown = false
    ends.text = ""
    hideUpNext()
    closeOptions()
    title.text = next.title
    subtitle.text = next.subtitle
    subtitle.visibility = if (next.subtitle.isEmpty()) View.GONE else View.VISIBLE
    nextButton.visibility = if (next.hasNext) View.VISIBLE else View.GONE
    message.visibility = View.GONE
    badges.text = ""
    intro = if (next.show.isNotEmpty()) prefs.intro(next.show) else null
    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
      .setPreferredTextLanguage(prefs.subtitleLanguage)
      .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, prefs.subtitleLanguage == null && !prefs.subtitlesOn)
      .clearOverrides()
      .build()
    player.playbackParameters = PlaybackParameters(prefs.speed)
    Players.load(player, next)
    view.showController()
  }

  // MARK: When it ends

  /** Kept up to date beside the controls (pausing moves it on), and shown for a few seconds when a film starts. */
  private fun updateEnds() {
    val text = Players.endsAt(this, player.currentPosition, player.duration, player.playbackParameters.speed)
    ends.text = text.orEmpty()
    if (text != null && !endsShown && player.isPlaying) {
      endsShown = true
      showToast(text, 6000)
    }
  }

  // MARK: Loading

  private var loadingSince = 0L

  /** "210 Mbps, and this film needs about 85", so a slow connection can be told from a fault. */
  private fun speedLine(): String {
    val needs = Speed.needs(player.duration)
    return "${Speed.mbps()} Mbps" + if (needs > 0) ", and this film needs about $needs" else ""
  }

  private fun updateLoading() {
    if (loadingSince == 0L || player.playbackState != Player.STATE_BUFFERING) return
    if (android.os.SystemClock.elapsedRealtime() - loadingSince < 2_500) return
    message.text = "\n\n\n\nLoading at ${speedLine()}"       // below the spinner
    message.visibility = View.VISIBLE
  }

  // MARK: Keeping it playing

  private var recoveries = 0
  private var recoveredAt = 0L
  private var lastPosition = -1L
  private var movedAt = 0L

  /** After a fault, carries on from the same place. Gives up after five in a row, so a broken file doesn't loop. */
  private fun recover(why: Throwable?): Boolean {
    val now = android.os.SystemClock.elapsedRealtime()
    if (now - recoveredAt > 120_000) recoveries = 0
    if (recoveries >= 5) return false
    recoveries++
    recoveredAt = now
    android.util.Log.w("Cinestash", "Carrying on after a fault ($recoveries)", why)
    val key = request?.key
    message.text = "Reconnecting…"
    message.visibility = View.VISIBLE
    handler.postDelayed({
      if (isDestroyed || request?.key != key) return@postDelayed
      val at = player.currentPosition
      val play = player.playWhenReady
      CloudSource.forget()
      player.stop()                 // also lets go of a stuck decoder
      player.seekTo(at)
      player.prepare()
      player.playWhenReady = play
      movedAt = android.os.SystemClock.elapsedRealtime()
    }, 500L * recoveries)
    return true
  }

  // MARK: A film the player can't make sense of

  private var workArounds = 0

  /** All the "parsing" faults, and the vague ones that nonsense data causes too. */
  private fun unreadable(e: PlaybackException) = e.errorCode in 3000..3999 ||
    e.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED || e.errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE

  /** What exactly went wrong, small under the message, so a photo of it says where to look. */
  private fun reason(e: PlaybackException): String {
    var c: Throwable = e
    while (c.cause != null && c.cause !== c) c = c.cause!!
    val from = player.currentPosition / 1000
    return "${c.javaClass.simpleName}: ${c.message.orEmpty().substringBefore("{").trim().take(160)} · at ${from}s · ${if (CloudSource.throughService) "B" else "A"}$workArounds"
  }

  /** Each try changes one thing: new links, then the other way of fetching, no separate subtitle files, and last a little further on. */
  private fun workAround(why: PlaybackException): Boolean {
    val r = request ?: return false
    val at = player.currentPosition.coerceAtLeast(0)
    val play = player.playWhenReady
    val step = ++workArounds
    android.util.Log.w("Cinestash", "Can't read the film, try $step: ${reason(why)}", why)
    var from = at
    var subs = r.subs
    when {
      step == 1 -> {}
      step == 2 -> CloudSource.throughService = true
      step == 3 && r.subs.isNotEmpty() -> subs = emptyList()
      step <= 6 && at > 0 -> { subs = emptyList(); from = at + 10_000L * (step - 2) }
      else -> return false
    }
    message.text = "Reconnecting…"
    message.visibility = View.VISIBLE
    handler.postDelayed({
      if (isDestroyed || request?.key != r.key) return@postDelayed
      CloudSource.forget()
      player.stop()
      Players.load(player, r.copy(resumeMs = from, subs = subs))
      player.playWhenReady = play
      movedAt = android.os.SystemClock.elapsedRealtime()
    }, 300)
    return true
  }

  /** The picture can stop with no error when the decoder gets stuck. */
  private fun checkMoving() {
    val now = android.os.SystemClock.elapsedRealtime()
    val pos = player.currentPosition
    if (!player.isPlaying || pos != lastPosition) { lastPosition = pos; movedAt = now; return }
    if (now - movedAt > 8_000) { movedAt = now; recover(null) }
  }

  // MARK: End of an episode

  private fun ended() {
    report("ended")
    val r = request
    if (r?.hasNext != true || sleepAfterEpisode) {
      if (sleepAfterEpisode) showToast("Sleep timer: stopped after this episode")
      finish(); return
    }
    upNextTitle.text = r.nextTitle.ifEmpty { "Next episode" }
    upNext.visibility = View.VISIBLE
    view.hideController()
    view.useController = false
    upNext.post { (upNext.getChildAt(3) as LinearLayout).getChildAt(0).requestFocus() }
    upNextCount = 10
    handler.removeCallbacks(upNextTick)
    handler.post(upNextTick)
  }

  private fun playNext() {
    hideUpNext()
    report("next")       // the screens send the next episode, which arrives in onNewIntent
  }

  private fun hideUpNext() {
    handler.removeCallbacks(upNextTick)
    upNext.visibility = View.GONE
    view.useController = true
  }

  // MARK: Skip Intro (learned per show, like on the iPhone)

  /** A forward jump of 20 s to 4 min that starts in the first 10 minutes is taken as "skipped the intro". */
  private fun learnIntro(fromMs: Long, toMs: Long) {
    val r = request ?: return
    if (r.show.isEmpty() || intro != null) return
    val jump = toMs - fromMs
    if (fromMs in 0..600_000 && jump in 20_000..240_000) {
      skipFrom = fromMs
      handler.postDelayed({
        // Only if they kept watching from there (not still skipping about).
        if (skipFrom == fromMs && kotlin.math.abs(player.currentPosition - toMs) < 15_000 + 8_000) {
          intro = PlayerPrefs.Span(fromMs, toMs).also { prefs.setIntro(r.show, it) }
        }
      }, 8_000)
    }
  }

  private fun updateSkip() {
    val span = intro
    val pos = player.currentPosition
    val show = span != null && player.isPlaying && pos >= span.startMs - 2_000 && pos < span.endMs - 3_000 &&
      panelBox.visibility != View.VISIBLE && upNext.visibility != View.VISIBLE
    if (show && skipButton.visibility != View.VISIBLE) skipButton.visibility = View.VISIBLE
    if (!show && skipButton.visibility == View.VISIBLE) skipButton.visibility = View.GONE
  }

  private fun skipIntro() {
    val span = intro ?: return
    skipFrom = -2
    player.seekTo(span.endMs)
    skipButton.visibility = View.GONE
  }

  // MARK: Options

  private val panelStack = ArrayList<() -> Unit>()

  private fun openOptions() {
    if (panelBox.visibility == View.VISIBLE) return
    view.hideController()
    panelStack.clear()
    showMain()
    panelBox.visibility = View.VISIBLE
  }

  private fun closeOptions() {
    panelBox.visibility = View.GONE
    panelStack.clear()
  }

  private fun backInPanel() {
    if (panelStack.size > 1) {
      panelStack.removeAt(panelStack.size - 1)
      panelStack[panelStack.size - 1]()
    } else closeOptions()
  }

  private fun showMain() {
    val main: () -> Unit = {
      panelTitle("Options")
      row("Sound", Players.currentLabel(player, C.TRACK_TYPE_AUDIO)) { push { showTracks(C.TRACK_TYPE_AUDIO) } }
      row("Subtitles", Players.currentLabel(player, C.TRACK_TYPE_TEXT)) { push { showTracks(C.TRACK_TYPE_TEXT) } }
      row("Subtitle style", "${prefs.subSize.title} · ${prefs.subColour.title}") { push { showSubtitleStyle() } }
      row("Playback speed", speedText(prefs.speed)) {
        push { choose("Playback speed", SPEEDS.map { speedText(it) }, SPEEDS.indexOf(prefs.speed)) { i ->
          prefs.speed = SPEEDS[i]; player.playbackParameters = PlaybackParameters(SPEEDS[i]) } }
      }
      row("Night mode", if (prefs.night) "On" else "Off", hint = "Quieter loud bits, clearer dialogue") {
        prefs.night = !prefs.night
        val ok = night.set(prefs.night)
        if (prefs.night && !ok) showToast("Night mode doesn't work with sound sent straight to a soundbar")
        refresh()
      }
      row("Loading speed", "${Speed.mbps()} Mbps", hint = Speed.needs(player.duration).let { (if (it > 0) "This film needs about $it Mbps. " else "") + "${player.totalBufferedDuration / 1000} seconds loaded ahead" }) { refresh() }
      row("Sleep timer", sleepText()) { push { showSleep() } }
      row("Picture", prefs.zoom.title) {
        push { choose("Picture", PlayerPrefs.Zoom.entries.map { it.title }, prefs.zoom.ordinal) { i ->
          prefs.zoom = PlayerPrefs.Zoom.entries[i]; view.resizeMode = prefs.zoom.mode } }
      }
      if (request?.hasNext == true) row("Next episode", "") { closeOptions(); report("next") }
      if (intro != null) row("Forget this show's intro", "") {
        request?.show?.let { prefs.setIntro(it, null) }; intro = null; showToast("Intro forgotten"); refresh()
      }
    }
    panelStack.add(main)
    main()
  }

  private fun push(screen: () -> Unit) { panelStack.add(screen); screen() }

  private fun refresh() { panelStack.lastOrNull()?.invoke() }

  // MARK: Online subtitles

  private var wantedSubs: String? = null       // turned on once the player lists them

  private fun panelNote(text: String) {
    panel.addView(TextView(this).apply {
      this.text = text; setTextColor(0x99FFFFFF.toInt()); textSize = 16f; setPadding(dp(14), dp(10), dp(14), dp(10))
      isFocusable = true
    })
    panel.getChildAt(1)?.requestFocus()
  }

  /** Searches, then lists what was found. The film carries on meanwhile. */
  private fun searchOnline() {
    val r = request ?: return
    if (r.onlineSearch.isEmpty()) { showToast("Add your free OpenSubtitles key in Cinestash's Settings first", 5000); return }
    var found: List<OnlineSubs.Found>? = null
    var problem: String? = null
    val screen: () -> Unit = {
      panelTitle("Search online")
      val list = found
      when {
        problem != null -> panelNote(problem!!)
        list == null -> panelNote("Searching…")
        list.isEmpty() -> panelNote("No subtitles found for this video")
        else -> list.forEach { sub -> row(sub.release, "", hint = sub.detail) { getOnline(r, sub) } }
      }
    }
    push(screen)
    OnlineSubs.search(r.onlineSearch) { list, error ->
      found = list; problem = error
      if (!isDestroyed && panelBox.visibility == View.VISIBLE && panelStack.lastOrNull() === screen) screen()
    }
  }

  private fun getOnline(r: PlayRequest, sub: OnlineSubs.Found) {
    closeOptions()
    showToast("Downloading subtitles…", 20_000)
    val url = r.onlineFile + sub.id
    OnlineSubs.fetch(url) { error ->
      if (isDestroyed || request?.key != r.key) return@fetch
      if (error != null) { showToast(error, 5000); return@fetch }
      Playback.reportSubtitles(r.key, sub)
      addSubtitles(PlayRequest.SubFile(url, sub.name, "srt", sub.language.substringBefore('-')))
    }
  }

  /** The player only takes new subtitle files with the video, so it picks up again from the same place. */
  private fun addSubtitles(sub: PlayRequest.SubFile) {
    val r = request ?: return
    val now = r.copy(subs = r.subs.filter { it.url != sub.url } + sub, resumeMs = player.currentPosition)
    request = now
    wantedSubs = sub.name
    prefs.subtitlesOn = true
    prefs.subtitleLanguage = sub.lang
    val playing = player.playWhenReady
    Players.load(player, now)
    player.playWhenReady = playing
  }

  private fun showTracks(type: Int) {
    val list = Players.tracks(player, type)
    val off = type == C.TRACK_TYPE_TEXT
    val labels = (if (off) listOf("Off") else emptyList()) + list.map { it.label }
    val disabled = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
    val selected = if (off && disabled) 0 else list.indexOfFirst { it.selected }.let { if (it < 0) -1 else it + if (off) 1 else 0 }
    choose(if (off) "Subtitles" else "Sound", labels, selected) { i ->
      val params = player.trackSelectionParameters.buildUpon()
      if (off && i == 0) {
        player.trackSelectionParameters = params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        prefs.subtitlesOn = false; prefs.subtitleLanguage = null
      } else {
        val t = list[i - if (off) 1 else 0]
        player.trackSelectionParameters = params.setTrackTypeDisabled(type, false)
          .setOverrideForType(TrackSelectionOverride(t.group.mediaTrackGroup, t.index)).build()
        if (off) { prefs.subtitlesOn = true; prefs.subtitleLanguage = t.group.getTrackFormat(t.index).language }
      }
    }
    if (off) row("Search online…", "", hint = "From opensubtitles.com") { searchOnline() }
  }

  private fun showSubtitleStyle() {
    panelTitle("Subtitle style")
    row("Size", prefs.subSize.title) {
      push { choose("Size", PlayerPrefs.SubSize.entries.map { it.title }, prefs.subSize.ordinal) { i -> prefs.subSize = PlayerPrefs.SubSize.entries[i]; applySubtitleStyle() } }
    }
    row("Colour", prefs.subColour.title) {
      push { choose("Colour", PlayerPrefs.SubColour.entries.map { it.title }, prefs.subColour.ordinal) { i -> prefs.subColour = PlayerPrefs.SubColour.entries[i]; applySubtitleStyle() } }
    }
    row("Background", prefs.subBackdrop.title) {
      push { choose("Background", PlayerPrefs.SubBackdrop.entries.map { it.title }, prefs.subBackdrop.ordinal) { i -> prefs.subBackdrop = PlayerPrefs.SubBackdrop.entries[i]; applySubtitleStyle() } }
    }
    row("Font", prefs.subFont.title) {
      push { choose("Font", PlayerPrefs.SubFont.entries.map { it.title }, prefs.subFont.ordinal) { i -> prefs.subFont = PlayerPrefs.SubFont.entries[i]; applySubtitleStyle() } }
    }
    row("Bold", if (prefs.subBold) "On" else "Off") { prefs.subBold = !prefs.subBold; applySubtitleStyle(); refresh() }
    row("Height", prefs.subLift.title) {
      push { choose("Height", PlayerPrefs.SubLift.entries.map { it.title }, prefs.subLift.ordinal) { i -> prefs.subLift = PlayerPrefs.SubLift.entries[i]; applySubtitleStyle() } }
    }
    row("Reset to default", "") { prefs.resetSubtitleStyle(); applySubtitleStyle(); refresh() }
  }

  private fun showSleep() {
    val options = listOf("Off", "15 minutes", "30 minutes", "45 minutes", "1 hour", "End of this episode")
    val current = when {
      sleepAfterEpisode -> 5
      sleepAt == 0L -> 0
      else -> -1
    }
    choose("Sleep timer", options, current) { i ->
      sleepAfterEpisode = i == 5
      sleepAt = when (i) {
        1 -> 15; 2 -> 30; 3 -> 45; 4 -> 60
        else -> 0
      }.let { if (it == 0) 0L else android.os.SystemClock.elapsedRealtime() + it * 60_000L }
      showToast(if (i == 0) "Sleep timer off" else "Sleep timer: ${options[i].lowercase()}")
    }
  }

  private fun sleepText(): String = when {
    sleepAfterEpisode -> "End of episode"
    sleepAt == 0L -> "Off"
    else -> "${((sleepAt - android.os.SystemClock.elapsedRealtime()) / 60_000 + 1).coerceAtLeast(1)} min left"
  }

  /** A list to pick one from; the ticked one is focused. Picking goes back a level. */
  private fun choose(heading: String, options: List<String>, selected: Int, onPick: (Int) -> Unit) {
    panelTitle(heading)
    if (options.isEmpty()) {
      panel.addView(TextView(this).apply { text = "None in this video"; setTextColor(0x99FFFFFF.toInt()); textSize = 16f; setPadding(dp(14), dp(10), dp(14), dp(10)) })
    }
    var focus: View? = null
    options.forEachIndexed { i, label ->
      val v = row((if (i == selected) "✓  " else "     ") + label, "") { onPick(i); backInPanel() }
      if (i == selected || (focus == null && selected < 0 && i == 0)) focus = v
    }
    focus?.post { focus?.requestFocus() }
  }

  private fun panelTitle(text: String) {
    panel.removeAllViews()
    panel.addView(TextView(this).apply {
      this.text = text; setTextColor(Color.WHITE); textSize = 22f; paint.isFakeBoldText = true
      setPadding(dp(14), 0, dp(14), dp(14))
    })
  }

  private fun row(label: String, value: String, hint: String? = null, onClick: () -> Unit): View {
    val v = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      isFocusable = true
      isClickable = true
      setPadding(dp(14), dp(12), dp(14), dp(12))
      background = focusBackground(10)
      setOnClickListener { onClick() }
      addView(LinearLayout(this@PlayerActivity).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(TextView(this@PlayerActivity).apply { text = label; setTextColor(Color.WHITE); textSize = 17f }, LinearLayout.LayoutParams(0, -2, 1f))
        if (value.isNotEmpty()) addView(TextView(this@PlayerActivity).apply { text = value; setTextColor(0xB3FFFFFF.toInt()); textSize = 15f; maxLines = 1 })
      })
      if (hint != null) addView(TextView(this@PlayerActivity).apply { text = hint; setTextColor(0x80FFFFFF.toInt()); textSize = 13f })
    }
    panel.addView(v, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
    if (panel.childCount == 2) v.post { v.requestFocus() }
    return v
  }

  // MARK: Subtitles, badges, messages

  private fun applySubtitleStyle() {
    val sub = view.subtitleView ?: return
    val colour = prefs.subColour.argb
    val (bg, edge) = when (prefs.subBackdrop) {
      PlayerPrefs.SubBackdrop.SHADOW -> Color.TRANSPARENT to CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
      PlayerPrefs.SubBackdrop.OUTLINE -> Color.TRANSPARENT to CaptionStyleCompat.EDGE_TYPE_OUTLINE
      PlayerPrefs.SubBackdrop.BOX -> 0xB3000000.toInt() to CaptionStyleCompat.EDGE_TYPE_NONE
    }
    val face = Typeface.create(prefs.subFont.family, if (prefs.subBold) Typeface.BOLD else Typeface.NORMAL)
    sub.setStyle(CaptionStyleCompat(colour, bg, Color.TRANSPARENT, edge, Color.BLACK, face))
    sub.setApplyEmbeddedStyles(false)
    sub.setApplyEmbeddedFontSizes(false)
    sub.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * prefs.subSize.scale)
    sub.setBottomPaddingFraction(prefs.subLift.fraction)
  }

  private fun formatBadges(tracks: Tracks): String {
    val out = ArrayList<String>()
    tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }?.let { g ->
      val f = (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } ?: return@let
      out.add(when {
        f.height >= 2000 || f.width >= 3800 -> "4K"
        f.height >= 1000 || f.width >= 1900 -> "HD 1080p"
        f.height >= 700 -> "HD 720p"
        f.height > 0 -> "SD"
        else -> return@let
      })
      when {
        f.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION -> out.add("Dolby Vision")
        f.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> out.add("HDR10")
        f.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> out.add("HLG")
      }
    }
    tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }?.let { g ->
      val f = (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } ?: return@let
      when (f.sampleMimeType) {
        MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Atmos"
        MimeTypes.AUDIO_TRUEHD -> "Dolby TrueHD"
        MimeTypes.AUDIO_E_AC3 -> "Dolby Digital Plus"
        MimeTypes.AUDIO_AC3 -> "Dolby Digital"
        MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
        MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_EXPRESS -> "DTS"
        else -> null
      }?.let { out.add(it) }
      when (f.channelCount) { 6 -> out.add("5.1"); 8 -> out.add("7.1") }
    }
    if (tracks.groups.any { it.type == C.TRACK_TYPE_TEXT }) out.add("CC")
    return out.joinToString("  ·  ")
  }

  private fun flashTime() = showToast("${Players.time(player.currentPosition)}  /  ${Players.time(player.duration)}")

  private val hideToast = Runnable { toast.visibility = View.GONE }

  private fun showToast(text: String, forMs: Long = 2200) {
    toast.text = text
    toast.visibility = View.VISIBLE
    handler.removeCallbacks(hideToast)
    handler.postDelayed(hideToast, forMs)
  }

  private fun report(type: String) {
    val r = request ?: return
    Playback.report(type, r.key, player.currentPosition, player.duration)
  }

  override fun onStart() { super.onStart(); handler.post(tick); handler.post(watch) }

  override fun onStop() {
    handler.removeCallbacks(tick)
    handler.removeCallbacks(watch)
    handler.removeCallbacks(upNextTick)
    report("progress")
    player.pause()
    super.onStop()
  }

  override fun onDestroy() {
    report("closed")
    night.release()
    player.release()
    super.onDestroy()
  }

  private fun focusBackground(radius: Int) = StateListDrawable().apply {
    addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = dp(radius).toFloat(); setColor(0xFFFF6A3D.toInt()) })
    addState(intArrayOf(), GradientDrawable().apply { cornerRadius = dp(radius).toFloat(); setColor(Color.TRANSPARENT) })
  }

  private fun pill(text: String, onClick: () -> Unit) = Button(this).apply {
    this.text = text
    isAllCaps = false
    textSize = 15f
    setTextColor(Color.WHITE)
    isFocusable = true
    background = StateListDrawable().apply {
      // The remote's focus shows as a bright orange pill.
      addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(0xFFFF6A3D.toInt()) })
      addState(intArrayOf(), GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(0x33FFFFFF) })
    }
    setPadding(dp(22), dp(8), dp(22), dp(8))
    minHeight = 0; minimumHeight = 0
    setOnClickListener { onClick() }
  }

  private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

  companion object {
    val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
    fun speedText(s: Float) = (if (s == s.toInt().toFloat()) s.toInt().toString() else s.toString()) + "×"
  }
}
