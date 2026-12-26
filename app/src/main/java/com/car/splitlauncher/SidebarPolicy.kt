package com.car.splitlauncher

/**
 * v1.5.0 — 왼쪽 사이드바 내비게이션 레일 정책 (순수 로직).
 *
 * OverDrive 대시보드처럼 왼쪽에 메뉴를 세로로 두고, 메인 영역에는 3×2 조합 그리드만 남긴다.
 * 펼침(196dp) / 접힘(68dp) 상태는 SharedPreferences 에 저장한다.
 */
object SidebarPolicy {
    const val WIDTH_EXPANDED_DP = 196
    const val WIDTH_COLLAPSED_DP = 68
    const val ITEM_HEIGHT_DP = 46
    const val ITEM_CORNER_RADIUS_DP = 14
    const val BRAND_HEIGHT_DP = 56
    const val SECTION_LABEL_HEIGHT_DP = 28
    const val SIDEBAR_PADDING_HORIZONTAL_DP = 10

    enum class Menu(val label: String, val glyph: String) {
        PRESETS("분할 조합", "▦"),
        SENTRY("센트리 모드", "◉"),
        WALLPAPER("배경화면", "▧"),
        TIMING("타이밍 설정", "⏱"),
        SETTINGS("설정", "⚙")
    }

    /** 메뉴 항목을 눌렀을 때 여는 대상 */
    enum class Destination { STAY, SENTRY_ACTIVITY, WALLPAPER_ACTIVITY, TIMING_DIALOG, SETTINGS_DIALOG }

    fun widthDp(collapsed: Boolean): Int = if (collapsed) WIDTH_COLLAPSED_DP else WIDTH_EXPANDED_DP

    fun labelsVisible(collapsed: Boolean): Boolean = !collapsed

    fun sectionLabelsVisible(collapsed: Boolean): Boolean = !collapsed

    fun toggleGlyph(collapsed: Boolean): String = if (collapsed) "›" else "‹"

    fun toggleLabel(collapsed: Boolean): String = if (collapsed) "› 펼치기" else "‹ 접기"

    fun toggleCollapsed(collapsed: Boolean): Boolean = !collapsed

    fun isActive(item: Menu, selected: Menu): Boolean = item == selected

    /** 타이밍 설정과 설정은 서로 다른 메뉴·다이얼로그로 분리한다 */
    fun destination(menu: Menu): Destination = when (menu) {
        Menu.PRESETS -> Destination.STAY
        Menu.SENTRY -> Destination.SENTRY_ACTIVITY
        Menu.WALLPAPER -> Destination.WALLPAPER_ACTIVITY
        Menu.TIMING -> Destination.TIMING_DIALOG
        Menu.SETTINGS -> Destination.SETTINGS_DIALOG
    }

    fun featureItems(): List<Menu> = listOf(Menu.SENTRY, Menu.WALLPAPER)

    fun systemItems(): List<Menu> = listOf(Menu.TIMING, Menu.SETTINGS)

    /** 사이드바가 차지한 뒤 메인 콘텐츠에 남는 폭 (dp) */
    fun contentWidthDp(screenWidthDp: Int, collapsed: Boolean): Int =
        (screenWidthDp - widthDp(collapsed)).coerceAtLeast(0)

    /** 사이드바를 뺀 콘텐츠 폭 기준 그리드 열 수 (넓으면 3열, 좁으면 2열) */
    fun contentGridColumns(screenWidthDp: Int, collapsed: Boolean): Int =
        MainLayoutPolicy.gridSpanCount(contentWidthDp(screenWidthDp, collapsed))

    /** 접힌 사이드바 안에서 아이콘만 남는지 (텍스트 숨김) */
    fun glyphOnly(collapsed: Boolean): Boolean = collapsed

    /** 사이드바 하단 ADB 상태 문구 */
    fun adbStatusLabel(verified: Boolean): String = if (verified) "ADB 인증됨" else "ADB 연결 안 됨"
}
