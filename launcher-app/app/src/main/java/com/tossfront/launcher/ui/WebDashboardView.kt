package com.tossfront.launcher.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.util.Log
import android.view.Gravity
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import com.tossfront.launcher.data.RustServerBridge
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
private class NativeWallpaperVideoController(
    private val context: Context,
    private val container: FrameLayout,
    private val surfaceView: SurfaceView,
    private val webView: WebView
) {

    companion object {
        private const val TAG = "NativeWallpaperVideo"
    }

    private var exoPlayer: ExoPlayer? = null
    private var activeUrl: String? = null
    private var fitMode: String = "cover"
    private var posX: Float = 50f
    private var zoom: Float = 100f
    private var videoW: Int = 0
    private var videoH: Int = 0
    private var dashboardVisible: Boolean = true
    private var lifecycleResumed: Boolean = true

    private val playerListener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                videoW = (videoSize.width * videoSize.pixelWidthHeightRatio).roundToInt().coerceAtLeast(1)
                videoH = videoSize.height
                updateSurfaceLayout()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                val durMs = exoPlayer?.duration ?: C.TIME_UNSET
                Log.i(TAG, "Media3 ExoPlayer READY (${videoW}x${videoH}, durationMs=$durMs, gapless REPEAT_MODE_ONE)")
                updateSurfaceLayout()
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            Log.i(TAG, "Media3 discontinuity reason=$reason oldMs=${oldPosition.positionMs} -> newMs=${newPosition.positionMs} durMs=${exoPlayer?.duration}")
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "Media3 ExoPlayer error: ${error.errorCodeName} (${error.message})", error)
        }
    }

    init {
        container.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (activeUrl != null) updateSurfaceLayout()
        }
    }

    private fun shouldDisplayVideo(): Boolean {
        return activeUrl != null && dashboardVisible && lifecycleResumed
    }

    private fun ensurePlayer(): ExoPlayer {
        exoPlayer?.let { return it }
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 1500,
                /* maxBufferMs = */ 6000,
                /* bufferForPlaybackMs = */ 250,
                /* bufferForPlaybackAfterRebufferMs = */ 500
            )
            .build()
        val extractorsFactory = DefaultExtractorsFactory()
            .setFragmentedMp4ExtractorFlags(FragmentedMp4Extractor.FLAG_WORKAROUND_IGNORE_TFDT_BOX)
        val player = ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(context, extractorsFactory))
            .setLoadControl(loadControl)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ONE
                volume = 0f
                videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
                setVideoSurfaceView(surfaceView)
                addListener(playerListener)
            }
        exoPlayer = player
        return player
    }

    fun setVideo(url: String, fit: String, posX: Float, zoom: Float) {
        container.post {
            val cleanUrl = url.trim()
            if (cleanUrl.isEmpty()) {
                clearVideoInternal()
                return@post
            }
            val urlChanged = (cleanUrl != activeUrl)
            activeUrl = cleanUrl
            fitMode = if (fit == "screen") "screen" else "cover"
            this.posX = posX.coerceIn(0f, 100f)
            this.zoom = zoom.coerceIn(80f, 250f)

            webView.setBackgroundColor(AndroidColor.TRANSPARENT)
            updateSurfaceVisibility()

            if (urlChanged || exoPlayer == null) {
                prepareMedia(cleanUrl)
            } else {
                updateSurfaceLayout()
                exoPlayer?.playWhenReady = shouldDisplayVideo()
            }
        }
    }

    fun clearVideo() {
        container.post { clearVideoInternal() }
    }

    private fun clearVideoInternal() {
        activeUrl = null
        videoW = 0
        videoH = 0
        releasePlayer()
        surfaceView.visibility = View.GONE
        webView.setBackgroundColor(AndroidColor.parseColor("#06090E"))
    }

    fun setDashboardVisible(visible: Boolean) {
        if (dashboardVisible == visible) return
        dashboardVisible = visible
        syncPlaybackState()
    }

    fun setLifecycleResumed(resumed: Boolean) {
        if (lifecycleResumed == resumed) return
        lifecycleResumed = resumed
        syncPlaybackState()
    }

    private fun updateSurfaceVisibility() {
        val targetVis = if (shouldDisplayVideo()) View.VISIBLE else View.GONE
        if (surfaceView.visibility != targetVis) {
            surfaceView.visibility = targetVis
        }
    }

    private fun syncPlaybackState() {
        updateSurfaceVisibility()
        val url = activeUrl ?: return
        if (shouldDisplayVideo()) {
            webView.setBackgroundColor(AndroidColor.TRANSPARENT)
            val player = exoPlayer
            if (player == null) {
                prepareMedia(url)
            } else {
                player.setVideoSurfaceView(surfaceView)
                player.playWhenReady = true
                if (player.playbackState == Player.STATE_IDLE) {
                    player.prepare()
                }
            }
        } else {
            exoPlayer?.playWhenReady = false
        }
    }

    private fun resolveLocalWallpaperFile(url: String): File? {
        val cleanPath = url.substringBefore('?').trim()
        val rustDir = File(context.filesDir, "rust_server")
        if (cleanPath == "/api/themes/wallpaper") {
            for (ext in listOf("mp4", "webm")) {
                val f = File(rustDir, "wallpaper.$ext")
                if (f.isFile && f.length() > 0L) return f
            }
            return null
        }
        val libPrefix = "/api/themes/wallpapers/"
        val libSuffix = "/media"
        if (cleanPath.startsWith(libPrefix) && cleanPath.endsWith(libSuffix)) {
            val id = cleanPath.removePrefix(libPrefix).removeSuffix(libSuffix)
            if (id.isNotEmpty() && !id.contains('/') && !id.contains("..")) {
                val libDir = File(rustDir, "wallpaper_library")
                for (ext in listOf("mp4", "webm")) {
                    val f = File(libDir, "$id.$ext")
                    if (f.isFile && f.length() > 0L) return f
                }
            }
            return null
        }
        val themePrefix = "/themes/"
        if (cleanPath.startsWith(themePrefix)) {
            val rest = cleanPath.removePrefix(themePrefix)
            val slash = rest.indexOf('/')
            if (slash > 0 && slash < rest.length - 1 && !rest.contains("..")) {
                val rawPackId = rest.substring(0, slash).removePrefix("pack-")
                val rel = rest.substring(slash + 1)
                val ovFile = File(File(File(rustDir, "theme_overrides"), rawPackId), rel)
                if (ovFile.isFile && ovFile.length() > 0L) return ovFile
                val baseFile = File(File(File(rustDir, "themes"), rawPackId), rel)
                if (baseFile.isFile && baseFile.length() > 0L) return baseFile
            }
        }
        return null
    }

    private fun prepareMedia(url: String) {
        try {
            val player = ensurePlayer()
            val localFile = resolveLocalWallpaperFile(url)
            val mediaUri = if (localFile != null) {
                Log.i(TAG, "Preparing Media3 local video: ${localFile.name} (${localFile.length()} bytes)")
                Uri.fromFile(localFile)
            } else {
                val fullUrl = if (url.startsWith("http://") || url.startsWith("https://")) {
                    url
                } else {
                    "http://127.0.0.1:${RustServerBridge.DEFAULT_PORT}$url"
                }
                Log.i(TAG, "Preparing Media3 HTTP video: $fullUrl")
                Uri.parse(fullUrl)
            }
            player.setVideoSurfaceView(surfaceView)
            player.setMediaItem(MediaItem.fromUri(mediaUri))
            player.repeatMode = Player.REPEAT_MODE_ONE
            player.volume = 0f
            player.playWhenReady = shouldDisplayVideo()
            player.prepare()
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to prepare Media3 wallpaper video", t)
            releasePlayer()
        }
    }

    private fun updateSurfaceLayout() {
        val cw = container.width
        val ch = container.height
        if (cw <= 0 || ch <= 0) return

        val vw = if (videoW > 0) videoW.toFloat() else cw.toFloat()
        val vh = if (videoH > 0) videoH.toFloat() else ch.toFloat()
        val z = zoom / 100f
        val baseScale = if (fitMode == "screen") {
            min(cw / vw, ch / vh)
        } else {
            max(cw / vw, ch / vh)
        }
        val scale = baseScale * z
        val dw = max(1, (vw * scale).roundToInt())
        val dh = max(1, (vh * scale).roundToInt())
        val left = ((cw - dw) * (posX / 100f)).roundToInt()
        val top = ((ch - dh) * 0.5f).roundToInt()

        val lp = (surfaceView.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(dw, dh)
        if (lp.width != dw || lp.height != dh || lp.leftMargin != left || lp.topMargin != top) {
            lp.width = dw
            lp.height = dh
            lp.leftMargin = left
            lp.topMargin = top
            lp.gravity = Gravity.TOP or Gravity.START
            surfaceView.layoutParams = lp
        }
    }

    private fun releasePlayer() {
        val player = exoPlayer
        exoPlayer = null
        if (player != null) {
            runCatching { player.removeListener(playerListener) }
            runCatching { player.clearVideoSurfaceView(surfaceView) }
            runCatching { player.release() }
        }
    }

    fun destroy() {
        releasePlayer()
    }
}

private class FrontNativeVideoBridge(
    private val controller: NativeWallpaperVideoController
) {
    @JavascriptInterface
    fun setVideo(url: String?, fit: String?, posX: Float, zoom: Float) {
        controller.setVideo(url ?: "", fit ?: "cover", posX, zoom)
    }

    @JavascriptInterface
    fun clearVideo() {
        controller.clearVideo()
    }
}

@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
fun WebDashboardView(
    url: String,
    visible: Boolean = true,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val host = remember(context) {
        val container = FrameLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(AndroidColor.parseColor("#06090E"))
            clipChildren = true
            clipToPadding = true
        }

        val surfaceView = SurfaceView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            visibility = View.GONE
        }

        val webView = WebView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(AndroidColor.parseColor("#06090E"))
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                cacheMode = WebSettings.LOAD_NO_CACHE
                allowFileAccess = false
                mediaPlaybackRequiresUserGesture = false
                useWideViewPort = true
                loadWithOverviewMode = true
            }
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(msg: ConsoleMessage?): Boolean {
                    if (msg != null) {
                        Log.i("WebDashboard", "[${msg.messageLevel()}] ${msg.message()} (${msg.lineNumber()})")
                    }
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                    Log.i("WebDashboard", "Loaded: $loadedUrl")
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) {
                        Log.w("WebDashboard", "Load error: ${error?.description}, retrying...")
                        view?.postDelayed({ view.loadUrl(url) }, 500L)
                    }
                }
            }
        }

        val videoController = NativeWallpaperVideoController(context, container, surfaceView, webView)
        webView.addJavascriptInterface(FrontNativeVideoBridge(videoController), "FrontNativeVideo")

        container.addView(surfaceView)
        container.addView(webView)
        webView.loadUrl(url)

        Triple(container, webView, videoController)
    }

    val (container, webView, videoController) = host

    DisposableEffect(lifecycleOwner, videoController) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> videoController.setLifecycleResumed(true)
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> videoController.setLifecycleResumed(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(webView, videoController) {
        onDispose {
            runCatching { videoController.destroy() }
            runCatching {
                webView.removeJavascriptInterface("FrontNativeVideo")
                webView.stopLoading()
                webView.destroy()
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF06090E))
    ) {
        AndroidView(
            factory = { container },
            update = { view ->
                val targetVis = if (visible) View.VISIBLE else View.INVISIBLE
                if (view.visibility != targetVis) {
                    view.visibility = targetVis
                }
                videoController.setDashboardVisible(visible)
            },
            modifier = Modifier.fillMaxSize()
        )
    }
}
