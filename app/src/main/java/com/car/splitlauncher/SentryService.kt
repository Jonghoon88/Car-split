package com.car.splitlauncher

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.media.MediaRecorder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * v1.4.8 — 센트리 정책 상수 + 순수 모션 감지 로직 (JVM 단위 테스트 대상).
 */
object SentryPolicy {
    const val CHANNEL_ID = "sentry_mode"
    const val CHANNEL_NAME = "센트리 모드"
    const val NOTIFICATION_ID = 1480
    const val CUTOFF_CHANNEL_ID = "sentry_cutoff"
    const val CUTOFF_CHANNEL_NAME = "센트리 저전압 경고"
    const val CUTOFF_NOTIFICATION_ID = 1481
    const val CHANNEL_IMPORTANCE = 2 // NotificationManager.IMPORTANCE_LOW
    const val CUTOFF_IMPORTANCE = 4 // NotificationManager.IMPORTANCE_HIGH

    const val VOLTAGE_CHECK_INTERVAL_MS = 30_000L
    const val CAMERA_RETRY_MS = 6_000L
    const val SNAPSHOT_TIMEOUT_MS = 3_500L

    const val DETECT_GRID_W = 32
    const val DETECT_GRID_H = 24
    const val MOTION_MIN_DELTA = 2.0
    const val MOTION_MAX_DELTA = 22.0
    const val MOTION_STREAK = 2

    const val DETECT_WIDTH = 320
    const val DETECT_HEIGHT = 240
    const val RECORD_WIDTH = 640
    const val RECORD_HEIGHT = 480
    const val RECORD_FPS = 15
    const val RECORD_BITRATE = 1_000_000

    /** 민감도(1..100)가 높을수록 더 작은 밝기 변화에도 반응한다 (임계값이 낮아짐) */
    fun motionThreshold(sensitivity: Int): Double {
        val s = SentryConfig.clampSensitivity(sensitivity)
        return MOTION_MIN_DELTA + (100 - s) / 99.0 * (MOTION_MAX_DELTA - MOTION_MIN_DELTA)
    }
}

object FrameMotion {
    /** Y 평면을 gridW×gridH 로 다운샘플한 휘도(0..255) 배열 */
    fun downsampleLuma(
        yPlane: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        gridW: Int = SentryPolicy.DETECT_GRID_W,
        gridH: Int = SentryPolicy.DETECT_GRID_H
    ): IntArray {
        val out = IntArray(gridW * gridH)
        if (width <= 0 || height <= 0) return out
        for (gy in 0 until gridH) {
            val sy = (((gy + 0.5) * height) / gridH).toInt().coerceIn(0, height - 1)
            for (gx in 0 until gridW) {
                val sx = (((gx + 0.5) * width) / gridW).toInt().coerceIn(0, width - 1)
                val idx = sy * rowStride + sx * pixelStride
                out[gy * gridW + gx] = if (idx in yPlane.indices) (yPlane[idx].toInt() and 0xFF) else 0
            }
        }
        return out
    }

    fun meanAbsDiff(a: IntArray, b: IntArray): Double {
        if (a.isEmpty() || b.isEmpty() || a.size != b.size) return 0.0
        var sum = 0L
        for (i in a.indices) sum += abs(a[i] - b[i])
        return sum.toDouble() / a.size
    }
}

/**
 * 저해상도 휘도 그리드의 프레임 간 평균 차이로 모션을 판정한다.
 * `streakNeeded` 프레임 연속 임계값 이상이면 트리거. 쿨다운으로 중복 트리거를 막는다.
 */
class MotionDetector(
    sensitivity: Int,
    private val streakNeeded: Int = SentryPolicy.MOTION_STREAK,
    private val cooldownMs: Long = 0L
) {
    var threshold: Double = SentryPolicy.motionThreshold(sensitivity)
        private set
    private var prev: IntArray? = null
    private var streak = 0
    private var lastTriggerAt = Long.MIN_VALUE
    var lastDelta: Double = 0.0
        private set

    fun updateSensitivity(sensitivity: Int) {
        threshold = SentryPolicy.motionThreshold(sensitivity)
    }

    fun reset() {
        prev = null
        streak = 0
    }

    fun onGrid(grid: IntArray, now: Long): Boolean {
        val p = prev
        prev = grid
        if (p == null || p.size != grid.size) {
            streak = 0
            return false
        }
        val delta = FrameMotion.meanAbsDiff(p, grid)
        lastDelta = delta
        if (delta < threshold) {
            streak = 0
            return false
        }
        streak++
        if (streak < streakNeeded) return false
        if (cooldownMs > 0 && lastTriggerAt != Long.MIN_VALUE && now - lastTriggerAt < cooldownMs) {
            // 쿨다운 중에는 트리거하지 않고 연속 카운트도 초기화한다
            streak = 0
            return false
        }
        streak = 0
        lastTriggerAt = now
        return true
    }
}

/** 센트리 상태 스냅샷 (UI · PWA 공용) */
data class SentryStatus(
    val armed: Boolean = false,
    val cameraState: String = "꺼짐",
    val cameraMessage: String = "",
    val webRunning: Boolean = false,
    val webPort: Int = SentryConfig.DEFAULT_WEB_PORT,
    val webMessage: String = "",
    val voltageText: String = BatteryVoltagePolicy.UNKNOWN_LABEL,
    val voltageSource: String = "",
    val lowVoltageWarning: Boolean = false,
    val clipCount: Int = 0,
    val storageBytes: Long = 0L,
    val storageCapBytes: Long = SentryConfig.DEFAULT_STORAGE_CAP_MB.toLong() * 1024L * 1024L
) {
    fun toJson(now: Long = System.currentTimeMillis()): String {
        val time = SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date(now))
        val webText = if (webRunning) "http://<차량IP>:$webPort" else (webMessage.ifBlank { "꺼짐" })
        val storageText = "${SentryStorage.formatSize(storageBytes)} / ${storageCapBytes / (1024L * 1024L)} MB"
        return buildString {
            append("{\"armed\":").append(armed)
            append(",\"cameraState\":").append(jsonQuote(cameraState))
            append(",\"cameraMessage\":").append(jsonQuote(cameraMessage))
            append(",\"webRunning\":").append(webRunning)
            append(",\"webPort\":").append(webPort)
            append(",\"webText\":").append(jsonQuote(webText))
            append(",\"voltageText\":").append(jsonQuote(voltageText))
            append(",\"voltageSource\":").append(jsonQuote(voltageSource))
            append(",\"lowVoltageWarning\":").append(lowVoltageWarning)
            append(",\"clipCount\":").append(clipCount)
            append(",\"storageText\":").append(jsonQuote(storageText))
            append(",\"serverTime\":").append(jsonQuote(time))
            append('}')
        }
    }

    companion object {
        fun idle(): SentryStatus = SentryStatus()

        /** 순수 JSON 문자열 이스케이프 (org.json 은 JVM 단위 테스트에서 쓸 수 없어 직접 구현) */
        fun jsonQuote(value: String): String {
            val sb = StringBuilder("\"")
            for (c in value) {
                when (c) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (c.code < 0x20) sb.append("\\u%04x".format(c.code)) else sb.append(c)
                }
            }
            sb.append('"')
            return sb.toString()
        }
    }
}

/**
 * v1.4.8 — 센트리 모드 포그라운드 서비스.
 *
 * - Camera2 로 저해상도 YUV 프레임을 받아 모션을 감지하고, 모션이 있으면 MediaRecorder 로
 *   `filesDir/sentry_clips/` 에 MP4 클립을 녹화한다 (카메라 없음/사용 중/권한 없음에도 크래시하지 않음).
 * - 무장 중 [SentryWebServer] 를 함께 띄워 PWA(모바일 웹)로 상태·클립·스냅샷·무장 제어를 제공한다.
 * - 30초마다 [BatteryVoltageMonitor] 로 12V 저전압을 점검해 임계값 이하이면 자동 해제 + 고우선 알림.
 */
class SentryService : Service() {

    private lateinit var storage: SentryStorage
    private lateinit var detector: MotionDetector

    @Volatile
    private var config: SentryConfig = SentryConfig()

    private var camThread: HandlerThread? = null
    private var camHandler: Handler? = null

    // Camera2 상태 (모두 camHandler 스레드에서만 접근)
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var detectReader: ImageReader? = null
    private var snapshotReader: ImageReader? = null
    private var recorder: MediaRecorder? = null
    private var recordingFile: File? = null
    private var recordSurface: Surface? = null
    private var recording = false
    private var recordStartedAt = 0L
    private var detecting = false
    private var cameraId: String? = null
    private var detectSize: Size = Size(SentryPolicy.DETECT_WIDTH, SentryPolicy.DETECT_HEIGHT)
    private var recordSize: Size = Size(SentryPolicy.RECORD_WIDTH, SentryPolicy.RECORD_HEIGHT)
    private var snapshotInProgress = false
    private var snapshotCallback: ((ByteArray?) -> Unit)? = null
    private var snapshotFinished = AtomicBoolean(true)
    private var cameraRetryScheduled = false
    private var startedAt = 0L

    // 상태 (다른 스레드에서 읽음)
    @Volatile
    private var cameraState: String = "준비 중"
    @Volatile
    private var cameraMessage: String = ""
    @Volatile
    private var webRunning = false
    @Volatile
    private var webMessage = ""
    @Volatile
    private var voltageText: String = BatteryVoltagePolicy.UNKNOWN_LABEL
    @Volatile
    private var voltageSource: String = ""

    private var webServer: SentryWebServer? = null
    private var webBackend: SentryWebBackend? = null
    private var lastWebPort: Int = -1
    private var voltageScheduler: java.util.concurrent.ScheduledExecutorService? = null

    /** 별도 스레드에서 12V 전압을 읽는다 (ADB 셸 대기로 카메라 스레드가 막히지 않도록) */
    private fun voltageCheck() {
        try {
            if (!SentryConfigStore.isArmed(applicationContext)) {
                stopSelf()
                return
            }
            val endpoint = PresetStore.loadAdbEndpoint(applicationContext)
            val app = applicationContext
            val (reading, cutoff) = BatteryVoltageMonitor.checkAndCutoffIfNeeded(
                app,
                adbShell = { cmd ->
                    val r = AdbConnector.executeShell(app, endpoint.host, endpoint.port, cmd)
                    AutoStartManager.ShellResult(r.ok, r.exitCode, r.output, r.message)
                },
                armed = true
            )
            voltageText = reading.label
            voltageSource = reading.source
            if (cutoff) return
        } catch (e: Throwable) {
            Log.w(TAG, "12V 전압 점검 오류", e)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        storage = SentryStorage(File(filesDir, SentryStorage.CLIPS_DIR))
        config = SentryConfigStore.load(this)
        detector = MotionDetector(config.sensitivity, cooldownMs = config.motionCooldownMs)
        detectSize = chooseSize(collectDetectSizes(), SentryPolicy.DETECT_WIDTH, SentryPolicy.DETECT_HEIGHT)
        recordSize = chooseSize(collectRecordSizes(), SentryPolicy.RECORD_WIDTH, SentryPolicy.RECORD_HEIGHT)
        voltageText = SentryConfigStore.lastVoltage(this)?.let { BatteryVoltagePolicy.format(it) }
            ?: BatteryVoltagePolicy.UNKNOWN_LABEL
        voltageSource = SentryConfigStore.lastVoltageSource(this)
        startedAt = SystemClock.elapsedRealtime()

        camThread = HandlerThread("carsplit-sentry-cam").also { it.start() }
        camHandler = Handler(camThread!!.looper)

        createModeChannel()
        startForeground(SentryPolicy.NOTIFICATION_ID, buildModeNotification())

        webBackend = WebBackend()
        startWebServerIfNeeded(force = true)
        camHandler?.post {
            if (!hasCameraPermission()) {
                cameraState = "권한 없음"
                cameraMessage = "카메라 권한이 없어 모션 감지·녹화를 할 수 없습니다. 센트리 화면에서 권한을 허용해 주세요."
            } else {
                startCameraMonitoring()
            }
        }
        try {
            val sched = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "carsplit-sentry-voltage").apply { isDaemon = true }
            }
            voltageScheduler = sched
            sched.scheduleWithFixedDelay(
                { voltageCheck() },
                800L,
                SentryPolicy.VOLTAGE_CHECK_INTERVAL_MS,
                TimeUnit.MILLISECONDS
            )
        } catch (e: Throwable) {
            Log.w(TAG, "12V 전압 감시 스케줄러를 시작하지 못했습니다", e)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!SentryConfigStore.isArmed(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        instance = null
        try {
            voltageScheduler?.shutdownNow()
        } catch (_: Throwable) {
            // ignore
        }
        voltageScheduler = null
        try {
            camHandler?.removeCallbacksAndMessages(null)
        } catch (_: Throwable) {
            // ignore
        }
        try {
            stopCameraMonitoring()
            cleanupRecorder()
        } catch (_: Throwable) {
            // ignore
        }
        try {
            webServer?.stop()
        } catch (_: Throwable) {
            // ignore
        }
        webServer = null
        webRunning = false
        cameraState = "꺼짐"
        camThread?.quitSafely()
        camThread = null
        camHandler = null
        lastStatus = buildStatus(armed = SentryConfigStore.isArmed(this))
        super.onDestroy()
    }

    // ---------------------------------------------------------------------
    // 설정 재적용
    // ---------------------------------------------------------------------

    fun reloadConfig() {
        config = SentryConfigStore.load(this)
        detector.updateSensitivity(config.sensitivity)
        startWebServerIfNeeded(force = false)
        if (hasCameraPermission() && camHandler != null) {
            camHandler?.post {
                if (!detecting && !recording && cameraDevice == null && SentryConfigStore.isArmed(applicationContext)) {
                    startCameraMonitoring()
                }
            }
        }
    }

    /** 카메라 권한을 새로 허용했을 때 즉시 재시도 */
    fun retryCameraNow() {
        if (!hasCameraPermission()) return
        camHandler?.post {
            if (!detecting && !recording && SentryConfigStore.isArmed(applicationContext)) {
                startCameraMonitoring()
            }
        }
    }

    // ---------------------------------------------------------------------
    // 웹 서버
    // ---------------------------------------------------------------------

    private fun startWebServerIfNeeded(force: Boolean) {
        val port = config.webPort
        if (!force && webRunning && webServer?.isRunning == true && lastWebPort == port) return
        try {
            webServer?.stop()
        } catch (_: Throwable) {
            // ignore
        }
        webServer = null
        lastWebPort = port
        val server = SentryWebServer(
            port = port,
            pinProvider = { SentryConfigStore.load(applicationContext).pin },
            backend = webBackend ?: WebBackend()
        )
        val ok = server.start()
        webServer = server
        webRunning = ok
        webMessage = if (ok) "" else "포트 $port 를 열지 못했습니다 (다른 앱이 사용 중일 수 있음)"
    }

    private inner class WebBackend : SentryWebBackend {
        override fun statusJson(): String = buildStatus(armed = SentryConfigStore.isArmed(applicationContext)).toJson()

        override fun clipsJson(): String {
            val arr = JSONArray()
            val timeFmt = SimpleDateFormat("MM-dd HH:mm", Locale.KOREA)
            for (clip in storage.listClips()) {
                arr.put(
                    JSONObject()
                        .put("name", clip.name)
                        .put("sizeBytes", clip.sizeBytes)
                        .put("durationMs", clip.durationMs)
                        .put("durationText", SentryStorage.formatDuration(clip.durationMs))
                        .put("sizeText", SentryStorage.formatSize(clip.sizeBytes))
                        .put("timeText", timeFmt.format(Date(clip.modifiedAt)))
                        .put("url", "/api/clips/${clip.name}")
                )
            }
            return arr.toString()
        }

        override fun clipFile(name: String): File? = storage.clipFile(name)

        override fun snapshotJpeg(): ByteArray? {
            val fresh = captureSnapshotBlocking(SentryPolicy.SNAPSHOT_TIMEOUT_MS)
            return fresh ?: storage.latestSnapshot()
        }

        override fun arm(): Boolean {
            SentryService.arm(applicationContext)
            return true
        }

        override fun disarm(): Boolean {
            SentryService.disarm(applicationContext)
            return true
        }

        override fun iconPng(): ByteArray? {
            return try {
                val bmp = android.graphics.BitmapFactory.decodeResource(resources, R.mipmap.ic_launcher)
                    ?: return null
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.toByteArray()
            } catch (_: Throwable) {
                null
            }
        }
    }

    // ---------------------------------------------------------------------
    // 카메라 모니터링 (모두 camHandler 스레드)
    // ---------------------------------------------------------------------

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun cameraManager(): CameraManager? = try {
        getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    } catch (_: Throwable) {
        null
    }

    private fun collectDetectSizes(): List<Size> {
        return try {
            val cm = cameraManager() ?: return emptyList()
            val id = pickCameraId(cm) ?: return emptyList()
            val ch = cm.getCameraCharacteristics(id)
            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
            map.getOutputSizes(ImageFormat.YUV_420_888)?.toList() ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun collectRecordSizes(): List<Size> {
        return try {
            val cm = cameraManager() ?: return emptyList()
            val id = pickCameraId(cm) ?: return emptyList()
            val ch = cm.getCameraCharacteristics(id)
            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
            map.getOutputSizes(MediaRecorder::class.java)?.toList()
                ?: map.getOutputSizes(ImageFormat.JPEG)?.toList()
                ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun pickCameraId(cm: CameraManager): String? {
        return try {
            val ids = cm.cameraIdList
            if (ids.isEmpty()) return null
            val back = ids.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            }
            back ?: ids.first()
        } catch (_: Throwable) {
            null
        }
    }

    private fun chooseSize(sizes: List<Size>, targetW: Int, targetH: Int): Size {
        if (sizes.isEmpty()) return Size(targetW, targetH)
        val targetArea = targetW * targetH
        return sizes.filter { it.width <= 1280 && it.height <= 720 }
            .ifEmpty { sizes }
            .minByOrNull { abs(it.width * it.height - targetArea) } ?: Size(targetW, targetH)
    }

    private fun openCameraDevice(onOpened: (CameraDevice) -> Unit, onFailed: (String, String) -> Unit) {
        val cm = cameraManager()
        if (cm == null) {
            onFailed("카메라 없음", "CameraManager 를 사용할 수 없습니다.")
            return
        }
        val id = try {
            pickCameraId(cm)
        } catch (e: Throwable) {
            null
        }
        if (id == null) {
            onFailed("카메라 없음", "이 기기에 사용할 수 있는 카메라가 없습니다.")
            return
        }
        cameraId = id
        try {
            cm.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    onOpened(camera)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    try {
                        camera.close()
                    } catch (_: Throwable) {
                        // ignore
                    }
                    if (cameraDevice === camera) cameraDevice = null
                    onFailed("카메라 사용 중/차단됨", "카메라 연결이 끊어졌습니다. 다른 앱(360 카메라 등)이 쓰고 있을 수 있습니다.")
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    try {
                        camera.close()
                    } catch (_: Throwable) {
                        // ignore
                    }
                    if (cameraDevice === camera) cameraDevice = null
                    onFailed("카메라 사용 중/차단됨", "카메라를 열지 못했습니다 (error=$error). 다른 앱이 사용 중일 수 있습니다.")
                }
            }, camHandler)
        } catch (e: SecurityException) {
            onFailed("권한 없음", "카메라 권한이 없습니다: ${e.message ?: ""}".take(200))
        } catch (e: Throwable) {
            onFailed("카메라 사용 중/차단됨", "카메라를 열지 못했습니다: ${e.javaClass.simpleName} ${e.message ?: ""}".take(200))
        }
    }

    private fun startCameraMonitoring() {
        if (!SentryConfigStore.isArmed(applicationContext)) return
        if (detecting || recording) return
        if (!hasCameraPermission()) {
            cameraState = "권한 없음"
            cameraMessage = "카메라 권한이 없어 모션 감지·녹화를 할 수 없습니다. 센트리 화면에서 권한을 허용해 주세요."
            return
        }
        detecting = true
        cameraState = "준비 중"
        cameraMessage = ""
        detector.reset()
        openCameraDevice(
            onOpened = { camera -> startDetectionSession(camera) },
            onFailed = { state, msg ->
                detecting = false
                cameraState = state
                cameraMessage = msg
                scheduleCameraRetry()
            }
        )
    }

    private fun startDetectionSession(camera: CameraDevice) {
        try {
            val w = detectSize.width
            val h = detectSize.height
            val reader = ImageReader.newInstance(w, h, ImageFormat.YUV_420_888, 2)
            detectReader = reader
            reader.setOnImageAvailableListener({ r ->
                if (!detecting || recording) return@setOnImageAvailableListener
                val image = try {
                    r.acquireLatestImage()
                } catch (_: Throwable) {
                    null
                } ?: return@setOnImageAvailableListener
                try {
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    val grid = FrameMotion.downsampleLuma(
                        bytes, w, h, plane.rowStride, plane.pixelStride,
                        SentryPolicy.DETECT_GRID_W, SentryPolicy.DETECT_GRID_H
                    )
                    val triggered = detector.onGrid(grid, SystemClock.elapsedRealtime())
                    cameraState = "모니터링 중 (Δ" + String.format(Locale.US, "%.1f", detector.lastDelta) + ")"
                    if (triggered) {
                        onMotionDetected()
                    }
                } catch (e: Throwable) {
                    Log.w(TAG, "프레임 처리 오류", e)
                } finally {
                    try {
                        image.close()
                    } catch (_: Throwable) {
                        // ignore
                    }
                }
            }, camHandler)
            camera.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (!detecting) {
                        try {
                            session.close()
                        } catch (_: Throwable) {
                            // ignore
                        }
                        return
                    }
                    captureSession = session
                    try {
                        val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                        req.addTarget(reader.surface)
                        req.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                        req.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                        session.setRepeatingRequest(req.build(), null, camHandler)
                        cameraState = "모니터링 중"
                        cameraMessage = ""
                    } catch (e: Throwable) {
                        failCamera("모니터링 시작 실패: ${e.javaClass.simpleName} ${e.message ?: ""}".take(200))
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    failCamera("카메라 세션 구성 실패 — 다른 앱이 사용 중일 수 있습니다.")
                }
            }, camHandler)
        } catch (e: Throwable) {
            failCamera("카메라 모니터링 오류: ${e.javaClass.simpleName} ${e.message ?: ""}".take(200))
        }
    }

    private fun failCamera(message: String) {
        detecting = false
        closeSessionAndDevice()
        cameraState = "사용 중/차단됨"
        cameraMessage = message
        scheduleCameraRetry()
    }

    private fun scheduleCameraRetry() {
        if (cameraRetryScheduled) return
        if (!SentryConfigStore.isArmed(applicationContext)) return
        cameraRetryScheduled = true
        camHandler?.postDelayed({
            cameraRetryScheduled = false
            if (SentryConfigStore.isArmed(applicationContext) && !detecting && !recording) {
                startCameraMonitoring()
            }
        }, SentryPolicy.CAMERA_RETRY_MS)
    }

    private fun closeSessionAndDevice() {
        try {
            captureSession?.close()
        } catch (_: Throwable) {
            // ignore
        }
        captureSession = null
        try {
            detectReader?.close()
        } catch (_: Throwable) {
            // ignore
        }
        detectReader = null
        try {
            snapshotReader?.close()
        } catch (_: Throwable) {
            // ignore
        }
        snapshotReader = null
        try {
            cameraDevice?.close()
        } catch (_: Throwable) {
            // ignore
        }
        cameraDevice = null
    }

    private fun stopCameraMonitoring() {
        detecting = false
        cleanupRecorder()
        closeSessionAndDevice()
    }

    // ---------------------------------------------------------------------
    // 모션 감지 → 녹화
    // ---------------------------------------------------------------------

    private fun onMotionDetected() {
        if (recording) return
        Log.i(TAG, "모션 감지 — 녹화 시작")
        detecting = false
        closeSessionAndDevice()
        startRecording()
    }

    private fun startRecording() {
        if (recording) return
        val file = try {
            storage.newClipFile()
        } catch (e: Throwable) {
            failRecording("클립 파일을 만들지 못했습니다: ${e.message ?: ""}")
            return
        }
        val rec = MediaRecorder()
        try {
            rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            rec.setVideoSize(recordSize.width, recordSize.height)
            rec.setVideoFrameRate(SentryPolicy.RECORD_FPS)
            rec.setVideoEncodingBitRate(SentryPolicy.RECORD_BITRATE)
            rec.setOutputFile(file.absolutePath)
            rec.prepare()
        } catch (e: Throwable) {
            try {
                rec.release()
            } catch (_: Throwable) {
                // ignore
            }
            failRecording("녹화 준비 실패: ${e.javaClass.simpleName} ${e.message ?: ""}".take(200))
            return
        }
        recorder = rec
        recordingFile = file
        recording = true
        recordStartedAt = SystemClock.elapsedRealtime()
        val surface = rec.surface
        recordSurface = surface

        openCameraDevice(
            onOpened = { camera ->
                try {
                    camera.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            captureSession = session
                            try {
                                val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                                req.addTarget(surface)
                                req.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                req.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                session.setRepeatingRequest(req.build(), null, camHandler)
                                rec.start()
                                cameraState = "녹화 중"
                                cameraMessage = ""
                                camHandler?.postDelayed({ stopRecordingIfNeeded() }, config.clipSeconds * 1000L)
                            } catch (e: Throwable) {
                                failRecording("녹화 시작 실패: ${e.javaClass.simpleName} ${e.message ?: ""}".take(200))
                            }
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            failRecording("녹화 세션 구성 실패 — 다른 앱이 카메라를 쓰고 있을 수 있습니다.")
                        }
                    }, camHandler)
                } catch (e: Throwable) {
                    failRecording("녹화 세션 오류: ${e.javaClass.simpleName} ${e.message ?: ""}".take(200))
                }
            },
            onFailed = { state, msg ->
                recording = false
                cleanupRecorder()
                cameraState = state
                cameraMessage = msg
                scheduleCameraRetry()
            }
        )
    }

    private fun stopRecordingIfNeeded() {
        if (!recording) return
        finishRecording()
    }

    private fun finishRecording() {
        recording = false
        val file = recordingFile
        val duration = SystemClock.elapsedRealtime() - recordStartedAt
        try {
            captureSession?.stopRepeating()
        } catch (_: Throwable) {
            // ignore
        }
        try {
            captureSession?.close()
        } catch (_: Throwable) {
            // ignore
        }
        captureSession = null
        try {
            recorder?.stop()
        } catch (e: Throwable) {
            Log.w(TAG, "MediaRecorder.stop 실패(프레임 부족 가능)", e)
        }
        cleanupRecorder()
        try {
            cameraDevice?.close()
        } catch (_: Throwable) {
            // ignore
        }
        cameraDevice = null
        if (file != null && file.exists() && file.length() > 0) {
            storage.writeMeta(file.name, duration, "motion")
            val deleted = try {
                storage.pruneToQuota(config.storageCapBytes)
            } catch (_: Throwable) {
                emptyList()
            }
            if (deleted.isNotEmpty()) Log.i(TAG, "용량 상한으로 오래된 클립 삭제: $deleted")
        }
        cameraState = "모니터링 재개 중"
        cameraMessage = ""
        if (SentryConfigStore.isArmed(applicationContext)) {
            camHandler?.postDelayed({
                if (SentryConfigStore.isArmed(applicationContext) && !detecting && !recording) {
                    startCameraMonitoring()
                }
            }, 600L)
        }
    }

    private fun failRecording(message: String) {
        recording = false
        cleanupRecorder()
        closeSessionAndDevice()
        cameraState = "녹화 오류"
        cameraMessage = message
        scheduleCameraRetry()
    }

    private fun cleanupRecorder() {
        try {
            recorder?.reset()
        } catch (_: Throwable) {
            // ignore
        }
        try {
            recorder?.release()
        } catch (_: Throwable) {
            // ignore
        }
        recorder = null
        try {
            recordSurface?.release()
        } catch (_: Throwable) {
            // ignore
        }
        recordSurface = null
        recordingFile = null
    }

    // ---------------------------------------------------------------------
    // 스냅샷 (JPEG)
    // ---------------------------------------------------------------------

    /** 웹 클라이언트 스레드에서 호출: 최신 JPEG 스냅샷을 동기 대기로 가져온다. 실패 시 null */
    fun captureSnapshotBlocking(timeoutMs: Long = SentryPolicy.SNAPSHOT_TIMEOUT_MS): ByteArray? {
        if (!hasCameraPermission()) return null
        val handler = camHandler ?: return null
        val latch = CountDownLatch(1)
        val result = AtomicReference<ByteArray?>()
        snapshotFinished.set(false)
        handler.post {
            captureSnapshotInternal { bytes ->
                result.set(bytes)
                snapshotFinished.set(true)
                latch.countDown()
            }
        }
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        return result.get()
    }

    private fun captureSnapshotInternal(cb: (ByteArray?) -> Unit) {
        if (snapshotInProgress) {
            cb(storage.latestSnapshot())
            return
        }
        if (recording) {
            // 녹화 중에는 방해하지 않고 마지막 저장 스냅샷을 돌려준다
            cb(storage.latestSnapshot())
            return
        }
        snapshotInProgress = true
        snapshotCallback = cb
        val wasDetecting = detecting
        detecting = false
        closeSessionAndDevice()
        val jpegSize = chooseSize(collectJpegSizes(), SentryPolicy.DETECT_WIDTH, SentryPolicy.DETECT_HEIGHT)
        val finished = AtomicBoolean(false)
        fun finish(bytes: ByteArray?) {
            if (!finished.compareAndSet(false, true)) return
            snapshotInProgress = false
            snapshotCallback = null
            try {
                snapshotReader?.close()
            } catch (_: Throwable) {
                // ignore
            }
            snapshotReader = null
            try {
                captureSession?.close()
            } catch (_: Throwable) {
                // ignore
            }
            captureSession = null
            try {
                cameraDevice?.close()
            } catch (_: Throwable) {
                // ignore
            }
            cameraDevice = null
            cb(bytes)
            if (wasDetecting && SentryConfigStore.isArmed(applicationContext)) {
                camHandler?.postDelayed({
                    if (!detecting && !recording && SentryConfigStore.isArmed(applicationContext)) startCameraMonitoring()
                }, 200L)
            }
        }
        camHandler?.postDelayed({ finish(null) }, 3000L)
        openCameraDevice(
            onOpened = { camera ->
                try {
                    val reader = ImageReader.newInstance(jpegSize.width, jpegSize.height, ImageFormat.JPEG, 1)
                    snapshotReader = reader
                    reader.setOnImageAvailableListener({ r ->
                        val image = try {
                            r.acquireLatestImage()
                        } catch (_: Throwable) {
                            null
                        }
                        if (image != null) {
                            try {
                                val buffer = image.planes[0].buffer
                                val bytes = ByteArray(buffer.remaining())
                                buffer.get(bytes)
                                storage.saveSnapshot(bytes)
                                finish(bytes)
                            } catch (_: Throwable) {
                                finish(storage.latestSnapshot())
                            } finally {
                                try {
                                    image.close()
                                } catch (_: Throwable) {
                                    // ignore
                                }
                            }
                        }
                    }, camHandler)
                    camera.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            captureSession = session
                            try {
                                val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                                req.addTarget(reader.surface)
                                req.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                session.capture(req.build(), null, camHandler)
                            } catch (_: Throwable) {
                                finish(storage.latestSnapshot())
                            }
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            finish(storage.latestSnapshot())
                        }
                    }, camHandler)
                } catch (_: Throwable) {
                    finish(storage.latestSnapshot())
                }
            },
            onFailed = { _, _ -> finish(storage.latestSnapshot()) }
        )
    }

    private fun collectJpegSizes(): List<Size> {
        return try {
            val cm = cameraManager() ?: return emptyList()
            val id = cameraId ?: pickCameraId(cm) ?: return emptyList()
            val ch = cm.getCameraCharacteristics(id)
            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
            map.getOutputSizes(ImageFormat.JPEG)?.toList() ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    // ---------------------------------------------------------------------
    // 상태 · 알림
    // ---------------------------------------------------------------------

    private fun buildStatus(armed: Boolean): SentryStatus {
        val capBytes = config.storageCapBytes
        val volts = SentryConfigStore.lastVoltage(applicationContext)
        val vText = volts?.let { BatteryVoltagePolicy.format(it) } ?: voltageText
        return SentryStatus(
            armed = armed,
            cameraState = cameraState,
            cameraMessage = cameraMessage,
            webRunning = webRunning,
            webPort = config.webPort,
            webMessage = webMessage,
            voltageText = vText,
            voltageSource = voltageSource,
            lowVoltageWarning = SentryConfigStore.isLowVoltageWarning(applicationContext),
            clipCount = storage.clipCount(),
            storageBytes = storage.totalBytes(),
            storageCapBytes = capBytes
        )
    }

    fun currentStatus(): SentryStatus = buildStatus(armed = SentryConfigStore.isArmed(applicationContext))

    private fun createModeChannel() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                SentryPolicy.CHANNEL_ID,
                SentryPolicy.CHANNEL_NAME,
                SentryPolicy.CHANNEL_IMPORTANCE
            ).apply { setShowBadge(false) }
            nm.createNotificationChannel(channel)
        } catch (_: Throwable) {
            // ignore
        }
    }

    private fun buildModeNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, SentryActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val text = "모션 감지를 위해 카메라를 사용합니다. 탭하여 센트리 화면 열기"
        return Notification.Builder(this, SentryPolicy.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("센트리 모드 무장 중")
            .setContentText(text)
            .setOngoing(true)
            .setShowWhen(false)
            .setContentIntent(contentIntent)
            .build()
    }

    companion object {
        private const val TAG = "SentryService"

        @Volatile
        var instance: SentryService? = null

        @Volatile
        private var lastStatus: SentryStatus = SentryStatus.idle()

        fun status(context: Context): SentryStatus {
            instance?.let { return it.currentStatus() }
            val app = context.applicationContext
            val cfg = try {
                SentryConfigStore.load(app)
            } catch (_: Throwable) {
                SentryConfig()
            }
            val storage = SentryStorage(File(app.filesDir, SentryStorage.CLIPS_DIR))
            val volts = SentryConfigStore.lastVoltage(app)
            return lastStatus.copy(
                armed = SentryConfigStore.isArmed(app),
                cameraState = "꺼짐",
                webRunning = false,
                webPort = cfg.webPort,
                voltageText = volts?.let { BatteryVoltagePolicy.format(it) } ?: BatteryVoltagePolicy.UNKNOWN_LABEL,
                voltageSource = SentryConfigStore.lastVoltageSource(app),
                lowVoltageWarning = SentryConfigStore.isLowVoltageWarning(app),
                clipCount = storage.clipCount(),
                storageBytes = storage.totalBytes(),
                storageCapBytes = cfg.storageCapBytes
            )
        }

        fun arm(context: Context) {
            val app = context.applicationContext
            SentryConfigStore.setArmed(app, true)
            try {
                app.startForegroundService(Intent(app, SentryService::class.java))
            } catch (e: Throwable) {
                Log.w(TAG, "센트리 서비스를 시작하지 못했습니다", e)
                SentryConfigStore.saveLastError(app, "서비스 시작 실패: ${e.message ?: e.javaClass.simpleName}")
            }
        }

        fun disarm(context: Context) {
            val app = context.applicationContext
            SentryConfigStore.setArmed(app, false)
            try {
                app.stopService(Intent(app, SentryService::class.java))
            } catch (e: Throwable) {
                Log.w(TAG, "센트리 서비스를 중지하지 못했습니다", e)
            }
        }

        /** 저전압 컷오프: 상태만 저장하고 서비스 중지 (알림은 별도로 호출) */
        fun stopForLowVoltage(context: Context) {
            val app = context.applicationContext
            SentryConfigStore.setArmed(app, false)
            try {
                app.stopService(Intent(app, SentryService::class.java))
            } catch (_: Throwable) {
                // ignore
            }
        }

        fun notifyLowVoltageCutoff(context: Context, volts: Double, threshold: Double) {
            val app = context.applicationContext
            try {
                val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val channel = NotificationChannel(
                    SentryPolicy.CUTOFF_CHANNEL_ID,
                    SentryPolicy.CUTOFF_CHANNEL_NAME,
                    SentryPolicy.CUTOFF_IMPORTANCE
                ).apply { setShowBadge(true) }
                nm.createNotificationChannel(channel)
                val contentIntent = PendingIntent.getActivity(
                    app,
                    1,
                    Intent(app, SentryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val detail = "측정 ${BatteryVoltagePolicy.format(volts)} ≤ 기준 ${BatteryVoltagePolicy.format(threshold)} — " +
                    "12V 배터리 보호를 위해 센트리 모드를 껐습니다."
                val notification = Notification.Builder(app, SentryPolicy.CUTOFF_CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setContentTitle(BatteryVoltagePolicy.CUTOFF_NOTIFICATION_TITLE)
                    .setContentText(detail)
                    .setStyle(Notification.BigTextStyle().bigText(detail))
                    .setPriority(Notification.PRIORITY_HIGH)
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setAutoCancel(true)
                    .setContentIntent(contentIntent)
                    .build()
                nm.notify(SentryPolicy.CUTOFF_NOTIFICATION_ID, notification)
            } catch (e: Throwable) {
                Log.w(TAG, "저전압 알림을 표시하지 못했습니다", e)
            }
        }

        fun onConfigChanged(context: Context) {
            instance?.reloadConfig()
        }

        fun retryCamera(context: Context) {
            instance?.retryCameraNow()
        }

        /** 카메라·BYD 노드/API 진단용 읽기 전용 프로브 명령 */
        fun cameraProbeCommands(): List<String> = listOf(
            "ls -l /dev/video*",
            "dumpsys media.camera",
            "getprop | grep -i -E 'camera|byd'"
        )
    }
}
