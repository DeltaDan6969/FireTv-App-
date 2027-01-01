package com.cinestash.firetv

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import org.json.JSONObject

/** The Cinestash screens (shared with the LG TV app), full screen on the TV. */
class MainActivity : ComponentActivity() {
  private lateinit var web: WebView
  private lateinit var splash: View
  private lateinit var splashText: TextView

  @SuppressLint("SetJavaScriptEnabled")
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    WebView.setWebContentsDebuggingEnabled(BuildConfigFlags.debuggable(this))
    web = WebView(this).apply {
      setBackgroundColor(Color.BLACK)
      settings.javaScriptEnabled = true
      settings.domStorageEnabled = true
      settings.allowFileAccess = true
      settings.mediaPlaybackRequiresUserGesture = false
      settings.setSupportZoom(false)
      settings.builtInZoomControls = false
      settings.textZoom = 100
      isVerticalScrollBarEnabled = false
      isHorizontalScrollBarEnabled = false
      overScrollMode = View.OVER_SCROLL_NEVER
      addJavascriptInterface(Bridge(), "CSNative")
      webChromeClient = object : WebChromeClient() {
        override fun onConsoleMessage(m: ConsoleMessage): Boolean {
          Log.i("CinestashWeb", "${m.message()} (${m.sourceId()}:${m.lineNumber()})")
          return true
        }
      }
      webViewClient = object : WebViewClient() {
        // As soon as the page draws, so the logo animation is seen from its first moment.
        override fun onPageCommitVisible(view: WebView, url: String) { splash.visibility = View.GONE }

        override fun onPageFinished(view: WebView, url: String) {
          splash.visibility = View.GONE
          WebHost.pageReady()
        }
      }
    }
    WebHost.attach(web)
    splashText = TextView(this).apply { setTextColor(0xAAFFFFFF.toInt()); textSize = 18f; gravity = Gravity.CENTER }
    // Normally the logo animation (web/js/intro.js) is up before this is needed.
    splashText.postDelayed({ if (splashText.text.isEmpty()) splashText.text = "Starting…" }, 4000)
    splash = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER
      setBackgroundColor(0xFF07040E.toInt())
      addView(splashText, LinearLayout.LayoutParams(-2, -2))
    }
    setContentView(FrameLayout(this).apply {
      setBackgroundColor(Color.BLACK)
      addView(web, FrameLayout.LayoutParams(-1, -1))
      addView(splash, FrameLayout.LayoutParams(-1, -1))
    })

    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
      override fun handleOnBackPressed() {
        web.evaluateJavascript("window.CSFire ? CSFire.back() : false", null)
      }
    })

    Thread {
      NodeRunner.start(applicationContext)
      val ok = NodeRunner.waitUntilReady()
      runOnUiThread {
        if (isDestroyed) return@runOnUiThread
        if (!ok) splashText.text = "The Cinestash service didn't start. Close the app and open it again."
        else if (savedInstanceState == null || web.url == null) {
          web.loadUrl("file:///android_asset/www/index.html?token=${NodeRunner.token}&platform=firetv")
        }
      }
    }.start()
  }

  /** Opened again from the Fire TV's home screen: look for new videos. */
  override fun onRestart() {
    super.onRestart()
    WebHost.run("window.CS && CS.app && CS.app.opened && CS.app.opened();")
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    web.saveState(outState)
  }

  override fun onDestroy() {
    WebHost.detach(web)
    web.destroy()
    super.onDestroy()
  }

  private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

  /** What the Cinestash screens can ask of the app (window.CSNative). */
  inner class Bridge {
    @JavascriptInterface fun play(json: String) {
      val request = try { PlayRequest.parse(json) } catch (e: Exception) { Log.e("Cinestash", "Bad play request", e); return }
      runOnUiThread { Playback.open(this@MainActivity, request) }
    }

    /** Opens a YouTube trailer in the Fire TV's YouTube app, or its browser without one. False if neither is there. */
    @JavascriptInterface fun trailer(id: String): Boolean {
      if (!Regex("[A-Za-z0-9_-]{5,20}").matches(id)) return false
      val page = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://www.youtube.com/watch?v=$id"))
      return listOf("com.amazon.firetv.youtube", null).any { app ->
        try { startActivity(android.content.Intent(page).setPackage(app)); true } catch (e: Exception) { false }
      }
    }

    @JavascriptInterface fun exit() = runOnUiThread { finishAndRemoveTask() }

    @JavascriptInterface fun info(): String = JSONObject()
      .put("platform", "firetv")
      .put("version", packageManager.getPackageInfo(packageName, 0).versionName)
      .toString()
  }
}

object BuildConfigFlags {
  fun debuggable(activity: android.app.Activity) =
    (activity.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
}
