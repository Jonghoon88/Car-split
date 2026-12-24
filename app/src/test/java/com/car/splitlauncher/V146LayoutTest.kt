package com.car.splitlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.4.6 — 메인 화면 UI 개편(콤팩트 상태 바 + 3열 × 2줄 그리드) 순수 로직 단위 테스트.
 * - DiLink 가로 화면(약 1280dp) 3열, 좁은 화면 2열
 * - 3×2 그리드에 6조합이 한 화면에 들어가는지
 * - 콤팩트 상태 바 라벨/안내 펼침 정책
 * - 카드 비율·방향 배지 문구 (`7:3 · 좌우`)
 */
class V146LayoutTest {

    @Test
    fun diLinkLandscapeUsesThreeColumns() {
        // 1920×1080 @ 240dpi = 1280dp 폭 → 3열
        assertEquals(3, MainLayoutPolicy.gridSpanCount(1280))
        assertEquals(3, MainLayoutPolicy.gridSpanCount(960))
        assertEquals(3, MainLayoutPolicy.gridSpanCount(600))
        // 600dp 미만의 세로/소형 화면 → 2열
        assertEquals(2, MainLayoutPolicy.gridSpanCount(599))
        assertEquals(2, MainLayoutPolicy.gridSpanCount(411))
        assertEquals(3, MainLayoutPolicy.GRID_COLUMNS)
        assertEquals(2, MainLayoutPolicy.GRID_COLUMNS_NARROW)
        assertEquals(600, MainLayoutPolicy.NARROW_WIDTH_THRESHOLD_DP)
    }

    @Test
    fun sixCombosFitInThreeByTwoGrid() {
        assertEquals(2, MainLayoutPolicy.VISIBLE_ROWS)
        assertEquals(6, MainLayoutPolicy.COMBOS_PER_SCREEN)
        assertEquals(6, MainLayoutPolicy.combosOnOneScreen())
        assertEquals(2, MainLayoutPolicy.gridRows(6))
        assertEquals(2, MainLayoutPolicy.gridRows(4))
        assertEquals(0, MainLayoutPolicy.gridRows(0))
        assertEquals(3, MainLayoutPolicy.gridRows(7))
        assertEquals(3, MainLayoutPolicy.gridRows(9))

        assertTrue(MainLayoutPolicy.fitsOnOneScreen(1))
        assertTrue(MainLayoutPolicy.fitsOnOneScreen(6))
        assertFalse(MainLayoutPolicy.fitsOnOneScreen(7))

        // 좁은 화면 2열에서는 4조합이 한 화면
        assertEquals(4, MainLayoutPolicy.combosOnOneScreen(2))
        assertEquals(3, MainLayoutPolicy.gridRows(5, spanCount = 2))
    }

    @Test
    fun compactDimensionsMatchLayoutContract() {
        assertEquals(16, MainLayoutPolicy.SCREEN_PADDING_HORIZONTAL_DP)
        assertEquals(44, MainLayoutPolicy.HEADER_HEIGHT_DP)
        assertEquals(36, MainLayoutPolicy.HEADER_BUTTON_HEIGHT_DP)
        assertEquals(34, MainLayoutPolicy.STATUS_BAR_BUTTON_HEIGHT_DP)
        assertEquals(5, MainLayoutPolicy.CARD_MARGIN_DP)
        assertEquals(12, MainLayoutPolicy.CARD_PADDING_DP)
        assertEquals(20, MainLayoutPolicy.CARD_CORNER_RADIUS_DP)
        assertEquals(30, MainLayoutPolicy.CARD_ICON_DP)
        assertEquals(40, MainLayoutPolicy.CARD_RUN_BUTTON_HEIGHT_DP)
        assertEquals(36, MainLayoutPolicy.CARD_ACTION_BUTTON_HEIGHT_DP)

        // 카드 한 장은 약 167dp — 두 줄(2×167 + 여백)이 1280×720dp 화면의 콘텐츠 영역에 여유 있게 들어간다
        val card = MainLayoutPolicy.estimatedCardHeightDp()
        assertEquals(167, card)
        val twoRows = 2 * (card + 2 * MainLayoutPolicy.CARD_MARGIN_DP)
        val chrome = MainLayoutPolicy.SCREEN_PADDING_TOP_DP +
            MainLayoutPolicy.HEADER_HEIGHT_DP +
            MainLayoutPolicy.STATUS_BAR_MARGIN_TOP_DP +
            MainLayoutPolicy.STATUS_BAR_PADDING_VERTICAL_DP * 2 +
            MainLayoutPolicy.STATUS_BAR_BUTTON_HEIGHT_DP +
            MainLayoutPolicy.GRID_MARGIN_TOP_DP +
            MainLayoutPolicy.SCREEN_PADDING_BOTTOM_DP + 30
        assertTrue("total=${chrome + twoRows}", chrome + twoRows <= 560)
    }

    @Test
    fun badgeLabelShowsRatioAndOrientation() {
        assertEquals("7:3 · 좌우", Preset(ratio = 70, vertical = false).badgeLabel())
        assertEquals("6:4 · 좌우", Preset(ratio = 60, vertical = false).badgeLabel())
        assertEquals("5:5 · 상하", Preset(ratio = 50, vertical = true).badgeLabel())
        assertEquals("55:45 · 상하", Preset(ratio = 55, vertical = true).badgeLabel())
        assertEquals("75:25 · 좌우", Preset(ratio = 75, vertical = false).badgeLabel())
        assertEquals("좌우", Preset(vertical = false).orientationLabel())
        assertEquals("상하", Preset(vertical = true).orientationLabel())
    }

    @Test
    fun compactStatusPolicyLabelsAndHintVisibility() {
        assertEquals("접근성 켜짐", CompactStatusPolicy.statusLabel(true))
        assertEquals("접근성 꺼짐", CompactStatusPolicy.statusLabel(false))
        assertEquals("ADB 인증됨", CompactStatusPolicy.ADB_BADGE)

        // 인증됨 → 재연결, 미인증 → 인증, 연결 중 → 대기 문구
        assertEquals("ADB 재연결", CompactStatusPolicy.adbButtonLabel(adbVerified = true))
        assertEquals("ADB 인증", CompactStatusPolicy.adbButtonLabel(adbVerified = false))
        assertEquals("ADB 인증 대기 중…", CompactStatusPolicy.adbButtonLabel(adbVerified = true, connecting = true))

        assertEquals("설정 열기", CompactStatusPolicy.accessibilityButtonLabel(true))
        assertEquals("권한 켜기", CompactStatusPolicy.accessibilityButtonLabel(false))

        // 켜짐 + 유휴 → 1줄 유지(안내 숨김). 꺼짐 또는 인증 대기 중 → 안내 펼침
        assertFalse(CompactStatusPolicy.hintVisible(accessibilityOn = true, connecting = false))
        assertTrue(CompactStatusPolicy.hintVisible(accessibilityOn = false, connecting = false))
        assertTrue(CompactStatusPolicy.hintVisible(accessibilityOn = true, connecting = true))
        assertTrue(CompactStatusPolicy.hintVisible(accessibilityOn = false, connecting = true))
    }
}
