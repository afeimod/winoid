package com.winoid.desktop

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.webkit.JavaScriptReplyProxy
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/** XP owns controls and geometry; the Android platform owns demuxing and decoding. */
internal class NativeVideoController(
    private val activity: ComponentActivity,
    private val root: FrameLayout,
    private val desktop: WebView,
    private val sendEvent: (JSONObject) -> Unit,
    private val resolveVideo: (String, String, (Uri?, String?, String?, String?) -> Unit) -> Unit,
    private val nativeUiBusy: () -> Boolean,
    private val onFocus: () -> Unit,
    private val onPlaybackStart: () -> Unit
) {
    private data class Item(val uri: Uri, var name: String, val temporary: File? = null, val resumeIdentity: String = uri.toString())
    private data class Track(val id: Int, val name: String, val type: Int)
    private data class ExternalTrack(val id: Int, val name: String, val bytes: ByteArray, val extension: String, var cues: List<NativeSubtitleParser.Cue>)
    private val ui = Handler(Looper.getMainLooper())
    private val mediaThread = HandlerThread("winoid-video-player").apply { start() }
    private val mediaHandler = Handler(mediaThread.looper)
    private val worker = ThreadPoolExecutor(2, 2, 30L, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(4))
    private var providerCancellation: CancellationSignal? = null
    private var subtitleCancellation: CancellationSignal? = null
    private var subtitleImport = 0L
    private val prefs = activity.getSharedPreferences("native-video", Context.MODE_PRIVATE)
    private var options = runCatching {
        val saved = JSONObject(prefs.getString("options", "{}")!!)
        saved.remove("decoder"); saved.remove("audioDelayMs")
        if (saved.optInt("volume", 100) > 100) saved.put("volume", 100)
        VideoPlaybackOptions().update(saved)
    }.getOrDefault(VideoPlaybackOptions())
    private val host = RemoteOverlayHost(activity) { onFocus(); emit("focus") }
    private var texture: TextureView? = null
    private var subtitleView: TextView? = null
    private var fullscreen = false
    private val fullscreenControls = NativeVideoFullscreenControls(activity) { action, fields ->
        if (action == "exitFullscreen") emit("exitFullscreen")
        else try { dispatchAction(action, fields); emit("state") } catch (failure: Exception) { error = (failure as? IllegalArgumentException)?.message ?: "video_unavailable"; emit("state") }
    }
    private var outputSurface: Surface? = null
    private var player: Engine? = null
    private var surfaceReady = false
    private var started = false
    private var sessionId: String? = null
    private var generation = 0L
    private var seq = -1L
    private var validLayout = false
    private var shown = false
    private var paused = false
    private var destroyed = false
    private var prepared = false
    private var wanted = false
    private var playing = false
    private var locked = false
    private var status = "idle"
    private var error = ""
    private var name = ""
    private var videoWidth = 0
    private var videoHeight = 0
    private var cachedPosition = 0L
    private var cachedDuration = 0L
    private var lastLayout = 0L
    private var factor = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private var picking = false
    private var pickerOwner: String? = null
    private var pickerGeneration = -1L
    private var pickerItemIdentity: String? = null
    private val playlist = mutableListOf<Item>()
    private var playlistIndex = -1
    private var pendingSeek = -1L
    private var pendingWanted = true
    private var loopA = -1L
    private var loopB = -1L
    private var sleepUntil = 0L
    private var lastSaved = 0L
    private val externalTracks = mutableListOf<ExternalTrack>()
    private var tracks = emptyList<Track>()
    private var audioSelection = -1
    private var subtitleSelection = -1
    private var internalSubtitleText = ""
    private var subtitleParseGeneration = 0L
    private var lastTransform = ""
    private val originalBrightness = activity.window.attributes.screenBrightness
    private val audioManager = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var audioFocus = false
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setOnAudioFocusChangeListener({ change -> if (change < 0) { wanted = false; pendingWanted = false; reconcile(); emit("state") } }, ui).build()
    val isBusy: Boolean get() = picking

    private val documentPicker = activity.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val valid = pickerCurrent(); picking = false
        if (valid) if (uris.isEmpty()) emit("cancelled") else {
            uris.forEach { runCatching { activity.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
            replacePlaylist(uris.filter { it.scheme == "content" }.take(200).map { Item(it, "Video") })
        }
    }
    private val subtitlePicker = activity.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val valid = pickerCurrent(); picking = false
        if (valid) if (uris.isEmpty()) emit("cancelled") else importSubtitles(uris.take(8))
    }
    private fun pickerCurrent() = !destroyed && pickerOwner == sessionId && pickerGeneration == generation && pickerItemIdentity == currentItemIdentity()
    private fun ownPicker() { picking = true; pickerOwner = sessionId; pickerGeneration = generation; pickerItemIdentity = currentItemIdentity() }
    private val geometryListener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (l != ol || t != ot || r != or || b != ob) invalidateLayout() }
    private val ticker = object : Runnable {
        override fun run() {
            if (destroyed) return
            if (validLayout && SystemClock.uptimeMillis() - lastLayout > 4000) invalidateLayout()
            if (sleepUntil > 0 && SystemClock.elapsedRealtime() >= sleepUntil) { sleepUntil = 0; wanted = false; pendingWanted = false; reconcile(); emit("state") }
            if (prepared) {
                player?.poll()
                if (wanted && loopA >= 0 && loopB > loopA && position() >= loopB) seek(loopA)
                if (SystemClock.elapsedRealtime() - lastSaved >= 5000) savePosition()
                renderSubtitle(); emit("state")
            }
            ui.postDelayed(this, 100)
        }
    }
    init { root.addView(host, FrameLayout.LayoutParams(-1, -1)); root.addOnLayoutChangeListener(geometryListener); desktop.addOnLayoutChangeListener(geometryListener); prefs.edit().putString("options", options.json().toString()).apply(); ui.post(ticker) }

    fun handle(type: String, message: JSONObject, requestId: String, reply: JavaScriptReplyProxy): Boolean {
        if (type !in setOf("video", "videoLayout", "videoInput")) return false
        try {
            require(!destroyed) { "video_unavailable" }
            val action = message.optString("action")
            if (type == "video" && action == "attach") { require(!locked) { "video_locked" }; destroySession(); sessionId = UUID.randomUUID().toString(); createPage() }
            else {
                require(sessionId != null && message.optString("sessionId") == sessionId) { "stale_session" }
                when (type) {
                    "videoLayout" -> layout(message)
                    "videoInput" -> {
                        val x = number(message, "x") * factor + offsetX; val y = number(message, "y") * factor + offsetY
                        require(validLayout && !paused && host.accepts(x.toFloat(), y.toFloat())) { "input_outside_video" }
                        onFocus(); emit("focus")
                        if (action == "click") { val point = host.pagePoint(x.toFloat(), y.toFloat()); if (!fullscreen || !fullscreenControls.clickAt(point.first, point.second)) tapped() } else if (action == "doubleClick" && !locked) toggle()
                    }
                    else -> dispatchAction(action, message)
                }
            }
            respond(reply, requestId, type, state()); emit("state")
        } catch (failure: Exception) {
            if (type == "videoLayout") invalidateLayout()
            if (failure is android.content.ActivityNotFoundException) picking = false
            respond(reply, requestId, type, error = (failure as? IllegalArgumentException)?.message ?: "video_unavailable")
        }
        return true
    }
    private fun dispatchAction(action: String, message: JSONObject) {
        require(!locked || action in setOf("lock", "state", "detach")) { "video_locked" }
        when (action) {
            "state" -> Unit
            "open" -> open(message)
            "pick", "pickDocument" -> pick(action == "pickDocument")
            "pickSubtitle" -> { require(prepared) { "video_not_ready" }; require(!picking && !nativeUiBusy()) { "picker_busy" }; ownPicker(); try { subtitlePicker.launch(arrayOf("*/*")) } catch (e: Exception) { picking = false; throw e } }
            "play" -> { require(playlistIndex in playlist.indices) { "video_not_ready" }; if (player == null || status in setOf("stopped", "ended", "error")) restart(0) else { wanted = true; pendingWanted = true; reconcile() } }
            "pause" -> { wanted = false; pendingWanted = false; reconcile() }
            "stop" -> { cancelOpen(); generation++; releasePlayer(); status = "stopped"; wanted = false; pendingWanted = false; loopA = -1; loopB = -1 }
            "seek" -> { require(prepared) { "video_not_ready" }; seek(number(message, "positionMs").toLong()) }
            "next" -> move(1)
            "previous" -> move(-1)
            "selectItem" -> select(integer(message, "index"))
            "configure" -> configure(message.optJSONObject("options") ?: throw IllegalArgumentException("invalid_option"))
            "audioTrack" -> { val id = integer(message, "trackId"); require(tracks.any { it.id == id && it.type == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO }) { "track_unavailable" }; audioSelection = id; player?.selectAudio(id) }
            "subtitleTrack" -> selectSubtitle(integer(message, "trackId"))
            "setSleep" -> { val minutes = integer(message, "minutes"); require(minutes in 0..180) { "invalid_sleep" }; sleepUntil = if (minutes == 0) 0 else SystemClock.elapsedRealtime() + minutes * 60000L }
            "setLoop" -> { val a = number(message, "aMs").toLong(); val b = number(message, "bMs").toLong(); require(a < 0 || b < 0 || a < b && b <= duration()) { "invalid_loop" }; loopA = if (a < 0 || b < 0) -1 else a; loopB = if (loopA < 0) -1 else b }
            "lock" -> { require(message.opt("locked") is Boolean) { "invalid_request" }; locked = message.getBoolean("locked") }
            "detach" -> destroySession()
            else -> throw IllegalArgumentException("unsupported_action")
        }
    }
    private fun createPage() {
        val page = FrameLayout(activity)
        texture = TextureView(activity).also { view ->
            installGestures(view)
            var ownedTexture: SurfaceTexture? = null
            view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(value: SurfaceTexture, width: Int, height: Int) {
                    if (destroyed || texture !== view) return
                    ownedTexture = value; replaceSurface(Surface(value)); lastTransform = ""; transform(); reconcile()
                }
                override fun onSurfaceTextureSizeChanged(value: SurfaceTexture, width: Int, height: Int) {
                    if (texture === view && ownedTexture === value) { lastTransform = ""; transform() }
                }
                override fun onSurfaceTextureDestroyed(value: SurfaceTexture): Boolean {
                    if (texture === view && ownedTexture === value) { ownedTexture = null; replaceSurface(null); reconcile() }
                    return true
                }
                override fun onSurfaceTextureUpdated(value: SurfaceTexture) = Unit
            }
            page.addView(view, FrameLayout.LayoutParams(-1, -1))
        }
        subtitleView = TextView(activity).also {
            it.gravity = Gravity.CENTER; it.setShadowLayer(3f, 1f, 1f, Color.BLACK); it.isClickable = false; it.isFocusable = false
            it.setPadding(16, 8, 16, 18); it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            page.addView(it, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        (fullscreenControls.view.parent as? android.view.ViewGroup)?.removeView(fullscreenControls.view)
        page.addView(fullscreenControls.view, FrameLayout.LayoutParams(-1, -1)); fullscreenControls.setEnabled(false)
        host.setPage(page); applySubtitleStyle()
    }
    private fun replaceSurface(next: Surface?) {
        val old = outputSurface; outputSurface = next; surfaceReady = next != null
        player?.surface(next)
        if (old != null) mediaHandler.post { old.release() }
    }
    private fun tapped() { if (fullscreen) fullscreenControls.toggle() else emit("tap") }
    private fun open(message: JSONObject) {
        val owner = sessionId; val turn = beginOpen()
        when (message.optString("source")) {
            "storage" -> resolveVideo(message.optString("session"), message.optString("entryId")) { uri, title, _, failure -> ui.post {
                if (!current(owner, turn)) return@post
                if (uri == null) fail(failure ?: "source_unavailable") else { clearPlaylist(); playlist.add(Item(uri, title ?: "Video")); playlistIndex = 0; prepareSelected(turn) }
            } }
            "virtual" -> {
                val encoded = message.optString("base64"); require(encoded.length in 1..MAX_VIRTUAL_BASE64) { "file_too_large" }
                val title = message.optString("name").take(160); val identity = "virtual:${message.optString("fileId", title)}"
                runWorker {
                    var file: File? = null
                    val result = runCatching { val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT); require(bytes.size in 1..MAX_VIRTUAL_BYTES) { "file_too_large" }; File.createTempFile("video-", ".media", activity.cacheDir).also { file = it; it.writeBytes(bytes) } }
                    ui.post { if (!current(owner, turn)) { file?.delete(); return@post }; val selected = result.getOrNull(); if (selected == null) { file?.delete(); fail("source_unavailable") } else { clearPlaylist(); playlist.add(Item(Uri.fromFile(selected), title, selected, identity)); playlistIndex = 0; prepareSelected(turn) } }
                }
            }
            else -> fail("unsupported_source")
        }
    }
    private fun pick(document: Boolean) {
        require(!picking && !nativeUiBusy()) { "picker_busy" }; ownPicker()
        try {
            if (document) documentPicker.launch(arrayOf("video/*"))
            else DesktopFilePickerBus.open(arrayOf("video/*"), true, "打开视频 / Open Video") { uris ->
                val valid = pickerCurrent(); picking = false
                if (valid) if (uris.isNullOrEmpty()) emit("cancelled") else replacePlaylist(uris.filter { it.scheme == "content" }.take(200).map { Item(it, "Video") })
            }
        } catch (_: Exception) { picking = false; throw IllegalArgumentException("picker_unavailable") }
    }
    private fun replacePlaylist(items: List<Item>) { require(items.isNotEmpty()) { "source_unavailable" }; cancelOpen(); releasePlayer(); clearPlaylist(); playlist.addAll(items); playlistIndex = 0; select(0) }
    private fun select(index: Int, at: Long = -1, play: Boolean = true) {
        require(index in playlist.indices) { "invalid_playlist_index" }; val turn = beginOpen(); playlistIndex = index; pendingSeek = at; pendingWanted = play
        loopA = -1; loopB = -1; audioSelection = -1; subtitleSelection = -1; clearSubtitles(); prepareSelected(turn)
    }
    private fun restart(at: Long, play: Boolean = true) { require(playlistIndex in playlist.indices) { "video_not_ready" }; val turn = beginOpen(); pendingSeek = at; pendingWanted = play; prepareSelected(turn) }
    private fun move(direction: Int) { require(playlist.isNotEmpty()) { "video_not_ready" }; val index = if (options.shuffle && playlist.size > 1) playlist.indices.filter { it != playlistIndex }.random() else (playlistIndex + direction + playlist.size) % playlist.size; select(index) }
    private fun beginOpen(): Long {
        cancelOpen(); releasePlayer(); generation++; providerCancellation = CancellationSignal(); val owner = sessionId; val turn = generation; status = "opening"; error = ""; emit("state")
        ui.postDelayed({ if (current(owner, turn) && !prepared) fail("video_timeout") }, 30000); return turn
    }
    private fun current(owner: String?, turn: Long) = !destroyed && owner != null && owner == sessionId && turn == generation
    private fun currentItemIdentity() = playlist.getOrNull(playlistIndex)?.resumeIdentity
    private fun prepareSelected(turn: Long) {
        val item = playlist.getOrNull(playlistIndex) ?: return; val owner = sessionId; val cancellation = providerCancellation
        name = item.name; status = "preparing"; wanted = pendingWanted; emit("state")
        if (pendingSeek < 0) pendingSeek = if (options.resume) prefs.getLong(resumeKey(item), 0) else 0
        runWorker {
            val result = runCatching {
                cancellation?.throwIfCanceled()
                if (item.name == "Video" && item.uri.scheme == "content") runCatching { activity.contentResolver.query(item.uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, cancellation)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()?.let { item.name = it.take(240) }
                activity.contentResolver.openAssetFileDescriptor(item.uri, "r", cancellation) ?: throw java.io.IOException("source_unavailable")
            }
            ui.post {
                val fd = result.getOrNull(); if (!current(owner, turn)) { runCatching { fd?.close() }; return@post }
                if (fd == null) fail(if (result.exceptionOrNull() is SecurityException) "permission_denied" else "source_unavailable")
                else { name = item.name; player = Engine(owner, turn, fd).also { it.prepare(outputSurface, options) } }
            }
        }
    }

    /** Every MediaPlayer call is serialized here, including provider-backed setDataSource. */
    private inner class Engine(private val owner: String?, private val turn: Long, private val fd: AssetFileDescriptor) {
        private var media: MediaPlayer? = null
        private var ready = false
        private var actualPlaying = false
        private var appliedRate = 1f
        private var released = false
        private fun deliver(block: () -> Unit) { ui.post { if (player === this && current(owner, turn)) block() } }
        private fun failure(code: String) = deliver { fail(code) }
        fun prepare(surface: Surface?, initial: VideoPlaybackOptions) { mediaHandler.post {
            if (released) { runCatching { fd.close() }; return@post }
            try {
                val next = MediaPlayer(); media = next
                next.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                next.setSurface(surface)
                next.setOnPreparedListener {
                    if (released) return@setOnPreparedListener
                    ready = true
                    val length = next.duration.toLong().coerceAtLeast(0); val width = next.videoWidth; val height = next.videoHeight
                    val found = readTracks(next); val selectedAudio = runCatching { next.getSelectedTrack(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) }.getOrDefault(-1)
                    deliver {
                        prepared = true; cachedDuration = length; videoWidth = width; videoHeight = height; tracks = found
                        if (audioSelection < 0) audioSelection = selectedAudio else selectAudio(audioSelection)
                        status = "paused"; applyOptions(); transform()
                        if (pendingSeek > 0) seek(pendingSeek.coerceAtMost((length - 1000).coerceAtLeast(0)))
                        pendingSeek = -1; if (subtitleSelection >= 0) selectSubtitle(subtitleSelection)
                        reconcile(); emit("state")
                    }
                }
                next.setOnVideoSizeChangedListener { _, width, height -> deliver { videoWidth = width; videoHeight = height; transform() } }
                next.setOnCompletionListener { actualPlaying = false; deliver { playing = false; completed() } }
                next.setOnErrorListener { _, what, extra -> failure(if (what == MediaPlayer.MEDIA_ERROR_SERVER_DIED) "decoder_unavailable" else if (extra == MediaPlayer.MEDIA_ERROR_TIMED_OUT) "video_timeout" else "unsupported_video"); true }
                next.setOnTimedTextListener { _, text -> deliver { internalSubtitleText = text?.text.orEmpty(); renderSubtitle() } }
                next.setOnInfoListener { _, what, _ -> if (what == MediaPlayer.MEDIA_INFO_METADATA_UPDATE) { val found = readTracks(next); deliver { tracks = found; emit("state") } }; false }
                next.setVolume(if (initial.muted) 0f else initial.volume / 100f, if (initial.muted) 0f else initial.volume / 100f)
                fd.use { next.setDataSource(it.fileDescriptor, it.startOffset, if (it.declaredLength < 0) Long.MAX_VALUE else it.declaredLength) }
                next.prepareAsync()
            } catch (cause: Exception) { runCatching { fd.close() }; failure(if (cause is SecurityException) "permission_denied" else "source_unavailable") }
        } }
        private fun readTracks(p: MediaPlayer): List<Track> = runCatching { p.trackInfo.mapIndexed { index, info -> Track(index, info.language.takeUnless { it.isNullOrBlank() || it == "und" } ?: "Track ${index + 1}", info.trackType) } }.getOrDefault(emptyList())
        fun surface(value: Surface?) { mediaHandler.post { if (!released) runCatching { media?.setSurface(value) }.onFailure { failure("decoder_unavailable") } } }
        fun playback(play: Boolean, opts: VideoPlaybackOptions) { mediaHandler.post {
            if (!ready || released) return@post
            val p = media ?: return@post
            try {
                val volume = if (opts.muted) 0f else opts.volume / 100f; p.setVolume(volume, volume)
                if (opts.rate != appliedRate) {
                    try { p.playbackParams = PlaybackParams().allowDefaults().setSpeed(opts.rate).setPitch(1f); appliedRate = opts.rate; actualPlaying = true }
                    catch (_: Exception) { deliver { error = "rate_unavailable"; options = options.copy(rate = appliedRate); persistOptions(); emit("state") } }
                }
                if (play && !actualPlaying) { p.start(); actualPlaying = true }
                if (!play && actualPlaying) { p.pause(); actualPlaying = false }
                val nowPlaying = actualPlaying; deliver { playing = nowPlaying }
            } catch (_: Exception) { failure("decoder_unavailable") }
        } }
        fun seek(at: Long) { mediaHandler.post { if (ready && !released) runCatching { media?.seekTo(at, MediaPlayer.SEEK_CLOSEST) }.onFailure { failure("invalid_seek") } } }
        fun poll() { mediaHandler.post { if (ready && !released) { val p = media ?: return@post; runCatching { Pair(p.currentPosition.toLong().coerceAtLeast(0), p.isPlaying) }.onSuccess { value -> deliver { cachedPosition = value.first; playing = value.second } } } } }
        fun selectAudio(id: Int) { mediaHandler.post { if (ready && !released) runCatching { media?.selectTrack(id) }.onFailure { deliver { error = "track_unavailable"; emit("state") } } } }
        fun selectText(id: Int) {
            mediaHandler.post {
                if (!ready || released) return@post
                val p = media ?: return@post
                runCatching {
                    for (type in listOf(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT, MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE)) {
                        val selected = p.getSelectedTrack(type)
                        if (selected >= 0) p.deselectTrack(selected)
                    }
                    if (id >= 0) p.selectTrack(id)
                }.onFailure {
                    deliver { error = "track_unavailable"; emit("state") }
                }
            }
        }
        fun release() { mediaHandler.post {
            released = true; ready = false
            media?.let { p ->
                media = null
                runCatching { p.setOnPreparedListener(null); p.setOnCompletionListener(null); p.setOnErrorListener(null); p.setOnTimedTextListener(null); p.setOnInfoListener(null); p.setOnVideoSizeChangedListener(null) }
                runCatching { p.setSurface(null) }
                runCatching { p.release() }
            }
            runCatching { fd.close() }
        } }
    }
    private fun completed() {
        prefs.edit().remove(playlist.getOrNull(playlistIndex)?.let(::resumeKey)).apply()
        when { loopA >= 0 -> restart(loopA); options.repeat == "one" -> restart(0); options.shuffle && playlist.size > 1 -> move(1); playlistIndex < playlist.lastIndex -> select(playlistIndex + 1); options.repeat == "all" -> if (playlist.size == 1) restart(0) else select(0, 0); else -> { wanted = false; pendingWanted = false; status = "ended"; host.keepScreenOn = false; abandonFocus(); emit("state") } }
    }
    private fun configure(input: JSONObject) {
        val previous = options; val next = options.update(input); options = next; persistOptions(); applyBrightness(); applyOptions(); applySubtitleStyle()
        if (previous.subtitleEncoding != next.subtitleEncoding && externalTracks.isNotEmpty()) {
            val owner = sessionId; val turn = generation; val parse = ++subtitleParseGeneration; val selected = externalTracks.toList()
            runWorker { val parsed = runCatching { selected.map { NativeSubtitleParser.parse(it.bytes, it.extension, next.subtitleEncoding) } }; ui.post { if (current(owner, turn) && parse == subtitleParseGeneration) parsed.onSuccess { cues -> selected.forEachIndexed { i, track -> track.cues = cues[i] }; renderSubtitle() }.onFailure { error = "subtitle_unavailable"; emit("state") } } }
        }
        renderSubtitle(); reconcile()
    }
    private fun persistOptions() { prefs.edit().putString("options", options.json().toString()).apply() }
    private fun applyOptions() { transform() }
    private fun applySubtitleStyle() { subtitleView?.let { it.textSize = options.subtitleSize.toFloat(); it.setTextColor(Color.parseColor(options.subtitleColor)) } }
    private fun applyBrightness() { val attrs = activity.window.attributes; attrs.screenBrightness = if (!paused && validLayout && shown && sessionId != null) options.brightness else originalBrightness; activity.window.attributes = attrs }
    private fun abandonFocus() { if (audioFocus) audioManager.abandonAudioFocusRequest(focusRequest); audioFocus = false }
    private fun toggle() { if (!locked) if (player == null || status in setOf("ended", "stopped", "error")) { if (playlistIndex in playlist.indices) restart(0) } else { wanted = !wanted; pendingWanted = wanted; reconcile(); emit("state") } }
    private fun reconcile() {
        applyBrightness(); val p = player ?: return; val foreground = !paused && validLayout && shown && surfaceReady
        var play = wanted && (foreground || options.backgroundAudio && started)
        if (prepared && play && !audioFocus) { audioFocus = audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED; if (!audioFocus) { wanted = false; pendingWanted = false; play = false } }
        if (prepared) { if (play && !started) { onPlaybackStart(); started = true }; p.playback(play, options); if (status !in setOf("ended", "error", "stopped")) status = if (play) "playing" else "paused" }
        if (!play) abandonFocus(); host.keepScreenOn = prepared && play && foreground
    }
    private fun position() = cachedPosition
    private fun duration() = cachedDuration
    private fun seek(at: Long) { require(at >= 0) { "invalid_seek" }; cachedPosition = at.coerceAtMost(duration()); player?.seek(cachedPosition); renderSubtitle() }
    private fun resumeKey(item: Item) = "position-" + MessageDigest.getInstance("SHA-256").digest(item.resumeIdentity.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun savePosition() { if (!prepared) return; val item = playlist.getOrNull(playlistIndex) ?: return; val edit = prefs.edit(); if (position() > 3000 && (duration() <= 0 || position() < duration() - 3000) && options.resume) edit.putLong(resumeKey(item), position()) else edit.remove(resumeKey(item)); val keys = prefs.all.keys.filter { it.startsWith("position-") }; if (keys.size > 150) keys.take(keys.size - 150).forEach(edit::remove); edit.apply(); lastSaved = SystemClock.elapsedRealtime() }
    private fun cancelSubtitleImport() { subtitleImport++; subtitleCancellation?.let { runCatching { it.cancel() } }; subtitleCancellation = null }
    private fun cancelOpen() { cancelSubtitleImport(); providerCancellation?.let { runCatching { it.cancel() } }; providerCancellation = null; worker.queue.clear() }
    private fun runWorker(onRejected: () -> Unit = { fail("source_unavailable") }, task: () -> Unit) { try { worker.execute(task) } catch (_: java.util.concurrent.RejectedExecutionException) { onRejected() } }
    private fun releasePlayer() { savePosition(); prepared = false; started = false; playing = false; cachedPosition = 0; cachedDuration = 0; tracks = emptyList(); internalSubtitleText = ""; subtitleView?.text = ""; host.keepScreenOn = false; abandonFocus(); val old = player; player = null; old?.release(); videoWidth = 0; videoHeight = 0; lastTransform = "" }
    private fun fail(code: String) { cancelOpen(); generation++; releasePlayer(); wanted = false; pendingWanted = false; status = "error"; error = code; emit("state") }
    private fun clearPlaylist() { playlist.forEach { it.temporary?.delete() }; playlist.clear(); playlistIndex = -1; pendingSeek = -1; pendingWanted = true; audioSelection = -1; subtitleSelection = -1; loopA = -1; loopB = -1; clearSubtitles() }
    private fun clearSubtitles() { cancelSubtitleImport(); subtitleParseGeneration++; externalTracks.clear(); internalSubtitleText = ""; subtitleView?.text = "" }
    private fun selectSubtitle(id: Int) {
        require(id == -1 || externalTracks.any { it.id == id } || tracks.any { it.id == id && it.type == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT }) { "track_unavailable" }
        subtitleSelection = id; internalSubtitleText = ""; player?.selectText(if (id in 0 until EXTERNAL_TRACK_BASE) id else -1); renderSubtitle()
    }
    private fun renderSubtitle() {
        val external = externalTracks.firstOrNull { it.id == subtitleSelection }
        val value = if (external != null) { val at = position() - options.subtitleDelayMs; external.cues.asSequence().filter { at >= it.startMs && at < it.endMs }.take(4).joinToString("\n") { it.text } } else if (subtitleSelection >= 0) internalSubtitleText else ""
        if (subtitleView?.text?.toString() != value) subtitleView?.text = value
    }
    private fun importSubtitles(uris: List<Uri>) {
        if (!prepared || uris.isEmpty()) { error = "video_not_ready"; emit("state"); return }
        cancelSubtitleImport(); val owner = sessionId; val turn = generation; val request = subtitleImport; val encoding = options.subtitleEncoding
        val cancellation = CancellationSignal(); subtitleCancellation = cancellation; val active = AtomicReference<AssetFileDescriptor?>()
        cancellation.setOnCancelListener { runCatching { active.getAndSet(null)?.close() } }
        ui.postDelayed({ if (current(owner, turn) && subtitleImport == request && subtitleCancellation === cancellation) { cancelSubtitleImport(); error = "subtitle_timeout"; emit("state") } }, 30000)
        runWorker(onRejected = { cancelSubtitleImport(); error = "subtitle_unavailable"; emit("state") }) {
            val result = runCatching {
                var total = 0L
                uris.mapIndexed { index, uri ->
                    cancellation.throwIfCanceled(); require(uri.scheme == "content") { "subtitle_unavailable" }
                    val title = activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, cancellation)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "subtitle.srt"
                    val extension = title.substringAfterLast('.', "").lowercase(); require(extension in setOf("srt", "vtt")) { "unsupported_subtitle" }
                    val afd = activity.contentResolver.openAssetFileDescriptor(uri, "r", cancellation) ?: throw java.io.IOException("subtitle_unavailable"); active.set(afd)
                    val bytes = try { cancellation.throwIfCanceled(); afd.use { it.createInputStream().use { input -> ByteArrayOutputStream().use { output -> val buffer = ByteArray(32768); while (true) { cancellation.throwIfCanceled(); val count = input.read(buffer); if (count < 0) break; total += count; require(total <= 32L * 1024 * 1024) { "subtitle_too_large" }; output.write(buffer, 0, count) }; output.toByteArray() } } } } finally { active.compareAndSet(afd, null); runCatching { afd.close() } }
                    ExternalTrack(EXTERNAL_TRACK_BASE + index, title.take(240), bytes, extension, NativeSubtitleParser.parse(bytes, extension, encoding).also { require(it.isNotEmpty()) { "unsupported_subtitle" } })
                }
            }
            cancellation.setOnCancelListener(null)
            ui.post {
                if (!current(owner, turn) || subtitleImport != request || subtitleCancellation !== cancellation || cancellation.isCanceled) return@post
                subtitleCancellation = null
                result.onSuccess { imported -> clearSubtitles(); externalTracks.addAll(imported); selectSubtitle(imported.first().id); error = ""; emit("state") }.onFailure { error = (it as? IllegalArgumentException)?.message ?: "subtitle_unavailable"; emit("state") }
            }
        }
    }
    @SuppressLint("ClickableViewAccessibility")
    private fun installGestures(view: TextureView) {
        var startPosition = 0L; var startVolume = 0; var startBrightness = 0f; var mode = 0
        val detector = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean { startPosition = position(); startVolume = options.volume; startBrightness = options.brightness; mode = 0; return true }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean { onFocus(); emit("focus"); tapped(); return true }
            override fun onDoubleTap(e: MotionEvent): Boolean { if (!locked) toggle() else tapped(); return true }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (locked || e1 == null || !prepared) return true
                val x = e2.x - e1.x; val y = e1.y - e2.y
                if (mode == 0 && maxOf(abs(x), abs(y)) > 12 * activity.resources.displayMetrics.density) mode = if (abs(x) > abs(y)) 1 else if (e1.x < view.width / 2f) 2 else 3
                when (mode) { 1 -> seek((startPosition + x / view.width.coerceAtLeast(1) * minOf(duration(), 180000L)).toLong().coerceIn(0, duration())); 2 -> { options = options.copy(brightness = (startBrightness + y / view.height.coerceAtLeast(1)).coerceIn(.05f, 1f)); applyBrightness() }; 3 -> { options = options.copy(volume = (startVolume + y / view.height.coerceAtLeast(1) * 100).toInt().coerceIn(0, 100), muted = false); reconcile() } }
                emit("state"); return true
            }
        })
        view.setOnTouchListener { _, event -> detector.onTouchEvent(event); if (event.actionMasked == MotionEvent.ACTION_UP && mode >= 2) persistOptions(); true }
    }
    private fun layout(m: JSONObject) {
        val n = number(m, "seq"); require(n >= 0 && n <= 9007199254740991.0 && n % 1.0 == 0.0 && n.toLong() > seq) { "invalid_layout" }
        val viewport = m.optJSONObject("viewport") ?: throw IllegalArgumentException("invalid_layout"); val width = number(viewport, "width"); val height = number(viewport, "height")
        require(width in 1.0..100000.0 && height in 1.0..100000.0 && desktop.width > 0 && host.width > 0) { "invalid_layout" }
        factor = (desktop.width / width).toFloat(); val dl = IntArray(2); val hl = IntArray(2); desktop.getLocationInWindow(dl); host.getLocationInWindow(hl); offsetX = (dl[0] - hl[0]).toFloat(); offsetY = (dl[1] - hl[1]).toFloat()
        fun rect(o: JSONObject?): RectF { require(o != null) { "invalid_layout" }; val x = number(o, "x"); val y = number(o, "y"); val w = number(o, "width"); val h = number(o, "height"); require(x in -width..width * 2 && y in -height..height * 2 && w in 0.0..width * 2 && h in 0.0..height * 2) { "invalid_layout" }; return RectF((x * factor + offsetX).toFloat(), (y * factor + offsetY).toFloat(), ((x + w) * factor + offsetX).toFloat(), ((y + h) * factor + offsetY).toFloat()) }
        fun rects(key: String): List<RectF> { val array = m.optJSONArray(key) ?: return emptyList(); require(array.length() <= 64) { "invalid_layout" }; return (0 until array.length()).map { rect(array.optJSONObject(it)) } }
        val slot = rect(m.optJSONObject("rect")); val clip = RectF(slot); if (!clip.intersect(offsetX, offsetY, offsetX + desktop.width, offsetY + desktop.height)) clip.setEmpty(); if (!clip.intersect(0f, 0f, host.width.toFloat(), host.height.toFloat())) clip.setEmpty()
        val cursor = m.optJSONObject("cursor") ?: JSONObject(); require(m.opt("visible") is Boolean && m.opt("trackpad") is Boolean) { "invalid_layout" }
        if (m.has("fullscreen")) require(m.opt("fullscreen") is Boolean) { "invalid_layout" }
        val nextFullscreen = m.optBoolean("fullscreen", false); if (fullscreen != nextFullscreen) { fullscreen = nextFullscreen; fullscreenControls.setEnabled(fullscreen) }
        shown = m.optBoolean("visible") && !clip.isEmpty; seq = n.toLong(); lastLayout = SystemClock.uptimeMillis(); validLayout = true
        host.applyLayout(slot, clip, rects("occluders"), shown, m.optBoolean("trackpad"), (cursor.optDouble("x", 0.0) * factor + offsetX).toFloat(), (cursor.optDouble("y", 0.0) * factor + offsetY).toFloat(), theme = cursor.optString("theme", "xp"), kind = cursor.optString("kind", "default"), showCursor = cursor.optBoolean("visible", false), hotspotX = cursor.optDouble("hotspotX", 3.0).toFloat() * factor, hotspotY = cursor.optDouble("hotspotY", 5.0).toFloat() * factor, scale = cursor.optDouble("scale", 1.0).toFloat(), width = cursor.optDouble("width", 24.0).toFloat() * factor, height = cursor.optDouble("height", 24.0).toFloat() * factor, inputHoles = rects("inputHoles"))
        transform(); reconcile()
    }
    private fun transform() {
        val view = texture ?: return; if (view.width <= 0 || view.height <= 0 || videoWidth <= 0 || videoHeight <= 0) return
        val key = "${view.width}:${view.height}:$videoWidth:$videoHeight:${options.aspect}"; if (key == lastTransform) return; lastTransform = key
        val w = view.width.toFloat(); val h = view.height.toFloat(); val ratio = when (options.aspect) { "16:9" -> 16f / 9; "4:3" -> 4f / 3; else -> videoWidth.toFloat() / videoHeight }
        val targetW: Float; val targetH: Float
        if (options.aspect == "original") { targetW = videoWidth.toFloat(); targetH = videoHeight.toFloat() }
        else if ((w / h > ratio) xor (options.aspect == "fill")) { targetH = h; targetW = h * ratio } else { targetW = w; targetH = w / ratio }
        view.setTransform(Matrix().apply { setScale(targetW / w, targetH / h, w / 2, h / 2) })
    }
    private fun number(m: JSONObject, key: String) = m.optDouble(key, Double.NaN).also { require(it.isFinite()) { "invalid_request" } }
    private fun integer(m: JSONObject, key: String): Int { val n = number(m, key); require(n % 1.0 == 0.0 && n in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()) { "invalid_request" }; return n.toInt() }
    private fun state(): JSONObject {
        fun trackJson(type: Int) = JSONArray().apply { tracks.filter { it.type == type }.forEach { put(JSONObject().put("id", it.id).put("name", it.name)) } }
        val subtitles = trackJson(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT); externalTracks.forEach { subtitles.put(JSONObject().put("id", it.id).put("name", it.name)) }
        return JSONObject().put("sessionId", sessionId).put("status", status).put("error", error).put("name", name).put("ready", prepared).put("playing", playing).put("positionMs", position()).put("durationMs", duration()).put("videoWidth", videoWidth).put("videoHeight", videoHeight).put("options", options.json()).put("engine", "Android MediaPlayer").put("decoder", "platform")
            .put("capabilities", JSONObject().put("decoderSelection", false).put("audioDelay", false).put("volumeMax", 100).put("externalSubtitleFormats", JSONArray(listOf("srt", "vtt"))).put("internalTimedText", true))
            .put("audioTracks", trackJson(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO)).put("subtitleTracks", subtitles).put("audioTrack", audioSelection).put("subtitleTrack", subtitleSelection)
            .put("playlist", JSONArray().apply { playlist.forEachIndexed { index, item -> put(JSONObject().put("index", index).put("name", item.name)) } }).put("playlistIndex", playlistIndex).put("sleepRemainingMs", if (sleepUntil > 0) (sleepUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0) else 0).put("loop", JSONObject().put("aMs", loopA).put("bMs", loopB)).put("locked", locked).put("fullscreen", fullscreen)
    }
    private fun emit(event: String) { if (sessionId != null) { val snapshot = state(); fullscreenControls.update(snapshot); sendEvent(JSONObject().put("sessionId", sessionId).put("event", event).put("state", snapshot)) } }
    private fun respond(reply: JavaScriptReplyProxy, id: String, type: String, data: JSONObject? = null, error: String? = null) { if (id.isBlank()) return; runCatching { reply.postMessage(JSONObject().put("requestId", id).put("type", type).put("ok", error == null).apply { if (data != null) put("data", data); if (error != null) put("error", error) }.toString()) } }
    private fun invalidateLayout() { validLayout = false; host.invalidateLayout(); reconcile() }
    fun onPause() { paused = true; host.setPaused(true); reconcile(); emit("state") }
    fun onResume() { paused = false; host.setPaused(false); invalidateLayout() }
    fun destroySession() { cancelOpen(); generation++; wanted = false; releasePlayer(); sessionId = null; seq = -1; shown = false; validLayout = false; locked = false; fullscreen = false; fullscreenControls.setEnabled(false); texture?.surfaceTextureListener = null; replaceSurface(null); host.setPage(null); host.invalidateLayout(); texture = null; subtitleView = null; clearPlaylist(); status = "idle"; error = ""; name = ""; sleepUntil = 0; loopA = -1; loopB = -1; applyBrightness() }
    fun destroy() { if (destroyed) return; destroySession(); destroyed = true; ui.removeCallbacks(ticker); worker.shutdownNow(); fullscreenControls.dispose(); mediaThread.quitSafely(); root.removeOnLayoutChangeListener(geometryListener); desktop.removeOnLayoutChangeListener(geometryListener); root.removeView(host) }
    companion object { private const val MAX_VIRTUAL_BYTES = 3 * 1024 * 1024; private const val MAX_VIRTUAL_BASE64 = 4 * 1024 * 1024; private const val EXTERNAL_TRACK_BASE = 100000 }
}
