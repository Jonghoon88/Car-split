package com.car.splitlauncher

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v1.4.8 — 센트리 모드 화면 (Pickle Matte Dark).
 *
 * - 무장/해제 토글, 실시간 상태(카메라·12V 전압·저장 공간·웹 서버)
 * - 센트리 설정(민감도·저전압 기준·용량 상한·포트·PIN·외부 접속 URL)
 * - 카메라·BYD 진단 (Camera2 목록 + ADB 읽기 전용 프로브)
 * - 클립 라이브러리 (목록·재생·삭제·전체 삭제)
 */
class SentryActivity : AppCompatActivity() {

    companion object {
        private const val REQ_CAMERA = 1480
        private const val POLL_INTERVAL_MS = 2000L
    }

    private lateinit var storage: SentryStorage
    private lateinit var tvArmedStatus: TextView
    private lateinit var tvCameraStatus: TextView
    private lateinit var tvCameraMessage: TextView
    private lateinit var tvVoltageStatus: TextView
    private lateinit var tvStorageStatus: TextView
    private lateinit var tvWebStatus: TextView
    private lateinit var tvWebUrl: TextView
    private lateinit var btnArmToggle: TextView
    private lateinit var cardLowVoltage: View
    private lateinit var tvLowVoltageBanner: TextView
    private lateinit var tvCameraDiag: TextView
    private lateinit var tvClipSummary: TextView
    private lateinit var tvNoClips: TextView
    private lateinit var clipsContainer: LinearLayout

    private val handler = Handler(Looper.getMainLooper())
    private val polling = AtomicBoolean(false)
    private var pendingArmAfterPermission = false
    private var diagRunning = false

    private val pollRunnable = object : Runnable {
        override fun run() {
            refreshStatus()
            if (polling.get()) handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sentry)
        storage = SentryStorage(File(filesDir, SentryStorage.CLIPS_DIR))

        tvArmedStatus = findViewById(R.id.tvArmedStatus)
        tvCameraStatus = findViewById(R.id.tvCameraStatus)
        tvCameraMessage = findViewById(R.id.tvCameraMessage)
        tvVoltageStatus = findViewById(R.id.tvVoltageStatus)
        tvStorageStatus = findViewById(R.id.tvStorageStatus)
        tvWebStatus = findViewById(R.id.tvWebStatus)
        tvWebUrl = findViewById(R.id.tvWebUrl)
        btnArmToggle = findViewById(R.id.btnArmToggle)
        cardLowVoltage = findViewById(R.id.cardLowVoltage)
        tvLowVoltageBanner = findViewById(R.id.tvLowVoltageBanner)
        tvCameraDiag = findViewById(R.id.tvCameraDiag)
        tvClipSummary = findViewById(R.id.tvClipSummary)
        tvNoClips = findViewById(R.id.tvNoClips)
        clipsContainer = findViewById(R.id.clipsContainer)

        findViewById<TextView>(R.id.btnSentryBack).setOnClickListener { finish() }
        btnArmToggle.setOnClickListener { onArmToggleClicked() }
        findViewById<TextView>(R.id.btnDismissBanner).setOnClickListener {
            SentryConfigStore.setLowVoltageWarning(this, false)
            refreshStatus()
        }
        findViewById<TextView>(R.id.btnSaveSentrySettings).setOnClickListener {
            if (saveSettingsFromFields(showToast = true)) refreshStatus()
        }
        findViewById<TextView>(R.id.btnRunDiag).setOnClickListener { runDiagnostics() }
        findViewById<TextView>(R.id.btnCopyDiag).setOnClickListener { copyDiagnostics() }
        findViewById<TextView>(R.id.btnClearClips).setOnClickListener { confirmClearAll() }
        tvWebUrl.setOnClickListener { copyWebUrl() }
        tvCameraDiag.setOnClickListener { copyDiagnostics() }

        populateSettingsFields()
        renderClips()
        val savedDiag = SentryConfigStore.cameraDiag(this)
        tvCameraDiag.text = if (savedDiag.isBlank()) "진단 기록이 없습니다. 『진단 실행』을 눌러 주세요."
        else savedDiag.take(1200) + if (savedDiag.length > 1200) "\n… (복사 시 전체)" else ""
    }

    override fun onResume() {
        super.onResume()
        polling.set(true)
        handler.removeCallbacks(pollRunnable)
        handler.post(pollRunnable)
        runVoltageCheckInBackground()
        SentryService.retryCamera(this)
    }

    override fun onPause() {
        polling.set(false)
        handler.removeCallbacks(pollRunnable)
        super.onPause()
    }

    // ---------------------------------------------------------------------
    // 상태 표시
    // ---------------------------------------------------------------------

    private fun refreshStatus() {
        if (isFinishing || isDestroyed) return
        val status = SentryService.status(this)
        val warning = ContextCompat.getColor(this, R.color.warning)
        val ok = ContextCompat.getColor(this, R.color.accent_green)
        val secondary = ContextCompat.getColor(this, R.color.text_secondary)
        val primary = ContextCompat.getColor(this, R.color.text_primary)

        tvArmedStatus.text = if (status.armed) "● 무장 중" else "● 꺼짐"
        tvArmedStatus.setTextColor(if (status.armed) ok else secondary)
        btnArmToggle.text = if (status.armed) "센트리 끄기" else "센트리 켜기"

        tvCameraStatus.text = "카메라: ${status.cameraState}"
        tvCameraStatus.setTextColor(
            when {
                status.cameraState.startsWith("모니터링") || status.cameraState.startsWith("녹화") -> primary
                status.cameraState.startsWith("사용 중") || status.cameraState.startsWith("권한") ||
                    status.cameraState.startsWith("녹화 오류") -> warning
                else -> secondary
            }
        )
        val msg = listOf(status.cameraMessage, SentryConfigStore.lastError(this)).filter { it.isNotBlank() }.joinToString(" · ")
        if (msg.isBlank()) {
            tvCameraMessage.visibility = View.GONE
        } else {
            tvCameraMessage.visibility = View.VISIBLE
            tvCameraMessage.text = msg
        }

        tvVoltageStatus.text = "12V 전압: ${status.voltageText}" +
            if (status.voltageSource.isNotBlank()) " · ${status.voltageSource}" else ""
        tvVoltageStatus.setTextColor(if (status.lowVoltageWarning) warning else secondary)

        tvStorageStatus.text = "저장 공간: ${SentryStorage.formatSize(status.storageBytes)} / " +
            "${status.storageCapBytes / (1024L * 1024L)} MB · 클립 ${status.clipCount}개"

        tvWebStatus.text = if (status.webRunning) {
            "웹 서버: 실행 중 (포트 ${status.webPort})"
        } else {
            "웹 서버: 꺼짐" + if (status.webMessage.isNotBlank()) " · ${status.webMessage}" else ""
        }

        val ip = localIpv4() ?: "차량IP"
        val port = SentryConfigStore.load(this).webPort
        val tunnel = SentryConfigStore.load(this).tunnelUrl
        val urlText = buildString {
            append("http://").append(ip).append(':').append(port)
            if (tunnel.isNotBlank()) append('\n').append("외부: ").append(tunnel)
            append("\nPIN: ").append(SentryConfigStore.ensurePin(this@SentryActivity))
            append("  (탭하여 복사)")
        }
        tvWebUrl.text = urlText

        if (status.lowVoltageWarning) {
            cardLowVoltage.visibility = View.VISIBLE
            val v = SentryConfigStore.lastVoltage(this)
            val cfg = SentryConfigStore.load(this)
            tvLowVoltageBanner.text = if (v != null) {
                "12V 저전압 감지 (${BatteryVoltagePolicy.format(v)} ≤ 기준 ${BatteryVoltagePolicy.format(cfg.lowVoltageThreshold)}V) — 센트리 모드를 자동 종료했습니다."
            } else {
                BatteryVoltagePolicy.CUTOFF_NOTIFICATION_TITLE
            }
        } else {
            cardLowVoltage.visibility = View.GONE
        }

        val clips = storage.listClips()
        tvClipSummary.text = "${clips.size}개 · ${SentryStorage.formatSize(storage.totalBytes())}"
        tvNoClips.visibility = if (clips.isEmpty()) View.VISIBLE else View.GONE
        renderClips()
    }

    // ---------------------------------------------------------------------
    // 설정
    // ---------------------------------------------------------------------

    private fun populateSettingsFields() {
        val c = SentryConfigStore.load(this)
        findViewById<EditText>(R.id.etSensitivity).setText(c.sensitivity.toString())
        findViewById<EditText>(R.id.etLowVoltage).setText(String.format(Locale.US, "%.1f", c.lowVoltageThreshold))
        findViewById<EditText>(R.id.etStorageCap).setText(c.storageCapMb.toString())
        findViewById<EditText>(R.id.etWebPort).setText(c.webPort.toString())
        findViewById<EditText>(R.id.etPin).setText(c.pin)
        findViewById<EditText>(R.id.etTunnelUrl).setText(c.tunnelUrl)
    }

    private fun saveSettingsFromFields(showToast: Boolean): Boolean {
        val sensitivity = findViewById<EditText>(R.id.etSensitivity).text.toString().trim().toIntOrNull()
        val lowVoltage = findViewById<EditText>(R.id.etLowVoltage).text.toString().trim().replace(',', '.').toDoubleOrNull()
        val cap = findViewById<EditText>(R.id.etStorageCap).text.toString().trim().toIntOrNull()
        val portRaw = findViewById<EditText>(R.id.etWebPort).text.toString().trim().toIntOrNull()
        val pinRaw = findViewById<EditText>(R.id.etPin).text.toString().trim()
        val tunnelRaw = findViewById<EditText>(R.id.etTunnelUrl).text.toString().trim()

        if (sensitivity == null || lowVoltage == null || cap == null || portRaw == null) {
            Toast.makeText(this, "민감도·저전압 기준·용량·포트는 숫자로 입력해 주세요.", Toast.LENGTH_LONG).show()
            return false
        }
        val pin = SentryConfig.normalizePin(pinRaw)
        if (pin == null) {
            Toast.makeText(this, "PIN 은 4~8자리 숫자로 입력해 주세요.", Toast.LENGTH_LONG).show()
            return false
        }
        val port = SentryConfig.normalizePort(portRaw)
        if (port == null) {
            Toast.makeText(this, "포트는 ${SentryConfig.MIN_WEB_PORT}~${SentryConfig.MAX_WEB_PORT} 사이 숫자로 입력해 주세요.", Toast.LENGTH_LONG).show()
            return false
        }
        if (tunnelRaw.isNotBlank() && SentryConfig.sanitizeTunnelUrl(tunnelRaw).isBlank()) {
            Toast.makeText(this, "외부 접속 URL 은 http:// 또는 https:// 로 시작해야 합니다.", Toast.LENGTH_LONG).show()
            return false
        }
        val current = SentryConfigStore.load(this)
        val updated = current.copy(
            sensitivity = SentryConfig.clampSensitivity(sensitivity),
            lowVoltageThreshold = SentryConfig.clampThreshold(lowVoltage),
            storageCapMb = SentryConfig.clampStorageCapMb(cap),
            webPort = port,
            pin = pin,
            tunnelUrl = SentryConfig.sanitizeTunnelUrl(tunnelRaw)
        ).normalized()
        SentryConfigStore.save(this, updated)
        SentryService.onConfigChanged(this)
        populateSettingsFields()
        if (showToast) Toast.makeText(this, "센트리 설정을 저장했습니다.", Toast.LENGTH_SHORT).show()
        return true
    }

    // ---------------------------------------------------------------------
    // 무장/해제 + 카메라 권한
    // ---------------------------------------------------------------------

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun onArmToggleClicked() {
        if (SentryConfigStore.isArmed(this) || SentryService.status(this).armed) {
            SentryService.disarm(this)
            Toast.makeText(this, "센트리 모드를 껐습니다.", Toast.LENGTH_SHORT).show()
            refreshStatus()
            return
        }
        if (!saveSettingsFromFields(showToast = false)) return
        if (!hasCameraPermission()) {
            pendingArmAfterPermission = true
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            return
        }
        armNow()
    }

    private fun armNow() {
        SentryConfigStore.setLowVoltageWarning(this, false)
        SentryService.arm(this)
        Toast.makeText(this, "센트리 모드를 켰습니다. 카메라를 확인하는 중…", Toast.LENGTH_SHORT).show()
        handler.postDelayed({ refreshStatus() }, 800L)
        refreshStatus()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_CAMERA) return
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        if (granted) {
            SentryService.retryCamera(this)
            if (pendingArmAfterPermission) armNow()
        } else {
            Toast.makeText(
                this,
                "카메라 권한이 없어 모션 감지·녹화·스냅샷은 동작하지 않습니다. 설정 → 앱 → CarSplit → 권한에서 허용할 수 있어요.",
                Toast.LENGTH_LONG
            ).show()
            if (pendingArmAfterPermission) armNow()
        }
        pendingArmAfterPermission = false
    }

    // ---------------------------------------------------------------------
    // 12V 전압 점검
    // ---------------------------------------------------------------------

    private fun runVoltageCheckInBackground() {
        Thread({
            try {
                val app = applicationContext
                val endpoint = PresetStore.loadAdbEndpoint(app)
                val hasAdb = PresetStore.isAdbVerified(app) || AdbConnector.hasStoredKey(app)
                val shell: ((String) -> AutoStartManager.ShellResult)? = if (hasAdb) { cmd ->
                    val r = AdbConnector.executeShell(app, endpoint.host, endpoint.port, cmd)
                    AutoStartManager.ShellResult(r.ok, r.exitCode, r.output, r.message)
                } else null
                BatteryVoltageMonitor.checkAndCutoffIfNeeded(app, shell, armed = SentryConfigStore.isArmed(app))
                runOnUiThread { if (!isFinishing && !isDestroyed) refreshStatus() }
            } catch (_: Throwable) {
                // 점검 실패는 무시 (다음 주기에 재시도)
            }
        }, "carsplit-sentry-voltage").start()
    }

    // ---------------------------------------------------------------------
    // 카메라 · BYD 진단
    // ---------------------------------------------------------------------

    private fun runDiagnostics() {
        if (diagRunning) return
        diagRunning = true
        val app = applicationContext
        Thread({
            val sb = StringBuilder()
            val stamp = SimpleDateFormat("MM-dd HH:mm:ss", Locale.KOREA).format(Date())
            sb.append("[sentry-diag] ").append(stamp).append('\n')
            sb.append("--- Camera2 ---\n")
            try {
                val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val ids = cm.cameraIdList
                sb.append("cameraIdList=").append(ids.joinToString(",")).append(" (${ids.size}개)\n")
                for (id in ids) {
                    try {
                        val ch = cm.getCameraCharacteristics(id)
                        val facing = when (ch.get(CameraCharacteristics.LENS_FACING)) {
                            CameraCharacteristics.LENS_FACING_FRONT -> "FRONT"
                            CameraCharacteristics.LENS_FACING_BACK -> "BACK"
                            CameraCharacteristics.LENS_FACING_EXTERNAL -> "EXTERNAL"
                            else -> "?"
                        }
                        val level = ch.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
                        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                        val yuv = map?.getOutputSizes(ImageFormat.YUV_420_888)?.joinToString(",") { "${it.width}x${it.height}" }.orEmpty()
                        val jpeg = map?.getOutputSizes(ImageFormat.JPEG)?.joinToString(",") { "${it.width}x${it.height}" }.orEmpty()
                        sb.append("id=").append(id).append(" facing=").append(facing).append(" level=").append(level).append('\n')
                        sb.append("  YUV=").append(yuv.take(400)).append('\n')
                        sb.append("  JPEG=").append(jpeg.take(400)).append('\n')
                    } catch (e: Throwable) {
                        sb.append("id=").append(id).append(" 오류: ").append(e.javaClass.simpleName).append(' ').append(e.message).append('\n')
                    }
                }
            } catch (e: Throwable) {
                sb.append("CameraManager 오류: ").append(e.javaClass.simpleName).append(' ').append(e.message).append('\n')
            }
            sb.append("카메라 권한: ").append(if (hasCameraPermission()) "허용" else "없음").append('\n')

            sb.append("--- ADB read-only probe ---\n")
            try {
                val endpoint = PresetStore.loadAdbEndpoint(app)
                if (PresetStore.isAdbVerified(app) || AdbConnector.hasStoredKey(app)) {
                    for (cmd in SentryService.cameraProbeCommands()) {
                        val r = AdbConnector.executeShell(app, endpoint.host, endpoint.port, cmd)
                        sb.append("$ ").append(cmd).append(" → exit=").append(r.exitCode).append('\n')
                        sb.append(r.output.trim().take(if (cmd.startsWith("dumpsys")) 2500 else 800)).append('\n')
                        if (r.message.isNotBlank() && r.message != "ok" && r.exitCode < 0) {
                            sb.append("  msg=").append(r.message.take(200)).append('\n')
                        }
                    }
                } else {
                    sb.append("ADB 미인증 — 프로브 생략\n")
                }
            } catch (e: Throwable) {
                sb.append("ADB 프로브 오류: ").append(e.javaClass.simpleName).append(' ').append(e.message).append('\n')
            }

            sb.append("--- 12V probe ---\n")
            val endpoint = PresetStore.loadAdbEndpoint(app)
            val hasAdb = PresetStore.isAdbVerified(app) || AdbConnector.hasStoredKey(app)
            val shell: ((String) -> AutoStartManager.ShellResult)? = if (hasAdb) { cmd ->
                val r = AdbConnector.executeShell(app, endpoint.host, endpoint.port, cmd)
                AutoStartManager.ShellResult(r.ok, r.exitCode, r.output, r.message)
            } else null
            try {
                val reading = BatteryVoltageMonitor.read(app, shell)
                sb.append("결과: ").append(reading.label).append('\n')
                sb.append(SentryConfigStore.voltageDiag(app).take(1200)).append('\n')
            } catch (e: Throwable) {
                sb.append("전압 프로브 오류: ").append(e.javaClass.simpleName).append(' ').append(e.message).append('\n')
            }

            val text = sb.toString().take(8000)
            SentryConfigStore.saveCameraDiag(app, text)
            runOnUiThread {
                diagRunning = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                tvCameraDiag.text = text.take(1400) + if (text.length > 1400) "\n… (복사 시 전체)" else ""
                Toast.makeText(this, "카메라·BYD 진단을 저장했습니다.", Toast.LENGTH_SHORT).show()
                refreshStatus()
            }
        }, "carsplit-sentry-diag").start()
    }

    private fun copyDiagnostics() {
        val parts = mutableListOf<String>()
        val cameraDiag = SentryConfigStore.cameraDiag(this)
        if (cameraDiag.isNotBlank()) parts.add(cameraDiag)
        val voltageDiag = SentryConfigStore.voltageDiag(this)
        if (voltageDiag.isNotBlank()) parts.add("[voltage-probe]\n$voltageDiag")
        val autostartDiag = AutoStartManager.loadDiag(this)
        if (autostartDiag.isNotBlank()) parts.add(autostartDiag)
        val text = parts.joinToString("\n\n")
        if (text.isBlank()) {
            Toast.makeText(this, "복사할 진단 기록이 없습니다. 『진단 실행』을 먼저 눌러 주세요.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("CarSplit 센트리 진단", text))
            Toast.makeText(this, "센트리 진단을 복사했습니다.", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, "진단을 복사하지 못했습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------------------------------------------------------------------
    // 클립 라이브러리
    // ---------------------------------------------------------------------

    private fun renderClips() {
        clipsContainer.removeAllViews()
        val clips = storage.listClips()
        val inflater = LayoutInflater.from(this)
        val timeFmt = SimpleDateFormat("MM-dd HH:mm", Locale.KOREA)
        for (clip in clips) {
            val row = inflater.inflate(R.layout.item_sentry_clip, clipsContainer, false)
            row.findViewById<TextView>(R.id.tvClipName).text = clip.name
            val meta = listOf(
                SentryStorage.formatSize(clip.sizeBytes),
                SentryStorage.formatDuration(clip.durationMs),
                timeFmt.format(Date(clip.modifiedAt))
            ).joinToString(" · ")
            row.findViewById<TextView>(R.id.tvClipMeta).text = meta
            row.findViewById<TextView>(R.id.btnPlayClip).setOnClickListener { playClip(clip.name) }
            row.findViewById<TextView>(R.id.btnDeleteClip).setOnClickListener { confirmDeleteClip(clip.name) }
            clipsContainer.addView(row)
        }
    }

    private fun playClip(name: String) {
        val file = storage.clipFile(name) ?: run {
            Toast.makeText(this, "클립을 찾을 수 없습니다.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!file.exists()) {
            Toast.makeText(this, "클립 파일이 없습니다.", Toast.LENGTH_SHORT).show()
            return
        }
        val dp = resources.displayMetrics.density
        val video = VideoView(this)
        val container = FrameLayout(this)
        container.setBackgroundColor(ContextCompat.getColor(this, R.color.surface_elevated))
        container.addView(video, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, (260 * dp).toInt(), Gravity.CENTER
        ))
        val controller = MediaController(this)
        controller.setAnchorView(video)
        video.setMediaController(controller)
        video.setVideoPath(file.absolutePath)
        val dialog = AlertDialog.Builder(this, R.style.Theme_CarSplit_GlassDialog)
            .setTitle(name)
            .setView(container)
            .setPositiveButton("닫기", null)
            .setOnDismissListener {
                try {
                    video.stopPlayback()
                } catch (_: Throwable) {
                    // ignore
                }
            }
            .create()
        dialog.setOnShowListener {
            try {
                video.start()
            } catch (_: Throwable) {
                Toast.makeText(this, "영상을 재생할 수 없습니다.", Toast.LENGTH_SHORT).show()
            }
        }
        dialog.show()
    }

    private fun confirmDeleteClip(name: String) {
        AlertDialog.Builder(this, R.style.Theme_CarSplit_GlassAlert)
            .setTitle("클립 삭제")
            .setMessage("'$name' 클립을 삭제할까요?")
            .setPositiveButton("삭제") { _, _ ->
                if (storage.delete(name)) Toast.makeText(this, "삭제했습니다.", Toast.LENGTH_SHORT).show()
                refreshStatus()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun confirmClearAll() {
        val count = storage.clipCount()
        if (count == 0) {
            Toast.makeText(this, "삭제할 클립이 없습니다.", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this, R.style.Theme_CarSplit_GlassAlert)
            .setTitle("클립 전체 삭제")
            .setMessage("저장된 클립 ${count}개를 모두 삭제할까요?")
            .setPositiveButton("전체 삭제") { _, _ ->
                val n = storage.clearAll()
                Toast.makeText(this, "${n}개를 삭제했습니다.", Toast.LENGTH_SHORT).show()
                refreshStatus()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    // ---------------------------------------------------------------------
    // 유틸
    // ---------------------------------------------------------------------

    private fun localIpv4(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (ni in interfaces) {
                if (!ni.isUp || ni.isLoopback) continue
                for (addr in ni.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        return addr.hostAddress
                    }
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun copyWebUrl() {
        val text = tvWebUrl.text.toString().substringBefore('\n').trim()
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("CarSplit 센트리 주소", text))
            Toast.makeText(this, "주소를 복사했습니다: $text", Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
            Toast.makeText(this, "복사하지 못했습니다.", Toast.LENGTH_SHORT).show()
        }
    }
}
