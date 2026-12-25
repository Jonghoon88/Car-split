package com.car.splitlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.4.8 — 오토스타트 관리자 순수 로직 단위 테스트.
 * - installTag 일치/불일치
 * - Doze 화이트리스트 파싱
 * - SecurityException / Permission Denial / 알 수 없는 스키마 안전 처리
 * - 상태 배지 (Doze 만 성공했을 때 BYD 오토스타트를 절대 허용됨으로 표시하지 않음)
 */
class V148AutoStartTest {

    private val pkg = AutoStartManager.PACKAGE
    private val tagA = AutoStartManager.installTagOf("/data/app/base.apk", 13)
    private val tagB = AutoStartManager.installTagOf("/data/app/base.apk", 14)

    private fun ok(out: String = "") = AutoStartManager.ShellResult(true, 0, out, "ok")
    private fun fail(out: String = "", msg: String = "err") = AutoStartManager.ShellResult(false, 1, out, msg)

    // ---------------------------------------------------------------------
    // installTag
    // ---------------------------------------------------------------------

    @Test
    fun installTagMatchesOnlySameSourceDirAndVersionCode() {
        assertEquals("/data/app/base.apk:13", tagA)
        assertTrue(AutoStartManager.isSameInstall(tagA, tagA))
        assertFalse(AutoStartManager.isSameInstall(tagB, tagA))
        assertFalse(AutoStartManager.isSameInstall(null, tagA))
        // versionCode 가 같아도 sourceDir 가 다르면 다른 설치본
        val otherDir = AutoStartManager.installTagOf("/data/app/other.apk", 13)
        assertFalse(AutoStartManager.isSameInstall(otherDir, tagA))
    }

    // ---------------------------------------------------------------------
    // Doze whitelist 파싱
    // ---------------------------------------------------------------------

    @Test
    fun dozeWhitelistParsingHandlesUserSystemAndUnrelatedEntries() {
        val dump = """
            Enabled whitelist:
              system-excidle,com.android.providers.telephony,1001
              user,com.car.splitlauncher,10123
              user,com.other.app,10100
            Disabled whitelist:
              user,com.car.splitlauncher.extra,10124
        """.trimIndent()
        assertTrue(AutoStartManager.parseDozeWhitelist(dump))
        assertTrue(AutoStartManager.parseDozeWhitelist("user,$pkg,10123"))
        assertFalse(AutoStartManager.parseDozeWhitelist("user,com.other.app,10100"))
        assertFalse(AutoStartManager.parseDozeWhitelist(""))
        assertFalse(AutoStartManager.parseDozeWhitelist(null))
        assertFalse(AutoStartManager.parseDozeWhitelist("com.car.splitlauncher.extra"))
    }

    // ---------------------------------------------------------------------
    // 권한 거부 / 스키마 인식
    // ---------------------------------------------------------------------

    @Test
    fun permissionDenialDetectionCoversSecurityTokens() {
        assertTrue(AutoStartManager.looksPermissionDenied("java.lang.SecurityException: Permission Denial: reading com.byd.providers.appops"))
        assertTrue(AutoStartManager.looksPermissionDenied("", "Permission Denial: requires permission"))
        assertTrue(AutoStartManager.looksPermissionDenied("Error: does not have android.permission.READ_APP_OPS"))
        assertTrue(AutoStartManager.looksPermissionDenied("SecurityException: uid 10123 is not allowed to access content://appops"))
        assertFalse(AutoStartManager.looksPermissionDenied("Row: 0 package=com.car.splitlauncher, autostart=1"))
        assertFalse(AutoStartManager.looksPermissionDenied(""))
        assertFalse(AutoStartManager.looksPermissionDenied(null, null))
    }

    @Test
    fun contentQueryParsesRowsAndFindsAutostartColumn() {
        val out = """
            Row: 0 _id=1, package=com.car.splitlauncher, autostart=1
            Row: 1 _id=2, package=com.other.app, autostart=0
        """.trimIndent()
        val rows = AutoStartManager.parseContentQueryRows(out)
        assertEquals(2, rows.size)
        assertEquals("com.car.splitlauncher", rows[0]["package"])
        assertEquals("1", rows[0]["autostart"])

        val target = AutoStartManager.findBydAutoTarget(out)
        assertNotNull(target)
        assertEquals("package", target!!.packageColumn)
        assertEquals("autostart", target.autoStartColumn)
        assertEquals(1, target.currentValue)
        assertEquals(
            "content update --uri content://appops/ --where \"package='com.car.splitlauncher'\" --bind autostart=i:0",
            AutoStartManager.contentUpdateCommand(target)
        )
    }

    @Test
    fun findBydAutoTargetSupportsBooleanValuesAndRejectsUnknownSchema() {
        val boolRow = "Row: 0 pkg=com.car.splitlauncher, auto_start=false"
        val t = AutoStartManager.findBydAutoTarget(boolRow)
        assertNotNull(t)
        assertEquals(0, t!!.currentValue)

        val trueRow = "Row: 0 package_name=\"com.car.splitlauncher\", start_auto=true"
        assertEquals(1, AutoStartManager.findBydAutoTarget(trueRow)!!.currentValue)

        // 오토스타트 열이 없으면 인식하지 않는다
        assertNull(AutoStartManager.findBydAutoTarget("Row: 0 package=com.car.splitlauncher, state=1"))
        // 다른 패키지 행만 있으면 null
        assertNull(AutoStartManager.findBydAutoTarget("Row: 0 package=com.other, autostart=1"))
        // 출력이 비었거나 권한 거부면 null
        assertNull(AutoStartManager.findBydAutoTarget("java.lang.SecurityException: Permission Denial"))
        assertNull(AutoStartManager.findBydAutoTarget(null))
        assertNull(AutoStartManager.findBydAutoTarget(""))
    }

    // ---------------------------------------------------------------------
    // 상태 배지 — 정직성
    // ---------------------------------------------------------------------

    @Test
    fun badgeNeverClaimsAutoUnlockedFromDozeOrVisitAlone() {
        // 아무것도 확인 안 됨
        val fresh = AutoStartManager.AutoStartState(currentTag = tagA)
        assertEquals(AutoStartManager.Badge.NEEDS_CHECK, fresh.badge)
        assertEquals("업데이트 후 확인 필요", AutoStartManager.badgeText(fresh))
        assertEquals(
            "BYD 오토스타트는 업데이트 후 다시 풀어야 해요. CarSplit을 OFF(허용)로 바꿔 주세요.",
            AutoStartManager.tipText(fresh)
        )
        assertFalse(fresh.dozeVerified)
        assertFalse(fresh.bydAutoVerified)

        // Doze 만 확인 → 여전히 확인 필요 (자동 허용 아님)
        val dozeOnly = fresh.copy(dozeTag = tagA)
        assertTrue(dozeOnly.dozeVerified)
        assertFalse(dozeOnly.bydAutoVerified)
        assertEquals(AutoStartManager.Badge.NEEDS_CHECK, dozeOnly.badge)
        assertNotNull(AutoStartManager.tipText(dozeOnly))
        assertTrue(AutoStartManager.statusText(dozeOnly).contains("Doze 배터리 최적화 예외: 허용됨"))
        assertTrue(AutoStartManager.statusText(dozeOnly).contains("확인 필요"))

        // 설정 화면을 연 경우 → 확인 필요 배지는 사라지지만 자동 허용은 아니다
        val visited = dozeOnly.copy(bydVisitedTag = tagA)
        assertEquals(AutoStartManager.Badge.VISITED, visited.badge)
        assertFalse(visited.bydAutoVerified)
        assertNull(AutoStartManager.tipText(visited))
        assertEquals("설정 화면 확인함", AutoStartManager.badgeText(visited))

        // 이전 설치본 태그는 무시된다
        val oldVisited = fresh.copy(dozeTag = tagB, bydAutoTag = tagB, bydVisitedTag = tagB)
        assertEquals(AutoStartManager.Badge.NEEDS_CHECK, oldVisited.badge)
        assertFalse(oldVisited.dozeVerified)
        assertFalse(oldVisited.bydAutoVerified)
        assertFalse(oldVisited.bydVisited)

        // BYD 자동 검증까지 끝난 경우에만 자동 허용
        val unlocked = fresh.copy(dozeTag = tagA, bydAutoTag = tagA)
        assertEquals(AutoStartManager.Badge.AUTO_ALLOWED, unlocked.badge)
        assertEquals("자동 허용됨", AutoStartManager.badgeText(unlocked))
        assertNull(AutoStartManager.tipText(unlocked))
        assertTrue(AutoStartManager.statusText(unlocked).contains("자동 허용 확인됨 (OFF)"))
    }

    @Test
    fun shouldAutoAttemptRunsOncePerInstallAndStopsWhenFullyVerified() {
        val state = AutoStartManager.AutoStartState(currentTag = tagA)
        assertTrue(AutoStartManager.shouldAutoAttempt(state, attemptedTag = null))
        assertTrue(AutoStartManager.shouldAutoAttempt(state, attemptedTag = tagB))
        // 같은 설치본에서 이미 시도했으면 다시 자동 시도하지 않는다
        assertFalse(AutoStartManager.shouldAutoAttempt(state, attemptedTag = tagA))
        // Doze·BYD 모두 이 설치본에서 확인됐으면 시도할 필요 없음
        val done = state.copy(dozeTag = tagA, bydAutoTag = tagA)
        assertFalse(AutoStartManager.shouldAutoAttempt(done, attemptedTag = null))
        // Doze 만 됐으면 (BYD 미확인) 다음 설치본에서 다시 시도
        val partial = state.copy(dozeTag = tagA)
        assertTrue(AutoStartManager.shouldAutoAttempt(partial, attemptedTag = tagB))
        assertFalse(AutoStartManager.shouldAutoAttempt(partial, attemptedTag = tagA))
    }

    // ---------------------------------------------------------------------
    // runAutoEnable 오케스트레이션 (가짜 셸)
    // ---------------------------------------------------------------------

    private val whitelistDump = "Enabled whitelist:\n  user,$pkg,10123\n  user,com.other,10100"

    private class FakeShell(private val handler: (String) -> AutoStartManager.ShellResult) {
        val commands = mutableListOf<String>()
        fun shell(cmd: String): AutoStartManager.ShellResult {
            commands.add(cmd)
            return handler(cmd)
        }
    }

    @Test
    fun runAutoEnableSetsDozeTagOnlyWhenWhitelistVerified() {
        val fake = FakeShell { cmd ->
            when {
                cmd == "dumpsys deviceidle whitelist +$pkg" -> ok()
                cmd.startsWith("appops set ") -> ok()
                cmd == "dumpsys deviceidle whitelist" -> ok(whitelistDump)
                cmd.startsWith("pm path ") -> ok("")
                else -> fail("", "not found")
            }
        }
        val before = AutoStartManager.AutoStartState(currentTag = tagA)
        val outcome = AutoStartManager.runAutoEnable(before, fake::shell)

        assertTrue(outcome.dozeVerifiedThisRun)
        assertEquals(tagA, outcome.state.dozeTag)
        assertFalse(outcome.bydAutoVerifiedThisRun)
        assertNull(outcome.state.bydAutoTag)
        assertEquals(AutoStartManager.Badge.NEEDS_CHECK, outcome.state.badge)
        assertTrue(fake.commands.contains("dumpsys deviceidle whitelist +$pkg"))
        assertTrue(fake.commands.contains("appops set $pkg RUN_IN_BACKGROUND allow"))
        assertTrue(fake.commands.contains("appops set $pkg RUN_ANY_IN_BACKGROUND allow"))
        // BYD 제공자가 없으면 content update 를 시도하지 않는다
        assertFalse(fake.commands.any { it.startsWith("content update") })
        assertTrue(outcome.diag.contains("dumpsys deviceidle whitelist"))
        assertTrue(outcome.diag.length <= AutoStartManager.MAX_DIAG)
    }

    @Test
    fun runAutoEnableDoesNotSetDozeTagWhenWhitelistMissing() {
        val fake = FakeShell { cmd ->
            when {
                cmd == "dumpsys deviceidle whitelist" -> ok("Enabled whitelist:\n  user,com.other,1000")
                else -> fail("", "err")
            }
        }
        val outcome = AutoStartManager.runAutoEnable(AutoStartManager.AutoStartState(tagA), fake::shell)
        assertFalse(outcome.dozeVerifiedThisRun)
        assertNull(outcome.state.dozeTag)
        assertTrue(outcome.steps.any { it.contains("미확인") })
    }

    @Test
    fun runAutoEnableHandlesPermissionDeniedSafely() {
        val fake = FakeShell { cmd ->
            when {
                cmd == "dumpsys deviceidle whitelist" -> ok(whitelistDump)
                cmd == "pm path ${AutoStartManager.BYD_APPOPS_PACKAGE}" -> ok("package:/system/app/BydAppOps/BydAppOps.apk")
                cmd == "content query --uri ${AutoStartManager.BYD_APPOPS_URI}" ->
                    fail("java.lang.SecurityException: Permission Denial: reading com.byd.providers.appops", "Permission Denial")
                else -> ok()
            }
        }
        val outcome = AutoStartManager.runAutoEnable(AutoStartManager.AutoStartState(tagA), fake::shell)
        assertTrue(outcome.dozeVerifiedThisRun)
        assertEquals(tagA, outcome.state.dozeTag)
        assertFalse(outcome.bydAutoVerifiedThisRun)
        assertNull(outcome.state.bydAutoTag)
        assertTrue(outcome.steps.any { it.contains("권한 거부") })
        assertFalse(fake.commands.any { it.startsWith("content update") })
        assertTrue(outcome.diag.contains("SecurityException"))
    }

    @Test
    fun runAutoEnableSkipsUnknownSchemaWithoutUpdate() {
        val fake = FakeShell { cmd ->
            when {
                cmd == "dumpsys deviceidle whitelist" -> ok(whitelistDump)
                cmd == "pm path ${AutoStartManager.BYD_APPOPS_PACKAGE}" -> ok("package:/system/app/BydAppOps.apk")
                cmd == "content query --uri ${AutoStartManager.BYD_APPOPS_URI}" ->
                    ok("Row: 0 package=com.car.splitlauncher, state=1, mode=3")
                else -> ok()
            }
        }
        val outcome = AutoStartManager.runAutoEnable(AutoStartManager.AutoStartState(tagA), fake::shell)
        assertFalse(outcome.bydAutoVerifiedThisRun)
        assertNull(outcome.state.bydAutoTag)
        assertTrue(outcome.steps.any { it.contains("스키마 미인식") })
        assertFalse(fake.commands.any { it.startsWith("content update") })
    }

    @Test
    fun runAutoEnableUpdatesBydAndVerifiesByRequery() {
        var queried = 0
        val fake = FakeShell { cmd ->
            when {
                cmd == "dumpsys deviceidle whitelist" -> ok(whitelistDump)
                cmd == "pm path ${AutoStartManager.BYD_AUTO_PACKAGE}" -> ok("package:/system/app/AppStart/app.apk")
                cmd == "pm path ${AutoStartManager.BYD_APPOPS_PACKAGE}" -> ok("package:/system/app/BydAppOps.apk")
                cmd == "content query --uri ${AutoStartManager.BYD_APPOPS_URI}" -> {
                    queried++
                    if (queried == 1) ok("Row: 0 package=com.car.splitlauncher, autostart=1")
                    else ok("Row: 0 package=com.car.splitlauncher, autostart=0")
                }
                cmd.startsWith("content update") -> ok("Updated 1 rows")
                else -> ok()
            }
        }
        val outcome = AutoStartManager.runAutoEnable(AutoStartManager.AutoStartState(tagA), fake::shell)
        assertTrue(outcome.dozeVerifiedThisRun)
        assertTrue(outcome.bydAutoVerifiedThisRun)
        assertEquals(tagA, outcome.state.dozeTag)
        assertEquals(tagA, outcome.state.bydAutoTag)
        assertEquals(AutoStartManager.Badge.AUTO_ALLOWED, outcome.state.badge)
        val update = fake.commands.firstOrNull { it.startsWith("content update") }
        assertNotNull(update)
        assertTrue(update!!.contains("--where \"package='com.car.splitlauncher'\""))
        assertTrue(update.contains("--bind autostart=i:0"))
        assertEquals(2, queried)
        assertTrue(outcome.steps.any { it.contains("재조회 확인") })
    }

    @Test
    fun runAutoEnableAlreadyAllowedIsVerifiedWithoutUpdate() {
        val fake = FakeShell { cmd ->
            when {
                cmd == "dumpsys deviceidle whitelist" -> ok(whitelistDump)
                cmd == "pm path ${AutoStartManager.BYD_APPOPS_PACKAGE}" -> ok("package:/system/app/BydAppOps.apk")
                cmd == "content query --uri ${AutoStartManager.BYD_APPOPS_URI}" ->
                    ok("Row: 0 package=com.car.splitlauncher, autostart=0")
                else -> ok()
            }
        }
        val outcome = AutoStartManager.runAutoEnable(AutoStartManager.AutoStartState(tagA), fake::shell)
        assertTrue(outcome.bydAutoVerifiedThisRun)
        assertEquals(tagA, outcome.state.bydAutoTag)
        assertFalse(fake.commands.any { it.startsWith("content update") })
    }

    @Test
    fun runAutoEnableDoesNotMarkBydWhenRequeryStillBlocked() {
        val fake = FakeShell { cmd ->
            when {
                cmd == "dumpsys deviceidle whitelist" -> ok(whitelistDump)
                cmd == "pm path ${AutoStartManager.BYD_APPOPS_PACKAGE}" -> ok("package:/system/app/BydAppOps.apk")
                cmd == "content query --uri ${AutoStartManager.BYD_APPOPS_URI}" ->
                    ok("Row: 0 package=com.car.splitlauncher, autostart=1")
                cmd.startsWith("content update") -> ok("Updated 1 rows")
                else -> ok()
            }
        }
        val outcome = AutoStartManager.runAutoEnable(AutoStartManager.AutoStartState(tagA), fake::shell)
        assertFalse(outcome.bydAutoVerifiedThisRun)
        assertNull(outcome.state.bydAutoTag)
        assertTrue(outcome.steps.any { it.contains("검증 실패") })
    }

    @Test
    fun runAutoEnableKeepsPreviousTagAndSurvivesShellExceptions() {
        val before = AutoStartManager.AutoStartState(currentTag = tagA, dozeTag = tagA, bydAutoTag = tagA)
        val outcome = AutoStartManager.runAutoEnable(before, adb = { throw IllegalStateException("ADB 끊김") })
        assertFalse(outcome.dozeVerifiedThisRun)
        assertFalse(outcome.bydAutoVerifiedThisRun)
        // 이전 설치본의 확인 기록을 지어내지 않는다 (실패해도 기존 값 유지)
        assertEquals(tagA, outcome.state.dozeTag)
        assertEquals(tagA, outcome.state.bydAutoTag)
        assertTrue(outcome.diag.contains("IllegalStateException"))
    }
}
