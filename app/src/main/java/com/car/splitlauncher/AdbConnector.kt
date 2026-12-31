package com.car.splitlauncher

import android.content.Context
import android.graphics.Point
import android.util.Log
import android.view.WindowManager
import dadb.AdbAuthException
import dadb.AdbConnectException
import dadb.AdbKeyPair
import dadb.AdbStreamOpenException
import dadb.AdbTimeoutException
import dadb.Dadb
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 앱에 내장한 ADB 클라이언트(오픈소스 `dev.mobile:dadb` 기반)로 차량 헤드유닛 자기 자신
 * (기본 127.0.0.1:5555)의 adbd에 접속해 RSA 키 인증을 마치고, 인증되면 곧바로
 * 접근성 서비스(`SplitScreenService`)를 켜는 도우미.
 *
 * - RSA 키 페어는 `filesDir/adbkey`, `filesDir/adbkey.pub`에 영구 저장한다.
 *   그래서 차량 화면의 "USB 디버깅을 허용하시겠습니까?" 팝업에서 "항상 허용"을 한 번 누르면
 *   다음부터는 팝업 없이 저장된 키로 바로 인증된다.
 * - 인증 직후 실행하는 명령:
 *     settings put secure enabled_accessibility_services <기존 목록에 ':'로 이어붙임>
 *     settings put secure accessibility_enabled 1
 */
object AdbConnector {

    private const val TAG = "AdbConnector"

    const val DEFAULT_HOST = "127.0.0.1"
    const val DEFAULT_PORT = 5555

    /** 차량 2분할 접근성 서비스 컴포넌트 (settings 명령에 쓰는 형식) */
    const val ACCESSIBILITY_COMPONENT =
        "com.car.splitlauncher/com.car.splitlauncher.SplitScreenService"

    /** PC에서 직접 실행할 때 쓰는 명령 미리보기 (ADB_COMMAND와 동일) */
    const val PC_ADB_COMMAND =
        "adb shell settings put secure enabled_accessibility_services $ACCESSIBILITY_COMPONENT && adb shell settings put secure accessibility_enabled 1"

    private const val CONNECT_TIMEOUT_MS = 4500

    /** 차량 화면의 "허용" 팝업에 응답할 때까지 기다려 주는 시간 */
    private const val READ_TIMEOUT_MS = 90_000

    private const val KEY_PRIVATE = "adbkey"
    private const val KEY_PUBLIC = "adbkey.pub"

    /** `▶ 실행` 직전 조용한 재연결(팝업 대기 없음)에 쓰는 짧은 타임아웃 */
    private const val QUICK_CONNECT_TIMEOUT_MS = 2500
    private const val QUICK_SOCKET_TIMEOUT_MS = 5000

    /** 첫 허용 직후 읽기 타임아웃이 났을 때 자동 재시도까지 기다리는 시간 (v1.5.2: 1s → 0.5s) */
    private const val RETRY_DELAY_MS = 500L

    /** 이미 등록된 서비스를 잠깐 뺐다가 다시 넣을 때의 간격 (재바인딩 유도) */
    private const val REBIND_GAP_MS = 250L

    /** ADB 명령으로 접근성을 켠 직후, 시스템 설정 반영이 화면에 늦게 보일 수 있어 잠깐 유지하는 유예 시간 */
    private const val JUST_ENABLED_WINDOW_MS = 8_000L

    // ---------------------------------------------------------------------
    // v1.4.4 — BydAutoSplit 1.2.0 순수 ADB 분할 엔진용 연결 캐시 상수
    // ---------------------------------------------------------------------

    /** 캐시 연결 수립(핸드셰이크 + echo ok 프로브)에 허용하는 최대 시간 */
    private const val CACHED_CONNECT_TIMEOUT_MS = 2500

    /** 캐시 연결의 소켓 읽기 타임아웃 (무한 대기 방지) */
    private const val CACHED_SOCKET_TIMEOUT_MS = 15_000

    /** isPortOpen() TCP 프로브 타임아웃 */
    private const val PORT_PROBE_TIMEOUT_MS = 400

    /** executeShell() 한 번 호출(재시도 포함)의 전체 대기 한도 */
    private const val SHELL_CALL_TIMEOUT_MS = 30_000L

    private const val ADB_THREAD_NAME = "carsplit-adb"

    @Volatile
    private var lastAccessibilityEnabledAt = 0L

    data class Endpoint(val host: String, val port: Int) {
        fun display(): String = "$host:$port"
    }

    sealed class Result {
        data class Success(
            val endpoint: Endpoint,
            val previousServices: String?,
            val mergedServices: String
        ) : Result()

        data class Failure(
            val endpoint: Endpoint,
            val title: String,
            val reason: String,
            val guide: List<String>,
            val technicalDetail: String,
            /** 허용 팝업 직후 핸드셰이크 읽기 타임아웃이라 자동 재시도 대상이었는지 */
            val readTimedOut: Boolean = false
        ) : Result()
    }

    /** `▶ 실행` 직전에 쓰는 조용한(팝업 없는) 접근성 복구 결과 */
    sealed class QuietResult {
        /** 접근성 서비스를 켰(거나 다시 등록했)다. rebound=true 이면 이미 목록에 있어 제거→재등록으로 재바인딩을 유도한 경우 */
        data class Enabled(
            val endpoint: Endpoint,
            val rebound: Boolean,
            val mergedServices: String
        ) : QuietResult()

        /** 저장된 키가 없어 조용한 복구를 건너뜀 */
        data class Skipped(val reason: String) : QuietResult()

        data class Failed(val endpoint: Endpoint, val detail: String) : QuietResult()
    }

    /** ADB 셸로 직접 2분할을 실행한 결과 */
    data class SplitOutcome(
        val ok: Boolean,
        val endpoint: Endpoint,
        val strategy: String,
        val steps: List<String>
    )

    /** 방금 ADB 명령으로 접근성 서비스를 켰다고 표시 (MainActivity 상태 배지가 즉시 바뀌도록) */
    fun markAccessibilityEnabled() {
        lastAccessibilityEnabledAt = System.currentTimeMillis()
    }

    fun isRecentlyEnabled(now: Long = System.currentTimeMillis()): Boolean {
        val at = lastAccessibilityEnabledAt
        if (at == 0L) return false
        return now - at in 0 until JUST_ENABLED_WINDOW_MS
    }

    /**
     * 차량 ADB(host:port)에 연결·인증하고 접근성 서비스를 켠다.
     * 블로킹 호출이므로 작업 스레드에서 불러야 한다. (차량 허용 팝업을 기다리는 동안 최대 ~90초)
     */
    fun connectAndEnable(context: Context, host: String, port: Int): Result {
        val endpoint = Endpoint(host, port)
        val app = context.applicationContext

        val keyPair = try {
            loadOrCreateKeyPair(app)
        } catch (e: Exception) {
            Log.w(TAG, "ADB 키를 준비하지 못했습니다", e)
            return failure(
                endpoint,
                title = "ADB 키를 만들지 못했어요",
                reason = "앱 내부에 저장할 RSA 키를 생성하지 못했습니다. 앱을 다시 실행한 뒤 시도해 주세요.",
                guide = listOf("그래도 안 되면 기기의 저장 공간을 확인한 뒤 다시 시도해 주세요."),
                detail = technicalDetail(e)
            )
        }

        // 1) 차량 화면의 "USB 디버깅을 허용하시겠습니까?" 팝업을 기다리는 정상 시도
        val first = enableOnce(endpoint, keyPair, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS)
        if (first !is Result.Failure || !first.readTimedOut) return first

        // 2) DiLink 등에서 "허용" 직후 첫 핸드셰이크 읽기가 타임아웃되는 경우가 있어,
        //    0.5초 뒤 짧은 타임아웃으로 한 번 더 접속해 이미 키가 승인됐는지 확인한다.
        Log.i(TAG, "첫 인증 시도가 읽기 타임아웃 → 0.5초 뒤 짧은 타임아웃으로 자동 재시도")
        sleepQuietly(RETRY_DELAY_MS)
        val second = enableOnce(endpoint, keyPair, QUICK_CONNECT_TIMEOUT_MS, QUICK_SOCKET_TIMEOUT_MS)
        if (second is Result.Success) return second
        Log.i(TAG, "자동 재시도도 실패 → 첫 번째 실패 안내를 그대로 표시")
        return first
    }

    /**
     * 실제 연결·명령 실행 1회 시도.
     * 블로킹 호출이므로 작업 스레드에서 불러야 한다. (긴 타임아웃이면 차량 허용 팝업을 기다리는 동안 최대 ~90초)
     */
    private fun enableOnce(
        endpoint: Endpoint,
        keyPair: AdbKeyPair,
        connectTimeoutMs: Int,
        socketTimeoutMs: Int
    ): Result {
        var dadb: Dadb? = null
        try {
            dadb = Dadb.create(
                host = endpoint.host,
                port = endpoint.port,
                keyPair = keyPair,
                connectTimeout = connectTimeoutMs,
                socketTimeout = socketTimeoutMs
            )

            // 1) 현재 접근성 서비스 목록 읽기
            //    (이 첫 명령을 보내는 순간 TCP 연결 → AUTH → CNXN 인증이 진행된다.
            //     키가 처음이면 차량 화면에 "USB 디버깅을 허용하시겠습니까?" 팝업이 뜨고,
            //     사용자가 "항상 허용"을 누르면 그대로 CNXN이 와서 인증이 끝난다.)
            val before = runShell(dadb, "settings get secure enabled_accessibility_services")
            if (before.exitCode != 0) {
                return failure(
                    endpoint,
                    title = "ADB 인증은 됐지만 명령을 실행하지 못했어요",
                    reason = "차량이 ADB 셸 명령을 거부했습니다. (exit ${before.exitCode})",
                    guide = listOf(
                        "차량 개발자 옵션에서 USB 디버깅이 켜져 있는지 확인한 뒤 다시 시도해 주세요.",
                        "계속 거부되면 안내 다이얼로그의 PC용 ADB 명령어를 사용해 주세요."
                    ),
                    detail = shellDetail("settings get", before)
                )
            }
            val previousServices = before.output.trim().takeUnless { it.isEmpty() || it == "null" }
            val mergedServices = mergeServices(previousServices, ACCESSIBILITY_COMPONENT)

            // 2) 기존 다른 접근성 서비스는 ':'로 이어붙여 보존하면서 우리 서비스를 추가
            val putServices = runShell(
                dadb,
                "settings put secure enabled_accessibility_services ${shellQuote(mergedServices)}"
            )
            if (putServices.exitCode != 0) {
                return failure(
                    endpoint,
                    title = "ADB 인증은 됐지만 접근성 설정을 바꾸지 못했어요",
                    reason = "차량이 접근성 서비스 목록 변경을 거부했습니다. (exit ${putServices.exitCode})",
                    guide = listOf(
                        "다시 연결을 눌러 한 번 더 시도해 주세요.",
                        "계속 실패하면 안내 다이얼로그의 PC용 ADB 명령어를 사용해 주세요."
                    ),
                    detail = shellDetail("settings put enabled_accessibility_services", putServices)
                )
            }

            // 3) 접근성 마스터 스위치 켜기
            val putEnabled = runShell(dadb, "settings put secure accessibility_enabled 1")
            if (putEnabled.exitCode != 0) {
                return failure(
                    endpoint,
                    title = "ADB 인증은 됐지만 접근성 스위치를 켜지 못했어요",
                    reason = "차량이 accessibility_enabled 변경을 거부했습니다. (exit ${putEnabled.exitCode})",
                    guide = listOf(
                        "다시 연결을 눌러 한 번 더 시도해 주세요.",
                        "계속 실패하면 안내 다이얼로그의 PC용 ADB 명령어를 사용해 주세요."
                    ),
                    detail = shellDetail("settings put accessibility_enabled", putEnabled)
                )
            }

            // 4) 실제로 반영됐는지 되읽어 확인
            val after = runShell(dadb, "settings get secure enabled_accessibility_services")
            val master = runShell(dadb, "settings get secure accessibility_enabled")
            val reflected = after.exitCode == 0 && serviceListContains(after.output, ACCESSIBILITY_COMPONENT)
            val masterOn = master.output.trim() == "1"
            if (!reflected || !masterOn) {
                return failure(
                    endpoint,
                    title = "접근성 설정이 반영되지 않았어요",
                    reason = if (!reflected) {
                        "명령은 전달됐지만 차량 설정에 'CarSplit 화면 나누기' 서비스가 아직 보이지 않습니다."
                    } else {
                        "서비스는 추가됐지만 접근성 스위치(accessibility_enabled)가 켜진 상태로 읽히지 않습니다."
                    },
                    guide = listOf(
                        "다시 연결을 눌러 한 번 더 시도해 주세요.",
                        "차량 개발자 옵션의 USB 디버깅 상태를 확인해 주세요."
                    ),
                    detail = "enabled_accessibility_services=${after.output.trim()} / accessibility_enabled=${master.output.trim()}"
                )
            }

            markAccessibilityEnabled()
            return Result.Success(endpoint, previousServices, mergedServices)
        } catch (e: Throwable) {
            return classifyFailure(endpoint, e)
        } finally {
            try {
                dadb?.close()
            } catch (_: Throwable) {
                // 연결 정리는 조용히
            }
        }
    }

    // ---------------------------------------------------------------------
    // v1.4.2 — 빠른 재연결 & 조용한 접근성 복구 (팝업 대기 없음)
    // ---------------------------------------------------------------------

    /** 저장된 ADB RSA 키(adbkey + adbkey.pub)가 있는지 — 있으면 조용한 재연결을 시도할 수 있다 */
    fun hasStoredKey(context: Context): Boolean {
        val dir = context.applicationContext.filesDir
        return isUsable(File(dir, KEY_PRIVATE)) && isUsable(File(dir, KEY_PUBLIC))
    }

    /**
     * `▶ 실행` 직전에 호출: 접근성이 꺼져 있거나(바인딩이 끊겼거나) 있으면,
     * 90초짜리 허용 팝업 대기 없이 짧은 타임아웃(connect 2.5s / socket 5s)으로 127.0.0.1:5555 에
     * 다시 접속해 접근성 설정을 조용히 다시 켠다.
     *
     * - 저장된 키가 이미 승인돼 있으면 차량 화면 팝업 없이 바로 인증된다.
     * - enabled_accessibility_services 에 우리 서비스가 이미 들어 있는데도 시스템이 바인딩을 끊은 경우
     *   (DiLink가 흔히 이렇게 함)에는 우리 서비스만 잠깐 빼고 다시 넣어 재바인딩을 유도한다.
     *
     * 블로킹 호출(최대 수 초)이므로 작업 스레드에서 불러야 한다.
     */
    fun ensureEnabledQuietly(context: Context, host: String, port: Int): QuietResult {
        val endpoint = Endpoint(host, port)
        val app = context.applicationContext
        if (!hasStoredKey(app)) {
            return QuietResult.Skipped("저장된 ADB 키가 없습니다")
        }
        val keyPair = try {
            loadOrCreateKeyPair(app)
        } catch (e: Exception) {
            Log.w(TAG, "조용한 복구용 ADB 키를 읽지 못했습니다", e)
            return QuietResult.Failed(endpoint, "키 준비 실패: ${technicalDetail(e)}")
        }

        var dadb: Dadb? = null
        try {
            dadb = Dadb.create(
                host = endpoint.host,
                port = endpoint.port,
                keyPair = keyPair,
                connectTimeout = QUICK_CONNECT_TIMEOUT_MS,
                socketTimeout = QUICK_SOCKET_TIMEOUT_MS
            )

            val before = runShell(dadb, "settings get secure enabled_accessibility_services")
            if (before.exitCode != 0) {
                return QuietResult.Failed(endpoint, shellDetail("settings get enabled_accessibility_services", before))
            }
            val currentList = before.output.trim().takeUnless { it.isEmpty() || it == "null" }.orEmpty()
            val alreadyListed = serviceListContains(currentList, ACCESSIBILITY_COMPONENT)

            val merged: String
            val rebound: Boolean
            if (alreadyListed) {
                // 목록에는 있는데 시스템이 바인딩을 끊은 상태 → 우리 서비스만 뺐다가 다시 넣는다
                val others = removeService(currentList, ACCESSIBILITY_COMPONENT)
                val removed = runShell(
                    dadb,
                    "settings put secure enabled_accessibility_services ${shellQuote(others)}"
                )
                if (removed.exitCode != 0) {
                    return QuietResult.Failed(endpoint, shellDetail("rebind remove", removed))
                }
                sleepQuietly(REBIND_GAP_MS)
                merged = mergeServices(others, ACCESSIBILITY_COMPONENT)
                val readded = runShell(
                    dadb,
                    "settings put secure enabled_accessibility_services ${shellQuote(merged)}"
                )
                if (readded.exitCode != 0) {
                    return QuietResult.Failed(endpoint, shellDetail("rebind add", readded))
                }
                rebound = true
            } else {
                merged = mergeServices(currentList, ACCESSIBILITY_COMPONENT)
                val put = runShell(
                    dadb,
                    "settings put secure enabled_accessibility_services ${shellQuote(merged)}"
                )
                if (put.exitCode != 0) {
                    return QuietResult.Failed(endpoint, shellDetail("settings put enabled_accessibility_services", put))
                }
                rebound = false
            }

            val putEnabled = runShell(dadb, "settings put secure accessibility_enabled 1")
            if (putEnabled.exitCode != 0) {
                return QuietResult.Failed(endpoint, shellDetail("settings put accessibility_enabled", putEnabled))
            }

            // 되읽어 반영 확인
            val after = runShell(dadb, "settings get secure enabled_accessibility_services")
            val master = runShell(dadb, "settings get secure accessibility_enabled")
            val reflected = after.exitCode == 0 && serviceListContains(after.output, ACCESSIBILITY_COMPONENT)
            val masterOn = master.exitCode == 0 && master.output.trim() == "1"
            if (!reflected || !masterOn) {
                return QuietResult.Failed(
                    endpoint,
                    "설정 반영 확인 실패: services=${after.output.trim().take(160)} / enabled=${master.output.trim()}"
                )
            }
            markAccessibilityEnabled()
            // 저장된 키로 조용히 인증·복구에 성공했으므로 ADB 인증 상태 배지도 유지한다
            try {
                PresetStore.setAdbVerified(app, true)
            } catch (_: Throwable) {
                // 상태 배지 갱신 실패는 무시
            }
            Log.i(TAG, "조용한 접근성 복구 성공 (rebound=$rebound)")
            return QuietResult.Enabled(endpoint, rebound, merged)
        } catch (e: Throwable) {
            Log.w(TAG, "조용한 접근성 복구 실패", e)
            return QuietResult.Failed(endpoint, technicalDetail(e))
        } finally {
            try {
                dadb?.close()
            } catch (_: Throwable) {
                // 연결 정리는 조용히
            }
        }
    }

    // ---------------------------------------------------------------------
    // v1.4.2 — 접근성이 끝내 안 붙을 때 ADB 셸로 직접 2분할 + 비율 보정
    // ---------------------------------------------------------------------

    /**
     * v1.4.4 — BydAutoSplit 1.2.0 의 순수 ADB 분할 엔진을 이식한 주(主) 경로.
     * 접근성 서비스를 전혀 쓰지 않고, 저장된 키로 인증된 루프백 ADB 셸 명령만으로 2분할과 비율을 설정한다.
     *
     *   1) `dumpsys activity activities | grep ...` 로 대상 앱 task 의 (taskId, windowingMode) 확인
     *   2) 왼쪽/위(primary, mode 3)
     *      - task 없음 → `am start --user 0 --windowingMode 3 -n '<component>'` (-f 없음) + 폴링, 실패 시 1회 재시도
     *      - task 있음, mode != 3 → 고스트 트릭(SplitGhostActivity → ghostStackId → `am stack move-task`) + 폴링
     *      - 이미 mode == 3 → 통과
     *   3) 오른쪽/아래(secondary, mode 4)
     *      - `am start --user 0 --windowingMode 4 -n '<component>'` + 폴링
     *      - 실패 시 mode=4 스택으로 `am stack move-task` + 폴링 → 그래도 실패 시 1회 재시도 + 폴링
     *   4) 비율: `am stack list` bounds 파싱 → `am stack resize-docked-stack` → 재확인(±3%)
     *      → 실패하거나 파싱 실패 시 기존 input swipe 폴백
     *
     * v1.5.3 — 고정 sleep·짧은 폴링만 믿지 않고 양쪽 도킹 스택을 검증한다:
     *   - 콜드 스타트 앱 첫 진입 대기 상한을 약 4.0초(COLD_POLL_ATTEMPTS)로 늘리고,
     *     두 번째 앱 투입 전 첫 앱 도킹 확인도 약 2.4초(DOCK_CONFIRM_ATTEMPTS)로 넉넉히 본다.
     *   - 두 앱을 모두 넣은 뒤 `dumpsys activity activities`(split-screen-primary/secondary)로 양쪽 칸을 검증하고,
     *     한쪽이 빠졌거나 왼쪽 자리에 BYD 분할 선택창이 남아 있으면 빠진 쪽만 move-task/am start 로
     *     다시 투입한다(최대 MAX_REINJECT_RETRIES 회).
     *
     * v1.5.4 — 왼쪽 앱이 이전 분할의 오른쪽(`mode=4`, split-screen-secondary)에 남아 있는 실차 상태 대응:
     *   - 초기 task 가 mode=4 면 `am start --windowingMode 3` 으로는 옮겨지지 않으므로(이미 살아 있는 task 는
     *     ActivityStarter 가 LAUNCH_ADJACENT 없이 현재 스택만 앞으로 가져온다) 실제 primary 스택(없으면 고스트로 생성)으로
     *     `am stack move-task` 로 승격하고, 안 되면 전체화면으로 잠깐 뺐다가 다시 primary 로 재진입한다
     *     (am force-stop 은 쓰지 않아 내비 길안내를 유지한다).
     *   - 왼쪽이 primary 로 확인되기 전에는 오른쪽 앱을 도킹하지 않고, 검증·재투입에서도 mode=4 고착은 승격 경로를 탄다.
     *
     * 블로킹 호출(수 초 ~ 수십 초)이므로 작업 스레드에서 불러야 한다.
     */
    fun executeSplitViaAdb(context: Context, host: String, port: Int, preset: Preset): SplitOutcome {
        val endpoint = Endpoint(host, port)
        val app = context.applicationContext
        val steps = mutableListOf<String>()
        val diag = mutableListOf<String>()

        fun saveDiag() {
            SplitDiagnostics.save(app, "adb-shell", diag + steps)
        }

        if (!hasStoredKey(app)) {
            steps.add("저장된 ADB 키 없음 — ADB 2분할 건너뜀")
            saveDiag()
            return SplitOutcome(false, endpoint, "none", steps)
        }
        val leftComponent = launchComponent(app, preset.leftPackage)
        val rightComponent = launchComponent(app, preset.rightPackage)
        if (leftComponent == null || rightComponent == null) {
            steps.add("앱 실행 컴포넌트를 찾지 못했습니다 (left=${preset.leftPackage}, right=${preset.rightPackage})")
            saveDiag()
            return SplitOutcome(false, endpoint, "none", steps)
        }

        val leftPackage = preset.leftPackage
        val rightPackage = preset.rightPackage
        val timing = PresetStore.loadTiming(app)
        var loggedShellError = false

        fun sh(command: String): ShellOutcome {
            val r = executeShell(app, host, port, command)
            if (r.exitCode < 0 && !loggedShellError) {
                loggedShellError = true
                diag.add("ADB 셸 실패: ${r.message.take(200)} · authPending=${r.authPending}")
            }
            return r
        }

        fun shellText(command: String): String = sh(command).output

        fun cmd(label: String, command: String): Boolean {
            val r = sh(command)
            val out = r.output.trim()
            val msg = r.message.trim()
            val failed = !r.ok || looksLikeShellError(out) || looksLikeShellError(msg)
            val summary = buildString {
                append(label).append(if (failed) " ✗" else " ✓")
                append(" · exit ").append(r.exitCode)
                if (out.isNotEmpty()) append(" · ").append(out.replace('\n', ' ').take(220))
                if (msg.isNotEmpty() && msg != "ok") append(" · ").append(msg.replace('\n', ' ').take(220))
            }
            steps.add(summary)
            Log.i(TAG, "ADB step: $summary")
            return !failed
        }

        fun findTask(component: String): SplitCommands.TaskState {
            val pkg = component.substringBefore('/')
            val out = shellText(SplitCommands.taskStateDumpCommand(pkg))
            return SplitCommands.parseTaskState(out, pkg, component)
        }

        fun traceState(label: String, state: SplitCommands.TaskState) {
            diag.add("$label task=${state.taskId} mode=${state.mode}")
        }

        fun waitForMode(
            component: String,
            mode: Int,
            label: String,
            attempts: Int = SplitCommands.POLL_ATTEMPTS
        ): Boolean {
            var last = SplitCommands.TaskState()
            for (i in 1..attempts) {
                // v1.5.2 — 첫 확인은 40ms 뒤에 바로, 이후 80ms 간격
                sleepQuietly(SplitCommands.pollDelayMs(i))
                last = findTask(component)
                if (last.taskId >= 0 && last.mode == mode) {
                    diag.add("$label poll=$i task=${last.taskId} mode=${last.mode} ✓")
                    return true
                }
            }
            diag.add("$label 실패 task=${last.taskId} mode=${last.mode} ($attempts 회 폴링)")
            return false
        }

        // v1.5.3 — 양쪽 도킹 스택 검증: `dumpsys activity activities` 의 split-screen-primary/secondary 스택에
        // 실제 대상 패키지가 올라왔는지, BYD 분할 선택창이 왼쪽 자리를 차지하고 있는지 읽는다.
        fun splitStacks(): SplitCommands.SplitStacks =
            SplitCommands.parseSplitStacks(shellText(SplitCommands.splitStacksDumpCommand()))

        fun describeStacks(st: SplitCommands.SplitStacks): String =
            "primary=${st.primary.ifEmpty { setOf("없음") }} secondary=${st.secondary.ifEmpty { setOf("없음") }} " +
                "chooser=${st.primaryChooser} chooserOnTop=${st.primaryChooserOnTop}"

        fun paneDocked(st: SplitCommands.SplitStacks, side: String): Boolean =
            if (side == "left") SplitCommands.leftPaneDocked(st, leftPackage)
            else SplitCommands.rightPaneDocked(st, rightPackage)

        /** 한쪽 분할 칸이 실제 대상 패키지로 채워질 때까지 폴링한다 (넉넉한 상한) */
        fun waitForPaneDocked(side: String, attempts: Int, label: String): SplitCommands.SplitStacks {
            var last = SplitCommands.SplitStacks()
            for (i in 1..attempts) {
                sleepQuietly(SplitCommands.pollDelayMs(i))
                last = splitStacks()
                if (paneDocked(last, side)) {
                    diag.add("$label dock=$side poll=$i ✓")
                    return last
                }
            }
            diag.add("$label dock=$side 실패 ($attempts 회 폴링) ${describeStacks(last)}")
            return last
        }

        /** 양쪽 분할 칸이 모두 채워질 때까지 폴링한다 */
        fun waitForBothDocked(attempts: Int, label: String): SplitCommands.SplitStacks {
            var last = SplitCommands.SplitStacks()
            for (i in 1..attempts) {
                sleepQuietly(SplitCommands.pollDelayMs(i))
                last = splitStacks()
                if (SplitCommands.splitPanesOk(last, leftPackage, rightPackage)) {
                    diag.add("$label poll=$i ✓ ${describeStacks(last)}")
                    return last
                }
            }
            diag.add("$label 대기 종료 ($attempts 회 폴링) ${describeStacks(last)}")
            return last
        }

        // -----------------------------------------------------------------
        // v1.5.4 — mode=4(오른쪽) 고착 왼쪽 앱을 primary 로 승격
        // -----------------------------------------------------------------

        /** 대상 task 의 mode 가 excludedMode 가 아닐 때까지 폴링한다 (전체화면 경유 확인용) */
        fun waitForModeNot(
            component: String,
            excludedMode: Int,
            label: String,
            attempts: Int = SplitCommands.POLL_ATTEMPTS
        ): Boolean {
            var last = SplitCommands.TaskState()
            for (i in 1..attempts) {
                sleepQuietly(SplitCommands.pollDelayMs(i))
                last = findTask(component)
                if (last.taskId >= 0 && last.mode != excludedMode) {
                    diag.add("$label poll=$i task=${last.taskId} mode=${last.mode} ✓")
                    return true
                }
            }
            diag.add("$label 실패 task=${last.taskId} mode=${last.mode} ($attempts 회 폴링)")
            return false
        }

        /** 실제 split-screen-primary 스택 id (없으면 -1) */
        fun currentPrimaryStackId(): Int = SplitCommands.findStackIdForMode(
            shellText(SplitCommands.stackModeDumpCommand()),
            SplitCommands.WINDOWING_SPLIT_PRIMARY
        )

        /**
         * 투명 고스트(SplitGhostActivity)를 분할 primary(mode 3)로 띄워 primary 스택을 만들고 그 스택 id 를 돌려준다.
         * (primary 스택이 이미 있으면 고스트는 그 스택 위에 올라간다)
         */
        fun ensureGhostPrimaryStack(label: String): Int {
            val ghostStarted = cmd("$label ghost start", SplitCommands.launchGhost())
            if (!ghostStarted) return -1
            var ghostStackId = -1
            var ghostPolls = 0
            while (ghostPolls < SplitCommands.DOCK_CONFIRM_ATTEMPTS && ghostStackId < 0) {
                ghostPolls++
                sleepQuietly(SplitCommands.pollDelayMs(ghostPolls))
                ghostStackId = SplitCommands.findGhostStackId(shellText(SplitCommands.ghostStackDumpCommand()))
            }
            if (ghostStackId < 0) {
                diag.add("$label ghost-stack=missing ($ghostPolls polls)")
            } else {
                diag.add("$label ghost-stack=$ghostStackId ($ghostPolls polls)")
            }
            return ghostStackId
        }

        /**
         * v1.5.4 — 왼쪽 앱 task 가 아직 primary(mode 3)가 아닐 때(특히 이전 분할의 오른쪽 = mode 4 에 남아 있을 때)
         * primary 스택으로 승격한다. 내비게이션 길안내를 유지해야 하므로 am force-stop 은 절대 쓰지 않는다.
         *
         *   1) 실제 primary 스택(없으면 고스트로 생성)으로 `am stack move-task <taskId> <primaryStackId> true`.
         *      `am start --windowingMode 3` 만으로는 이미 살아 있는 task 가 mode 4 에서 mode 3 으로 옮겨지지 않는다
         *      (ActivityStarter 가 LAUNCH_ADJACENT 없이는 현재 스택만 앞으로 가져온다).
         *   2) 그래도 mode 3 이 아니면 전체화면 스택으로 잠깐 뺐다가(없으면 `--windowingMode 1`) 다시 primary 로 넣는다.
         *   3) 마지막으로 LAUNCH_ADJACENT 를 붙여 `--windowingMode 3` 재요청.
         *
         * @return 왼쪽 task 가 primary(mode 3)로 승격됐으면 true
         */
        fun promoteLeftFromSecondary(label: String): Boolean {
            var state = findTask(leftComponent)
            traceState("$label-state", state)
            if (state.taskId < 0) return false
            if (state.mode == SplitCommands.WINDOWING_SPLIT_PRIMARY) return true

            // 1) primary 스택으로 직접 이동 — primary 스택이 없으면 고스트로 먼저 만든다
            var primaryStackId = currentPrimaryStackId()
            if (primaryStackId >= 0) {
                diag.add("$label primary-stack=$primaryStackId")
            } else {
                diag.add("$label primary-stack=missing → ghost")
                primaryStackId = ensureGhostPrimaryStack(label)
            }
            if (primaryStackId >= 0) {
                cmd("$label move-task", SplitCommands.moveTaskToStack(state.taskId, primaryStackId))
                if (waitForMode(
                        leftComponent,
                        SplitCommands.WINDOWING_SPLIT_PRIMARY,
                        "$label-moved",
                        SplitCommands.COLD_POLL_ATTEMPTS
                    )
                ) {
                    return true
                }
                state = findTask(leftComponent)
                traceState("$label-after-move", state)
                if (state.taskId >= 0 && state.mode != SplitCommands.WINDOWING_SPLIT_PRIMARY) {
                    diag.add("$label move-task retry task=${state.taskId} stack=$primaryStackId")
                    cmd("$label move-task retry", SplitCommands.moveTaskToStack(state.taskId, primaryStackId))
                    if (waitForMode(
                            leftComponent,
                            SplitCommands.WINDOWING_SPLIT_PRIMARY,
                            "$label-moved-retry",
                            SplitCommands.DOCK_CONFIRM_ATTEMPTS
                        )
                    ) {
                        return true
                    }
                }
            }

            // 2) 전체화면으로 잠깐 뺐다가 다시 primary 로 재진입 (force-stop 금지 — 내비 길안내 유지)
            state = findTask(leftComponent)
            traceState("$label-before-fullscreen", state)
            if (state.taskId < 0) return false
            val fullscreenStackId = SplitCommands.findFullscreenStackId(
                shellText(SplitCommands.stackModeDumpCommand())
            )
            if (fullscreenStackId >= 0) {
                diag.add("$label fullscreen-stack=$fullscreenStackId task=${state.taskId}")
                cmd("$label fullscreen move-task", SplitCommands.moveTaskToStack(state.taskId, fullscreenStackId))
            } else {
                diag.add("$label fullscreen-stack=missing — --windowingMode 1 시도")
                cmd("$label fullscreen start", SplitCommands.launchInFullscreen(leftComponent))
            }
            if (!waitForModeNot(
                    leftComponent,
                    SplitCommands.WINDOWING_SPLIT_SECONDARY,
                    "$label-fullscreen",
                    SplitCommands.DOCK_CONFIRM_ATTEMPTS
                )
            ) {
                diag.add("$label fullscreen-detour 실패 — 아직 mode=4")
                return false
            }

            state = findTask(leftComponent)
            traceState("$label-after-fullscreen", state)
            if (state.taskId < 0) return false
            if (state.mode == SplitCommands.WINDOWING_SPLIT_PRIMARY) return true

            var reenterStackId = currentPrimaryStackId()
            if (reenterStackId < 0) {
                diag.add("$label reenter primary-stack=missing → ghost")
                reenterStackId = ensureGhostPrimaryStack("$label-reenter")
            }
            if (reenterStackId >= 0) {
                diag.add("$label reenter move-task task=${state.taskId} stack=$reenterStackId")
                cmd("$label reenter move-task", SplitCommands.moveTaskToStack(state.taskId, reenterStackId))
                if (waitForMode(
                        leftComponent,
                        SplitCommands.WINDOWING_SPLIT_PRIMARY,
                        "$label-reentered",
                        SplitCommands.COLD_POLL_ATTEMPTS
                    )
                ) {
                    return true
                }
            }
            diag.add("$label reenter adjacent start mode=3")
            cmd(
                "$label reenter adjacent",
                SplitCommands.relaunchAdjacentInWindowingMode(leftComponent, SplitCommands.WINDOWING_SPLIT_PRIMARY)
            )
            return waitForMode(
                leftComponent,
                SplitCommands.WINDOWING_SPLIT_PRIMARY,
                "$label-reentered-adjacent",
                SplitCommands.DOCK_CONFIRM_ATTEMPTS
            )
        }

        try {
            // 0) 해상도 — v1.5.2: realScreenSize()가 유효(>0)하면 `wm size` 셸 왕복을 생략한다 (0일 때만 폴백)
            val real = realScreenSize(app)
            val wmOut = if (SplitCommands.shouldQueryWmSize(real.x, real.y)) {
                shellText(SplitCommands.WM_SIZE_COMMAND)
            } else null
            val wmSize = SplitCommands.parseWmSize(wmOut)
            val resolved = SplitCommands.resolveScreenSize(real.x, real.y, wmOut)
            val screenW = resolved?.width ?: 0
            val screenH = resolved?.height ?: 0
            diag.add(
                "해상도: ${screenW}x${screenH} · wm size=" +
                    when {
                        wmOut != null -> wmSize?.let { "${it.width}x${it.height}" } ?: "파싱 실패"
                        else -> "생략"
                    }
            )
            diag.add(
                "left=${preset.leftPackage} right=${preset.rightPackage} ratio=${preset.firstRatio}% vertical=${preset.vertical}"
            )

            // 1) 왼쪽/위 앱 → 분할 primary(mode 3)
            val initial = findTask(leftComponent)
            traceState("primary-initial", initial)
            var primaryOk: Boolean
            if (initial.taskId < 0) {
                // 콜드 스타트: 아직 task 가 없다 — v1.5.3: 첫 진입 대기 상한을 약 4.0초로 넉넉히
                cmd("left primary", SplitCommands.launchInWindowingMode(leftComponent, SplitCommands.WINDOWING_SPLIT_PRIMARY))
                primaryOk = waitForMode(
                    leftComponent,
                    SplitCommands.WINDOWING_SPLIT_PRIMARY,
                    "primary-cold",
                    SplitCommands.COLD_POLL_ATTEMPTS
                )
                if (!primaryOk) {
                    diag.add("primary-cold-retry")
                    if (cmd("left primary retry", SplitCommands.launchInWindowingMode(leftComponent, SplitCommands.WINDOWING_SPLIT_PRIMARY))) {
                        primaryOk = waitForMode(
                            leftComponent,
                            SplitCommands.WINDOWING_SPLIT_PRIMARY,
                            "primary-cold-retry",
                            SplitCommands.COLD_POLL_ATTEMPTS
                        )
                    }
                }
            } else if (initial.mode == SplitCommands.WINDOWING_SPLIT_PRIMARY) {
                diag.add("primary-already-split task=${initial.taskId}")
                primaryOk = true
            } else if (SplitCommands.stuckInSecondary(initial)) {
                // v1.5.4 — 왼쪽 앱이 이전 분할의 오른쪽(split-screen-secondary, mode=4)에 남아 있는 경우.
                // `am start --windowingMode 3` 은 이미 살아 있는 task 를 secondary 에서 primary 로 옮기지 못한다.
                // 실제 primary 스택으로 move-task 로 승격하고, 안 되면 전체화면 경유로 재진입한다.
                diag.add("primary-stuck-secondary task=${initial.taskId} mode=${initial.mode}")
                primaryOk = promoteLeftFromSecondary("primary-promote")
            } else {
                // 이미 전체화면 등으로 떠 있는 task → 고스트 트릭
                val ghostStarted = cmd("ghost start", SplitCommands.launchGhost())
                var ghostStackId = -1
                var ghostPolls = 0
                while (ghostStarted && ghostPolls < SplitCommands.DOCK_CONFIRM_ATTEMPTS && ghostStackId < 0) {
                    ghostPolls++
                    sleepQuietly(SplitCommands.pollDelayMs(ghostPolls))
                    ghostStackId = SplitCommands.findGhostStackId(shellText(SplitCommands.ghostStackDumpCommand()))
                }
                if (ghostStackId < 0) {
                    diag.add("ghost-stack=missing ($ghostPolls polls)")
                    primaryOk = false
                } else {
                    diag.add("ghost-stack=$ghostStackId ($ghostPolls polls)")
                    // v1.5.2 — 고스트를 띄운 뒤에도 left 앱 taskId 는 그대로라서 dumpsys 재조회를 생략한다
                    diag.add("primary-move task=${initial.taskId}")
                    primaryOk = cmd("primary move-task", SplitCommands.moveTaskToStack(initial.taskId, ghostStackId)) &&
                        waitForMode(
                            leftComponent,
                            SplitCommands.WINDOWING_SPLIT_PRIMARY,
                            "primary-moved",
                            SplitCommands.COLD_POLL_ATTEMPTS
                        )
                }
            }
            diag.add("primary 결과: $primaryOk")

            // 1.5) v1.5.3 — 두 번째 앱을 넣기 전에 첫 앱이 실제 도킹 스택(primary)에 올라왔는지 확인한다.
            //      task 모드 폴링이 놓쳤거나 BYD 기본 분할 선택창이 왼쪽 자리를 차지하고 있으면 여기서 걸러진다.
            var stacks = waitForPaneDocked("left", SplitCommands.DOCK_CONFIRM_ATTEMPTS, "primary-dock")
            primaryOk = SplitCommands.leftPaneDocked(stacks, leftPackage)
            diag.add("primary dock 확인: $primaryOk ${describeStacks(stacks)}")

            // 1.6) v1.5.4 — 왼쪽이 아직 primary 로 확인되지 않았는데 task 덤프상 오른쪽(mode=4)에 고착돼 있으면
            //      승격을 한 번 더 시도한다. 그래도 primary 가 아니면 오른쪽 앱을 넣지 않고 끝낸다
            //      (왼쪽 자리에 BYD 선택창만 남고 오른쪽에 앱 하나만 도킹되는 반쪽 상태 방지).
            if (!primaryOk) {
                val recheck = findTask(leftComponent)
                traceState("primary-recheck", recheck)
                if (recheck.taskId >= 0 && recheck.mode == SplitCommands.WINDOWING_SPLIT_PRIMARY) {
                    // 도킹 스택 파싱에는 안 잡혔지만 task 덤프상 primary(mode=3) — primary 로 인정 (mode=4 는 인정하지 않는다)
                    diag.add("primary-recheck: task 덤프 mode=3 — primary 인정 task=${recheck.taskId}")
                    primaryOk = true
                } else if (SplitCommands.stuckInSecondary(recheck)) {
                    diag.add("primary-recheck: left mode=4 고착 — 승격 재시도")
                    promoteLeftFromSecondary("primary-recheck")
                    stacks = waitForPaneDocked("left", SplitCommands.DOCK_CONFIRM_ATTEMPTS, "primary-recheck-dock")
                    primaryOk = SplitCommands.leftPaneDocked(stacks, leftPackage)
                    if (!primaryOk) {
                        val after = findTask(leftComponent)
                        traceState("primary-recheck-after", after)
                        primaryOk = after.taskId >= 0 && after.mode == SplitCommands.WINDOWING_SPLIT_PRIMARY
                    }
                    diag.add("primary-recheck 결과: $primaryOk ${describeStacks(stacks)}")
                    if (!primaryOk) {
                        diag.add("primary-unresolved: left 가 mode=4 에 고착 — 오른쪽 앱 투입 중단")
                        saveDiag()
                        Log.w(TAG, "ADB 2분할 중단 — 왼쪽이 split-screen-secondary 에 고착\n" + steps.joinToString("\n"))
                        return SplitOutcome(false, endpoint, "none", steps)
                    }
                }
            }
            diag.add("primary 최종: $primaryOk")

            // 2) 오른쪽/아래 앱 → 분할 secondary(mode 4)
            var secondaryOk = cmd(
                "right secondary",
                SplitCommands.launchInWindowingMode(rightComponent, SplitCommands.WINDOWING_SPLIT_SECONDARY)
            ) && waitForMode(
                rightComponent,
                SplitCommands.WINDOWING_SPLIT_SECONDARY,
                "secondary",
                SplitCommands.COLD_POLL_ATTEMPTS
            )
            if (!secondaryOk) {
                val state = findTask(rightComponent)
                // v1.5.2 — task 가 없으면 스택 모드 dumpsys 조회를 건너뛴다
                val stackId = if (state.taskId >= 0) {
                    SplitCommands.findStackIdForMode(
                        shellText(SplitCommands.stackModeDumpCommand()),
                        SplitCommands.WINDOWING_SPLIT_SECONDARY
                    )
                } else -1
                if (state.taskId >= 0 && stackId >= 0) {
                    diag.add("move-existing task=${state.taskId} stack=$stackId")
                    secondaryOk = cmd("secondary move-task", SplitCommands.moveTaskToStack(state.taskId, stackId)) &&
                        waitForMode(
                            rightComponent,
                            SplitCommands.WINDOWING_SPLIT_SECONDARY,
                            "secondary-moved",
                            SplitCommands.DOCK_CONFIRM_ATTEMPTS
                        )
                } else {
                    diag.add("move-existing-unavailable task=${state.taskId} stack=$stackId")
                }
            }
            if (!secondaryOk) {
                diag.add("secondary-mode4-retry")
                secondaryOk = cmd(
                    "right secondary retry",
                    SplitCommands.launchInWindowingMode(rightComponent, SplitCommands.WINDOWING_SPLIT_SECONDARY)
                ) && waitForMode(
                    rightComponent,
                    SplitCommands.WINDOWING_SPLIT_SECONDARY,
                    "secondary-retry",
                    SplitCommands.COLD_POLL_ATTEMPTS
                )
            }
            diag.add("secondary 결과: $secondaryOk")

            // 2.5) v1.5.3 — 양쪽 도킹 스택 검증: 왼쪽·오른쪽 앱이 실제 split-screen-primary/secondary 스택에
            //      올라왔는지 dumpsys activity activities 로 확인한다 (고정 sleep만 믿지 않는다).
            stacks = waitForBothDocked(SplitCommands.DOCK_CONFIRM_ATTEMPTS, "verify")
            var leftMissing = SplitCommands.leftPaneNeedsReinject(stacks, leftPackage)
            var rightMissing = SplitCommands.rightPaneNeedsReinject(stacks, rightPackage)
            diag.add(
                "verify: left=${if (leftMissing) "빠짐" else "도킹됨"} right=${if (rightMissing) "빠짐" else "도킹됨"} " +
                    describeStacks(stacks)
            )

            // 2.6) v1.5.3 — 한쪽이 빠졌거나 왼쪽 자리에 BYD 분할 선택창이 남았으면 빠진 쪽만 다시 투입한다 (최대 2회)
            var reinjectRound = 0
            while ((leftMissing || rightMissing) && reinjectRound < SplitCommands.MAX_REINJECT_RETRIES) {
                reinjectRound++
                if (leftMissing) {
                    diag.add(
                        "reinject-left round=$reinjectRound primary=${stacks.primary} " +
                            "chooser=${stacks.primaryChooser} chooserOnTop=${stacks.primaryChooserOnTop}"
                    )
                    val state = findTask(leftComponent)
                    traceState("reinject-left-state", state)
                    if (SplitCommands.stuckInSecondary(state)) {
                        // v1.5.4 — mode=4(오른쪽) 고착: `am start --windowingMode 3` 반복으로는 옮겨지지 않는다.
                        // move-task · 전체화면 경유 승격 경로를 탄다.
                        diag.add("reinject-left promote (task=${state.taskId} mode=${state.mode})")
                        promoteLeftFromSecondary("reinject-left-$reinjectRound")
                    } else if (state.taskId >= 0 && state.mode == SplitCommands.WINDOWING_SPLIT_PRIMARY) {
                        // 이미 primary(mode=3)인데 선택창이 위를 가리거나 스택 파싱이 어긋난 경우 — 같은 스택으로 다시 요청
                        diag.add("reinject-left am start (task=${state.taskId} mode=${state.mode})")
                        cmd(
                            "left reinject primary",
                            SplitCommands.launchInWindowingMode(leftComponent, SplitCommands.WINDOWING_SPLIT_PRIMARY)
                        )
                    } else {
                        // 전체화면 등 다른 스택에 있거나 task 가 없음 — 승격(없으면 고스트로 primary 생성·콜드 스타트)
                        if (state.taskId >= 0) {
                            diag.add("reinject-left promote (task=${state.taskId} mode=${state.mode})")
                            promoteLeftFromSecondary("reinject-left-$reinjectRound")
                        } else {
                            diag.add("reinject-left cold start")
                            cmd(
                                "left reinject primary",
                                SplitCommands.launchInWindowingMode(leftComponent, SplitCommands.WINDOWING_SPLIT_PRIMARY)
                            )
                        }
                    }
                    stacks = waitForPaneDocked("left", SplitCommands.DOCK_CONFIRM_ATTEMPTS, "reinject-left-$reinjectRound")
                }
                if (rightMissing) {
                    diag.add("reinject-right round=$reinjectRound secondary=${stacks.secondary}")
                    val state = findTask(rightComponent)
                    val secondaryStackId = if (state.taskId >= 0 && state.mode != SplitCommands.WINDOWING_SPLIT_SECONDARY) {
                        SplitCommands.findStackIdForMode(
                            shellText(SplitCommands.stackModeDumpCommand()),
                            SplitCommands.WINDOWING_SPLIT_SECONDARY
                        )
                    } else -1
                    val moved = if (state.taskId >= 0 && state.mode != SplitCommands.WINDOWING_SPLIT_SECONDARY && secondaryStackId >= 0) {
                        diag.add("reinject-right move-task task=${state.taskId} stack=$secondaryStackId (mode=${state.mode})")
                        cmd("right reinject move-task", SplitCommands.moveTaskToStack(state.taskId, secondaryStackId))
                    } else false
                    if (!moved) {
                        diag.add("reinject-right am start (task=${state.taskId} mode=${state.mode})")
                        cmd(
                            "right reinject secondary",
                            SplitCommands.launchInWindowingMode(rightComponent, SplitCommands.WINDOWING_SPLIT_SECONDARY)
                        )
                    }
                    stacks = waitForPaneDocked("right", SplitCommands.DOCK_CONFIRM_ATTEMPTS, "reinject-right-$reinjectRound")
                }
                leftMissing = SplitCommands.leftPaneNeedsReinject(stacks, leftPackage)
                rightMissing = SplitCommands.rightPaneNeedsReinject(stacks, rightPackage)
            }

            // 2.7) v1.5.3 — 실제 창 표시 여부(dumpsys window)를 진단에 남기고, 도킹 스택 검증 결과로 최종 판정한다
            val visibleWindows = SplitCommands.parseVisibleWindowPackages(
                shellText(SplitCommands.WINDOW_VISIBILITY_DUMP_COMMAND)
            )
            diag.add(
                "window visible: left=${leftPackage in visibleWindows} right=${rightPackage in visibleWindows} " +
                    "(windows=${visibleWindows.size})"
            )
            val splitOk = !leftMissing && !rightMissing
            diag.add("split: primary=$primaryOk secondary=$secondaryOk verified=$splitOk reinject=$reinjectRound")

            // 3) 비율 직접 제어 — am stack list → resize-docked-stack → 재확인(±3%) → 실패 시 input swipe 폴백
            if (!splitOk) {
                saveDiag()
                Log.w(TAG, "ADB 2분할 실패 (split=$splitOk)\n" + steps.joinToString("\n"))
                return SplitOutcome(false, endpoint, "none", steps)
            }

            if (!timing.autoDragRatio) {
                diag.add("비율 자동 조절 꺼짐 — 비율 설정 생략")
            } else {
                val percent = preset.firstRatio
                val beforeList = shellText(SplitCommands.AM_STACK_LIST)
                val pair = SplitCommands.parseStackBounds(beforeList)
                diag.add("stack bounds: primary=${pair.primary ?: "없음"} secondary=${pair.secondary ?: "없음"}")
                val plan = SplitCommands.planRatio(pair.primary, pair.secondary, percent)
                var directOk = false
                var ratioOk = false
                if (plan != null) {
                    diag.add("ratio 목표: percent=$percent axis=${plan.axis} divider=${plan.dividerPx} target=${plan.target}")
                    directOk = cmd("ratio resize", SplitCommands.resizeDockedStack(plan.target))
                } else {
                    diag.add("ratio: bounds 파싱/방향 판별 실패 — input swipe 폴백")
                    if (beforeList.isNotBlank()) {
                        diag.add("am stack list(before): " + beforeList.replace('\n', ' ').take(700))
                    }
                }
                if (directOk) {
                    val after1 = shellText(SplitCommands.AM_STACK_LIST)
                    val pair1 = SplitCommands.parseStackBounds(after1)
                    var check = SplitCommands.verifyRatio(pair1.primary, pair1.secondary, percent)
                    diag.add("ratio verify1: ok=${check.ok} expected=${check.expectedPercent} actual=${check.actualPercent} axis=${check.axis}")
                    if (!check.ok) {
                        // 한 번 더 목표를 다시 계산해 재시도
                        val plan2 = SplitCommands.planRatio(pair1.primary, pair1.secondary, percent)
                        if (plan2 != null) {
                            diag.add("ratio 목표2: axis=${plan2.axis} divider=${plan2.dividerPx} target=${plan2.target}")
                            cmd("ratio resize retry", SplitCommands.resizeDockedStack(plan2.target))
                            val after2 = shellText(SplitCommands.AM_STACK_LIST)
                            val pair2 = SplitCommands.parseStackBounds(after2)
                            check = SplitCommands.verifyRatio(pair2.primary, pair2.secondary, percent)
                            diag.add("ratio verify2: ok=${check.ok} expected=${check.expectedPercent} actual=${check.actualPercent} axis=${check.axis}")
                            if (!check.ok && after2.isNotBlank()) {
                                diag.add("am stack list(after): " + after2.replace('\n', ' ').take(700))
                            }
                        } else if (after1.isNotBlank()) {
                            diag.add("am stack list(after): " + after1.replace('\n', ' ').take(700))
                        }
                    }
                    if (check.ok) {
                        ratioOk = true
                        val axisLabel = if (check.axis == "Y") "상하" else "좌우"
                        steps.add("ratio ✓ · $axisLabel ${check.actualPercent}% (목표 ${check.expectedPercent}%, ±3% 이내)")
                    }
                }
                if (!ratioOk) {
                    // 기존 input swipe 폴백
                    if (screenW > 0 && screenH > 0) {
                        val axis = if (preset.vertical) "y" else "x"
                        val divider = SplitCommands.parseDividerCenter(
                            shellText("dumpsys window windows"),
                            preset.vertical
                        )
                        val target = SplitCommands.targetDividerPx(percent, preset.vertical, screenW, screenH)
                        diag.add(
                            "스와이프 폴백: 분할선 감지=" +
                                (divider?.let { "$axis=$it" } ?: "실패(중앙 50% 기준)") +
                                " · 목표 $axis=$target (${percent}%)"
                        )
                        cmd(
                            "ratio swipe fallback",
                            SplitCommands.swipeForRatio(percent, preset.vertical, screenW, screenH, timing.dragDurationMs, divider)
                        )
                        val dividerAfter = SplitCommands.parseDividerCenter(
                            shellText("dumpsys window windows"),
                            preset.vertical
                        )
                        diag.add("스와이프 후 분할선: " + (dividerAfter?.let { "$axis=$it" } ?: "감지 실패"))
                        val afterList = shellText(SplitCommands.AM_STACK_LIST)
                        val pairAfter = SplitCommands.parseStackBounds(afterList)
                        val finalCheck = SplitCommands.verifyRatio(pairAfter.primary, pairAfter.secondary, percent)
                        diag.add("폴백 후 비율: actual=${finalCheck.actualPercent}% (목표 ${finalCheck.expectedPercent}%)")
                    } else {
                        diag.add("스와이프 폴백 불가 — 화면 크기 없음")
                    }
                }
            }

            // 4) v1.5.0 — 미디어 앱 자동 실행 및 재생: 분할이 자리 잡은 뒤 잠깐 기다렸다가
            //    KEYCODE_MEDIA_PLAY(126) 를 한 번 보낸다. 실패해도 분할 결과에는 영향이 없다.
            if (MediaConfigPolicy.shouldAutoPlay(preset.mediaSlot, preset.autoPlayMedia)) {
                try {
                    sleepQuietly(MediaConfigPolicy.settleDelayMs())
                    val mediaOk = cmd("media autoplay", MediaConfigPolicy.mediaPlayCommand())
                    diag.add(
                        "media autoplay: " + if (mediaOk) "✓ slot=${preset.mediaSlot}"
                        else "✗ 실패(분할 결과에는 영향 없음)"
                    )
                } catch (e: Throwable) {
                    diag.add("media autoplay 오류(무시): ${technicalDetail(e)}")
                }
            }

            saveDiag()
            Log.i(TAG, "ADB 2분할 실행 완료 (split=$splitOk)\n" + steps.joinToString("\n"))
            return SplitOutcome(true, endpoint, "adb-shell", steps)
        } catch (e: Throwable) {
            steps.add("오류: ${technicalDetail(e)}")
            diag.add("오류: ${technicalDetail(e)}")
            saveDiag()
            Log.w(TAG, "ADB 2분할 실행 실패\n" + steps.joinToString("\n"))
            return SplitOutcome(false, endpoint, "none", steps)
        }
    }

    /** `am start -n` 에 쓸 실행 컴포넌트 문자열 (예: pkg/.MainActivity) */
    private fun launchComponent(context: Context, packageName: String): String? {
        return try {
            context.packageManager.getLaunchIntentForPackage(packageName)
                ?.component
                ?.flattenToShortString()
                ?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun realScreenSize(context: Context): Point {
        return try {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val point = Point()
            wm.defaultDisplay.getRealSize(point)
            point
        } catch (_: Exception) {
            Point()
        }
    }

    // ---------------------------------------------------------------------
    // v1.4.4 — 단일 ADB 연결 캐시 + 빠른 타임아웃 셸 (BydAutoSplit LocalAdbShell 이식)
    // ---------------------------------------------------------------------

    /** 셸 명령 1회 실행 결과 */
    data class ShellOutcome(
        val ok: Boolean,
        val exitCode: Int,
        val output: String,
        val message: String,
        val authPending: Boolean = false
    )

    private val CONNECTION_LOCK = Any()
    private var cachedConnection: Dadb? = null
    private var cachedEndpoint: Endpoint? = null
    private val adbExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, ADB_THREAD_NAME).apply { isDaemon = true }
    }

    /** 400ms TCP 연결로 host:port 가 열려 있는지 빠르게 확인한다 (authPending 팝업 허용 대기 판별용) */
    fun isPortOpen(
        host: String = DEFAULT_HOST,
        port: Int = DEFAULT_PORT,
        timeoutMs: Int = PORT_PROBE_TIMEOUT_MS
    ): Boolean {
        var socket: Socket? = null
        return try {
            socket = Socket()
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            true
        } catch (_: Throwable) {
            false
        } finally {
            try {
                socket?.close()
            } catch (_: Throwable) {
                // 정리는 조용히
            }
        }
    }

    /**
     * 캐시된 단일 Dadb 연결로 셸 명령을 실행한다.
     * - 락으로 보호된 정적 연결 캐시를 재사용하고, 단일 스레드 executor 로 명령을 직렬화한다.
     * - 연결 계열 오류(exitCode < 0)면 연결을 닫고 1회 자동 재시도한다.
     */
    fun executeShell(context: Context, host: String, port: Int, command: String): ShellOutcome {
        val app = context.applicationContext
        if (Thread.currentThread().name == ADB_THREAD_NAME) {
            return executeShellSync(app, host, port, command)
        }
        return try {
            adbExecutor.submit<ShellOutcome> { executeShellSync(app, host, port, command) }
                .get(SHELL_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            closeConnection()
            ShellOutcome(false, -1, "", "셸 응답 시간 초과", isPortOpen(host, port))
        } catch (e: Throwable) {
            ShellOutcome(false, -1, "", technicalDetail(e), false)
        }
    }

    private fun executeShellSync(context: Context, host: String, port: Int, command: String): ShellOutcome {
        val first = executeShellOnce(context, host, port, command)
        if (first.ok || first.exitCode >= 0) return first
        // 연결이 끊겼거나 인증이 풀린 경우 → 연결을 닫고 1회 자동 재시도
        closeConnection()
        val second = executeShellOnce(context, host, port, command)
        if (second.ok) return second
        return second.copy(message = "first=${first.message}; retry=${second.message}")
    }

    private fun executeShellOnce(context: Context, host: String, port: Int, command: String): ShellOutcome {
        return try {
            val dadb = synchronized(CONNECTION_LOCK) { getConnectionLocked(context, host, port) }
            val response = synchronized(CONNECTION_LOCK) { dadb.shell(command) }
            val out = response.output
            val err = response.errorOutput.trim()
            val ok = response.exitCode == 0
            val message = when {
                ok -> "ok"
                err.isNotEmpty() -> err
                out.isNotBlank() -> out.trim()
                else -> "exit=${response.exitCode}"
            }
            ShellOutcome(ok, response.exitCode, out, message, false)
        } catch (e: Throwable) {
            closeConnection()
            val portOpen = isPortOpen(host, port)
            ShellOutcome(false, -1, "", technicalDetail(e), portOpen)
        }
    }

    private fun getConnectionLocked(context: Context, host: String, port: Int): Dadb {
        val endpoint = Endpoint(host, port)
        val existing = cachedConnection
        if (existing != null && cachedEndpoint == endpoint) return existing
        closeConnectionLocked()
        if (!isPortOpen(host, port)) {
            throw IOException("${endpoint.display()}가 열려 있지 않습니다")
        }
        val keyPair = loadOrCreateKeyPair(context.applicationContext)
        val created = connectWithTimeout(host, port, keyPair, CACHED_CONNECT_TIMEOUT_MS.toLong())
            ?: throw IOException("ADB 인증 대기 또는 연결 시간 초과")
        cachedConnection = created
        cachedEndpoint = endpoint
        return created
    }

    /**
     * 별도 스레드에서 `Dadb.create` + `echo ok` 프로브를 실행하고 최대 timeoutMs(2.5초)만 기다린다.
     * 시간이 지나면 스레드를 인터럽트하고 null 을 돌려준다 (BydAutoSplit LocalAdbShell.connectWithTimeout 이식).
     */
    private fun connectWithTimeout(host: String, port: Int, keyPair: AdbKeyPair, timeoutMs: Long): Dadb? {
        val result = AtomicReference<Dadb?>()
        val error = AtomicReference<Throwable?>()
        val cancelled = AtomicBoolean(false)
        val thread = Thread({
            var created: Dadb? = null
            try {
                created = Dadb.create(
                    host = host,
                    port = port,
                    keyPair = keyPair,
                    connectTimeout = timeoutMs.toInt(),
                    socketTimeout = CACHED_SOCKET_TIMEOUT_MS
                )
                val probe = created.shell("echo ok")
                if (probe.exitCode != 0) {
                    throw IOException("echo ok 프로브 실패 (exit=${probe.exitCode})")
                }
                if (cancelled.get()) {
                    try {
                        created.close()
                    } catch (_: Throwable) {
                        // 정리는 조용히
                    }
                } else {
                    result.set(created)
                }
            } catch (e: Throwable) {
                try {
                    created?.close()
                } catch (_: Throwable) {
                    // 정리는 조용히
                }
                error.set(e)
            }
        }, "carsplit-adb-connect")
        thread.isDaemon = true
        thread.start()
        thread.join(timeoutMs)
        if (thread.isAlive) {
            cancelled.set(true)
            thread.interrupt()
            return null
        }
        val failure = error.get()
        if (failure != null) {
            throw (failure as? Exception) ?: IOException(failure)
        }
        return result.get()
    }

    private fun closeConnection() {
        synchronized(CONNECTION_LOCK) {
            closeConnectionLocked()
        }
    }

    private fun closeConnectionLocked() {
        val connection = cachedConnection
        cachedConnection = null
        cachedEndpoint = null
        try {
            connection?.close()
        } catch (_: Throwable) {
            // 정리는 조용히
        }
    }

    /** 셸 명령 출력이 실패를 알리는지 (am start 는 종료 코드 0이어도 'Error:' 를 찍는 경우가 있다) */
    fun looksLikeShellError(output: String?): Boolean {
        if (output.isNullOrBlank()) return false
        return output.lineSequence().any { raw ->
            val line = raw.trim().lowercase()
            line.startsWith("error:") ||
                line.startsWith("java.lang.") ||
                line.contains("exception") ||
                line.contains("unknown option") ||
                line.contains("permission denial")
        }
    }

    private fun sleepQuietly(ms: Long) {
        if (ms <= 0L) return
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    // ---------------------------------------------------------------------
    // RSA 키 저장/로드
    // ---------------------------------------------------------------------

    @Synchronized
    private fun loadOrCreateKeyPair(context: Context): AdbKeyPair {
        val dir = context.filesDir
        val priv = File(dir, KEY_PRIVATE)
        val pub = File(dir, KEY_PUBLIC)
        if (!isUsable(priv) || !isUsable(pub)) {
            // 반쪽만 남은 파일이 있으면 지우고 새로 만든다
            priv.delete()
            pub.delete()
            AdbKeyPair.generate(priv, pub)
        }
        return try {
            AdbKeyPair.read(priv, pub)
        } catch (e: Exception) {
            Log.w(TAG, "저장된 ADB 키를 읽지 못해 새로 생성합니다", e)
            priv.delete()
            pub.delete()
            AdbKeyPair.generate(priv, pub)
            AdbKeyPair.read(priv, pub)
        }
    }

    private fun isUsable(file: File): Boolean = file.exists() && file.isFile && file.length() > 0L

    // ---------------------------------------------------------------------
    // 셸 명령 실행 / 접근성 서비스 목록 유틸
    // ---------------------------------------------------------------------

    private data class ShellResult(val output: String, val error: String, val exitCode: Int)

    private fun runShell(dadb: Dadb, command: String): ShellResult {
        return try {
            val resp = dadb.shell(command)
            ShellResult(resp.output, resp.errorOutput, resp.exitCode)
        } catch (e: AdbStreamOpenException) {
            // 아주 오래된 adbd는 shell,v2 서비스를 거부할 수 있어 구형 shell:<cmd>로 한 번 더 시도
            Log.w(TAG, "shell v2 스트림이 거부되어 v1으로 재시도: $command", e)
            dadb.open("shell:$command").use { stream ->
                val text = String(stream.source.readByteArray(), Charsets.UTF_8)
                ShellResult(text, "", 0)
            }
        }
    }

    /** "pkg/.Cls" 같은 축약 표기를 "pkg/pkg.Cls"로 펼쳐 비교를 쉽게 한다. */
    fun normalizeComponent(item: String): String {
        val trimmed = item.trim()
        val slash = trimmed.indexOf('/')
        if (slash <= 0 || slash == trimmed.length - 1) return trimmed
        val pkg = trimmed.substring(0, slash)
        val cls = trimmed.substring(slash + 1)
        val fullCls = if (cls.startsWith(".")) pkg + cls else cls
        return "$pkg/$fullCls"
    }

    /** settings get 결과 문자열에 해당 컴포넌트가 들어 있는지 확인 */
    fun serviceListContains(raw: String?, component: String): Boolean {
        if (raw.isNullOrBlank()) return false
        val target = normalizeComponent(component)
        return raw.split(':', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "null" }
            .any { normalizeComponent(it) == target }
    }

    /** 설정 문자열을 접근성 서비스 항목 목록으로 나눈다 */
    private fun serviceEntries(existing: String?): List<String> =
        existing
            ?.split(':')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() && it != "null" }
            ?: emptyList()

    /**
     * 기존 접근성 서비스 목록을 보존한 채 우리 서비스를 ':'로 이어붙인다.
     * 이미 들어 있으면 중복 추가하지 않고 기존 목록을 그대로 돌려준다.
     */
    fun mergeServices(existing: String?, component: String): String {
        val entries = serviceEntries(existing)
        val target = normalizeComponent(component)
        if (entries.any { normalizeComponent(it) == target }) {
            return entries.joinToString(":")
        }
        return (entries + component).joinToString(":")
    }

    /**
     * 기존 접근성 서비스 목록에서 해당 컴포넌트만 빼고 나머지를 ':'로 이어 돌려준다.
     * (재바인딩 유도용 — 다른 접근성 서비스는 그대로 보존된다)
     */
    fun removeService(existing: String?, component: String): String {
        val target = normalizeComponent(component)
        return serviceEntries(existing)
            .filterNot { normalizeComponent(it) == target }
            .joinToString(":")
    }

    /** 차량 셸(mksh)에 안전하게 넘기기 위한 작은따옴표 인용 */
    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    private fun shellDetail(label: String, result: ShellResult): String {
        val err = result.error.trim().take(240)
        val out = result.output.trim().take(160)
        return buildString {
            append(label).append(" · exit ").append(result.exitCode)
            if (err.isNotEmpty()) append(" · ").append(err)
            if (out.isNotEmpty()) append(" · ").append(out)
        }
    }

    // ---------------------------------------------------------------------
    // 실패 원인 분류 + 안내 문구
    // ---------------------------------------------------------------------

    private fun classifyFailure(endpoint: Endpoint, e: Throwable): Result.Failure {
        val base = classifyFailureInternal(endpoint, e)
        return if (isHandshakeReadTimeout(e)) base.copy(readTimedOut = true) else base
    }

    /**
     * 허용 팝업 직후 핸드셰이크 '읽기' 타임아웃인지 판별한다.
     * (TCP 연결 자체가 안 되는 타임아웃은 재시도 대상에서 제외)
     */
    private fun isHandshakeReadTimeout(e: Throwable): Boolean {
        if (e is AdbTimeoutException) return true
        val chain = generateSequence(e) { it.cause }.take(8).toList()
        val tcpStage = e is AdbConnectException && e.message?.startsWith("Failed to connect") == true
        if (tcpStage) return false
        return chain.any {
            it is SocketTimeoutException ||
                (it is java.io.InterruptedIOException &&
                    it.message?.contains("timed out", ignoreCase = true) == true) ||
                it.message?.contains("Read timed out", ignoreCase = true) == true
        }
    }

    private fun classifyFailureInternal(endpoint: Endpoint, e: Throwable): Result.Failure {
        val detail = technicalDetail(e)
        val chain = generateSequence(e) { it.cause }.take(8).toList()
        val root = chain.last()

        // 1) 인증 자체가 거부됨 (팝업에서 취소를 눌렀거나 키가 거부됨)
        if (e is AdbAuthException) {
            return failure(
                endpoint,
                title = "차량이 ADB 인증을 거부했어요",
                reason = "차량 화면의 『USB 디버깅을 허용하시겠습니까?』 팝업에서 『취소』를 누르면 이 오류가 나옵니다.",
                guide = listOf(
                    "다시 연결을 누르고, 차량 화면 팝업에서 『항상 허용』을 눌러 주세요.",
                    "계속 거부되면 차량 개발자 옵션에서 『USB 디버깅 허용 해지』를 누른 뒤 다시 시도해 주세요."
                ),
                detail = detail
            )
        }

        // 2) TCP 연결 단계 실패 vs 핸드셰이크(인증) 단계 실패 구분 — dadb는 둘 다 AdbConnectException으로 던진다
        if (e is AdbConnectException) {
            val tcpStage = e.message?.startsWith("Failed to connect") == true
            if (tcpStage) {
                return when {
                    chain.any { it is UnknownHostException } -> failure(
                        endpoint,
                        title = "차량 ADB 주소를 찾을 수 없어요",
                        reason = "입력한 주소(${endpoint.display()})가 올바른 IP 형식이 아닙니다.",
                        guide = listOf(
                            "기본값 127.0.0.1 · 5555 로 다시 시도해 주세요.",
                            "차량 Wi-Fi IP를 넣는다면 예: 192.168.0.10 처럼 숫자와 점(.)만 입력해 주세요."
                        ),
                        detail = detail
                    )
                    chain.any { it is ConnectException } -> failure(
                        endpoint,
                        title = "차량 ADB 포트(${endpoint.port})가 열려 있지 않아요",
                        reason = "차량 adbd가 ${endpoint.display()}에서 연결을 거부했습니다. (Connection refused)",
                        guide = listOf(
                            "차량 설정 → 시스템(개발자 옵션)에서 『USB 디버깅』이 켜져 있는지 확인해 주세요.",
                            "USB 디버깅은 켜져 있는데도 계속 닫혀 있으면, 차량이 ADB를 TCP 포트로 열지 않은 상태입니다. PC가 있으면 `adb tcpip 5555`를 한 번 실행하거나 차량의 무선 디버깅(ADB) 설정을 켜 주세요.",
                            "차량이 Wi-Fi(핫스팟)에 연결돼 있다면 아래 주소칸에 차량 IP와 포트(예: 192.168.0.10 · 5555)를 직접 넣어 다시 시도해 보세요."
                        ),
                        detail = detail
                    )
                    chain.any { it is SocketTimeoutException } -> failure(
                        endpoint,
                        title = "차량 ADB 연결 시간이 초과됐어요",
                        reason = "입력한 주소(${endpoint.display()})에 차량이 응답하지 않습니다.",
                        guide = listOf(
                            "기본값 127.0.0.1 · 5555 로 다시 시도해 주세요.",
                            "차량 Wi-Fi IP를 넣었다면 차량과 같은 Wi-Fi(핫스팟)에 연결돼 있는지 확인해 주세요."
                        ),
                        detail = detail
                    )
                    else -> failure(
                        endpoint,
                        title = "차량 ADB에 연결하지 못했어요",
                        reason = "${endpoint.display()} 로 TCP 연결을 맺지 못했습니다.",
                        guide = listOf(
                            "주소와 포트를 확인해 주세요. 기본값은 127.0.0.1 · 5555 입니다.",
                            "차량 개발자 옵션에서 USB 디버깅이 켜져 있는지 확인해 주세요."
                        ),
                        detail = detail
                    )
                }
            }

            // 핸드셰이크 단계 실패
            if (chain.any { it is SocketTimeoutException }) {
                return failure(
                    endpoint,
                    title = "허용 팝업에 응답이 없어 시간이 초과됐어요",
                    reason = "차량 화면에 뜬 『USB 디버깅을 허용하시겠습니까?』 팝업에 약 90초 안에 답하지 않으면 연결이 끊깁니다.",
                    guide = listOf(
                        "다시 연결을 누른 뒤, 차량 화면에 뜨는 팝업에서 『항상 허용』을 눌러 주세요.",
                        "팝업이 다른 화면 뒤에 가려졌다면 홈·최근 앱 버튼으로 팝업을 찾아 눌러 주세요.",
                        "『항상 허용』을 누른 직후에 이 오류가 나면, 앱이 0.5초 뒤 짧은 타임아웃으로 한 번 더 자동 재시도합니다(이미 승인된 키면 바로 통과)."
                    ),
                    detail = detail
                )
            }
            return failure(
                endpoint,
                title = "ADB 인증 도중 연결이 끊어졌어요",
                reason = "차량 화면의 허용 팝업을 누르기 전에 연결이 끊어질 수 있습니다.",
                guide = listOf(
                    "다시 연결을 눌러 한 번 더 시도해 주세요.",
                    "계속 끊기면 차량의 USB 디버깅을 껐다 켠 뒤 다시 시도해 주세요."
                ),
                detail = detail
            )
        }

        // 3) 그 밖의 dadb 예외
        if (e is AdbTimeoutException) {
            return failure(
                endpoint,
                title = "차량 ADB 응답이 없어요",
                reason = "명령을 보낸 뒤 차량이 응답하지 않아 시간이 초과됐습니다.",
                guide = listOf(
                    "다시 연결을 눌러 한 번 더 시도해 주세요.",
                    "계속 응답이 없으면 차량의 USB 디버깅을 껐다 켠 뒤 다시 시도해 주세요."
                ),
                detail = detail
            )
        }
        if (e is AdbStreamOpenException) {
            return failure(
                endpoint,
                title = "차량이 셸 명령을 거부했어요",
                reason = "ADB 연결은 됐지만 차량이 명령 실행 통로를 열어 주지 않았습니다.",
                guide = listOf(
                    "차량 개발자 옵션에서 USB 디버깅을 확인한 뒤 다시 시도해 주세요.",
                    "계속 거부되면 안내 다이얼로그의 PC용 ADB 명령어를 사용해 주세요."
                ),
                detail = detail
            )
        }

        // 4) 네트워크 예외가 그대로 올라온 경우
        when {
            root is ConnectException -> return failure(
                endpoint,
                title = "차량 ADB 포트(${endpoint.port})가 열려 있지 않아요",
                reason = "차량 adbd가 ${endpoint.display()}에서 연결을 거부했습니다. (Connection refused)",
                guide = listOf(
                    "차량 개발자 옵션에서 『USB 디버깅』이 켜져 있는지 확인해 주세요.",
                    "PC가 있으면 `adb tcpip 5555`를 한 번 실행하거나 차량의 무선 디버깅(ADB) 설정을 켜 주세요.",
                    "차량 Wi-Fi IP와 포트를 아래 칸에 직접 넣어 다시 시도해 볼 수도 있어요."
                ),
                detail = detail
            )
            root is SocketTimeoutException -> return failure(
                endpoint,
                title = "차량 ADB 연결 시간이 초과됐어요",
                reason = "입력한 주소(${endpoint.display()})에 차량이 응답하지 않습니다.",
                guide = listOf(
                    "기본값 127.0.0.1 · 5555 로 다시 시도해 주세요.",
                    "차량과 같은 Wi-Fi(핫스팟)에 연결돼 있는지 확인해 주세요."
                ),
                detail = detail
            )
        }

        return failure(
            endpoint,
            title = "ADB 연결에 실패했어요",
            reason = "알 수 없는 오류로 차량 ADB 연결을 마치지 못했습니다.",
            guide = listOf(
                "주소와 포트를 확인하고 다시 연결을 눌러 주세요. 기본값은 127.0.0.1 · 5555 입니다.",
                "차량 개발자 옵션에서 USB 디버깅이 켜져 있는지 확인해 주세요."
            ),
            detail = detail
        )
    }

    private fun technicalDetail(e: Throwable): String {
        val chain = generateSequence(e) { it.cause }.take(6).toList()
        val root = chain.last()
        return buildString {
            append(e::class.java.simpleName)
            e.message?.take(160)?.let { append(": ").append(it) }
            if (root !== e) {
                append(" / ").append(root::class.java.simpleName)
                root.message?.take(120)?.let { append(": ").append(it) }
            }
        }.take(320)
    }

    private fun failure(
        endpoint: Endpoint,
        title: String,
        reason: String,
        guide: List<String>,
        detail: String
    ): Result.Failure = Result.Failure(endpoint, title, reason, guide, detail)
}
