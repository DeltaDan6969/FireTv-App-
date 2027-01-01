import java.util.Properties

plugins {
  id("com.android.application")
}

// The web screens and the background service are a copy of the LG TV app's (web/, kept in step
// with sync-web.sh). This task copies them into the app, adds the Fire TV script and styles, and writes
// js/config.js with the TMDB key from the environment (TMDB_KEY), so the key never goes in git.
abstract class PrepareWebAssets : DefaultTask() {
  @get:InputDirectory abstract val webDir: DirectoryProperty
  @get:InputDirectory abstract val fireWebDir: DirectoryProperty
  @get:Input @get:Optional abstract val tmdbKey: Property<String>
  @get:Input @get:Optional abstract val subtitlesKey: Property<String>
  @get:OutputDirectory abstract val outputDir: DirectoryProperty

  @TaskAction
  fun run() {
    val out = outputDir.get().asFile
    out.deleteRecursively()
    val web = webDir.get().asFile
    val www = File(out, "www")
    listOf("index.html", "icon.png", "largeIcon.png", "splash.png").forEach { name ->
      File(web, name).takeIf { it.exists() }?.copyTo(File(www, name), overwrite = true)
    }
    File(web, "css").copyRecursively(File(www, "css"), overwrite = true)
    File(web, "js").copyRecursively(File(www, "js"), overwrite = true)
    File(web, "img").copyRecursively(File(www, "img"), overwrite = true)
    val fire = fireWebDir.get().asFile
    File(fire, "firetv.js").copyTo(File(www, "js/firetv.js"), overwrite = true)
    File(fire, "firetv.css").copyTo(File(www, "css/firetv.css"), overwrite = true)
    val key = tmdbKey.orNull?.trim().orEmpty()
    File(www, "js/config.js").writeText(
      if (key.isNotEmpty()) "CS.defaultTmdbKey = \"$key\";\n" else "// No built-in TMDB key.\n")
    subtitlesKey.orNull?.trim()?.takeIf { it.isNotEmpty() }?.let { File(www, "js/config.js").appendText("CS.defaultOpenSubtitlesKey = \"$it\";\n") }
    val index = File(www, "index.html")
    var html = index.readText()
    html = html.replace("<link rel=\"stylesheet\" href=\"css/app.css\">",
      "<link rel=\"stylesheet\" href=\"css/app.css\">\n  <link rel=\"stylesheet\" href=\"css/firetv.css\">")
    html = html.replace("<script src=\"js/app.js\"></script>",
      "<script src=\"js/firetv.js\"></script>\n  <script src=\"js/app.js\"></script>")
    require(html.contains("js/firetv.js") && html.contains("css/firetv.css")) { "index.html changed: can't add the Fire TV files" }
    index.writeText(html)
    File(web, "services/com.cinestash.tv.service").copyRecursively(File(out, "nodejs-project"), overwrite = true)
  }
}

val prepareWeb = tasks.register<PrepareWebAssets>("prepareWebAssets") {
  webDir.set(rootProject.layout.projectDirectory.dir("web"))
  fireWebDir.set(rootProject.layout.projectDirectory.dir("web/firetv"))
  tmdbKey.set(providers.environmentVariable("TMDB_KEY"))
  subtitlesKey.set(providers.environmentVariable("OPENSUBTITLES_KEY"))
  outputDir.set(layout.buildDirectory.dir("generated/webAssets"))
}

val signing = Properties().apply {
  val f = rootProject.file("keystore.properties")
  if (f.exists()) f.inputStream().use { load(it) }
}

android {
  namespace = "com.cinestash.firetv"
  compileSdk { version = release(36) { minorApiLevel = 1 } }
  ndkVersion = "29.0.14206865"

  defaultConfig {
    applicationId = "com.cinestash.firetv"
    minSdk = 25          // Fire OS 6 (Fire TV Stick 4K, 2018) and newer
    targetSdk = 34
    versionCode = 11
    versionName = "1.3.5"
    // Most Fire TV devices run 32-bit Android even with a 64-bit chip, so both are included.
    ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
    externalNativeBuild { cmake { arguments += "-DANDROID_STL=c++_shared" } }
  }

  signingConfigs {
    create("sideload") {
      // Made by build.sh on the first build and kept out of git. Keep it: every later version
      // must be signed with the same key, or the Fire TV won't install it over the old one.
      storeFile = rootProject.file(signing.getProperty("storeFile", "cinestash-firetv.keystore"))
      storePassword = signing.getProperty("storePassword")
      keyAlias = signing.getProperty("keyAlias", "cinestash")
      keyPassword = signing.getProperty("keyPassword")
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = false
      signingConfig = signingConfigs.getByName("sideload")
    }
  }

  externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.31.6" } }

  sourceSets { getByName("main") { jniLibs.directories += "libnode/bin" } }

  packaging {
    jniLibs {
      useLegacyPackaging = true          // keeps the APK small: Node.js alone is 60 MB unpacked
      pickFirsts += "**/libc++_shared.so"
    }
    resources { excludes += setOf("META-INF/*.kotlin_module", "META-INF/LICENSE*", "META-INF/NOTICE*") }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  testOptions { unitTests.isIncludeAndroidResources = true }
  dependenciesInfo { includeInApk = false; includeInBundle = false }
}

androidComponents {
  onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(prepareWeb, PrepareWebAssets::outputDir)
  }
}

dependencies {
  val media3 = "1.9.0"
  implementation("androidx.media3:media3-exoplayer:$media3")
  implementation("androidx.media3:media3-ui:$media3")
  // FFmpeg sound decoders for what the Fire TV can't decode itself (DTS, TrueHD...).
  implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.9.0+1")
  implementation("com.squareup.okhttp3:okhttp:4.12.0")
  implementation("androidx.activity:activity:1.10.1")
  implementation("androidx.webkit:webkit:1.12.1")
  testImplementation("junit:junit:4.13.2")
  testImplementation("org.robolectric:robolectric:4.16.1")
}
