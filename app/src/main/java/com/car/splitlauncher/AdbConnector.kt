package com.car.splitlauncher

import android.content.Context
import android.util.Log
import dadb.AdbAuthException
import dadb.AdbConnectException
import dadb.AdbKeyPair
import dadb.AdbStreamOpenException
import dadb.AdbTimeoutException
import dadb.Dadb
import java.io.File
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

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

    /** ADB 명령으로 접근성을 켠 직후, 시스템 설정 반영이 화면에 늦게 보일 수 있어 잠깐 유지하는 유예 시간 */
    private const val JUST_ENABLED_WINDOW_MS = 8_000L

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
            val technicalDetail: String
        ) : Result()
    }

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

        var dadb: Dadb? = null
        try {
            dadb = Dadb.create(
                host = host,
                port = port,
                keyPair = keyPair,
                connectTimeout = CONNECT_TIMEOUT_MS,
                socketTimeout = READ_TIMEOUT_MS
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

    /**
     * 기존 접근성 서비스 목록을 보존한 채 우리 서비스를 ':'로 이어붙인다.
     * 이미 들어 있으면 중복 추가하지 않고 기존 목록을 그대로 돌려준다.
     */
    fun mergeServices(existing: String?, component: String): String {
        val entries = existing
            ?.split(':')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() && it != "null" }
            ?: emptyList()
        val target = normalizeComponent(component)
        if (entries.any { normalizeComponent(it) == target }) {
            return entries.joinToString(":")
        }
        return (entries + component).joinToString(":")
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
                        "팝업이 다른 화면 뒤에 가려졌다면 홈·최근 앱 버튼으로 팝업을 찾아 눌러 주세요."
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
