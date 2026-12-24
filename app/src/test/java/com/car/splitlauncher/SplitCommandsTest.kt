package com.car.splitlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitCommandsTest {

    private val ourService = AdbConnector.ACCESSIBILITY_COMPONENT

    @Test
    fun launchCommandsUseSplitWindowingModesAndFlags() {
        assertEquals(
            "am start -n com.a/.A --windowingMode 3 -f 0x10000000",
            SplitCommands.launchSplitPrimary("com.a/.A")
        )
        assertEquals(
            "am start -n com.a/.A -f 0x10000000",
            SplitCommands.launchPlain("com.a/.A")
        )
        assertEquals(
            "am start -n com.b/.B --windowingMode 4 -f 0x10001000",
            SplitCommands.launchSplitSecondary("com.b/.B")
        )
        assertEquals(
            "am start -n com.b/.B -f 0x18001000",
            SplitCommands.launchAdjacent("com.b/.B")
        )
    }

    @Test
    fun swipeForRatioHorizontalMovesFromCenterToRatio() {
        // 2048 x 1536, 70% -> x = round(2048 * 0.7) = 1434, 시작은 화면 중앙 (1024, 768)
        assertEquals(
            "input swipe 1024 768 1434 768 350",
            SplitCommands.swipeForRatio(70, false, 2048, 1536, 350)
        )
        assertEquals(
            "input swipe 1024 768 614 768 350",
            SplitCommands.swipeForRatio(30, false, 2048, 1536, 350)
        )
    }

    @Test
    fun swipeForRatioVerticalMovesYOnly() {
        // 1536 * 0.30 = 460.8 -> 461
        assertEquals(
            "input swipe 1024 768 1024 461 400",
            SplitCommands.swipeForRatio(30, true, 2048, 1536, 400)
        )
    }

    @Test
    fun swipeForRatioClampsRatioAndDuration() {
        assertEquals(
            "input swipe 1024 768 512 768 350",
            SplitCommands.swipeForRatio(10, false, 2048, 1536, 350)
        )
        assertEquals(
            "input swipe 1024 768 1536 768 2000",
            SplitCommands.swipeForRatio(90, false, 2048, 1536, 99999)
        )
        assertTrue(SplitCommands.swipeForRatio(50, false, 2048, 1536, 1).endsWith(" 100"))
    }

    @Test
    fun serviceListHelpersPreserveOtherServices() {
        val other = "com.other.service/.OtherService"
        val existing = "$other:$ourService"

        assertTrue(AdbConnector.serviceListContains(existing, ourService))
        assertTrue(AdbConnector.serviceListContains("$other:com.car.splitlauncher/.SplitScreenService", ourService))
        assertFalse(AdbConnector.serviceListContains(other, ourService))

        // 이미 들어 있으면 중복 추가하지 않는다
        assertEquals(existing, AdbConnector.mergeServices(existing, ourService))
        // 없으면 뒤에 이어붙인다
        assertEquals("$other:$ourService", AdbConnector.mergeServices(other, ourService))
        assertEquals(ourService, AdbConnector.mergeServices("", ourService))
        assertEquals(ourService, AdbConnector.mergeServices(null, ourService))

        // 재바인딩용 제거: 우리 서비스만 빠지고 나머지는 남는다
        assertEquals(other, AdbConnector.removeService(existing, ourService))
        assertEquals("", AdbConnector.removeService(ourService, ourService))
        assertEquals(other, AdbConnector.removeService(other, ourService))
    }

    @Test
    fun shellErrorDetection() {
        assertFalse(AdbConnector.looksLikeShellError(null))
        assertFalse(AdbConnector.looksLikeShellError(""))
        assertFalse(
            AdbConnector.looksLikeShellError(
                "Starting: Intent { cmp=com.nhn.android.nmap/.MapActivity }\nWarning: Activity not started, its current task has been brought to the front"
            )
        )
        assertTrue(AdbConnector.looksLikeShellError("Error: Unknown option: --windowingMode"))
        assertTrue(AdbConnector.looksLikeShellError("Error: Activity not started, unable to resolve Intent"))
        assertTrue(AdbConnector.looksLikeShellError("java.lang.SecurityException: Permission Denial: starting Intent"))
    }

    // ---------------------------------------------------------------------
    // v1.4.3 — wm size · 분할선 좌표 파싱 · 실제 위치에서 스와이프 · 스택 확인
    // ---------------------------------------------------------------------

    @Test
    fun parseWmSizePrefersOverrideSize() {
        assertEquals(
            SplitCommands.ScreenSize(1920, 1080),
            SplitCommands.parseWmSize("Physical size: 1920x1080\n")
        )
        assertEquals(
            SplitCommands.ScreenSize(1920, 1000),
            SplitCommands.parseWmSize("Physical size: 1920x1080\nOverride size: 1920x1000\n")
        )
        assertNull(SplitCommands.parseWmSize(""))
        assertNull(SplitCommands.parseWmSize(null))
        assertNull(SplitCommands.parseWmSize("Unknown command"))
    }

    @Test
    fun parseDividerCenterReadsDockedStackDividerFrame() {
        val dumpsys = """
            WINDOW MANAGER WINDOWS (dumpsys window windows)
              Window #3 Window{a1 u0 com.nhn.android.nmap/com.nhn.android.nmap.MapActivity}:
                mFrame=[0,0][1152,1080] last=[0,0][1152,1080]
              Window #8 Window{67faf21 u0 DockedStackDivider}:
                mAttrs={(0,0)(16xfill) ty=DOCK_DIVIDER fmt=TRANSLUCENT}
                mFrame=[1144,0][1160,1080] last=[1144,0][1160,1080]
                isVisible=true
              Window #9 Window{b2 u0 app.revanced.android.apps.youtube.music/.MainActivity}:
                mFrame=[1160,0][1920,1080]
        """.trimIndent()
        // 좌우 분할: x 중심 = (1144 + 1160) / 2
        assertEquals(1152, SplitCommands.parseDividerCenter(dumpsys, vertical = false))
        // 상하 분할을 찾을 때는 세로 막대라 방향이 맞지 않아 null
        assertNull(SplitCommands.parseDividerCenter(dumpsys, vertical = true))
    }

    @Test
    fun parseDividerCenterHorizontalAndHiddenWindows() {
        val horizontal = """
              Window #4 Window{aaa u0 DockedStackDivider}:
                mFrame=[0,648][1920,664] last=[0,648][1920,664]
                isVisible=true
        """.trimIndent()
        // 상하 분할: y 중심 = (648 + 664) / 2 = 656
        assertEquals(656, SplitCommands.parseDividerCenter(horizontal, vertical = true))
        assertNull(SplitCommands.parseDividerCenter(horizontal, vertical = false))

        // 숨겨진 분할선(0 크기)만 있으면 null
        val hidden = """
              Window #8 Window{cf3a6da u0 DockedStackDivider}:
                mFrame=[0,0][0,0] last=[0,0][0,0]
                isVisible=false
              Window #9 Window{eee u0 com.example/.Main}:
                mFrame=[0,0][1080,1920]
        """.trimIndent()
        assertNull(SplitCommands.parseDividerCenter(hidden, vertical = false))
        assertNull(SplitCommands.parseDividerCenter("", vertical = false))
    }

    @Test
    fun parseDividerCenterFallsBackToDividerRect() {
        val dump = "  mDividerRect=Rect(944, 0 - 976, 1080)\n"
        assertEquals(960, SplitCommands.parseDividerCenter(dump, vertical = false))
    }

    @Test
    fun swipeForRatioStartsFromDetectedDividerPosition() {
        // 1920 x 1080, 실제 분할선 x=1152 에서 70% (1344) 까지
        assertEquals(
            "input swipe 1152 540 1344 540 350",
            SplitCommands.swipeForRatio(70, false, 1920, 1080, 350, 1152)
        )
        // start 가 가장자리 밖이면 안전 범위로 제한
        assertEquals(
            "input swipe 1728 540 1344 540 350",
            SplitCommands.swipeForRatio(70, false, 1920, 1080, 350, 1900)
        )
        // start 없으면 기존처럼 중앙 50% 출발
        assertEquals(
            "input swipe 960 540 1344 540 350",
            SplitCommands.swipeForRatio(70, false, 1920, 1080, 350, null)
        )
        // 상하 분할: start 는 y 좌표
        assertEquals(
            "input swipe 960 648 960 324 350",
            SplitCommands.swipeForRatio(30, true, 1920, 1080, 350, 648)
        )
    }

    @Test
    fun targetDividerPxMatchesRatioAndClamps() {
        assertEquals(1152, SplitCommands.targetDividerPx(60, false, 1920, 1080))
        assertEquals(324, SplitCommands.targetDividerPx(30, true, 1920, 1080))
        // 10% → 25% 로 제한 (1920 * 0.25 = 480)
        assertEquals(480, SplitCommands.targetDividerPx(10, false, 1920, 1080))
    }

    @Test
    fun parseSplitStacksReadsPrimaryAndSecondaryPackages() {
        val dump = """
            ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)
            Display #0 (activities from top to bottom):
              Stack #1: type=standard mode=fullscreen
              mBounds=Rect(0, 0 - 1920, 1080)
                * TaskRecord{aaa #1 A=com.android.launcher3 U=0 StackId=1 sz=1}
              Stack #7: type=standard mode=split-screen-primary
              isSleeping=false
              mBounds=Rect(0, 0 - 1152, 1080)
                Task id #41
                * TaskRecord{bbb #41 A=com.nhn.android.nmap U=0 StackId=7 sz=1}
                  * Hist #0: ActivityRecord{ccc u0 com.nhn.android.nmap/.MapActivity t41}
              Stack #8: type=standard mode=split-screen-secondary
              mBounds=Rect(1152, 0 - 1920, 1080)
                * TaskRecord{ddd #52 A=app.revanced.android.apps.youtube.music U=0 StackId=8 sz=1}
                  * Hist #0: ActivityRecord{eee u0 app.revanced.android.apps.youtube.music/.MainActivity t52}
              Stack #2: type=home mode=fullscreen
                * TaskRecord{fff #2 A=com.byd.launcher U=0 StackId=2 sz=1}
        """.trimIndent()
        val stacks = SplitCommands.parseSplitStacks(dump)
        assertEquals(setOf("com.nhn.android.nmap"), stacks.primary)
        assertEquals(setOf("app.revanced.android.apps.youtube.music"), stacks.secondary)
        assertFalse(stacks.primary.contains("com.android.launcher3"))
        assertFalse(stacks.secondary.contains("com.byd.launcher"))
        assertFalse(SplitCommands.shouldRePromoteLeft(stacks, "com.nhn.android.nmap"))
        assertFalse(SplitCommands.shouldReLaunchSecondary(stacks, "app.revanced.android.apps.youtube.music"))
    }

    @Test
    fun displacedLeftAndPickerSecondaryAreDetected() {
        // 실차 제보처럼 primary 에 오른쪽 앱, secondary 가 비었거나 앱 선택창인 상태
        val displaced = SplitCommands.SplitStacks(
            primary = setOf("app.revanced.android.apps.youtube.music"),
            secondary = emptySet()
        )
        assertTrue(SplitCommands.shouldRePromoteLeft(displaced, "com.nhn.android.nmap"))
        assertTrue(SplitCommands.shouldReLaunchSecondary(displaced, "app.revanced.android.apps.youtube.music"))

        val leftInSecondary = SplitCommands.SplitStacks(
            primary = setOf("com.byd.apppicker"),
            secondary = setOf("com.nhn.android.nmap")
        )
        assertTrue(SplitCommands.shouldRePromoteLeft(leftInSecondary, "com.nhn.android.nmap"))

        // 파싱 자체가 비면 아무 것도 하지 않는다
        val empty = SplitCommands.SplitStacks()
        assertFalse(SplitCommands.shouldRePromoteLeft(empty, "com.nhn.android.nmap"))
        assertFalse(SplitCommands.shouldReLaunchSecondary(empty, "app.revanced.android.apps.youtube.music"))
        assertFalse(SplitCommands.shouldRePromoteLeft(empty, ""))
    }
}
