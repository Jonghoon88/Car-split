package com.car.splitlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
