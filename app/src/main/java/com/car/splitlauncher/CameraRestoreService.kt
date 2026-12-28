package com.car.splitlauncher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v1.4.5 — 360 카메라(`com.byd.avc/`) 분할 자동 복귀 정책·순수 로직.
 * Android API에 의존하지 않아 JVM 단위 테스트로 검증한다.
 */
object CameraRestorePolicy {

    const val CAMERA_PACKAGE = "com.byd.avc"

    /** v1.5.2 — 타이밍 설정 메뉴 제거로 360 카메라 후 분할 자동 복귀는 항상 ON */
    const val ALWAYS_ON = true

    /** `scheduleWithFixedDelay(1500ms)` 감시 주기 */
    const val POLL_INTERVAL_MS = 1500L

    /** 카메라 종료 판정에 필요한 연속 비카메라 샘플 수 */
    const val NON_CAMERA_SAMPLES = 2

    /** 복귀 후 재감지 전 쿨다운 (5초) */
    const val COOLDOWN_MS = 5000L

    /** 분할 엔진 재실행 최대 시도 횟수 */
    const val MAX_RESTORE_ATTEMPTS = 3

    /** 재시도 전 대기: 1회 실패 후 1600ms, 2회 실패 후 2600ms */
    val RETRY_DELAYS_MS = longArrayOf(1600L, 2600L)

    /** 복귀 후 비율 verify → 실패 시 resize-docked-stack 재시도 간격 (ms) */
    val RATIO_VERIFY_DELAYS_MS = longArrayOf(800L, 1200L, 2500L, 5000L)

    const val CHANNEL_ID = "camera_restore"
    const val CHANNEL_NAME = "360 카메라 분할 복귀"
    const val NOTIFICATION_ID = 360

    /** NotificationManager.IMPORTANCE_LOW (2) */
    const val CHANNEL_IMPORTANCE = 2

    /** 최상단 액티비티 확인용 dumpsys grep 명령 */
    const val TOP_ACTIVITY_DUMP_COMMAND =
        "dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity|ResumedActivity'"

    private val TOP_PACKAGE = Regex("""\b([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)/""")

    /** dumpsys 결과에 `com.byd.avc/` 가 있으면 360 카메라가 최상단 */
    fun isCameraTop(dumpOutput: String?, cameraPackage: String = CAMERA_PACKAGE): Boolean =
        !dumpOutput.isNullOrBlank() && dumpOutput.contains("$cameraPackage/")

    /** dumpsys 의 ResumedActivity 줄에서 최상단 패키지 이름을 읽는다 (로그/진단용) */
    fun extractTopPackage(dumpOutput: String?): String? {
        if (dumpOutput.isNullOrBlank()) return null
        val line = dumpOutput.lineSequence().firstOrNull { it.isNotBlank() } ?: return null
        return TOP_PACKAGE.find(line)?.groupValues?.get(1)
    }

    /** 실패한 시도 횟수(1-based) 뒤에 기다릴 재시도 지연 */
    fun retryDelayMs(failedAttempt: Int): Long =
        RETRY_DELAYS_MS.getOrElse(failedAttempt - 1) { RETRY_DELAYS_MS.last() }

    /**
     * `am stack list` 출력으로 분할 상태가 살아 있는지 확인한다.
     * - split-screen-primary / split-screen-secondary 스택이 모두 있고
     * - 왼쪽·오른쪽 패키지가 출력에 모두 보이면 활성으로 본다.
     */
    fun isSplitActive(stackListOutput: String?, leftPackage: String, rightPackage: String): Boolean {
        if (stackListOutput.isNullOrBlank()) return false
        val lower = stackListOutput.lowercase(Locale.US)
        if (!lower.contains("split-screen-primary") || !lower.contains("split-screen-secondary")) return false
        return containsPackage(stackListOutput, leftPackage) && containsPackage(stackListOutput, rightPackage)
    }

    private fun containsPackage(output: String, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        if (output.contains("$packageName/")) return true
        val affinity = Regex("""\bA=(?:\d+:)?${Regex.escape(packageName)}(?=[\s/},]|$)""")
        return affinity.containsMatchIn(output)
    }
}

/**
 * v1.4.5 — 360 카메라 진입/종료 감지 상태 머신 (순수 Kotlin).
 *
 * - 카메라(`com.byd.avc/`)가 최상단이면 `splitWasActive = true` 기록
 * - 카메라가 내려가고 비카메라 샘플이 2회 연속이면서 5초 쿨다운이 지나면 `true` 를 돌려줘 복귀 시작
 * - 복귀가 끝나면 성공 여부를 기록하고 5초 쿨다운을 건다
 */
class CameraRestoreStateMachine(
    private val cooldownMs: Long = CameraRestorePolicy.COOLDOWN_MS,
    private val nonCameraSamplesToExit: Int = CameraRestorePolicy.NON_CAMERA_SAMPLES
) {
    var cameraVisible: Boolean = false
        private set
    var splitWasActive: Boolean = false
        private set
    var nonCameraSamples: Int = 0
        private set
    var cooldownUntil: Long = 0L
        private set

    /**
     * 1.5초 주기 샘플 하나를 반영한다.
     * @return true 이면 지금 분할 복귀를 시작해야 한다
     */
    fun onSample(isCameraTop: Boolean, now: Long): Boolean {
        if (isCameraTop) {
            cameraVisible = true
            splitWasActive = true
            nonCameraSamples = 0
            return false
        }
        if (!cameraVisible) return false
        nonCameraSamples++
        if (nonCameraSamples < nonCameraSamplesToExit) return false
        if (now < cooldownUntil) return false
        cameraVisible = false
        nonCameraSamples = 0
        return splitWasActive
    }

    /** 비율 재검증 대기 중 카메라가 다시 열린 경우 */
    fun onCameraReopened() {
        cameraVisible = true
        splitWasActive = true
        nonCameraSamples = 0
    }

    /** 복귀 시도(성공/실패) 종료 — 5초 쿨다운을 걸고 상태를 갱신한다 */
    fun onRestoreFinished(success: Boolean, now: Long) {
        cooldownUntil = now + cooldownMs
        splitWasActive = success
    }
}

/**
 * v1.4.5 — 360 카메라 분할 복귀 포그라운드 서비스.
 *
 * 분할 실행 직후 [`arm`]/[`armIfEnabled`] 로 시작되어 1.5초마다 최상단 액티비티를 확인한다.
 * - `com.byd.avc/`(360 카메라)가 앞에 오면 분할이 깨졌다고 보고 기록
 * - 카메라가 종료되면(비카메라 2샘플 연속, 5초 쿨다운) 마지막 실행한 프리셋으로
 *   v1.4.4 순수 ADB 분할 엔진(`AdbConnector.executeSplitViaAdb`)을 최대 3회 재실행
 *   (재시도 전 1600ms / 2600ms 대기)
 * - 성공 후 비율을 verify 하고 실패하면 `am stack resize-docked-stack` 로 재적용
 *   (800 / 1200 / 2500 / 5000ms 간격)
 * - v1.5.2부터 타이밍 설정 메뉴가 없어져 `360 카메라 후 분할 자동 복귀`는 항상 ON이다
 *   (`PresetStore.isCameraRestoreEnabled` 가 `ALWAYS_ON` 을 돌려준다)
 *
 * 알림: 채널 `camera_restore`, id `360`, 이름 `360 카메라 분할 복귀`.
 */
class CameraRestoreService : Service() {

    private val polling = AtomicBoolean(false)
    private val machine = CameraRestoreStateMachine()
    private var scheduler: ScheduledExecutorService? = null

    @Volatile
    private var restoring = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(CameraRestorePolicy.NOTIFICATION_ID, buildNotification())
        val exec = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "carsplit-camera-restore").apply { isDaemon = true }
        }
        scheduler = exec
        exec.scheduleWithFixedDelay(
            { poll() },
            0L,
            CameraRestorePolicy.POLL_INTERVAL_MS,
            TimeUnit.MILLISECONDS
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!PresetStore.isCameraRestoreEnabled(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scheduler?.shutdownNow()
        scheduler = null
        super.onDestroy()
    }

    private fun poll() {
        // 스위치가 꺼졌으면 즉시 서비스 중지
        if (!PresetStore.isCameraRestoreEnabled(this)) {
            stopSelf()
            return
        }
        if (restoring) return
        if (!polling.compareAndSet(false, true)) return
        try {
            if (!PresetStore.isCameraRestoreArmed(this)) {
                stopSelf()
                return
            }
            val endpoint = PresetStore.loadAdbEndpoint(this)
            val top = AdbConnector.executeShell(
                applicationContext,
                endpoint.host,
                endpoint.port,
                CameraRestorePolicy.TOP_ACTIVITY_DUMP_COMMAND
            )
            if (top.exitCode < 0) return // ADB 연결 문제 — 다음 주기에 다시 시도
            val isCamera = CameraRestorePolicy.isCameraTop(top.output)
            val now = SystemClock.elapsedRealtime()
            if (top.output.isNotBlank()) {
                val topPackage = CameraRestorePolicy.extractTopPackage(top.output)
                if (topPackage != null && isCamera && !machine.cameraVisible) {
                    Log.i(TAG, "360 카메라 감지 top=$topPackage")
                }
            }
            if (machine.onSample(isCamera, now)) {
                restore(endpoint)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "카메라 복귀 감시 중 오류", e)
        } finally {
            polling.set(false)
        }
    }

    private fun restore(endpoint: AdbConnector.Endpoint) {
        restoring = true
        val app = applicationContext
        val preset = PresetStore.loadCameraRestorePreset(this)
        if (preset == null) {
            machine.onRestoreFinished(false, SystemClock.elapsedRealtime())
            restoring = false
            return
        }
        val log = mutableListOf<String>()
        var success = false
        try {
            for (attempt in 1..CameraRestorePolicy.MAX_RESTORE_ATTEMPTS) {
                if (!isEnabledNow()) break
                log.add("attempt=$attempt stage=before")
                val outcome = AdbConnector.executeSplitViaAdb(app, endpoint.host, endpoint.port, preset)
                log.add("attempt=$attempt engine=${outcome.ok}")
                // v1.5.2 — 엔진이 이미 분할 모드 전환을 폴링했으므로 안정화 여유만 짧게 둔다 (900 → 250ms)
                if (!sleepIfEnabled(250L)) break
                val active = outcome.ok || isSplitActive(endpoint, preset)
                log.add("attempt=$attempt splitActive=$active")
                if (active) {
                    verifyAndRetryRatio(endpoint, preset, log)
                    success = true
                    break
                }
                if (attempt < CameraRestorePolicy.MAX_RESTORE_ATTEMPTS) {
                    val delay = CameraRestorePolicy.retryDelayMs(attempt)
                    log.add("retry next=${attempt + 1} delay=$delay")
                    if (!sleepIfEnabled(delay)) break
                }
            }
        } catch (e: Throwable) {
            log.add("error=${e::class.java.simpleName}: ${e.message?.take(120)}")
            Log.w(TAG, "카메라 복귀 실행 중 오류", e)
        } finally {
            machine.onRestoreFinished(success, SystemClock.elapsedRealtime())
            restoring = false
            log.add("restore complete success=$success")
            Log.i(TAG, "카메라 복귀 결과\n" + log.joinToString("\n"))
            SplitDiagnostics.append(app, log.map { "[camera-restore] $it" })
        }
    }

    private fun isSplitActive(endpoint: AdbConnector.Endpoint, preset: Preset): Boolean {
        val out = AdbConnector.executeShell(
            applicationContext,
            endpoint.host,
            endpoint.port,
            SplitCommands.AM_STACK_LIST
        )
        return CameraRestorePolicy.isSplitActive(out.output, preset.leftPackage, preset.rightPackage)
    }

    /**
     * 복귀 성공 후 비율 검증: 즉시 verify → 실패 시 resize-docked-stack →
     * 800/1200/2500/5000ms 간격으로 verify → 실패 시 resize-docked-stack 재적용.
     * 대기 중 카메라가 다시 열리면 중단한다.
     */
    private fun verifyAndRetryRatio(
        endpoint: AdbConnector.Endpoint,
        preset: Preset,
        log: MutableList<String>
    ) {
        val percent = preset.firstRatio
        if (!PresetStore.loadTiming(this).autoDragRatio) {
            log.add("ratio auto-drag off — verify skipped")
            return
        }

        fun sh(command: String): AdbConnector.ShellOutcome =
            AdbConnector.executeShell(applicationContext, endpoint.host, endpoint.port, command)

        fun verify(): SplitCommands.RatioCheck {
            val pair = SplitCommands.parseStackBounds(sh(SplitCommands.AM_STACK_LIST).output)
            return SplitCommands.verifyRatio(pair.primary, pair.secondary, percent)
        }

        fun applyRatio(): Boolean {
            val pair = SplitCommands.parseStackBounds(sh(SplitCommands.AM_STACK_LIST).output)
            val plan = SplitCommands.planRatio(pair.primary, pair.secondary, percent) ?: return false
            return sh(SplitCommands.resizeDockedStack(plan.target)).ok
        }

        fun cameraReopened(): Boolean =
            CameraRestorePolicy.isCameraTop(sh(CameraRestorePolicy.TOP_ACTIVITY_DUMP_COMMAND).output)

        val immediate = verify()
        log.add("ratio immediate ok=${immediate.ok} expected=${immediate.expectedPercent} actual=${immediate.actualPercent}")
        if (!immediate.ok) {
            val applied = applyRatio()
            val after = verify()
            log.add("ratio immediate resize=$applied after=${after.ok} actual=${after.actualPercent}")
        }

        var elapsed = 0L
        for (delay in CameraRestorePolicy.RATIO_VERIFY_DELAYS_MS) {
            if (!sleepIfEnabled(delay)) return
            elapsed += delay
            if (cameraReopened()) {
                machine.onCameraReopened()
                log.add("ratio retry aborted=camera reopened delay=$elapsed")
                return
            }
            val check = verify()
            if (check.ok) {
                log.add("ratio delay=$elapsed verify=true actual=${check.actualPercent}")
            } else {
                val applied = applyRatio()
                val after = verify()
                log.add("ratio delay=$elapsed verify=false resize=$applied after=${after.ok} actual=${after.actualPercent}")
            }
        }
        val finalCheck = verify()
        log.add("ratio final ok=${finalCheck.ok} actual=${finalCheck.actualPercent}")
    }

    private fun isEnabledNow(): Boolean = PresetStore.isCameraRestoreEnabled(this)

    /** ms 대기 후 스위치가 꺼졌거나 서비스가 중지(인터럽트)됐으면 false */
    private fun sleepIfEnabled(ms: Long): Boolean {
        if (ms <= 0L) return isEnabledNow()
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return false
        }
        return isEnabledNow() && !Thread.currentThread().isInterrupted
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CameraRestorePolicy.CHANNEL_ID,
            CameraRestorePolicy.CHANNEL_NAME,
            CameraRestorePolicy.CHANNEL_IMPORTANCE
        ).apply { setShowBadge(false) }
        nm.createNotificationChannel(channel)
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CameraRestorePolicy.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(CameraRestorePolicy.CHANNEL_NAME)
            .setContentText("360 카메라가 닫히면 마지막 분할과 비율을 자동으로 복원합니다.")
            .setOngoing(true)
            .setShowWhen(false)
            .setContentIntent(contentIntent)
            .build()
    }

    companion object {
        private const val TAG = "CameraRestore"

        /** 스위치가 ON이고 ADB 가 인증된 상태(저장 키 또는 인증 기록)면 감시 서비스를 시작한다 */
        fun armIfEnabled(context: Context, preset: Preset) {
            val app = context.applicationContext
            if (!PresetStore.isCameraRestoreEnabled(app)) return
            if (!(AdbConnector.hasStoredKey(app) || PresetStore.isAdbVerified(app))) return
            arm(app, preset)
        }

        fun arm(context: Context, preset: Preset) {
            val app = context.applicationContext
            PresetStore.armCameraRestore(app, preset)
            try {
                app.startForegroundService(Intent(app, CameraRestoreService::class.java))
            } catch (e: Throwable) {
                Log.w(TAG, "카메라 복귀 감시 서비스를 시작하지 못했습니다", e)
            }
        }

        /** 스위치 OFF/중지 요청 시 감시 상태를 해제하고 서비스를 멈춘다 */
        fun stop(context: Context) {
            val app = context.applicationContext
            PresetStore.disarmCameraRestore(app)
            try {
                app.stopService(Intent(app, CameraRestoreService::class.java))
            } catch (e: Throwable) {
                Log.w(TAG, "카메라 복귀 감시 서비스를 중지하지 못했습니다", e)
            }
        }
    }
}
