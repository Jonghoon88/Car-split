package com.car.splitlauncher

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.materialswitch.MaterialSwitch

class MainActivity : AppCompatActivity() {

    companion object {
        private const val MISSING_LABEL = "미설치 앱"

        private const val SETTINGS_PACKAGE = "com.android.settings"
        private const val ACCESSIBILITY_SETTINGS_ACTIVITY =
            "com.android.settings.Settings\$AccessibilitySettingsActivity"
        private const val SUB_SETTINGS_ACTIVITY = "com.android.settings.SubSettings"
        private const val EXTRA_SHOW_FRAGMENT = ":settings:show_fragment"
        private const val ACCESSIBILITY_SETTINGS_FRAGMENT =
            "com.android.settings.accessibility.AccessibilitySettings"

        /** 접근성이 숨겨진 BYD DiLink 등에서 PC(ADB)로 서비스를 켤 때 쓰는 정확한 2줄 명령 */
        const val ADB_COMMAND =
            "adb shell settings put secure enabled_accessibility_services com.car.splitlauncher/com.car.splitlauncher.SplitScreenService && adb shell settings put secure accessibility_enabled 1"

        /** ADB로 접근성을 조용히 다시 켠 뒤 시스템이 서비스를 바인딩할 때까지 기다리는 시간 */
        private const val SERVICE_BIND_WAIT_MS = 2000L

        /** 서비스 바인딩 확인 폴링 간격 */
        private const val SPLIT_POLL_INTERVAL_MS = 80L

        /** 앱을 다시 열었을 때 자동 접근성 복구의 최소 간격 (v1.4.3) */
        private const val AUTO_RECOVER_COOLDOWN_MS = 15_000L
    }

    private lateinit var presetGrid: RecyclerView
    private lateinit var tvEmptyPresets: TextView
    private val presetAdapter = PresetAdapter()
    private lateinit var tvAccessibilityStatus: TextView
    private lateinit var tvAccessibilityHint: TextView
    private lateinit var tvAdbBadge: TextView
    private lateinit var btnOpenAccessibility: TextView
    private lateinit var btnAdbConnect: TextView
    private lateinit var statusDotContainer: FrameLayout
    private lateinit var statusDot: View

    // v1.5.0 — 왼쪽 사이드바 내비게이션 레일
    private lateinit var sidebarRoot: View
    private lateinit var sidebarBrand: View
    private lateinit var sidebarBrandText: View
    private lateinit var sidebarAdbRow: View
    private lateinit var tvSidebarAdb: TextView
    private lateinit var sidebarAdbDotContainer: FrameLayout
    private lateinit var sidebarAdbDot: View
    private lateinit var btnSidebarToggle: TextView
    private lateinit var lblSidebarFeatures: TextView
    private lateinit var lblSidebarSystem: TextView
    private lateinit var navPresets: View
    private lateinit var navSentry: View
    private lateinit var navWallpaper: View
    private lateinit var navTiming: View
    private lateinit var navSettings: View
    private lateinit var sidebarGlyphLabels: List<Pair<TextView, TextView>>
    private var sidebarCollapsed = false

    /** 앱 내장 ADB 연결 작업이 진행 중인지 (중복 실행 방지) */
    @Volatile
    private var adbConnecting = false

    /** `▶ 실행`의 ADB 복구·2분할 작업이 진행 중인지 (중복 실행 방지) */
    @Volatile
    private var runInProgress = false

    /** onResume 자동 접근성 복구가 진행 중인지 (중복 실행 방지, v1.4.3) */
    @Volatile
    private var autoRecoverInProgress = false

    /** v1.4.8 — 오토스타트 자동 해제 시도가 진행 중인지 (중복 실행 방지) */
    @Volatile
    private var autoStartRunning = false

    /** 마지막 자동 복구 시각 (elapsedRealtime, 쿨다운용, v1.4.3) */
    @Volatile
    private var lastAutoRecoverAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        presetGrid = findViewById(R.id.presetGrid)
        tvEmptyPresets = findViewById(R.id.tvEmptyPresets)
        tvAccessibilityStatus = findViewById(R.id.tvAccessibilityStatus)
        tvAccessibilityHint = findViewById(R.id.tvAccessibilityHint)
        tvAdbBadge = findViewById(R.id.tvAdbBadge)
        btnOpenAccessibility = findViewById(R.id.btnOpenAccessibility)
        btnAdbConnect = findViewById(R.id.btnAdbConnect)
        statusDotContainer = findViewById(R.id.statusDotContainer)
        statusDot = findViewById(R.id.statusDot)

        // v1.5.0 — 사이드바 상태를 먼저 읽어 콘텐츠 폭에 맞는 그리드 열 수(3열/2열)를 정한다
        sidebarCollapsed = PresetStore.isSidebarCollapsed(this)
        val spanCount = SidebarPolicy.contentGridColumns(resources.configuration.screenWidthDp, sidebarCollapsed)
        presetGrid.layoutManager = GridLayoutManager(this, spanCount)
        presetGrid.adapter = presetAdapter
        presetGrid.setHasFixedSize(false)

        bindSidebar()
        applySidebarState(sidebarCollapsed, persist = false)

        btnOpenAccessibility.setOnClickListener { openAccessibilitySettings() }
        btnAdbConnect.setOnClickListener { startAdbConnect() }
        findViewById<TextView>(R.id.btnAddPreset).setOnClickListener {
            startActivity(Intent(this, PresetEditorActivity::class.java))
        }

        maybeShowFirstRunGuide()
    }

    /** v1.5.0 — 왼쪽 사이드바 내비게이션 레일 연결 (OverDrive 스타일) */
    private fun bindSidebar() {
        sidebarRoot = findViewById(R.id.sidebarRoot)
        sidebarBrand = findViewById(R.id.sidebarBrand)
        sidebarBrandText = findViewById(R.id.sidebarBrandText)
        tvSidebarAdb = findViewById(R.id.tvSidebarAdb)
        sidebarAdbDotContainer = findViewById(R.id.sidebarAdbDotContainer)
        sidebarAdbDot = findViewById(R.id.sidebarAdbDot)
        sidebarAdbRow = sidebarAdbDotContainer.parent as View
        btnSidebarToggle = findViewById(R.id.btnSidebarToggle)
        lblSidebarFeatures = findViewById(R.id.lblSidebarFeatures)
        lblSidebarSystem = findViewById(R.id.lblSidebarSystem)
        navPresets = findViewById(R.id.navPresets)
        navSentry = findViewById(R.id.navSentry)
        navWallpaper = findViewById(R.id.navWallpaper)
        navTiming = findViewById(R.id.navTiming)
        navSettings = findViewById(R.id.navSettings)
        sidebarGlyphLabels = listOf(
            findViewById<TextView>(R.id.navPresetsGlyph) to findViewById(R.id.navPresetsLabel),
            findViewById<TextView>(R.id.navSentryGlyph) to findViewById(R.id.navSentryLabel),
            findViewById<TextView>(R.id.navWallpaperGlyph) to findViewById(R.id.navWallpaperLabel),
            findViewById<TextView>(R.id.navTimingGlyph) to findViewById(R.id.navTimingLabel),
            findViewById<TextView>(R.id.navSettingsGlyph) to findViewById(R.id.navSettingsLabel)
        )
        lblSidebarFeatures.text = "기능"
        lblSidebarSystem.text = "시스템"

        navPresets.setOnClickListener {
            // 현재 화면(분할 조합) — 맨 위로 스크롤만 한다
            findViewById<ScrollView>(R.id.contentScroll)?.smoothScrollTo(0, 0)
        }
        navSentry.setOnClickListener {
            startActivity(Intent(this, SentryActivity::class.java))
        }
        navWallpaper.setOnClickListener {
            startActivity(Intent(this, WallpaperActivity::class.java))
        }
        navTiming.setOnClickListener { showTimingDialog() }
        navSettings.setOnClickListener { showSettingsDialog() }
        btnSidebarToggle.setOnClickListener {
            sidebarCollapsed = SidebarPolicy.toggleCollapsed(sidebarCollapsed)
            applySidebarState(sidebarCollapsed)
        }
    }

    /** v1.5.0 — 사이드바 펼침/접힘 반영 (접힘 상태는 SharedPreferences 에 저장) */
    private fun applySidebarState(collapsed: Boolean, persist: Boolean = true) {
        sidebarRoot.layoutParams = sidebarRoot.layoutParams.apply {
            width = dp(SidebarPolicy.widthDp(collapsed))
        }
        val labelsVisible = SidebarPolicy.labelsVisible(collapsed)
        val labelVis = if (labelsVisible) View.VISIBLE else View.GONE
        sidebarBrandText.visibility = labelVis
        (sidebarBrand as? LinearLayout)?.gravity =
            if (collapsed) Gravity.CENTER else Gravity.CENTER_VERTICAL
        lblSidebarFeatures.visibility =
            if (SidebarPolicy.sectionLabelsVisible(collapsed)) View.VISIBLE else View.GONE
        lblSidebarSystem.visibility =
            if (SidebarPolicy.sectionLabelsVisible(collapsed)) View.VISIBLE else View.GONE
        val itemGravity = if (collapsed) Gravity.CENTER else Gravity.CENTER_VERTICAL
        listOf(navPresets, navSentry, navWallpaper, navTiming, navSettings).forEach { item ->
            (item as? LinearLayout)?.gravity = itemGravity
            if (collapsed) item.setPadding(0, 0, 0, 0)
            else item.setPadding(dp(12), 0, dp(8), 0)
        }
        sidebarGlyphLabels.forEach { (_, label) -> label.visibility = labelVis }
        tvSidebarAdb.visibility = labelVis
        (sidebarAdbRow as? LinearLayout)?.gravity = itemGravity
        if (collapsed) sidebarAdbRow.setPadding(0, 0, 0, dp(8))
        else sidebarAdbRow.setPadding(dp(8), 0, dp(4), dp(8))
        btnSidebarToggle.text =
            if (collapsed) SidebarPolicy.toggleGlyph(true) else SidebarPolicy.toggleLabel(false)
        btnSidebarToggle.contentDescription =
            SidebarPolicy.toggleLabel(collapsed).removePrefix("‹ ").removePrefix("› ")
        sidebarRoot.requestLayout()
        updateGridColumns()
        updateSidebarAdbStatus(PresetStore.isAdbVerified(this))
        if (persist) PresetStore.setSidebarCollapsed(this, collapsed)
    }

    /** 사이드바 폭을 뺀 콘텐츠 폭에 맞춰 그리드 열 수를 다시 계산한다 (DiLink 1280dp → 3열 유지) */
    private fun updateGridColumns() {
        if (!::presetGrid.isInitialized) return
        val span = SidebarPolicy.contentGridColumns(
            resources.configuration.screenWidthDp,
            sidebarCollapsed
        )
        val current = (presetGrid.layoutManager as? GridLayoutManager)?.spanCount
        if (current != span) {
            presetGrid.layoutManager = GridLayoutManager(this, span)
        }
    }

    /** 사이드바 하단 ADB 상태 점·문구 (인증됨 = 초록, 연결 안 됨 = 앰버) */
    private fun updateSidebarAdbStatus(adbVerified: Boolean) {
        tvSidebarAdb.text = SidebarPolicy.adbStatusLabel(adbVerified)
        if (adbVerified) {
            sidebarAdbDotContainer.setBackgroundResource(R.drawable.bg_status_chip)
            sidebarAdbDot.setBackgroundResource(R.drawable.dot_on)
            tvSidebarAdb.setTextColor(ContextCompat.getColor(this, R.color.sidebar_green))
        } else {
            sidebarAdbDotContainer.setBackgroundResource(R.drawable.bg_status_dot_off)
            sidebarAdbDot.setBackgroundResource(R.drawable.dot_warn)
            tvSidebarAdb.setTextColor(ContextCompat.getColor(this, R.color.sidebar_dim_text))
        }
    }

    override fun onResume() {
        super.onResume()
        // ADB 인증 대기 중에는(차량 허용 팝업을 기다리는 동안) 안내 문구를 덮어쓰지 않는다
        if (!adbConnecting) refreshAccessibilityCard()
        renderPresets()
        updateGridColumns()
        maybeAutoRecoverAccessibility()
        // v1.4.8 — ADB 인증이 이미 되어 있으면 설치본당 1회 오토스타트 자동 해제 시도 (새 팝업 유발 안 함)
        maybeAutoEnableAutoStart()
    }

    /**
     * v1.4.8 — 오토스타트 자동 해제 1회 시도.
     * ADB 인증 기록이 있고 이 설치본(installTag)에서 아직 시도하지 않았을 때만 백그라운드로 실행한다.
     */
    private fun maybeAutoEnableAutoStart() {
        if (autoStartRunning || adbConnecting) return
        if (!AutoStartManager.shouldAutoAttempt(this)) return
        autoStartRunning = true
        Thread({
            try {
                AutoStartManager.markAttempted(applicationContext)
                val outcome = AutoStartManager.attemptWithConnector(applicationContext)
                SplitDiagnostics.append(
                    applicationContext,
                    listOf("[autostart] " + outcome.steps.joinToString(" / "))
                )
            } catch (_: Throwable) {
                // 실패 내용은 autostart_last_diag 에 남는다
            } finally {
                autoStartRunning = false
            }
        }, "carsplit-autostart-auto").start()
    }

    /**
     * v1.4.3: 앱을 다시 열었을 때 ADB 인증 기록(또는 저장된 키)이 있는데
     * 접근성 서비스가 꺼져 있으면 버튼을 누르지 않아도 조용히 다시 켠다.
     * 중복 방지 플래그와 15초 쿨다운을 둔다.
     */
    private fun maybeAutoRecoverAccessibility() {
        if (adbConnecting || autoRecoverInProgress) return
        if (!(AdbConnector.hasStoredKey(this) || PresetStore.isAdbVerified(this))) return
        // 서비스가 실제로 살아 있거나 방금 ADB 로 켠 직후면 건드리지 않는다
        if (SplitScreenService.instance != null || AdbConnector.isRecentlyEnabled()) return
        val now = SystemClock.elapsedRealtime()
        if (lastAutoRecoverAt != 0L && now - lastAutoRecoverAt < AUTO_RECOVER_COOLDOWN_MS) return
        lastAutoRecoverAt = now
        autoRecoverInProgress = true
        val endpoint = PresetStore.loadAdbEndpoint(this)

        Thread({
            val quiet = AdbConnector.ensureEnabledQuietly(applicationContext, endpoint.host, endpoint.port)
            if (quiet is AdbConnector.QuietResult.Enabled) {
                waitForServiceInstance(SERVICE_BIND_WAIT_MS)
            }
            runOnUiThread {
                autoRecoverInProgress = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (!adbConnecting) refreshAccessibilityCard()
                if (quiet is AdbConnector.QuietResult.Enabled && !adbConnecting) {
                    Toast.makeText(this, "접근성 권한을 자동으로 다시 켰습니다.", Toast.LENGTH_SHORT).show()
                }
            }
        }, "carsplit-auto-recover").start()
    }

    /**
     * 접근성 설정 화면 열기 — 다단계 폴백.
     * 1) 표준 ACTION_ACCESSIBILITY_SETTINGS
     * 2) Settings$AccessibilitySettingsActivity 컴포넌트 직접 실행
     * 3) SubSettings + :settings:show_fragment = AccessibilitySettings
     * 위 경로로 직접 접근성 화면이 열리지 않으면
     * 4) ACTION_APPLICATION_DETAILS_SETTINGS → ACTION_SETTINGS 를 시도하고
     *    BYD DiLink 용 안내(ADB 명령어 복사) 다이얼로그를 띄운다.
     */
    private fun openAccessibilitySettings() {
        // 1) 표준 접근성 설정 인텐트
        if (tryStartSettings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))) {
            Toast.makeText(this, "목록에서 'CarSplit 화면 나누기' 서비스를 찾아 켜 주세요.", Toast.LENGTH_LONG).show()
            return
        }
        // 2) AccessibilitySettingsActivity 직접 컴포넌트
        val accessibilityComponent = Intent().setComponent(
            ComponentName(SETTINGS_PACKAGE, ACCESSIBILITY_SETTINGS_ACTIVITY)
        )
        if (tryStartSettings(accessibilityComponent)) {
            Toast.makeText(this, "목록에서 'CarSplit 화면 나누기' 서비스를 찾아 켜 주세요.", Toast.LENGTH_LONG).show()
            return
        }
        // 3) SubSettings + show_fragment
        val subSettings = Intent()
            .setComponent(ComponentName(SETTINGS_PACKAGE, SUB_SETTINGS_ACTIVITY))
            .putExtra(EXTRA_SHOW_FRAGMENT, ACCESSIBILITY_SETTINGS_FRAGMENT)
        if (tryStartSettings(subSettings)) {
            Toast.makeText(this, "목록에서 'CarSplit 화면 나누기' 서비스를 찾아 켜 주세요.", Toast.LENGTH_LONG).show()
            return
        }

        // 직접 접근성 화면을 열지 못함 → 앱 정보(또는 시스템 설정)로 폴백하고 안내 다이얼로그 표시
        if (!openApplicationDetails()) {
            tryStartSettings(Intent(Settings.ACTION_SETTINGS))
        }
        showAccessibilityFallbackDialog()
    }

    private fun tryStartSettings(intent: Intent): Boolean {
        return try {
            startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** 4) Settings.ACTION_APPLICATION_DETAILS_SETTINGS (본 앱) */
    private fun openApplicationDetails(): Boolean {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null)
        )
        return tryStartSettings(intent)
    }

    /** 첫 실행(v1.3.0) 1회 안내 — 접근성이 꺼져 있으면 안내 다이얼로그를 한 번만 띄운다. */
    private fun maybeShowFirstRunGuide() {
        if (PresetStore.hasSeenV13Onboarding(this)) return
        PresetStore.markV13OnboardingSeen(this)
        if (!SplitScreenService.isEnabled(this)) {
            showAccessibilityFallbackDialog()
        }
    }

    /** 피클 매트 다크 톤의 BYD DiLink 대응 안내 다이얼로그 */
    private fun showAccessibilityFallbackDialog() {
        if (isFinishing || isDestroyed) return
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_accessibility_fallback, null)
        view.findViewById<TextView>(R.id.tvAdbCommand).text = ADB_COMMAND

        val dialog = AlertDialog.Builder(this, R.style.Theme_CarSplit_GlassDialog)
            .setView(view)
            .create()

        view.findViewById<TextView>(R.id.btnFallbackAdb).setOnClickListener {
            dialog.dismiss()
            startAdbConnect()
        }
        view.findViewById<TextView>(R.id.btnCopyAdb).setOnClickListener {
            copyAdbCommand()
        }
        view.findViewById<TextView>(R.id.btnOpenAppDetails).setOnClickListener {
            if (!openApplicationDetails()) {
                if (!tryStartSettings(Intent(Settings.ACTION_SETTINGS))) {
                    Toast.makeText(this, "설정 화면을 열 수 없습니다.", Toast.LENGTH_SHORT).show()
                }
            }
            dialog.dismiss()
        }
        view.findViewById<TextView>(R.id.btnContinueWithout).setOnClickListener {
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun copyAdbCommand() {
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("CarSplit ADB 명령어", ADB_COMMAND))
            Toast.makeText(this, "ADB 명령어를 복사했습니다.", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, "ADB 명령어를 복사하지 못했습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------------------------------------------------------------------
    // v1.4.0 — 앱 내장 ADB 클라이언트로 루프백(127.0.0.1:5555) 인증 → 접근성 자동 활성화
    // ---------------------------------------------------------------------

    private fun isAccessibilityOn(): Boolean =
        SplitScreenService.isEnabled(this) || AdbConnector.isRecentlyEnabled()

    /** `ADB 연결 및 인증` 버튼: 저장된 주소(기본 127.0.0.1:5555)로 백그라운드 연결을 시작한다. */
    private fun startAdbConnect() {
        if (adbConnecting) return
        val endpoint = PresetStore.loadAdbEndpoint(this)
        adbConnecting = true
        showAdbConnectingUi(endpoint)

        Thread({
            val result = AdbConnector.connectAndEnable(applicationContext, endpoint.host, endpoint.port)
            runOnUiThread {
                adbConnecting = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                resetAdbButton()
                when (result) {
                    is AdbConnector.Result.Success -> handleAdbSuccess(result)
                    is AdbConnector.Result.Failure -> {
                        refreshAccessibilityCard()
                        showAdbFailureDialog(result)
                    }
                }
            }
        }, "carsplit-adb-connect").start()
    }

    private fun showAdbConnectingUi(endpoint: AdbConnector.Endpoint) {
        btnAdbConnect.isEnabled = false
        btnAdbConnect.isClickable = false
        btnAdbConnect.alpha = 0.55f
        btnAdbConnect.text = CompactStatusPolicy.ADB_CONNECTING
        tvAccessibilityHint.text =
            "차량 ADB(${endpoint.display()})에 연결하는 중… 차량 화면에 『USB 디버깅을 허용하시겠습니까?』 팝업이 뜨면 『항상 허용』을 눌러 주세요."
        tvAccessibilityHint.visibility = View.VISIBLE
    }

    private fun resetAdbButton() {
        btnAdbConnect.isEnabled = true
        btnAdbConnect.isClickable = true
        btnAdbConnect.alpha = 1f
        btnAdbConnect.text = CompactStatusPolicy.adbButtonLabel(
            PresetStore.isAdbVerified(this),
            connecting = false
        )
    }

    private fun handleAdbSuccess(result: AdbConnector.Result.Success) {
        PresetStore.saveAdbEndpoint(this, result.endpoint.host, result.endpoint.port)
        PresetStore.setAdbVerified(this, true)
        refreshAccessibilityCard()
        Toast.makeText(this, "ADB 인증 완료 · 접근성 권한을 켰습니다.", Toast.LENGTH_LONG).show()
        // v1.4.8 — 방금 인증된 ADB 로 오토스타트 자동 해제를 1회 시도
        maybeAutoEnableAutoStart()
        // 시스템 설정 반영이 조금 늦게 올 수 있어 한 번 더 새로고침
        window.decorView.postDelayed({
            if (!isFinishing && !isDestroyed && !adbConnecting) refreshAccessibilityCard()
        }, 700L)
    }

    /** 실패 시 원인·해결 안내 + 차량 IP/포트 직접 입력칸이 있는 매트 다크 다이얼로그 */
    private fun showAdbFailureDialog(failure: AdbConnector.Result.Failure) {
        if (isFinishing || isDestroyed) return
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_adb_connect, null)
        view.findViewById<TextView>(R.id.tvAdbDialogTitle).text = failure.title
        view.findViewById<TextView>(R.id.tvAdbDialogReason).text = failure.reason
        view.findViewById<TextView>(R.id.tvAdbDialogGuide).text =
            failure.guide.mapIndexed { index, line -> "${index + 1}. $line" }.joinToString("\n")
        val tvDetail = view.findViewById<TextView>(R.id.tvAdbDialogDetail)
        if (failure.technicalDetail.isBlank()) {
            tvDetail.visibility = View.GONE
        } else {
            tvDetail.text = failure.technicalDetail
        }

        val etHost = view.findViewById<EditText>(R.id.etAdbHost)
        val etPort = view.findViewById<EditText>(R.id.etAdbPort)
        etHost.setText(failure.endpoint.host)
        etPort.setText(failure.endpoint.port.toString())

        val dialog = AlertDialog.Builder(this, R.style.Theme_CarSplit_GlassDialog)
            .setView(view)
            .create()

        view.findViewById<TextView>(R.id.btnAdbRetry).setOnClickListener {
            val host = etHost.text.toString().trim().ifEmpty { AdbConnector.DEFAULT_HOST }
            val port = etPort.text.toString().trim().toIntOrNull() ?: AdbConnector.DEFAULT_PORT
            if (host.contains(' ') || host.contains('\n')) {
                Toast.makeText(this, "주소는 공백 없이 입력해 주세요.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (port !in 1..65535) {
                Toast.makeText(this, "포트는 1~65535 사이 숫자로 입력해 주세요.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            PresetStore.saveAdbEndpoint(this, host, port)
            dialog.dismiss()
            startAdbConnect()
        }
        view.findViewById<TextView>(R.id.btnAdbDialogClose).setOnClickListener {
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun refreshAccessibilityCard() {
        val adbVerified = PresetStore.isAdbVerified(this)
        val accessibilityOn = isAccessibilityOn()
        tvAdbBadge.visibility = if (adbVerified) View.VISIBLE else View.GONE
        tvAdbBadge.text = CompactStatusPolicy.ADB_BADGE
        updateSidebarAdbStatus(adbVerified)

        if (accessibilityOn) {
            tvAccessibilityStatus.text = CompactStatusPolicy.statusLabel(true)
            tvAccessibilityStatus.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            tvAccessibilityHint.text = "CarSplit 화면 나누기 서비스가 준비되었습니다."
            btnOpenAccessibility.text = CompactStatusPolicy.accessibilityButtonLabel(true)
            statusDotContainer.setBackgroundResource(R.drawable.bg_status_dot)
            statusDot.setBackgroundResource(R.drawable.dot_on)
        } else {
            tvAccessibilityStatus.text = CompactStatusPolicy.statusLabel(false)
            tvAccessibilityStatus.setTextColor(ContextCompat.getColor(this, R.color.warning))
            tvAccessibilityHint.text = if (adbVerified) {
                "『▶ 실행』을 누르면 저장된 ADB 키로 접근성 권한 없이 바로 2분할과 비율을 설정합니다."
            } else {
                "우측 『ADB 인증』을 누르면 차량 화면 팝업 한 번으로 ADB 인증을 마칠 수 있어요. ADB 인증 전에는 접근성 서비스로 ▶ 실행을 시도합니다."
            }
            btnOpenAccessibility.text = CompactStatusPolicy.accessibilityButtonLabel(false)
            statusDotContainer.setBackgroundResource(R.drawable.bg_status_dot_off)
            statusDot.setBackgroundResource(R.drawable.dot_off)
        }
        // 평소에는 1줄 바 유지, 접근성이 꺼졌거나 ADB 인증 대기 중일 때만 안내를 펼친다
        tvAccessibilityHint.visibility =
            if (CompactStatusPolicy.hintVisible(accessibilityOn, adbConnecting)) View.VISIBLE else View.GONE
        if (!adbConnecting) {
            btnAdbConnect.text = CompactStatusPolicy.adbButtonLabel(adbVerified, connecting = false)
        }
    }

    private fun renderPresets() {
        val presets = PresetStore.loadPresets(this)
        presetAdapter.submit(presets)
        tvEmptyPresets.visibility = if (presets.isEmpty()) View.VISIBLE else View.GONE
    }

    /** v1.4.6 — 3열 그리드 RecyclerView 어댑터 */
    private class PresetViewHolder(view: View) : RecyclerView.ViewHolder(view)

    private inner class PresetAdapter : RecyclerView.Adapter<PresetViewHolder>() {
        private var items: List<Preset> = emptyList()

        fun submit(newItems: List<Preset>) {
            items = newItems
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PresetViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_preset, parent, false)
            return PresetViewHolder(view)
        }

        override fun onBindViewHolder(holder: PresetViewHolder, position: Int) {
            bindPresetCard(holder.itemView, items[position])
        }
    }

    private fun bindPresetCard(item: View, preset: Preset) {
        val ivLeft = item.findViewById<ImageView>(R.id.ivLeftIcon)
        val ivRight = item.findViewById<ImageView>(R.id.ivRightIcon)
        val tvPresetName = item.findViewById<TextView>(R.id.tvPresetName)
        val tvAppNames = item.findViewById<TextView>(R.id.tvAppNames)
        val tvRatioBadge = item.findViewById<TextView>(R.id.tvRatioBadge)

        val leftLabel = bindCardIcon(preset.leftPackage, ivLeft)
        val rightLabel = bindCardIcon(preset.rightPackage, ivRight)
        val hasMissing = leftLabel == MISSING_LABEL || rightLabel == MISSING_LABEL

        tvPresetName.text = preset.name.ifBlank { leftLabel + " + " + rightLabel }
        tvAppNames.text = "$leftLabel · $rightLabel"
        tvAppNames.setTextColor(
            ContextCompat.getColor(
                this,
                if (hasMissing) R.color.warning else R.color.text_secondary
            )
        )

        tvRatioBadge.text = preset.badgeLabel()
        // v1.5.0 — 미디어 앱 지정 · 자동 재생 배지
        val tvMediaBadge = item.findViewById<TextView>(R.id.tvMediaBadge)
        val mediaBadge = MediaConfigPolicy.cardBadge(preset.mediaSlot, preset.shouldAutoPlayMedia)
        if (mediaBadge != null) {
            tvMediaBadge.text = mediaBadge
            tvMediaBadge.visibility = View.VISIBLE
        } else {
            tvMediaBadge.visibility = View.GONE
        }

        item.findViewById<TextView>(R.id.btnRun).setOnClickListener { runPreset(preset) }
        item.findViewById<TextView>(R.id.btnShortcut).setOnClickListener {
            pinShortcut(preset, ShortcutHelper.shortcutLineLabel(preset, leftLabel, rightLabel))
        }
        item.findViewById<TextView>(R.id.btnEdit).setOnClickListener {
            startActivity(
                Intent(this, PresetEditorActivity::class.java)
                    .putExtra(PresetEditorActivity.EXTRA_PRESET_ID, preset.id)
            )
        }
        item.findViewById<TextView>(R.id.btnDelete).setOnClickListener { confirmDelete(preset) }
    }

    /** v1.4.5 — 프리셋 카드 `바로가기`: 홈 화면에 바로가기 고정 요청 */
    private fun pinShortcut(preset: Preset, label: String) {
        val result = ShortcutHelper.requestPinShortcut(this, preset, label)
        val message = when (result) {
            ShortcutHelper.PinResult.Requested ->
                "홈 화면에 바로가기 추가 요청을 보냈습니다. 확인 창이 뜨면 『추가』를 눌러 주세요."
            ShortcutHelper.PinResult.AlreadyPinned -> "이미 홈 화면에 바로가기가 있습니다."
            ShortcutHelper.PinResult.Unsupported -> "이 런처에서는 홈 화면 바로가기를 지원하지 않습니다."
            ShortcutHelper.PinResult.Failed -> "바로가기를 추가하지 못했습니다."
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    /** 카드 아이콘을 바인딩하고 카드에 표시할 앱 이름을 돌려준다. */
    private fun bindCardIcon(packageName: String, icon: ImageView): String {
        return if (AppRepository.isInstalled(this, packageName)) {
            icon.setImageDrawable(
                AppRepository.appIcon(this, packageName)
                    ?: ContextCompat.getDrawable(this, R.drawable.ic_placeholder_app)
            )
            AppRepository.appLabel(this, packageName)
        } else {
            icon.setImageDrawable(ContextCompat.getDrawable(this, R.drawable.ic_missing_app))
            MISSING_LABEL
        }
    }

    private fun runPreset(preset: Preset) {
        val leftOk = AppRepository.isInstalled(this, preset.leftPackage)
        val rightOk = AppRepository.isInstalled(this, preset.rightPackage)
        if (!leftOk || !rightOk) {
            val missing = mutableListOf<String>()
            if (!leftOk) missing.add(AppRepository.appLabel(this, preset.leftPackage))
            if (!rightOk) missing.add(AppRepository.appLabel(this, preset.rightPackage))
            Toast.makeText(
                this,
                "설치되지 않은 앱: ${missing.joinToString(", ")}\n편집에서 설치된 앱으로 바꿔 주세요.",
                Toast.LENGTH_LONG
            ).show()
            startActivity(
                Intent(this, PresetEditorActivity::class.java)
                    .putExtra(PresetEditorActivity.EXTRA_PRESET_ID, preset.id)
            )
            return
        }

        if (runInProgress) return

        // v1.4.4 — ADB 인증 기록(또는 저장된 키)이 있으면
        // 접근성 권한 복구를 기다리거나 GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN 을 먼저 시도하지 않고
        // 바로 순수 ADB 분할 엔진(--windowingMode 3/4 폴링 + 고스트 트릭 + 비율 직접 제어)으로 실행한다.
        val endpoint = PresetStore.loadAdbEndpoint(this)
        if (AdbConnector.hasStoredKey(this) || PresetStore.isAdbVerified(this)) {
            runInProgress = true
            Toast.makeText(this, "ADB로 2분할 실행 중…", Toast.LENGTH_SHORT).show()
            Thread({
                val split = AdbConnector.executeSplitViaAdb(applicationContext, endpoint.host, endpoint.port, preset)
                if (split.ok) {
                    // v1.4.5 — 스위치 ON + ADB 인증 상태면 360 카메라 복귀 감시 시작
                    CameraRestoreService.armIfEnabled(applicationContext, preset)
                }
                runOnUiThread {
                    runInProgress = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (split.ok) {
                        Toast.makeText(this, "ADB로 2분할을 실행했습니다.", Toast.LENGTH_SHORT).show()
                    } else if (SplitScreenService.instance != null && SplitScreenService.requestSplit(this, preset)) {
                        Toast.makeText(this, "분할화면 실행 중…", Toast.LENGTH_SHORT).show()
                        scheduleMediaAutoPlay(preset)
                    } else {
                        launchFallbackWithoutAccessibility(preset)
                    }
                    refreshAccessibilityCard()
                }
            }, "carsplit-adb-split").start()
            return
        }

        // 접근성 서비스는 ADB 미인증 기기용 폴백으로만 유지한다
        if (SplitScreenService.instance != null && SplitScreenService.requestSplit(this, preset)) {
            Toast.makeText(this, "분할화면 실행 중…", Toast.LENGTH_SHORT).show()
            scheduleMediaAutoPlay(preset)
            return
        }
        if (SplitScreenService.isEnabled(this) && SplitScreenService.requestSplit(this, preset)) {
            Toast.makeText(this, "분할화면 실행 중…", Toast.LENGTH_SHORT).show()
            scheduleMediaAutoPlay(preset)
            return
        }
        launchFallbackWithoutAccessibility(preset)
    }

    /**
     * v1.5.0 — ADB 분할 엔진을 거치지 않는 실행 경로(접근성/폴백)에서도
     * 미디어 앱 자동 재생을 잠깐 기다렸다가 한 번 보낸다.
     * 저장된 ADB 키가 없거나 실패하면 조용히 넘어가 분할 실행에는 영향을 주지 않는다.
     */
    private fun scheduleMediaAutoPlay(preset: Preset) {
        if (!MediaConfigPolicy.shouldAutoPlay(preset.mediaSlot, preset.autoPlayMedia)) return
        if (!AdbConnector.hasStoredKey(this)) return
        val endpoint = PresetStore.loadAdbEndpoint(this)
        val appContext = applicationContext
        Thread({
            try {
                Thread.sleep(MediaConfigPolicy.settleDelayMs())
                val result = AdbConnector.executeShell(
                    appContext,
                    endpoint.host,
                    endpoint.port,
                    MediaConfigPolicy.mediaPlayCommand()
                )
                SplitDiagnostics.append(
                    appContext,
                    listOf(
                        "[media] autoplay " +
                            if (result.ok) "✓ slot=${preset.mediaSlot}"
                            else "✗ ${result.message.take(120)}"
                    )
                )
            } catch (_: Throwable) {
                // 자동 재생 실패는 분할 결과에 영향을 주지 않는다
            }
        }, "carsplit-media-autoplay").start()
    }

    /** 접근성 서비스가 바인딩되어 instance 가 생길 때까지 짧게 폴링한다 */
    private fun waitForServiceInstance(timeoutMs: Long): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (SplitScreenService.instance != null) return true
            try {
                Thread.sleep(SPLIT_POLL_INTERVAL_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        return SplitScreenService.instance != null
    }

    private fun launchFallbackWithoutAccessibility(preset: Preset) {
        val ok = FallbackSplitLauncher.launch(this, preset)
        val sizeNow = try {
            val p = android.graphics.Point()
            @Suppress("DEPRECATION")
            val wm = getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
            wm.defaultDisplay.getRealSize(p)
            "${p.x}x${p.y}"
        } catch (_: Exception) {
            "?"
        }
        SplitDiagnostics.save(
            this,
            "intent-fallback",
            listOf(
                "해상도: $sizeNow",
                "left=${preset.leftPackage} right=${preset.rightPackage} ratio=${preset.firstRatio}% vertical=${preset.vertical}",
                "결과: " + if (ok) "다중창 인텐트 실행 요청됨" else "실패"
            )
        )
        if (ok) {
            Toast.makeText(this, "접근성 없이 2분할 실행을 시도했습니다.", Toast.LENGTH_LONG).show()
            scheduleMediaAutoPlay(preset)
        } else {
            Toast.makeText(this, "앱을 실행할 수 없습니다. 설치 상태를 확인해 주세요.", Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmDelete(preset: Preset) {
        AlertDialog.Builder(this, R.style.Theme_CarSplit_GlassAlert)
            .setTitle("조합 삭제")
            .setMessage("'${preset.name}' 조합을 삭제할까요?")
            .setPositiveButton("삭제") { _, _ ->
                PresetStore.deletePreset(this, preset.id)
                // v1.4.5 — BYD 런처에 고정된 바로가기도 정리 요청 (try/catch)
                ShortcutHelper.cancelPinnedShortcutBroadcast(this, preset.id)
                Toast.makeText(this, "삭제했습니다.", Toast.LENGTH_SHORT).show()
                renderPresets()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    // ---------------------------------------------------------------------
    // v1.5.0 — 타이밍 설정: 대기 시간(ms) 항목 + 분할 관련 스위치 + 저장/기본값만
    // ---------------------------------------------------------------------
    private fun showTimingDialog() {
        val current = PresetStore.loadTiming(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_timing, null)
        val etSplit = view.findViewById<EditText>(R.id.etDelaySplit)
        val etSecond = view.findViewById<EditText>(R.id.etDelaySecond)
        val etDragWait = view.findViewById<EditText>(R.id.etDelayDrag)
        val etDragDuration = view.findViewById<EditText>(R.id.etDragDuration)
        val swAutoDrag = view.findViewById<MaterialSwitch>(R.id.swAutoDrag)
        val swCameraRestore = view.findViewById<MaterialSwitch>(R.id.swCameraRestore)

        etSplit.setText(current.delaySplitMs.toString())
        etSecond.setText(current.delaySecondAppMs.toString())
        etDragWait.setText(current.delayDragMs.toString())
        etDragDuration.setText(current.dragDurationMs.toString())
        swAutoDrag.isChecked = current.autoDragRatio
        swCameraRestore.isChecked = PresetStore.isCameraRestoreEnabled(this)

        val dialog = AlertDialog.Builder(this, R.style.Theme_CarSplit_GlassDialog)
            .setView(view)
            .setPositiveButton("저장", null)
            .setNegativeButton("취소", null)
            .setNeutralButton("기본값", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val split = etSplit.text.toString().trim().toIntOrNull()
                val second = etSecond.text.toString().trim().toIntOrNull()
                val dragWait = etDragWait.text.toString().trim().toIntOrNull()
                val dragDuration = etDragDuration.text.toString().trim().toIntOrNull()
                if (split == null || second == null || dragWait == null || dragDuration == null) {
                    Toast.makeText(this, "대기 시간은 숫자로 입력해 주세요.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val settings = TimingSettings(
                    delaySplitMs = TimingSettings.clampWait(split),
                    delaySecondAppMs = TimingSettings.clampWait(second),
                    delayDragMs = TimingSettings.clampWait(dragWait),
                    dragDurationMs = TimingSettings.clampDragDuration(dragDuration),
                    autoDragRatio = swAutoDrag.isChecked
                )
                PresetStore.saveTiming(this, settings)
                // v1.4.5 — 360 카메라 후 분할 자동 복귀 스위치 (끄면 감시 서비스 즉시 중지)
                val cameraRestore = swCameraRestore.isChecked
                PresetStore.setCameraRestoreEnabled(this, cameraRestore)
                if (!cameraRestore) {
                    CameraRestoreService.stop(this)
                }
                Toast.makeText(this, "타이밍 설정을 저장했습니다.", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val defaults = TimingSettings.defaults()
                etSplit.setText(defaults.delaySplitMs.toString())
                etSecond.setText(defaults.delaySecondAppMs.toString())
                etDragWait.setText(defaults.delayDragMs.toString())
                etDragDuration.setText(defaults.dragDurationMs.toString())
                swAutoDrag.isChecked = defaults.autoDragRatio
                swCameraRestore.isChecked = true
            }
        }
        dialog.show()
    }

    // ---------------------------------------------------------------------
    // v1.5.0 — 설정 다이얼로그 (타이밍 설정에서 분리)
    //   앱 업데이트(AppUpdater) · 오토스타트(AutoStartManager) · 마지막 실행 진단 로그
    // ---------------------------------------------------------------------
    private fun showSettingsDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)

        // -----------------------------------------------------------------
        // v1.4.7 — GitHub Releases 기반 앱 내 업데이트
        //   확인 → 새 버전 안내 → 다운로드(진행률) → SHA-256 대조 → 설치 화면 열기
        // -----------------------------------------------------------------
        val tvCurrentVersion = view.findViewById<TextView>(R.id.tvCurrentVersion)
        val etGithubToken = view.findViewById<EditText>(R.id.etGithubToken)
        val btnCheckUpdate = view.findViewById<TextView>(R.id.btnCheckUpdate)
        val tvUpdateStatus = view.findViewById<TextView>(R.id.tvUpdateStatus)
        val progressUpdate = view.findViewById<ProgressBar>(R.id.progressUpdate)
        val btnDownloadInstall = view.findViewById<TextView>(R.id.btnDownloadInstall)

        val statusSecondary = ContextCompat.getColor(this, R.color.text_secondary)
        val statusOk = ContextCompat.getColor(this, R.color.accent_green)
        val statusWarning = ContextCompat.getColor(this, R.color.warning)
        val statusDanger = ContextCompat.getColor(this, R.color.danger)

        tvCurrentVersion.text = "현재 v${BuildConfig.VERSION_NAME}"
        etGithubToken.setText(PresetStore.loadGithubToken(this))

        var latestRelease: AppUpdater.ReleaseInfo? = null
        var updateBusy = false

        fun setUpdateStatus(text: String, color: Int) {
            tvUpdateStatus.text = text
            tvUpdateStatus.setTextColor(color)
        }

        fun resetUpdateBusyUi() {
            updateBusy = false
            btnCheckUpdate.alpha = 1f
            btnDownloadInstall.alpha = 1f
        }

        btnCheckUpdate.setOnClickListener {
            if (updateBusy) return@setOnClickListener
            val token = etGithubToken.text.toString().trim()
            PresetStore.saveGithubToken(this, token)
            updateBusy = true
            latestRelease = null
            btnCheckUpdate.alpha = 0.55f
            btnDownloadInstall.visibility = View.GONE
            progressUpdate.visibility = View.GONE
            setUpdateStatus("최신 버전 확인 중…", statusSecondary)
            Thread({
                try {
                    val release = AppUpdater.fetchLatestRelease(token.ifBlank { null })
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        resetUpdateBusyUi()
                        if (AppUpdater.isNewer(release.tagName, BuildConfig.VERSION_NAME)) {
                            latestRelease = release
                            setUpdateStatus(
                                "새 버전 ${release.tagName} 을(를) 사용할 수 있습니다. (현재 v${BuildConfig.VERSION_NAME})\n${release.asset.name}",
                                statusOk
                            )
                            btnDownloadInstall.text = "업데이트 다운로드 및 설치 (${release.tagName})"
                            btnDownloadInstall.visibility = View.VISIBLE
                        } else {
                            setUpdateStatus("최신 버전(v${BuildConfig.VERSION_NAME})을 사용 중입니다.", statusOk)
                        }
                    }
                } catch (e: AppUpdater.UpdaterException) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        resetUpdateBusyUi()
                        setUpdateStatus(e.userMessage, statusWarning)
                    }
                }
            }, "carsplit-update-check").start()
        }

        btnDownloadInstall.setOnClickListener {
            val release = latestRelease ?: return@setOnClickListener
            if (updateBusy) return@setOnClickListener
            val token = etGithubToken.text.toString().trim()
            PresetStore.saveGithubToken(this, token)
            updateBusy = true
            btnDownloadInstall.alpha = 0.55f
            btnCheckUpdate.alpha = 0.55f
            progressUpdate.visibility = View.VISIBLE
            progressUpdate.progress = 0
            setUpdateStatus("다운로드 준비 중…", statusSecondary)
            val appContext = applicationContext
            Thread({
                try {
                    var lastPercent = -1
                    val file = AppUpdater.downloadApk(appContext, release, token.ifBlank { null }) { done, total ->
                        val percent = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else -1
                        if (percent != lastPercent) {
                            lastPercent = percent
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                progressUpdate.progress = percent.coerceAtLeast(0)
                                setUpdateStatus(
                                    if (percent >= 0) "다운로드 중… ${percent}%  (${done / 1024}KB / ${total / 1024}KB)"
                                    else "다운로드 중… ${done / 1024}KB",
                                    statusSecondary
                                )
                            }
                        }
                    }
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            progressUpdate.progress = 100
                            setUpdateStatus("SHA-256 검증 중…", statusSecondary)
                        }
                    }
                    val actual = AppUpdater.Sha256.ofFile(file)
                    when (val verify = AppUpdater.verify(release.sha256, actual)) {
                        is AppUpdater.VerifyResult.Verified -> {
                            val install = AppUpdater.installApk(appContext, file)
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                resetUpdateBusyUi()
                                when (install) {
                                    is AppUpdater.InstallResult.InstallerOpened ->
                                        setUpdateStatus("SHA-256 검증 완료 · 설치 화면에서 『설치』를 눌러 주세요.", statusOk)
                                    is AppUpdater.InstallResult.NeedUnknownSourcesPermission ->
                                        setUpdateStatus("『알 수 없는 앱 설치 허용』을 켠 뒤 다시 시도해 주세요. 설정 화면을 열었습니다.", statusWarning)
                                    is AppUpdater.InstallResult.Failed ->
                                        setUpdateStatus("설치 화면을 열지 못했습니다: ${install.reason}", statusDanger)
                                }
                            }
                        }
                        is AppUpdater.VerifyResult.Mismatch -> {
                            file.delete()
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                resetUpdateBusyUi()
                                progressUpdate.visibility = View.GONE
                                setUpdateStatus(
                                    "${AppUpdater.HASH_MISMATCH_MESSAGE}\n(릴리스 ${verify.expected}\n 파일 ${verify.actual})",
                                    statusDanger
                                )
                            }
                        }
                        AppUpdater.VerifyResult.MissingHash -> {
                            file.delete()
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                resetUpdateBusyUi()
                                progressUpdate.visibility = View.GONE
                                setUpdateStatus(AppUpdater.MISSING_HASH_MESSAGE, statusDanger)
                            }
                        }
                    }
                } catch (e: AppUpdater.UpdaterException) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        resetUpdateBusyUi()
                        progressUpdate.visibility = View.GONE
                        setUpdateStatus(e.userMessage, statusWarning)
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        resetUpdateBusyUi()
                        progressUpdate.visibility = View.GONE
                        setUpdateStatus("업데이트 처리 중 오류가 발생했습니다: ${e.message}", statusDanger)
                    }
                }
            }, "carsplit-update-download").start()
        }

        // -----------------------------------------------------------------
        // 마지막 실행 진단 로그 (v1.4.3, v1.4.8 오토스타트 진단 포함)
        // -----------------------------------------------------------------
        val tvDiagLog = view.findViewById<TextView>(R.id.tvDiagLog)
        val diagPreview = SplitDiagnostics.preview(this, 4)
        val hasAutoDiag = AutoStartManager.loadDiag(this).isNotBlank()
        val autoNote = if (hasAutoDiag) "· 오토스타트 진단 포함 · 탭하여 전체 복사" else ""
        tvDiagLog.text = when {
            diagPreview.isBlank() && !hasAutoDiag -> "마지막 실행 진단 로그가 없습니다."
            diagPreview.isBlank() -> autoNote
            autoNote.isBlank() -> diagPreview
            else -> diagPreview + "\n" + autoNote
        }
        tvDiagLog.setOnClickListener { copyDiagnosticLog() }

        // -----------------------------------------------------------------
        // v1.4.8 — 오토스타트 관리 카드
        // -----------------------------------------------------------------
        val tvAutoStartBadge = view.findViewById<TextView>(R.id.tvAutoStartBadge)
        val tvAutoStartStatus = view.findViewById<TextView>(R.id.tvAutoStartStatus)
        val tvAutoStartTip = view.findViewById<TextView>(R.id.tvAutoStartTip)
        val btnOpenBydAutostart = view.findViewById<TextView>(R.id.btnOpenBydAutostart)
        val btnRetryAutostart = view.findViewById<TextView>(R.id.btnRetryAutostart)

        fun renderAutoStartUi() {
            val state = AutoStartManager.currentState(this)
            tvAutoStartBadge.text = AutoStartManager.badgeText(state)
            when (state.badge) {
                AutoStartManager.Badge.AUTO_ALLOWED -> {
                    tvAutoStartBadge.setBackgroundResource(R.drawable.bg_status_chip)
                    tvAutoStartBadge.setTextColor(ContextCompat.getColor(this, R.color.accent_green))
                }
                AutoStartManager.Badge.VISITED -> {
                    tvAutoStartBadge.setBackgroundResource(R.drawable.bg_pill)
                    tvAutoStartBadge.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
                }
                AutoStartManager.Badge.NEEDS_CHECK -> {
                    tvAutoStartBadge.setBackgroundResource(R.drawable.bg_warning_chip)
                    tvAutoStartBadge.setTextColor(ContextCompat.getColor(this, R.color.warning))
                }
            }
            tvAutoStartStatus.text = AutoStartManager.statusText(state)
            val tip = AutoStartManager.tipText(state)
            tvAutoStartTip.text = tip ?: ""
            tvAutoStartTip.visibility = if (tip != null) View.VISIBLE else View.GONE
        }

        renderAutoStartUi()

        btnOpenBydAutostart.setOnClickListener {
            AutoStartManager.openBydAutoStartSettings(this)
            renderAutoStartUi()
        }
        btnRetryAutostart.setOnClickListener {
            if (autoStartRunning) return@setOnClickListener
            autoStartRunning = true
            Toast.makeText(this, "오토스타트 자동 해제를 다시 시도하는 중…", Toast.LENGTH_SHORT).show()
            Thread({
                val outcome = try {
                    AutoStartManager.attemptWithConnector(applicationContext)
                } catch (_: Throwable) {
                    null
                }
                AutoStartManager.markAttempted(applicationContext)
                runOnUiThread {
                    autoStartRunning = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    renderAutoStartUi()
                    val message = when {
                        outcome == null -> "오토스타트 재시도 중 오류가 발생했습니다."
                        outcome.bydAutoVerifiedThisRun -> "BYD 오토스타트 OFF(허용)를 자동으로 확인했습니다."
                        outcome.dozeVerifiedThisRun -> "Doze 예외는 확인됐지만 BYD 오토스타트는 자동 해제하지 못했습니다. 『오토스타트 설정 열기』에서 OFF(허용)로 바꿔 주세요."
                        else -> "오토스타트를 자동으로 해제하지 못했습니다. ADB 인증 상태를 확인하거나 『오토스타트 설정 열기』를 눌러 주세요."
                    }
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                }
            }, "carsplit-autostart-retry").start()
        }

        // 하단 버전·저장소 표기
        view.findViewById<TextView>(R.id.tvVersionFooter).text =
            "CarSplit v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE}) · Jonghoon88/Car-split"

        val dialog = AlertDialog.Builder(this, R.style.Theme_CarSplit_GlassDialog)
            .setView(view)
            .setPositiveButton("닫기", null)
            .create()
        dialog.setOnDismissListener {
            // 업데이트 확인을 누르지 않고 닫아도 입력해 둔 토큰은 저장해 둔다
            PresetStore.saveGithubToken(this, etGithubToken.text.toString().trim())
        }
        dialog.show()
    }

    /** 타이밍 설정 다이얼로그의 진단 로그를 탭했을 때 전체 로그를 클립보드로 복사한다 (v1.4.3, v1.4.8 오토스타트 진단 포함) */
    private fun copyDiagnosticLog() {
        val split = SplitDiagnostics.load(this)
        val autostart = AutoStartManager.loadDiag(this)
        val text = buildString {
            if (split.isNotBlank()) append(split)
            if (autostart.isNotBlank()) {
                if (isNotEmpty()) append("\n\n")
                append(autostart)
            }
        }
        if (text.isBlank()) {
            Toast.makeText(this, "저장된 진단 로그가 없습니다.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("CarSplit 진단 로그", text))
            Toast.makeText(this, "진단 로그를 복사했습니다.", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, "진단 로그를 복사하지 못했습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

}
