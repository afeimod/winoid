package com.winoid.desktop

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.Region
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.hardware.display.DisplayManager
import android.media.ExifInterface
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.webkit.JavaScriptReplyProxy
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** Camera2 stays in this Activity. The trusted DOM owns its clipped preview aperture. */
internal class EmbeddedCameraController(
    private val activity: ComponentActivity,
    private val root: FrameLayout,
    private val desktop: WebView,
    private val sendEvent: (JSONObject) -> Unit,
    private val onFocus: () -> Unit = {},
    private val openPermissionSettings: () -> Boolean = { false }
) {
    private data class Pending(val session: String, val request: String, val reply: JavaScriptReplyProxy, val type: String)
    private val ui = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("winoid-camera").apply { start() }
    private val worker = Handler(thread.looper)
    private val manager = activity.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val host = RemoteOverlayHost(activity) { onFocus(); emit("focus") }
    private var texture: TextureView? = null
    private var sessionId: String? = null
    private var seq = -1L
    private var validLayout = false
    private var shown = false
    private var paused = false
    private var wanted = true
    private var destroyed = false
    private var status = "permission_required"
    private var front = false
    private var canSwitch = false
    private var lastLayout = 0L
    private var permissionPending: Pending? = null
    private var permissionInFlight = false
    private var capturePending: Pending? = null
    private val photos = LinkedHashMap<String, File>()
    @Volatile private var epoch = 0L
    private var opening = false
    // Camera handles are owned only by the camera worker; generation rejects late callbacks.
    private var device: CameraDevice? = null
    private var stream: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var previewSize = Size(1280, 720)
    private var sensorOrientation = 0
    private var workerFront = false
    private var captureToken: Pending? = null
    private var captureEpoch = 0L
    val isBusy: Boolean get() = permissionInFlight || capturePending != null

    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        completePermission(granted)
    }
    private val displayManager = activity.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            // A 180-degree rotation need not resize the Activity or trigger its layout listener.
            if (root.display?.displayId == displayId) transform()
        }
    }
    private val geometryListener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
        if (l != ol || t != ot || r != or || b != ob) invalidateLayout()
    }
    private val lease = object : Runnable {
        override fun run() {
            if (destroyed) return
            if (validLayout && SystemClock.uptimeMillis() - lastLayout > 4000) invalidateLayout()
            ui.postDelayed(this, 1500)
        }
    }

    init {
        root.addView(host, FrameLayout.LayoutParams(-1, -1))
        root.addOnLayoutChangeListener(geometryListener)
        desktop.addOnLayoutChangeListener(geometryListener)
        displayManager.registerDisplayListener(displayListener, ui)
        ui.postDelayed(lease, 1500)
    }

    fun handle(type: String, message: JSONObject, requestId: String, reply: JavaScriptReplyProxy): Boolean {
        if (type !in setOf("camera", "cameraLayout", "cameraInput")) return false
        val p = Pending(sessionId.orEmpty(), requestId, reply, type)
        try {
            if (destroyed) throw IllegalArgumentException("camera_unavailable")
            if (type == "camera" && message.optString("action") == "attach") {
                destroySession()
                sessionId = UUID.randomUUID().toString()
                wanted = true
                front = false
                status = if (granted()) "waiting_layout" else "permission_required"
                texture = createEmbeddedCameraPreview(activity).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(s: SurfaceTexture, width: Int, height: Int) { reconcile() }
                        override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, width: Int, height: Int) { transform() }
                        override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean { closeCamera(); return true }
                        override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}
                    }
                    setOnClickListener { onFocus(); emit("focus"); focus() }
                }
                host.setPage(texture)
                respond(reply, requestId, type, state())
                return true
            }
            require(message.optString("sessionId") == sessionId && sessionId != null) { "stale_session" }
            when (type) {
                "cameraLayout" -> layout(message)
                "cameraInput" -> {
                    val point = point(message)
                    require(host.accepts(point.first, point.second)) { "input_outside_preview" }
                    onFocus(); emit("focus")
                    when (message.optString("action")) {
                        "focus", "click", "down", "up", "move", "cancel" -> if (message.optString("action") in setOf("focus", "click")) focus()
                        "capture" -> { capture(p); return true }
                        else -> throw IllegalArgumentException("unsupported_action")
                    }
                }
                else -> when (message.optString("action")) {
                    "state" -> {}
                    "permissionSettings" -> {
                        require(!granted()) { "permission_already_granted" }
                        if (!openPermissionSettings()) throw IllegalArgumentException("settings_unavailable")
                        respond(reply, requestId, type, state())
                        return true
                    }
                    "start" -> {
                        wanted = true
                        if (!granted()) {
                            require(!permissionInFlight) { "permission_busy" }
                            permissionInFlight = true
                            permissionPending = p
                            try { permission.launch(Manifest.permission.CAMERA) }
                            catch (_: RuntimeException) { permissionInFlight = false; permissionPending = null; throw IllegalArgumentException("permission_unavailable") }
                            return true
                        }
                        reconcile()
                    }
                    "stop" -> { wanted = false; closeCamera(); status = "stopped" }
                    "switch" -> { require(canSwitch) { "lens_unavailable" }; require(capturePending == null) { "capture_busy" }; front = !front; closeCamera(); reconcile() }
                    "capture" -> { capture(p); return true }
                    "review" -> {
                        val file = photos[message.optString("photoId")] ?: throw IllegalArgumentException("invalid_id")
                        worker.post {
                            val data = runCatching { JSONObject().put("name", file.name).put("preview", thumbnail(file, 1280)) }.getOrNull()
                            ui.post { if (p.session == sessionId) reply(p, data, if (data == null) "photo_unavailable" else null) }
                        }
                        return true
                    }
                    "detach" -> { val result = state(); destroySession(); respond(reply, requestId, type, result); return true }
                    else -> throw IllegalArgumentException("unsupported_action")
                }
            }
            respond(reply, requestId, type, state())
        } catch (e: Exception) {
            val attaching = type == "camera" && message.optString("action") == "attach"
            if (attaching) {
                android.util.Log.e("WinoidCamera", "Preview view initialization failed", e)
                destroySession()
            }
            respond(reply, requestId, type, error = if (attaching) "preview_initialization_failed"
                else (e as? IllegalArgumentException)?.message ?: "camera_unavailable")
        }
        return true
    }

    private var factor = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private fun layout(m: JSONObject) {
        val n = number(m, "seq")
        require(n >= 0 && n <= 9007199254740991.0 && n % 1.0 == 0.0 && n.toLong() > seq) { "invalid_layout" }
        val viewport = m.optJSONObject("viewport") ?: throw IllegalArgumentException("invalid_layout")
        val width = number(viewport, "width"); val height = number(viewport, "height")
        require(width in 1.0..100000.0 && height in 1.0..100000.0 && desktop.width > 0 && host.width > 0) { "invalid_layout" }
        factor = (desktop.width / width).toFloat()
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
        val holes = m.optJSONArray("occluders") ?: throw IllegalArgumentException("invalid_layout")
        require(holes.length() <= 64) { "invalid_layout" }
        val occluders = (0 until holes.length()).map { rect(holes.optJSONObject(it)) }
        val inputJson = m.optJSONArray("inputHoles")
        require(inputJson == null || inputJson.length() <= 64) { "invalid_layout" }
        val inputHoles = if (inputJson == null) emptyList() else (0 until inputJson.length()).map { rect(inputJson.optJSONObject(it)) }
        val clip = RectF(slot)
        if (!clip.intersect(offsetX, offsetY, offsetX + desktop.width, offsetY + desktop.height)) clip.setEmpty()
        if (!clip.intersect(0f, 0f, host.width.toFloat(), host.height.toFloat())) clip.setEmpty()
        val region = Region(clip.left.toInt(), clip.top.toInt(), ceil(clip.right.toDouble()).toInt(), ceil(clip.bottom.toDouble()).toInt())
        occluders.forEach { region.op(it.left.toInt(), it.top.toInt(), ceil(it.right.toDouble()).toInt(), ceil(it.bottom.toDouble()).toInt(), Region.Op.DIFFERENCE) }
        require(m.opt("visible") is Boolean && m.opt("trackpad") is Boolean) { "invalid_layout" }
        val cursor = m.optJSONObject("cursor") ?: throw IllegalArgumentException("invalid_layout")
        val cx = number(cursor, "x"); val cy = number(cursor, "y")
        require(cx in 0.0..width && cy in 0.0..height) { "invalid_layout" }
        shown = m.optBoolean("visible") && !clip.isEmpty && !region.isEmpty
        seq = n.toLong(); lastLayout = SystemClock.uptimeMillis(); validLayout = true
        host.applyLayout(
            slot, clip, occluders, shown, m.optBoolean("trackpad"),
            (cx * factor + offsetX).toFloat(), (cy * factor + offsetY).toFloat(),
            theme = cursor.optString("theme", "xp"), kind = cursor.optString("kind", "default"),
            showCursor = cursor.optBoolean("visible", true),
            hotspotX = (cursor.optDouble("hotspotX", 3.0).takeIf { it.isFinite() } ?: 3.0).toFloat() * factor,
            hotspotY = (cursor.optDouble("hotspotY", 5.0).takeIf { it.isFinite() } ?: 5.0).toFloat() * factor,
            scale = cursor.optDouble("scale", 1.0).takeIf { it.isFinite() }?.toFloat() ?: 1f,
            width = (cursor.optDouble("width", 24.0).takeIf { it.isFinite() } ?: 24.0).toFloat() * factor,
            height = (cursor.optDouble("height", 24.0).takeIf { it.isFinite() } ?: 24.0).toFloat() * factor,
            inputHoles = inputHoles
        )
        transform(); reconcile()
    }
    private fun number(o: JSONObject, key: String): Double = o.optDouble(key, Double.NaN).also { require(it.isFinite()) { "invalid_layout" } }
    private fun point(m: JSONObject): Pair<Float, Float> = (number(m, "x") * factor + offsetX).toFloat() to (number(m, "y") * factor + offsetY).toFloat()
    private fun completePermission(@Suppress("UNUSED_PARAMETER") resultGranted: Boolean) {
        permissionInFlight = false
        val p = permissionPending
        permissionPending = null
        if (destroyed) return
        val actualGranted = granted()
        // The current system permission is authoritative; OEM callbacks may be stale
        // when the Activity resumes from its permission/settings surface.
        val allowed = actualGranted
        if (p != null && p.session == sessionId) {
            status = if (!allowed) "permission_denied" else permissionReadyStatus()
            reply(p, if (allowed) state() else null, if (allowed) null else "permission_denied")
            emit("state")
            reconcile()
            return
        }
        // A dialog can outlive its XP window, or some devices can deliver the result
        // after a resume-triggered reconciliation. Refresh the surviving session.
        refreshPermissionState()
    }

    private fun permissionReadyStatus(): String = when {
        paused -> "paused"
        !validLayout || !shown -> "waiting_layout"
        else -> "opening"
    }

    private fun refreshPermissionState() {
        if (destroyed || sessionId == null) return
        if (granted()) {
            if (status == "permission_denied" || status == "permission_required") status = permissionReadyStatus()
            emit("state")
            reconcile()
        } else if (permissionPending == null && !permissionInFlight && status !in setOf("permission_denied", "permission_required")) {
            if (status == "opening" || status == "ready") closeCamera()
            status = "permission_required"
            emit("state")
        }
    }

    private fun granted() = activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    private fun reconcile() {
        if (destroyed || paused || !wanted || !shown || !validLayout || !granted() || texture?.isAvailable != true) {
            if (opening || status == "ready") closeCamera()
            return
        }
        if (opening || status == "ready") return
        val view = texture ?: return
        val surfaceTexture = view.surfaceTexture ?: return
        val token = ++epoch
        opening = true; status = "opening"; emit("state")
        val desiredFront = front
        val targetWidth = view.width.coerceAtLeast(1); val targetHeight = view.height.coerceAtLeast(1)
        val displayRotation = rotationDegrees()
        worker.post {
            if (epoch != token) return@post
            try {
                val lenses = manager.cameraIdList.mapNotNull { id ->
                    try { id to manager.getCameraCharacteristics(id) }
                    catch (failure: Exception) {
                        android.util.Log.w("WinoidCamera", "Skipping unreadable camera $id", failure)
                        null
                    }
                }
                val availableFront = lenses.any { it.second.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT }
                val availableBack = lenses.any { it.second.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
                val selected = lenses.firstOrNull { it.second.get(CameraCharacteristics.LENS_FACING) == if (desiredFront) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK } ?: lenses.firstOrNull() ?: throw IllegalStateException("camera_unavailable")
                val characteristics = selected.second
                workerFront = characteristics.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
                sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
                val config = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: throw IllegalStateException("camera_unavailable")
                val jpegSizes = config.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
                val previewSizes = config.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
                require(jpegSizes.isNotEmpty() && previewSizes.isNotEmpty())
                val swap = CameraOrientation.swapsDimensions(sensorOrientation, displayRotation)
                val aspect = if (swap) targetHeight.toDouble() / targetWidth else targetWidth.toDouble() / targetHeight
                val selectedPreview = previewSizes.minByOrNull { abs(ln((it.width.toDouble() / it.height) / aspect)) * 10 + (if (max(it.width, it.height) > 1920) 25 else 0) + abs(it.width * it.height - 1280.0 * 720) / 10000000 }!!
                val selectedJpeg = jpegSizes.minByOrNull { abs(ln((it.width.toDouble() / it.height) / (selectedPreview.width.toDouble() / selectedPreview.height))) * 30 + (if (it.width.toLong() * it.height > 16_000_000) 25 else 0) + abs(it.width.toDouble() * it.height - 4_000_000) / 10000000 }!!
                previewSize = selectedPreview
                surfaceTexture.setDefaultBufferSize(selectedPreview.width, selectedPreview.height)
                val surface = Surface(surfaceTexture)
                previewSurface = surface
                val images = ImageReader.newInstance(selectedJpeg.width, selectedJpeg.height, ImageFormat.JPEG, 2)
                reader = images
                images.setOnImageAvailableListener({ source -> receiveImage(source, token) }, worker)
                @Suppress("MissingPermission")
                manager.openCamera(selected.first, object : CameraDevice.StateCallback() {
                            override fun onOpened(camera: CameraDevice) {
                                if (epoch != token) { camera.close(); return }
                                device = camera
                                try {
                                    @Suppress("DEPRECATION")
                                    camera.createCaptureSession(listOf(surface, images.surface), object : CameraCaptureSession.StateCallback() {
                                        override fun onConfigured(session: CameraCaptureSession) {
                                            if (epoch != token) { session.close(); return }
                                            stream = session
                                            try {
                                                session.setRepeatingRequest(previewRequest(camera, surface), null, worker)
                                                ui.post { if (epoch == token) { opening = false; status = "ready"; front = workerFront; canSwitch = availableFront && availableBack; transform(); emit("state") } }
                                            } catch (error: Exception) { android.util.Log.e("WinoidCamera", "Preview session failed", error); failure(token, "preview_failed") }
                                        }
                                        override fun onConfigureFailed(session: CameraCaptureSession) { android.util.Log.e("WinoidCamera", "Camera stream configuration rejected"); session.close(); failure(token, "preview_failed") }
                                    }, worker)
                                } catch (error: Exception) { android.util.Log.e("WinoidCamera", "Preview session failed", error); failure(token, "preview_failed") }
                            }
                    override fun onDisconnected(camera: CameraDevice) { camera.close(); failure(token, "camera_disconnected") }
                    override fun onError(camera: CameraDevice, error: Int) { android.util.Log.e("WinoidCamera", "Camera ${camera.id} device error $error"); camera.close(); failure(token, if (error == CameraDevice.StateCallback.ERROR_CAMERA_IN_USE || error == CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE) "camera_in_use" else "camera_unavailable") }
                }, worker)
            } catch (error: SecurityException) { android.util.Log.e("WinoidCamera", "Camera permission rejected", error); failure(token, "permission_denied") }
            catch (error: Exception) { android.util.Log.e("WinoidCamera", "Camera initialization/open failed", error); failure(token, "camera_unavailable") }
        }
    }
    private fun previewRequest(camera: CameraDevice, surface: Surface): CaptureRequest = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
        addTarget(surface); set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
    }.build()
    private fun focus() {
        val token = epoch
        worker.post {
            if (epoch != token) return@post
            val camera = device ?: return@post; val surface = previewSurface ?: return@post
            runCatching { stream?.capture(camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface); set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
            }.build(), null, worker) }
        }
    }
    private fun capture(p: Pending) {
        require(capturePending == null) { "capture_busy" }
        require(!paused && wanted && shown && validLayout && granted() && status == "ready") { "preview_not_ready" }
        capturePending = p
        val token = epoch
        // Capture the desktop's orientation at shutter time, before the worker is scheduled.
        val displayRotation = rotationDegrees()
        worker.post {
            val camera = device
            val session = stream
            val images = reader
            if (epoch != token || camera == null || session == null || images == null) {
                failCapture(p, "preview_not_ready")
                return@post
            }
            captureToken = p
            captureEpoch = token
            try {
                val orientation = CameraOrientation.jpegDegrees(sensorOrientation, displayRotation, workerFront)
                val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(images.surface)
                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    set(CaptureRequest.JPEG_ORIENTATION, orientation)
                    set(CaptureRequest.JPEG_QUALITY, 92.toByte())
                }.build()
                session.capture(request, object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureFailed(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        failure: android.hardware.camera2.CaptureFailure
                    ) {
                        captureToken = null
                        failCapture(p, "capture_failed")
                    }
                }, worker)
            } catch (_: Exception) {
                captureToken = null
                failCapture(p, "capture_failed")
            }
        }
        ui.postDelayed({ if (capturePending === p) { capturePending = null; reply(p, error = "capture_timeout"); closeCamera(); reconcile() } }, 12000)
    }
    private fun receiveImage(images: ImageReader, token: Long) {
        val image = try { images.acquireLatestImage() } catch (_: Exception) { null } ?: return
        val pending = captureToken
        if (pending == null || token != epoch || captureEpoch != token) { image.close(); return }
        captureToken = null
        var file: File? = null
        try {
            val buffer = image.planes[0].buffer
            require(buffer.remaining() in 1..32 * 1024 * 1024)
            val bytes = ByteArray(buffer.remaining()); buffer.get(bytes); image.close()
            val base = activity.getExternalFilesDir(null) ?: File(activity.filesDir, "DesktopFiles")
            val folder = File(base, "Pictures/winoid")
            require(folder.isDirectory || folder.mkdirs())
            file = File.createTempFile("winoid-${System.currentTimeMillis()}-", ".jpg", folder)
            file.outputStream().use { it.write(bytes) }
            val saved = file
            val id = UUID.randomUUID().toString()
            val data = JSONObject().put("captured", true).put("name", saved.name)
                .put("relativePath", "Pictures/winoid/${saved.name}").put("storageScope", "app")
                .put("photo", JSONObject().put("id", id).put("name", saved.name).put("mime", "image/jpeg").put("size", saved.length()))
                .put("preview", thumbnail(saved, 720))
            ui.post {
                if (capturePending !== pending || pending.session != sessionId || epoch != token) { saved.delete(); return@post }
                capturePending = null
                photos[id] = saved; while (photos.size > 64) photos.remove(photos.keys.first())
                reply(pending, data); emit("captured", data)
            }
        } catch (_: Exception) {
            runCatching { image.close() }; file?.delete(); failCapture(pending, "save_failed")
        }
    }
    private fun thumbnail(file: File, edge: Int): JSONObject {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0)
        val options = BitmapFactory.Options().apply { inSampleSize = 1; while (max(bounds.outWidth, bounds.outHeight) / inSampleSize > edge * 2) inSampleSize *= 2 }
        val bitmap = BitmapFactory.decodeFile(file.path, options) ?: throw IllegalStateException("decode_failed")
        val orientation = runCatching { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }.getOrDefault(1)
        val matrix = Matrix().apply {
            when (orientation) { 2 -> setScale(-1f, 1f); 3 -> setRotate(180f); 4 -> setScale(1f, -1f); 5 -> { setRotate(90f); postScale(-1f, 1f) }; 6 -> setRotate(90f); 7 -> { setRotate(270f); postScale(-1f, 1f) }; 8 -> setRotate(270f) }
        }
        val upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        val factor = min(1f, edge.toFloat() / max(upright.width, upright.height))
        val scaled = if (factor < 1f) Bitmap.createScaledBitmap(upright, (upright.width * factor).toInt().coerceAtLeast(1), (upright.height * factor).toInt().coerceAtLeast(1), true) else upright
        return try {
            val out = ByteArrayOutputStream(); scaled.compress(Bitmap.CompressFormat.JPEG, 78, out)
            JSONObject().put("mime", "image/jpeg").put("encoding", "base64").put("base64", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)).put("width", scaled.width).put("height", scaled.height)
        } finally { if (scaled !== upright) scaled.recycle(); if (upright !== bitmap) upright.recycle(); bitmap.recycle() }
    }
    private fun failCapture(p: Pending, code: String) { ui.post { if (capturePending === p) { capturePending = null; reply(p, error = code) } } }
    private fun failure(token: Long, code: String) { ui.post { if (epoch == token) { closeCamera(); status = code; emit("state") } } }
    @Suppress("DEPRECATION") private fun rotationDegrees(): Int = when ((texture?.display ?: root.display ?: activity.windowManager.defaultDisplay).rotation) { Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0 }
    private fun transform() {
        val view = texture ?: return
        if (view.width <= 0 || view.height <= 0) return
        val values = CameraOrientation.previewMatrix(
            view.width, view.height, previewSize.width, previewSize.height,
            sensorOrientation, rotationDegrees()
        )
        view.setTransform(Matrix().apply { setValues(values) })
    }
    private fun closeCamera() {
        epoch++; opening = false
        if (status == "ready" || status == "opening") status = "paused"
        capturePending?.let { reply(it, error = "cancelled") }; capturePending = null
        worker.post {
            captureToken = null
            runCatching { stream?.stopRepeating() }; runCatching { stream?.close() }; stream = null
            runCatching { device?.close() }; device = null
            runCatching { reader?.close() }; reader = null
            previewSurface?.release(); previewSurface = null
        }
    }
    private fun invalidateLayout() { validLayout = false; shown = false; host.invalidateLayout(); closeCamera() }
    fun onPause() { paused = true; host.setPaused(true); closeCamera() }
    fun onResume() {
        paused = false
        host.setPaused(false)
        if (permissionPending != null && granted()) completePermission(true) else refreshPermissionState()
        reconcile()
    }
    fun destroySession() {
        closeCamera(); permissionPending?.let { reply(it, error = "cancelled") }; permissionPending = null
        sessionId = null; seq = -1; validLayout = false; shown = false; photos.clear(); status = "stopped"
        host.setPage(null); host.invalidateLayout(); texture = null
    }
    fun destroy() {
        if (destroyed) return
        destroySession(); destroyed = true; ui.removeCallbacks(lease)
        root.removeOnLayoutChangeListener(geometryListener); desktop.removeOnLayoutChangeListener(geometryListener)
        displayManager.unregisterDisplayListener(displayListener)
        root.removeView(host); worker.post { thread.quitSafely() }
    }
    private fun state() = JSONObject().put("sessionId", sessionId).put("status", status).put("permissionGranted", granted()).put("ready", status == "ready").put("front", front).put("canSwitch", canSwitch).put("capturing", capturePending != null)
    private fun emit(event: String, data: JSONObject? = null) { if (sessionId != null && !destroyed) sendEvent(JSONObject().put("event", event).put("sessionId", sessionId).put("state", state()).apply { if (data != null) put("photo", data) }) }
    private fun reply(p: Pending, data: JSONObject? = null, error: String? = null) = respond(p.reply, p.request, p.type, data, error)
    private fun respond(proxy: JavaScriptReplyProxy, requestId: String, type: String, data: JSONObject? = null, error: String? = null) {
        if (requestId.isBlank() || destroyed) return
        try { proxy.postMessage(JSONObject().put("type", type).put("requestId", requestId).put("ok", error == null).apply { if (data != null) put("data", data); if (error != null) put("error", error) }.toString()) } catch (_: RuntimeException) {}
    }
}
