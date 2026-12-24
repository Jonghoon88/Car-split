package com.car.splitlauncher

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v1.4.5 — 홈 화면(바탕화면) 바로가기 진입점.
 *
 * 런처 바로가기나 외부 `com.car.splitlauncher.RUN_PROFILE` 인텐트
 * (extra `preset_id` 또는 data URI `carsplit://preset/<id>`)로 실행되면,
 * 메인 화면을 띄우지 않고 v1.4.4 순수 ADB 분할 엔진(`AdbConnector.executeSplitViaAdb`)으로
 * 곧바로 2분할을 실행한 뒤 스스로 `finish()` 한다.
 *
 * - 투명 테마(`@android:style/Theme.Translucent.NoTitleBar`) + `excludeFromRecents=true`,
 *   `launchMode=singleTask`, `taskAffinity=com.car.splitlauncher.profile_run` 라 최근 앱에 남지 않는다.
 * - ADB 미인증(저장된 키 없음 + 인증 기록 없음)이면 메인 화면 안내로 이동한다.
 */
class QuickSplitActivity : Activity() {

    private val running = AtomicBoolean(false)
    private val handler = Handler(Looper.getMainLooper())
    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 투명 테마라 화면을 그리지 않는다 — 바로 분할 엔진을 실행하고 finish 한다.
    }

    override fun onResume() {
        super.onResume()
        if (!handled) {
            handled = true
            runRequestedPreset(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!running.get()) {
            handled = true
            runRequestedPreset(intent)
        }
    }

    private fun runRequestedPreset(intent: Intent?) {
        if (intent == null) {
            finishQuietly()
            return
        }
        val presetId = ShortcutHelper.parsePresetId(
            intent.getStringExtra(ShortcutHelper.EXTRA_PRESET_ID),
            intent.dataString
        )
        val preset = presetId?.let { PresetStore.findPreset(this, it) }
        if (preset == null) {
            toast("바로가기에 연결된 조합을 찾을 수 없습니다.")
            finishQuietly()
            return
        }

        // ADB 미인증 → 메인 화면 안내로 이동
        if (!(AdbConnector.hasStoredKey(this) || PresetStore.isAdbVerified(this))) {
            toast("ADB 인증이 필요합니다. 메인 화면에서 『ADB 연결 및 인증』을 눌러 주세요.", long = true)
            openMainGuide()
            finishQuietly()
            return
        }

        if (!AppRepository.isInstalled(this, preset.leftPackage) ||
            !AppRepository.isInstalled(this, preset.rightPackage)
        ) {
            toast("설치되지 않은 앱이 있어 조합을 실행할 수 없습니다.", long = true)
            finishQuietly()
            return
        }

        if (!running.compareAndSet(false, true)) return
        val app = applicationContext
        Thread({
            val endpoint = PresetStore.loadAdbEndpoint(app)
            val outcome = AdbConnector.executeSplitViaAdb(app, endpoint.host, endpoint.port, preset)
            if (outcome.ok) {
                CameraRestoreService.armIfEnabled(app, preset)
            }
            handler.post {
                running.set(false)
                if (isFinishing || isDestroyed) return@post
                if (outcome.ok) {
                    toast("분할화면을 실행했습니다.")
                } else {
                    toast("분할화면 실행에 실패했습니다. CarSplit의 『타이밍 설정』에서 진단 로그를 확인해 주세요.", long = true)
                }
                finishQuietly()
            }
        }, "carsplit-quick-split").start()
    }

    private fun openMainGuide() {
        try {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        } catch (_: Throwable) {
            // 메인 화면을 열지 못해도 바로가기는 조용히 종료한다
        }
    }

    private fun finishQuietly() {
        if (isFinishing) return
        finish()
        try {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        } catch (_: Throwable) {
            // 전환 효과 생략 실패는 무시
        }
    }

    private fun toast(text: String, long: Boolean = false) {
        try {
            Toast.makeText(this, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
            // 토스트 실패는 무시
        }
    }
}
