package com.winoid.desktop

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import android.webkit.MimeTypeMap
import androidx.webkit.JavaScriptReplyProxy
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.anwindmusic.music.MusicContent
import com.anwindmusic.music.LocalMusicTrackpad
import com.anwindmusic.music.MusicEngineHolder
import com.anwindmusic.music.DesktopLyricsSnapshot
import com.anwindmusic.music.MusicInputFocus
import com.anwindmusic.music.PickBus
import com.anwindmusic.music.PlaybackServiceController
import com.anwindmusic.music.SongInfo
import com.anwindmusic.music.TvCompat
import com.linbox.core.input.VirtualKeyboardController
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.ceil

/** Same-Activity native music window. JS supplies only window geometry and opaque file ids. */
internal class MusicController(
    private val activity: ComponentActivity,
    private val root: FrameLayout,
    private val desktop: View,
    private val sendEvent: (JSONObject) -> Unit,
    private val onFocus: () -> Unit,
    private val resolveAudio: ((String, String, (Uri?, String?, String?, String?) -> Unit) -> Unit)? = null,
    private val nativeUiBusy: (() -> Boolean)? = null
) {
    private data class Pending(val session: String, val request: String, val reply: JavaScriptReplyProxy, val type: String)

    private val ui = Handler(Looper.getMainLooper())
    private val host = RemoteOverlayHost(activity) { onFocus(); emit("focus") }
    private val lyrics = NativeDesktopLyricsView(activity)
    private var lyricRevision = 0L
    private var sessionId: String? = null
    private var compose: ComposeView? = null
    private var seq = -1L
    private var validLayout = false
    private var factor = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private var lastLayout = 0L
    private var destroyed = false
    private var paused = false
    private var permissionRequestInFlight = false
    private var pickerInFlight = false
    private var virtualImportInFlight = false
    private val pointerStream = MusicPointerStream()
    private var inputSlot = RectF()
    private var inputHoles: List<RectF> = emptyList()
    private var inputTrackpad by androidx.compose.runtime.mutableStateOf(false)
    private var permissionGranted by androidx.compose.runtime.mutableStateOf(hasAudioPermission())
    private var fullscreen by androidx.compose.runtime.mutableStateOf(false)
    private var hostVisible by androidx.compose.runtime.mutableStateOf(false)
    private var hostActive by androidx.compose.runtime.mutableStateOf(false)
    private var layoutVisible = false
    private var layoutActive = false
    private var windowFocused = activity.hasWindowFocus()
    private var lyricSignature = ""
    private val lyricTicker = object : Runnable {
        override fun run() {
            if (destroyed) return
            if (sessionId != null && validLayout && !paused) {
                val engine = MusicEngineHolder.peek()
                if (engine != null) {
                    val snapshot = DesktopLyricsSnapshot.create(engine.currentSong?.name, engine.currentSong?.artist,
                        engine.lyricDoc, engine.rawPositionMs(), engine.isPlaying, engine.isPreparing,
                        engine.lyricLoading, engine.musicSettings, engine.durationMs)
                    val data = JSONObject().put("enabled", snapshot.enabled).put("fullscreen", snapshot.fullscreen).put("title", snapshot.title)
                        .put("text", snapshot.text).put("translation", snapshot.translation).put("next", snapshot.next)
                        .put("status", snapshot.status).put("fontSize", snapshot.fontSize)
                        .put("color", snapshot.color).put("contextColor", snapshot.contextColor)
                        .put("hasTimedLyrics", snapshot.hasTimedLyrics).put("opacity", snapshot.opacity.toDouble())
                        .put("locked", snapshot.locked)
                    val lines = JSONArray()
                    snapshot.lines.forEach { line ->
                        lines.put(JSONObject().put("text", line.text).put("translation", line.translation)
                            .put("active", line.active).put("progress", line.progress.toDouble()).put("slot", line.slot))
                    }
                    data.put("lines", lines).put("ktv", engine.musicSettings.desktopLyricsKtv)
                    val signature = data.toString()
                    if (signature != lyricSignature) {
                        lyricSignature = signature
                        lyricRevision++
                        lyrics.setSnapshot(snapshot, lyricRevision, engine.musicSettings.desktopLyricsKtv)
                        emit("lyrics", data.put("revision", lyricRevision))
                    }
                }
            }
            ui.postDelayed(this, 250L)
        }
    }

    private val permissionLauncher = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        permissionRequestInFlight = false
        permissionGranted = hasAudioPermission()
        emit("permission", JSONObject().put("audioGranted", permissionGranted))
    }

    private val layoutListener = View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
        if (left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom) invalidateInputLayout()
    }

    private val lease = object : Runnable {
        override fun run() {
            if (destroyed) return
            if (validLayout && SystemClock.uptimeMillis() - lastLayout > 4000L) invalidateInputLayout()
            ui.postDelayed(this, 1000L)
        }
    }

    init {
        PlaybackServiceController.clearLegacyPlayback(activity)
        TvCompat.init(activity)
        host.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        root.addView(host, FrameLayout.LayoutParams(-1, -1))
        root.addView(lyrics, FrameLayout.LayoutParams(-1, -1))
        root.addOnLayoutChangeListener(layoutListener)
        desktop.addOnLayoutChangeListener(layoutListener)
        ui.postDelayed(lease, 1000L)
        ui.post(lyricTicker)
    }

    fun setOpaqueAudioResolver(resolver: (String, String, (Uri?, String?, String?, String?) -> Unit) -> Unit) {
        // MainActivity supplies the StorageBridge-backed resolver. URI values stay native.
        opaqueAudioResolver = resolver
    }
    private var opaqueAudioResolver = resolveAudio

    fun handle(type: String, message: JSONObject, requestId: String, reply: JavaScriptReplyProxy): Boolean {
        if (type !in setOf("music", "musicLayout", "musicInput", "musicLyricsDrag", "musicOpen")) return false
        val p = Pending(sessionId.orEmpty(), requestId, reply, type)
        try {
            check(!destroyed) { "music_unavailable" }
            when (type) {
                "music" -> when (message.optString("action")) {
                    "attach" -> {
                        destroySession()
                        sessionId = UUID.randomUUID().toString()
                        compose = createComposeView().also(host::setPage)
                        respond(reply, requestId, type, JSONObject().put("sessionId", sessionId).put("ready", true)
                            .put("nativeLyrics", lyrics.parent === root).put("audioPermission", hasAudioPermission()))
                        emit("attached")
                        return true
                    }
                    "detach" -> {
                        requireSession(message)
                        val state = JSONObject().put("sessionId", sessionId).put("detached", true)
                        destroySession()
                        respond(reply, requestId, type, state)
                        return true
                    }
                    "desktopLyrics" -> {
                        requireSession(message)
                        require(message.opt("enabled") is Boolean) { "invalid_lyrics_setting" }
                        MusicEngineHolder.peek()?.let { engine ->
                            engine.updateMusicSettings(engine.musicSettings.copy(desktopLyricsEnabled = message.optBoolean("enabled")))
                        }
                    }
                    "state" -> Unit
                    "setFullscreen" -> {
                        requireSession(message)
                        require(message.opt("fullscreen") is Boolean) { "invalid_fullscreen" }
                        if (message.optBoolean("fullscreen")) require(!paused && hostVisible && hostActive) { "music_not_active" }
                        setFullscreen(message.optBoolean("fullscreen"), notifyDesktop = false)
                    }
                    "pickAudio" -> { pickAudio(); respond(reply, requestId, type, status()); return true }
                    "requestAudioPermission" -> { requestAudioPermission(); respond(reply, requestId, type, status()); return true }
                    "focusInput" -> { focusInput(); respond(reply, requestId, type, status()); return true }
                    "showKeyboard" -> { VirtualKeyboardController.show(); respond(reply, requestId, type, status()); return true }
                    "hideKeyboard" -> { VirtualKeyboardController.hide(); respond(reply, requestId, type, status()); return true }
                    else -> throw IllegalArgumentException("unsupported_action")
                }
                "musicLayout" -> { requireSession(message); applyLayout(message) }
                "musicLyricsDrag" -> {
                    requireSession(message)
                    val x = number(message, "anchorX")
                    val y = number(message, "anchorY")
                    require(x in -100000.0..100000.0 && y in -100000.0..100000.0) { "invalid_lyrics_drag" }
                    val cursor = message.optJSONObject("cursor")
                    val cx = cursor?.let { number(it, "x") }
                    val cy = cursor?.let { number(it, "y") }
                    if (!validLayout) return true
                    lastLayout = SystemClock.uptimeMillis()
                    lyrics.moveTo((x * factor + offsetX).toFloat(), (y * factor + offsetY).toFloat())
                    if (cx != null && cy != null) {
                        host.updateCursor((cx * factor + offsetX).toFloat(), (cy * factor + offsetY).toFloat())
                    }
                    return true
                }
                "musicInput" -> { requireSession(message); dispatchInput(message) }
                "musicOpen" -> {
                    requireSession(message)
                    val source = message.optString("source")
                    when (source) {
                        "storage" -> openStorage(message, p)
                        "virtual" -> openVirtual(message, p)
                        else -> throw IllegalArgumentException("unsupported_source")
                    }
                    return true
                }
            }
            respond(reply, requestId, type, status())
        } catch (e: Exception) {
            if (type == "musicLayout") invalidateInputLayout()
            respond(reply, requestId, type, error = (e as? IllegalArgumentException)?.message ?: "music_unavailable")
        }
        return true
    }

    /** Call only from a native Android-grant or already-validated storage resolver; never from JS. */
    fun openUriFromGrant(uri: Uri, name: String? = null, mime: String? = null): Boolean {
        if (destroyed || uri.scheme != ContentResolver.SCHEME_CONTENT) return false
        return try {
            val actualMime = activity.contentResolver.getType(uri)?.lowercase() ?: mime?.lowercase().orEmpty()
            require(actualMime.startsWith("audio/"))
            activity.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                val size = descriptor.statSize
                require(size < 0 || size <= MAX_AUDIO_BYTES)
            } ?: return false
            val song = songFromUri(activity, uri, name, actualMime)
            val engine = MusicEngineHolder.obtain(activity)
            engine.play(song, listOf(song))
            if (sessionId == null) {
                emit("open")
            }
            true
        } catch (_: Exception) { false }
    }

    fun focusInput() {
        val owner = sessionId ?: return
        onFocus()
        ui.post {
            if (destroyed || sessionId != owner) return@post
            MusicInputFocus.focusInput()
            ui.postDelayed({ if (!destroyed && sessionId == owner) VirtualKeyboardController.show() }, 120L)
        }
    }

    fun showKeyboard() { VirtualKeyboardController.show() }
    fun hideKeyboard() { VirtualKeyboardController.hide() }

    fun onPause() {
        cancelPointerStream()
        paused = true; hostVisible = false; hostActive = false; host.setPaused(true); lyrics.setPaused(true)
    }
    fun onWindowFocusChanged(hasFocus: Boolean) {
        windowFocused = hasFocus
        if (!hasFocus) cancelPointerStream()
        hostActive = layoutVisible && layoutActive && !paused && windowFocused
        lyrics.setWindowFocused(hasFocus)
    }
    fun onResume() {
        permissionGranted = hasAudioPermission(); paused = false; lyricSignature = ""
        hostVisible = layoutVisible
        hostActive = layoutVisible && layoutActive && windowFocused
        host.setPaused(false); lyrics.setPaused(false)
    }

    private fun createComposeView() = ComposeView(activity).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        isFocusable = true
        isFocusableInTouchMode = true
        setContent {
            DesktopAppearance {
                // Density/font scale belong to the desktop; Material palette belongs to MusicContent.
                androidx.compose.foundation.layout.Box {
                    androidx.compose.runtime.CompositionLocalProvider(LocalMusicTrackpad provides inputTrackpad) {
                        MusicContent(
                            onPickImage = { kind -> openPicker("image/*") { PickBus.publish(it) }; true },
                            onPickVideo = { kind -> openPicker("video/*") { PickBus.publish(it) }; true },
                            onPickFolder = { openFolder { PickBus.publish(it) }; true },
                            onPickAudio = { pickAudio() },
                            hasAudioPermission = permissionGranted,
                            onRequestAudioPermission = { requestAudioPermission() },
                            isFullscreen = fullscreen,
                            hostVisible = hostVisible && hostActive && !paused,
                            onToggleFullscreen = {
                                setFullscreen(!fullscreen, notifyDesktop = true)
                            }
                        )
                    }
                }
            }
        }
    }

    private fun openPicker(mime: String, publish: (String) -> Unit) {
        if (!acquireNativeUi()) return
        val owner = sessionId ?: return
        pickerInFlight = true
        DesktopFilePickerBus.open(arrayOf(mime), false, if (mime.startsWith("image")) "选择图片" else "选择视频") { uris ->
            pickerInFlight = false
            if (destroyed || sessionId != owner) return@open
            val uri = uris?.firstOrNull() ?: return@open
            Thread {
                val local = runCatching { copyPickedMedia(uri, mime) }.getOrNull()
                ui.post { if (!destroyed && sessionId == owner && local != null) publish(local) }
            }.start()
        }
    }

    private fun openFolder(publish: (String) -> Unit) {
        if (!acquireNativeUi()) return
        val owner = sessionId ?: return
        pickerInFlight = true
        DesktopFilePickerBus.directory("选择音乐目录") { folder ->
            pickerInFlight = false
            if (!destroyed && sessionId == owner && folder != null && folder.isDirectory) publish(folder.absolutePath)
        }
    }

    private fun copyPickedMedia(uri: Uri, requestedMime: String): String? {
        val actual = activity.contentResolver.getType(uri)?.lowercase() ?: return null
        if (!actual.startsWith("image/") && !actual.startsWith("video/")) return null
        val directory = java.io.File(activity.filesDir, "picked_media").apply { mkdirs() }
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(actual)?.take(8) ?: if (requestedMime.startsWith("video")) "mp4" else "jpg"
        val out = java.io.File(directory, "music_${UUID.randomUUID()}.$ext")
        return try {
            activity.contentResolver.openInputStream(uri)?.use { input ->
                out.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024); var total = 0L
                    while (true) { val count = input.read(buffer); if (count < 0) break; total += count; require(total <= MAX_PICKED_MEDIA_BYTES); output.write(buffer, 0, count) }
                }
            } ?: return null
            out.absolutePath
        } catch (_: Exception) { out.delete(); null }
    }

    private fun pickAudio() {
        if (!acquireNativeUi()) return
        val owner = sessionId ?: return
        pickerInFlight = true
        DesktopFilePickerBus.open(arrayOf("audio/*"), true, "选择音频文件") { uris ->
            pickerInFlight = false
            if (destroyed || sessionId != owner) return@open
            val files = uris?.take(64).orEmpty()
            if (files.isEmpty()) return@open
            Thread {
                val songs = files.mapNotNull { uri -> runCatching {
                    val mime = activity.contentResolver.getType(uri)?.lowercase().orEmpty()
                    require(mime.startsWith("audio/"))
                    activity.contentResolver.openFileDescriptor(uri, "r")?.use { d -> require(d.statSize < 0 || d.statSize <= MAX_AUDIO_BYTES) } ?: throw IllegalArgumentException()
                    songFromUri(activity, uri, null, mime)
                }.getOrNull() }
                ui.post {
                    if (destroyed || sessionId != owner) return@post
                    if (songs.isNotEmpty()) MusicEngineHolder.obtain(activity).playAll(songs)
                    emit("opened", JSONObject().put("count", songs.size))
                }
            }.start()
        }
    }

    private fun requestAudioPermission() {
        if (hasAudioPermission()) { permissionGranted = true; return }
        if (permissionRequestInFlight || !acquireNativeUi()) return
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        permissionRequestInFlight = true
        try { permissionLauncher.launch(permission) }
        catch (_: RuntimeException) { permissionRequestInFlight = false; toast("权限请求暂不可用") }
    }

    val isBusy: Boolean get() = permissionRequestInFlight || pickerInFlight

    private fun acquireNativeUi(): Boolean {
        if (pickerInFlight || permissionRequestInFlight || nativeUiBusy?.invoke() == true) {
            toast("请先完成当前手机系统窗口操作")
            return false
        }
        return true
    }

    private fun toast(message: String) { ui.post { Toast.makeText(activity, message, Toast.LENGTH_SHORT).show() } }

    private fun hasAudioPermission(): Boolean = if (Build.VERSION.SDK_INT >= 33)
        activity.checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
    else activity.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun openStorage(message: JSONObject, p: Pending) {
        require(message.optString("source") == "storage")
        val session = message.optString("session").take(256)
        val id = message.optString("entryId").take(256)
        require(session.isNotBlank() && id.isNotBlank()) { "invalid_entry" }
        val expectedName = message.optString("name").take(256).ifBlank { null }
        val expectedMime = message.optString("mime").lowercase().take(128).ifBlank { null }
        require(expectedMime == null || expectedMime.startsWith("audio/")) { "unsupported_media_type" }
        val size = message.optLong("size", -1)
        require(size < 0 || size <= MAX_AUDIO_BYTES) { "file_too_large" }
        val resolver = opaqueAudioResolver ?: throw IllegalArgumentException("storage_resolver_unavailable")
        resolver(session, id) { uri, resolvedName, resolvedMime, error ->
            ui.post {
                if (destroyed || p.session != sessionId.orEmpty()) return@post
                if (uri == null) { reply(p, error = error?.take(128) ?: "audio_unavailable"); return@post }
                val safeMime = resolvedMime?.lowercase() ?: expectedMime.orEmpty()
                val safeName = resolvedName?.take(256) ?: expectedName
                val ok = (expectedMime == null || safeMime == expectedMime) && openUriFromGrant(uri, safeName, safeMime)
                if (ok) {
                    emit("opened", JSONObject().put("name", safeName ?: "audio").put("mime", safeMime))
                    reply(p, JSONObject().put("opened", true).put("name", safeName ?: "audio").put("mime", safeMime))
                } else reply(p, error = "audio_unavailable")
            }
        }
    }

    private fun openVirtual(message: JSONObject, p: Pending) {
        require(!virtualImportInFlight) { "music_import_busy" }
        val encoded = message.opt("dataBase64") as? String ?: throw IllegalArgumentException("invalid_virtual_audio")
        val declaredSize = message.opt("size") as? Number ?: throw IllegalArgumentException("invalid_virtual_audio")
        val size = declaredSize.toLong()
        require(declaredSize.toDouble().isFinite() && declaredSize.toDouble() == size.toDouble()) { "invalid_virtual_audio" }
        val metadata = VirtualAudioImport.validateMetadata(message.optString("name"), message.optString("mime"), size, encoded.length)
        val engine = MusicEngineHolder.obtain(activity)
        val liveSongs = engine.queue.toList() + listOfNotNull(engine.currentSong)
        virtualImportInFlight = true
        Thread {
            var staged: java.io.File? = null
            try {
                val bytes = VirtualAudioImport.decode(encoded, size)
                val file = VirtualAudioImport.write(activity.cacheDir, metadata, bytes)
                staged = file
                val song = songFromUri(activity, Uri.fromFile(file), metadata.displayName, metadata.mime)
                    .copy(localPath = file.absolutePath)
                val retained = liveSongs + engine.store.loadFavorites() + engine.store.loadRecent() +
                    engine.store.loadLastSession()?.songs.orEmpty()
                VirtualAudioImport.prune(activity.cacheDir, retained.mapNotNull { it.localPath }.toSet() + file.absolutePath)
                ui.post {
                    virtualImportInFlight = false
                    if (destroyed || p.session != sessionId.orEmpty()) {
                        file.delete()
                        return@post
                    }
                    engine.play(song, listOf(song))
                    emit("opened", JSONObject().put("name", metadata.displayName).put("mime", metadata.mime))
                    reply(p, JSONObject().put("opened", true).put("name", metadata.displayName).put("mime", metadata.mime))
                }
            } catch (error: Exception) {
                staged?.delete()
                ui.post {
                    virtualImportInFlight = false
                    if (!destroyed && p.session == sessionId.orEmpty()) {
                        reply(p, error = (error as? IllegalArgumentException)?.message ?: "virtual_import_failed")
                    }
                }
            }
        }.start()
    }

    private fun applyLayout(m: JSONObject) {
        val n = number(m, "seq")
        require(n in 0.0..9007199254740991.0 && n % 1.0 == 0.0 && n.toLong() > seq) { "invalid_layout" }
        val viewport = m.optJSONObject("viewport") ?: throw IllegalArgumentException("invalid_layout")
        val width = number(viewport, "width"); val height = number(viewport, "height")
        require(width in 1.0..100000.0 && height in 1.0..100000.0 && desktop.width > 0 && host.width > 0) { "invalid_layout" }
        factor = desktop.width / width.toFloat()
        val dl = IntArray(2); val hl = IntArray(2)
        desktop.getLocationInWindow(dl); host.getLocationInWindow(hl)
        offsetX = (dl[0] - hl[0]).toFloat(); offsetY = (dl[1] - hl[1]).toFloat()
        fun rect(o: JSONObject?): RectF {
            require(o != null) { "invalid_layout" }
            val x = number(o, "x"); val y = number(o, "y"); val w = number(o, "width"); val h = number(o, "height")
            require(x in -width..width * 2 && y in -height..height * 2 && w in 0.0..width * 2 && h in 0.0..height * 2) { "invalid_layout" }
            return RectF((x * factor + offsetX).toFloat(), (y * factor + offsetY).toFloat(), ((x + w) * factor + offsetX).toFloat(), ((y + h) * factor + offsetY).toFloat())
        }
        val slot = rect(m.optJSONObject("rect"))
        val holesJson = m.optJSONArray("occluders") ?: throw IllegalArgumentException("invalid_layout")
        require(holesJson.length() <= 64) { "invalid_layout" }
        val holes = (0 until holesJson.length()).map { rect(holesJson.optJSONObject(it)) }
        val inputJson = m.optJSONArray("inputHoles")
        require(inputJson == null || inputJson.length() <= 64) { "invalid_layout" }
        val exclusions = if (inputJson == null) emptyList() else (0 until inputJson.length()).map { rect(inputJson.optJSONObject(it)) }
        val lyricGeometry = NativeDesktopLyricsView.parseGeometry(m.optJSONObject("lyrics"), width, height, factor, offsetX, offsetY)
        val clip = RectF(slot)
        if (!clip.intersect(offsetX, offsetY, offsetX + desktop.width, offsetY + desktop.height)) clip.setEmpty()
        if (!clip.intersect(0f, 0f, host.width.toFloat(), host.height.toFloat())) clip.setEmpty()
        val region = android.graphics.Region(clip.left.toInt(), clip.top.toInt(), ceil(clip.right.toDouble()).toInt(), ceil(clip.bottom.toDouble()).toInt())
        holes.forEach { region.op(it.left.toInt(), it.top.toInt(), ceil(it.right.toDouble()).toInt(), ceil(it.bottom.toDouble()).toInt(), android.graphics.Region.Op.DIFFERENCE) }
        require(m.opt("visible") is Boolean && m.opt("active") is Boolean && m.opt("trackpad") is Boolean)
        val cursor = m.optJSONObject("cursor") ?: throw IllegalArgumentException("invalid_layout")
        val cx = number(cursor, "x"); val cy = number(cursor, "y")
        require(cx in 0.0..width && cy in 0.0..height)
        val visible = m.optBoolean("visible") && !clip.isEmpty && !region.isEmpty
        layoutVisible = visible
        layoutActive = visible && m.optBoolean("active")
        hostVisible = visible && !paused
        hostActive = layoutVisible && layoutActive && !paused && windowFocused
        val trackpad = m.optBoolean("trackpad")
        val allInputHoles = holes + exclusions
        if (!visible || inputSlot != slot || inputHoles != allInputHoles || inputTrackpad != trackpad) cancelPointerStream()
        inputSlot = RectF(slot); inputHoles = allInputHoles.map(::RectF); inputTrackpad = trackpad
        seq = n.toLong(); lastLayout = SystemClock.uptimeMillis(); validLayout = true
        host.applyLayout(slot, clip, holes, visible, trackpad,
            (cx * factor + offsetX).toFloat(), (cy * factor + offsetY).toFloat(), theme = cursor.optString("theme", "xp"), kind = cursor.optString("kind", "default"),
            showCursor = cursor.optBoolean("visible", true), hotspotX = (cursor.optDouble("hotspotX", 3.0).takeIf { it.isFinite() } ?: 3.0).toFloat() * factor,
            hotspotY = (cursor.optDouble("hotspotY", 5.0).takeIf { it.isFinite() } ?: 5.0).toFloat() * factor,
            scale = cursor.optDouble("scale", 1.0).takeIf { it.isFinite() }?.toFloat() ?: 1f,
            width = (cursor.optDouble("width", 24.0).takeIf { it.isFinite() } ?: 24.0).toFloat() * factor,
            height = (cursor.optDouble("height", 24.0).takeIf { it.isFinite() } ?: 24.0).toFloat() * factor,
            inputHoles = exclusions)
        // Desktop lyrics remain visible when only the music window is minimized.
        lyrics.applyGeometry(lyricGeometry)
    }

    private fun dispatchInput(m: JSONObject) {
        val action = m.optString("action")
        if (action == "focus") { onFocus(); return }
        val pointerId = m.optInt("pointerId", 0)
        if (action == "move" && !pointerStream.owns(pointerId)) return
        if (action == "up" || action == "cancel") {
            // An accepted stream retains its owner outside the viewport or behind an occluder.
            // Even malformed terminal coordinates must not leave its native button pressed.
            pointerStream.finish(pointerId) { press ->
                val point = runCatching { point(m).let { host.pagePoint(it.first, it.second) } }.getOrNull()
                if (point != null) { press.x = point.first; press.y = point.second }
                compose?.let { dispatchPointer(it, if (action == "up") MotionEvent.ACTION_UP else MotionEvent.ACTION_CANCEL, press, 0) }
            }
            return
        }
        val (x, y) = point(m)
        require(pointerStream.accepts(action, pointerId, !paused && validLayout && host.accepts(x, y))) { "input_outside_viewport" }
        val view = compose ?: throw IllegalArgumentException("music_not_attached")
        onFocus()
        val pagePoint = host.pagePoint(x, y)
        when (action) {
            "click" -> {
                cancelPointerStream()
                val press = pointerStream.begin(pointerId, SystemClock.uptimeMillis(), MotionEvent.BUTTON_PRIMARY, pagePoint.first, pagePoint.second)
                try { dispatchPointer(view, MotionEvent.ACTION_DOWN, press, press.buttons) }
                finally { pointerStream.finish(pointerId) { dispatchPointer(view, MotionEvent.ACTION_UP, it, 0) } }
            }
            "down" -> {
                cancelPointerStream()
                val press = pointerStream.begin(pointerId, SystemClock.uptimeMillis(), m.optInt("buttons", MotionEvent.BUTTON_PRIMARY), pagePoint.first, pagePoint.second)
                try { dispatchPointer(view, MotionEvent.ACTION_DOWN, press, press.buttons) }
                catch (error: RuntimeException) { cancelPointerStream(); throw error }
            }
            "move" -> pointerStream.current?.let { press ->
                press.x = pagePoint.first; press.y = pagePoint.second
                dispatchPointer(view, MotionEvent.ACTION_MOVE, press, press.buttons)
            }
            "scroll" -> dispatchScroll(view, pagePoint.first, pagePoint.second, m.optDouble("deltaY", 0.0).toFloat())
            else -> throw IllegalArgumentException("unsupported_action")
        }
    }

    private fun cancelPointerStream() {
        val press = pointerStream.current ?: return
        // Keep lifecycle/layout cleanup available even if a view rejects cancellation.
        runCatching { pointerStream.finish(press.id) { compose?.let { view -> dispatchPointer(view, MotionEvent.ACTION_CANCEL, it, 0) } } }
    }

    private fun invalidateInputLayout() {
        cancelPointerStream()
        validLayout = false
        hostActive = false
        host.invalidateLayout()
        lyrics.invalidateLayout()
    }

    private fun dispatchPointer(view: View, action: Int, press: MusicPointerStream.Press, buttons: Int) {
        val now = SystemClock.uptimeMillis()
        // Logical bridge ids (e.g. 999) are not valid Android pointer ids (0..31).
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { x = press.x; y = press.y; pressure = if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) 0f else 1f; size = 1f })
        val event = MotionEvent.obtain(press.downTime, now, action, 1, props, coords, 0, buttons, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        try { view.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun dispatchScroll(view: View, x: Float, y: Float, deltaY: Float) {
        val now = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; setAxisValue(MotionEvent.AXIS_VSCROLL, deltaY / 60f) })
        val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        try { view.dispatchGenericMotionEvent(event) } finally { event.recycle() }
    }

    private fun point(m: JSONObject): Pair<Float, Float> = (number(m, "x") * factor + offsetX).toFloat() to (number(m, "y") * factor + offsetY).toFloat()
    private fun number(o: JSONObject, key: String): Double = o.optDouble(key, Double.NaN).also { require(it.isFinite()) { "invalid_layout" } }
    private fun requireSession(message: JSONObject) { require(sessionId != null && message.optString("sessionId") == sessionId) { "stale_session" } }

    private fun songFromUri(context: Context, uri: Uri, suppliedName: String?, suppliedMime: String): SongInfo {
        var name = suppliedName.orEmpty()
        var size = -1L
        if (name.isBlank()) context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val nameIndex = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0) name = c.getString(nameIndex).orEmpty()
                val sizeIndex = c.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIndex >= 0 && !c.isNull(sizeIndex)) size = c.getLong(sizeIndex)
            }
        }
        require(size < 0 || size <= MAX_AUDIO_BYTES)
        if (name.isBlank()) name = "音频文件"
        var artist = "未知歌手"; var album = "未知专辑"; var duration = 0L
        runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty().ifBlank { artist }
                album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty().ifBlank { album }
                duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally {
                retriever.release()
            }
        }
        return SongInfo(id = uri.toString(), name = name, artist = artist, album = album, durationMs = duration, picUrl = "", source = SongInfo.SOURCE_LOCAL, localUri = uri.toString())
    }

    private fun setFullscreen(enabled: Boolean, notifyDesktop: Boolean) {
        if (enabled && (paused || !hostVisible || !hostActive)) return
        if (fullscreen == enabled) return
        fullscreen = enabled
        if (notifyDesktop) emit("fullscreen", JSONObject().put("fullscreen", enabled))
    }

    private fun status() = JSONObject().put("sessionId", sessionId).put("attached", compose != null).put("audioPermission", hasAudioPermission()).put("keyboardVisible", VirtualKeyboardController.visible)
    private fun emit(event: String, data: JSONObject? = null) {
        if (destroyed) return
        sendEvent(JSONObject().put("event", event).put("sessionId", sessionId).put("state", status()).apply { if (data != null) put("data", data) })
    }
    private fun reply(p: Pending, data: JSONObject? = null, error: String? = null) = respond(p.reply, p.request, p.type, data, error)
    private fun respond(reply: JavaScriptReplyProxy, requestId: String, type: String, data: JSONObject? = null, error: String? = null) {
        if (requestId.isBlank() || destroyed) return
        try { reply.postMessage(JSONObject().put("type", type).put("requestId", requestId).put("ok", error == null).apply { if (data != null) put("data", data); if (error != null) put("error", error) }.toString()) } catch (_: RuntimeException) {}
    }

    fun destroySession() {
        val hadWindow = sessionId != null
        if (hadWindow) emit("detached")
        cancelPointerStream()
        sessionId = null; seq = -1; validLayout = false; hostVisible = false; hostActive = false; lyricSignature = ""; lyricRevision = 0L
        lyrics.clear()
        inputSlot = RectF(); inputHoles = emptyList(); inputTrackpad = false
        compose?.disposeComposition(); compose = null
        host.setPage(null); host.invalidateLayout()
        MusicInputFocus.clear()
        fullscreen = false
        if (hadWindow) {
            VirtualKeyboardController.hide()
            MusicEngineHolder.shutdown()
            PlaybackServiceController.clearLegacyPlayback(activity)
        }
    }

    fun destroy() {
        if (destroyed) return
        destroySession(); destroyed = true
        MusicEngineHolder.shutdown()
        PlaybackServiceController.clearLegacyPlayback(activity)
        ui.removeCallbacks(lease)
        ui.removeCallbacks(lyricTicker)
        root.removeOnLayoutChangeListener(layoutListener); desktop.removeOnLayoutChangeListener(layoutListener)
        root.removeView(host)
        root.removeView(lyrics)
    }

    companion object { private const val MAX_AUDIO_BYTES = 256L * 1024L * 1024L; private const val MAX_PICKED_MEDIA_BYTES = 50L * 1024L * 1024L }
}
