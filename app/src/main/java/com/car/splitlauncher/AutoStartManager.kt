package com.car.splitlauncher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * v1.4.8 — 오토스타트 관리자.
 *
 * - `installTag = "${context.applicationInfo.sourceDir}:${versionCode}"` 로 "이 설치본"을 구분한다.
 *   업데이트로 APK가 바뀌면 sourceDir/versionCode 가 달라져 태그가 바뀐다.
 * - 상태를 서로 다른 SharedPreferences 키로 나눠 저장해 거짓 보고를 하지 않는다.
 *   · `autostart_doze_whitelist_tag` : `dumpsys deviceidle whitelist` 로 실제 확인된 경우에만 기록
 *   · `autostart_byd_auto_tag`       : BYD `com.byd.providers.appops` 변경 + 재조회 검증까지 통과한 경우에만 기록
 *   · `autostart_byd_visited_tag`    : 사용자가 `com.byd.appstartmanagement` 설정 화면을 연 경우 기록
 *   · `autostart_last_diag`          : 마지막 진단(명령·출력·오류) 문자열
 * - BYD 오토스타트 스위치는 반전 논리다: ON(1)=차단, OFF(0)=허용.
 */
object AutoStartManager {

    const val PREFS = "car_split_prefs"
    const val KEY_DOZE_TAG = "autostart_doze_whitelist_tag"
    const val KEY_BYD_AUTO_TAG = "autostart_byd_auto_tag"
    const val KEY_BYD_VISITED_TAG = "autostart_byd_visited_tag"
    const val KEY_LAST_DIAG = "autostart_last_diag"
    const val KEY_ATTEMPTED_TAG = "autostart_attempted_tag"

    const val PACKAGE = "com.car.splitlauncher"
    const val BYD_AUTO_PACKAGE = "com.byd.appstartmanagement"
    const val BYD_APPOPS_PACKAGE = "com.byd.providers.appops"
    const val BYD_APPOPS_URI = "content://appops/"

    /** BYD 스위치 반전 논리: OFF(0) = 허용 */
    const val BYD_ALLOWED_VALUE = 0
    const val BYD_BLOCKED_VALUE = 1

    const val MAX_DIAG = 6000
    const val MAX_BLOCK_CHARS = 1200

    /** ADB 셸 1회 실행 결과 (AdbConnector.ShellOutcome 과 분리해 JVM 단위 테스트 가능) */
    data class ShellResult(
        val ok: Boolean,
        val exitCode: Int,
        val output: String,
        val message: String = ""
    )

    /** 토스트·배지용 상태 */
    enum class Badge { AUTO_ALLOWED, VISITED, NEEDS_CHECK }

    data class AutoStartState(
        val currentTag: String,
        val dozeTag: String? = null,
        val bydAutoTag: String? = null,
        val bydVisitedTag: String? = null
    ) {
        val dozeVerified: Boolean get() = dozeTag != null && dozeTag == currentTag
        val bydAutoVerified: Boolean get() = bydAutoTag != null && bydAutoTag == currentTag
        val bydVisited: Boolean get() = bydVisitedTag != null && bydVisitedTag == currentTag

        /** 자동 해제가 확인된 경우에만 AUTO_ALLOWED. 방문 기록만으로는 절대 AUTO_ALLOWED 가 되지 않는다. */
        val badge: Badge
            get() = when {
                bydAutoVerified -> Badge.AUTO_ALLOWED
                bydVisited -> Badge.VISITED
                else -> Badge.NEEDS_CHECK
            }
    }

    data class AutoEnableOutcome(
        val state: AutoStartState,
        val dozeVerifiedThisRun: Boolean,
        val bydAutoVerifiedThisRun: Boolean,
        val steps: List<String>,
        val diag: String
    )

    /** BYD appops 행에서 찾은 오토스타트 대상 정보 */
    data class BydAutoTarget(
        val packageColumn: String,
        val autoStartColumn: String,
        val currentValue: Int
    )

    // ---------------------------------------------------------------------
    // 순수 로직 (JVM 단위 테스트 대상)
    // ---------------------------------------------------------------------

    fun installTagOf(sourceDir: String, versionCode: Int): String = "$sourceDir:$versionCode"

    fun isSameInstall(tag: String?, currentTag: String): Boolean = tag != null && tag == currentTag

    /**
     * `dumpsys deviceidle whitelist` 출력에서 패키지가 whitelist 에 실제로 들어 있는지 확인한다.
     * 예: `  user,com.car.splitlauncher,10123` / `  system-excidle,com.car.splitlauncher,1000`
     */
    fun parseDozeWhitelist(output: String?, packageName: String = PACKAGE): Boolean {
        if (output.isNullOrBlank()) return false
        return output.lineSequence().any { line ->
            val columns = line.trim().split(',').map { it.trim() }
            columns.any { it == packageName }
        }
    }

    /** 셸 출력/메시지에 권한 거부(SecurityException 등)가 있는지 */
    fun looksPermissionDenied(output: String?, message: String? = null): Boolean {
        val text = listOfNotNull(output, message).joinToString("\n")
        if (text.isBlank()) return false
        val lower = text.lowercase(Locale.US)
        return PERMISSION_TOKENS.any { lower.contains(it) }
    }

    private val PERMISSION_TOKENS = listOf(
        "securityexception",
        "permission denial",
        "does not have android.permission",
        "does not have permission",
        "not allowed to",
        "requires permission",
        "permission denied"
    )

    /**
     * `content query` 출력의 각 `Row:` 줄을 컬럼 map 으로 파싱한다.
     * 예: `Row: 0 package=com.car.splitlauncher, autostart=1`
     */
    fun parseContentQueryRows(output: String?): List<Map<String, String>> {
        if (output.isNullOrBlank()) return emptyList()
        val rows = mutableListOf<Map<String, String>>()
        for (line in output.lineSequence()) {
            val trimmed = line.trim()
            if (!trimmed.startsWith("Row:")) continue
            val rest = trimmed.substring("Row:".length).trim()
            val body = rest.substringAfter(' ', "")
            if (body.isBlank()) continue
            val cols = linkedMapOf<String, String>()
            for (part in body.split(',')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val key = part.substring(0, eq).trim()
                val value = part.substring(eq + 1).trim()
                if (key.isNotEmpty()) cols[key] = value
            }
            if (cols.isNotEmpty()) rows.add(cols)
        }
        return rows
    }

    private fun isPackageColumn(name: String): Boolean {
        val n = name.lowercase(Locale.US)
        return n == "package" || n == "pkg" || n == "package_name" || n == "packagename" ||
            n == "app_package" || n == "apppackage" || n.contains("package")
    }

    private fun isAutoStartColumn(name: String): Boolean {
        val n = name.lowercase(Locale.US)
        return n.contains("autostart") || n.contains("auto_start") || n.contains("start_auto") ||
            n.contains("startauto")
    }

    private fun parseBoolInt(raw: String?): Int? {
        val v = raw?.trim()?.trim('"')?.lowercase(Locale.US) ?: return null
        return when (v) {
            "0", "false" -> 0
            "1", "true" -> 1
            else -> v.toIntOrNull()
        }
    }

    /**
     * 읽기 전용 `content query` 결과에서 패키지 열 + 정수/불리언 오토스타트 열을 가진
     * `com.car.splitlauncher` 행을 찾는다. 스키마가 다르거나 없으면 null (자동 변경 생략).
     */
    fun findBydAutoTarget(output: String?, packageName: String = PACKAGE): BydAutoTarget? {
        for (row in parseContentQueryRows(output)) {
            val pkgCol = row.keys.firstOrNull { isPackageColumn(it) } ?: continue
            val rowPkg = row[pkgCol]?.trim()?.trim('"')
            if (rowPkg != packageName) continue
            val autoCol = row.keys.firstOrNull { isAutoStartColumn(it) } ?: continue
            val value = parseBoolInt(row[autoCol]) ?: continue
            return BydAutoTarget(pkgCol, autoCol, value)
        }
        return null
    }

    /** BYD 오토스타트를 OFF(허용=0)로 바꾸는 대상 지정 content update 명령 */
    fun contentUpdateCommand(target: BydAutoTarget, packageName: String = PACKAGE): String =
        "content update --uri $BYD_APPOPS_URI --where \"${target.packageColumn}='$packageName'\" " +
            "--bind ${target.autoStartColumn}=i:$BYD_ALLOWED_VALUE"

    fun badgeText(state: AutoStartState): String = when (state.badge) {
        Badge.AUTO_ALLOWED -> "자동 허용됨"
        Badge.VISITED -> "설정 화면 확인함"
        Badge.NEEDS_CHECK -> "업데이트 후 확인 필요"
    }

    fun statusText(state: AutoStartState): String {
        val doze = if (state.dozeVerified) "허용됨" else "미확인"
        val byd = when {
            state.bydAutoVerified -> "자동 허용 확인됨 (OFF)"
            state.bydVisited -> "설정 화면 확인함 · 자동 검증 안 됨"
            else -> "확인 필요"
        }
        return "Doze 배터리 최적화 예외: $doze · BYD 오토스타트: $byd"
    }

    /** 자동 해제가 확인되지 않았고 아직 설정 화면을 열지 않은 경우에만 노란 안내를 보여 준다 */
    fun tipText(state: AutoStartState): String? =
        if (state.badge == Badge.NEEDS_CHECK) {
            "BYD 오토스타트는 업데이트 후 다시 풀어야 해요. CarSplit을 OFF(허용)로 바꿔 주세요."
        } else null

    fun shouldAutoAttempt(state: AutoStartState, attemptedTag: String?): Boolean =
        !isSameInstall(attemptedTag, state.currentTag) && (!state.dozeVerified || !state.bydAutoVerified)

    private fun block(cmd: String, r: ShellResult): String {
        val out = r.output.trim().replace('\n', ' ').take(MAX_BLOCK_CHARS)
        val msg = r.message.trim().replace('\n', ' ').take(300)
        return buildString {
            append("$ ").append(cmd).append("  → exit=").append(r.exitCode)
            if (out.isNotEmpty()) append(" | ").append(out)
            if (msg.isNotEmpty() && msg != "ok") append(" | ").append(msg)
        }
    }

    /**
     * 오토스타트 자동 해제 시도 (Step A: 표준 Doze/백그라운드 허용, Step B: BYD appops best-effort).
     *
     * Step B 는 읽기 전용 프로브로 스키마를 먼저 확인하고, `com.car.splitlauncher` 행에
     * 오토스타트 열이 명확히 있는 경우에만 대상 지정 업데이트를 한 뒤 재조회로 검증한다.
     * 권한 거부·스키마 미인식·검증 실패 시 `autostart_byd_auto_tag` 는 절대 갱신하지 않는다.
     */
    fun runAutoEnable(
        state: AutoStartState,
        adb: (String) -> ShellResult,
        packageName: String = PACKAGE
    ): AutoEnableOutcome {
        val steps = mutableListOf<String>()
        val diag = StringBuilder()
        var dozeVerifiedThisRun = false
        var bydAutoVerifiedThisRun = false
        val currentTag = state.currentTag

        fun run(cmd: String, logDiag: Boolean = true): ShellResult {
            val result = try {
                adb(cmd)
            } catch (e: Throwable) {
                ShellResult(false, -1, "", "${e.javaClass.simpleName}: ${e.message ?: ""}")
            }
            if (logDiag) diag.append(block(cmd, result)).append('\n')
            return result
        }

        // -----------------------------------------------------------------
        // Step A — 표준 Android Doze 화이트리스트 + 백그라운드 허용
        // -----------------------------------------------------------------
        run("dumpsys deviceidle whitelist +$packageName")
        run("appops set $packageName RUN_IN_BACKGROUND allow")
        run("appops set $packageName RUN_ANY_IN_BACKGROUND allow")
        val whitelist = run("dumpsys deviceidle whitelist")
        val dozeOk = !looksPermissionDenied(whitelist.output, whitelist.message) &&
            parseDozeWhitelist(whitelist.output, packageName)
        dozeVerifiedThisRun = dozeOk
        steps.add(if (dozeOk) "Doze 예외 ✓ 확인됨" else "Doze 예외 ✗ 미확인")

        // -----------------------------------------------------------------
        // Step B — BYD `com.byd.providers.appops` 읽기 전용 프로브 후 대상 지정 변경
        // -----------------------------------------------------------------
        val pathAuto = run("pm path $BYD_AUTO_PACKAGE", logDiag = false)
        val pathOps = run("pm path $BYD_APPOPS_PACKAGE", logDiag = false)
        diag.append(block("pm path $BYD_AUTO_PACKAGE", pathAuto)).append('\n')
        diag.append(block("pm path $BYD_APPOPS_PACKAGE", pathOps)).append('\n')

        val hasBydAuto = pathAuto.ok && pathAuto.output.contains("package:")
        val hasBydOps = pathOps.ok && pathOps.output.contains("package:")
        steps.add("BYD 오토스타트 앱: ${if (hasBydAuto) "있음" else "없음"} · appops 제공자: ${if (hasBydOps) "있음" else "없음"}")

        if (!hasBydOps) {
            steps.add("BYD appops 없음 — 자동 변경 생략")
        } else {
            val pkgDump = run("dumpsys package $BYD_APPOPS_PACKAGE", logDiag = false)
            diag.append(block("dumpsys package $BYD_APPOPS_PACKAGE", pkgDump)).append('\n')

            val query = run("content query --uri $BYD_APPOPS_URI")
            if (looksPermissionDenied(query.output, query.message)) {
                steps.add("BYD appops 조회 권한 거부 — 수동 설정 필요")
            } else if (!query.ok && query.output.isBlank()) {
                steps.add("BYD appops 조회 실패 (exit=${query.exitCode}) — 자동 변경 생략")
            } else {
                val target = findBydAutoTarget(query.output, packageName)
                if (target == null) {
                    steps.add("BYD appops 스키마 미인식 — 자동 변경 생략")
                } else if (target.currentValue == BYD_ALLOWED_VALUE) {
                    // 이미 OFF(허용) 상태임을 읽기 전용 조회로 확인했다
                    bydAutoVerifiedThisRun = true
                    steps.add("BYD 오토스타트 이미 OFF(허용) 확인 ✓")
                } else {
                    val updateCmd = contentUpdateCommand(target, packageName)
                    val update = run(updateCmd)
                    if (looksPermissionDenied(update.output, update.message) || !update.ok) {
                        steps.add(
                            "BYD appops 변경 실패 — 수동 설정 필요" +
                                if (looksPermissionDenied(update.output, update.message)) " (권한 거부)" else " (exit=${update.exitCode})"
                        )
                    } else {
                        val after = run("content query --uri $BYD_APPOPS_URI")
                        val verifiedTarget = if (looksPermissionDenied(after.output, after.message)) null
                        else findBydAutoTarget(after.output, packageName)
                        if (verifiedTarget != null && verifiedTarget.currentValue == BYD_ALLOWED_VALUE) {
                            bydAutoVerifiedThisRun = true
                            steps.add("BYD 오토스타트 OFF(허용) 변경·재조회 확인 ✓")
                        } else {
                            steps.add("BYD appops 변경 후 검증 실패 — 수동 설정 필요")
                        }
                    }
                }
            }
        }

        val newDozeTag = if (dozeVerifiedThisRun) currentTag else state.dozeTag
        val newBydAutoTag = if (bydAutoVerifiedThisRun) currentTag else state.bydAutoTag

        val header = buildString {
            append("[autostart] ").append(stamp()).append('\n')
            steps.forEach { append("- ").append(it).append('\n') }
            append("--- commands ---\n")
        }
        val diagText = (header + diag.toString()).trim().take(MAX_DIAG)

        val newState = state.copy(
            dozeTag = newDozeTag,
            bydAutoTag = newBydAutoTag
        )
        return AutoEnableOutcome(
            state = newState,
            dozeVerifiedThisRun = dozeVerifiedThisRun,
            bydAutoVerifiedThisRun = bydAutoVerifiedThisRun,
            steps = steps,
            diag = diagText
        )
    }

    private fun stamp(): String = try {
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.KOREA).format(Date())
    } catch (_: Throwable) {
        ""
    }

    // ---------------------------------------------------------------------
    // Android 글루 (SharedPreferences · ADB · 설정 화면 열기)
    // ---------------------------------------------------------------------

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun currentTag(context: Context): String =
        installTagOf(context.applicationInfo.sourceDir, BuildConfig.VERSION_CODE)

    fun currentState(context: Context): AutoStartState {
        val p = prefs(context)
        return AutoStartState(
            currentTag = currentTag(context),
            dozeTag = p.getString(KEY_DOZE_TAG, null),
            bydAutoTag = p.getString(KEY_BYD_AUTO_TAG, null),
            bydVisitedTag = p.getString(KEY_BYD_VISITED_TAG, null)
        )
    }

    fun loadDiag(context: Context): String =
        prefs(context).getString(KEY_LAST_DIAG, "").orEmpty()

    private fun persist(context: Context, state: AutoStartState, diag: String?) {
        val editor = prefs(context).edit()
            .putString(KEY_DOZE_TAG, state.dozeTag)
            .putString(KEY_BYD_AUTO_TAG, state.bydAutoTag)
        if (diag != null) editor.putString(KEY_LAST_DIAG, diag.take(MAX_DIAG))
        editor.apply()
    }

    /**
     * ADB 셸 함수로 오토스타트 자동 해제를 시도하고 결과를 저장한다.
     */
    fun attemptAutoEnableViaAdb(
        context: Context,
        adbShell: (String) -> ShellResult
    ): AutoEnableOutcome {
        val before = currentState(context)
        val outcome = runAutoEnable(before, adbShell)
        persist(context, outcome.state, outcome.diag)
        return outcome
    }

    /** 앱 내장 ADB(캐시 연결)로 시도. 연결 실패 등은 diag 에만 남기고 예외를 던지지 않는다. */
    fun attemptWithConnector(context: Context): AutoEnableOutcome {
        val app = context.applicationContext
        val endpoint = PresetStore.loadAdbEndpoint(app)
        return attemptAutoEnableViaAdb(app) { cmd ->
            val r = AdbConnector.executeShell(app, endpoint.host, endpoint.port, cmd)
            ShellResult(r.ok, r.exitCode, r.output, r.message)
        }
    }

    fun markAttempted(context: Context) {
        prefs(context).edit()
            .putString(KEY_ATTEMPTED_TAG, currentTag(context))
            .apply()
    }

    fun attemptedTag(context: Context): String? = prefs(context).getString(KEY_ATTEMPTED_TAG, null)

    /** ADB 인증이 이미 된 상태에서 설치본당 한 번만 자동 시도 */
    fun shouldAutoAttempt(context: Context): Boolean {
        if (!PresetStore.isAdbVerified(context)) return false
        return shouldAutoAttempt(currentState(context), attemptedTag(context))
    }

    /**
     * `오토스타트 설정 열기`: BYD 오토스타트 설정 앱(com.byd.appstartmanagement)을 연다.
     * 설치되어 있지 않으면 앱 정보 설정 화면으로 폴백하고 안내 토스트를 띄운다.
     */
    fun openBydAutoStartSettings(context: Context): Boolean {
        val app = context.applicationContext
        val launch = try {
            app.packageManager.getLaunchIntentForPackage(BYD_AUTO_PACKAGE)
        } catch (_: Exception) {
            null
        }
        if (launch != null) {
            try {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                app.startActivity(launch)
                prefs(app).edit()
                    .putString(KEY_BYD_VISITED_TAG, currentTag(app))
                    .apply()
                Toast.makeText(
                    app,
                    "BYD 오토스타트 설정에서 CarSplit을 OFF(허용)로 바꿔 주세요.",
                    Toast.LENGTH_LONG
                ).show()
                return true
            } catch (_: Exception) {
                // 아래 폴백으로
            }
        }
        val fallback = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", app.packageName, null)
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            app.startActivity(fallback)
            Toast.makeText(
                app,
                "BYD 오토스타트 설정 앱을 찾을 수 없습니다. 앱 정보 설정으로 이동합니다.",
                Toast.LENGTH_LONG
            ).show()
        } catch (_: Exception) {
            Toast.makeText(
                app,
                "오토스타트 설정 화면을 열 수 없습니다.",
                Toast.LENGTH_SHORT
            ).show()
        }
        return false
    }
}
