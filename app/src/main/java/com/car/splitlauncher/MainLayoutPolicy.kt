package com.car.splitlauncher

/**
 * v1.4.6 — 메인 화면 레이아웃 정책.
 *
 * BYD DiLink 가로 태블릿(약 1280dp 폭, 1920×1080 @ 240dpi 기준)에서
 * 조합 카드를 3열 × 2줄 = 한 화면에 6조합으로 보여 준다.
 * 화면 폭이 600dp 미만인 세로/소형 기기에서는 2열로 줄인다.
 */
object MainLayoutPolicy {
    /** 가로 태블릿(DiLink) 그리드 열 수 */
    const val GRID_COLUMNS = 3
    /** 600dp 미만 좁은 화면의 그리드 열 수 */
    const val GRID_COLUMNS_NARROW = 2
    /** 3열을 쓰는 최소 화면 폭 (dp) */
    const val NARROW_WIDTH_THRESHOLD_DP = 600
    /** 한 화면에 들어가는 행 수 */
    const val VISIBLE_ROWS = 2
    /** 한 화면에 보이는 조합 수 (3 × 2 = 6) */
    const val COMBOS_PER_SCREEN = GRID_COLUMNS * VISIBLE_ROWS
    /** v1.5.1 — 그리드 끝에 항상 붙는 「+ 새 분할 조합 추가」 카드 수 */
    const val ADD_PRESET_CARD_COUNT = 1

    // 주요 치수 (dp) — activity_main.xml / item_preset.xml 과 동일하게 유지
    const val SCREEN_PADDING_HORIZONTAL_DP = 16
    const val SCREEN_PADDING_TOP_DP = 10
    const val SCREEN_PADDING_BOTTOM_DP = 14
    const val HEADER_HEIGHT_DP = 44
    const val HEADER_BUTTON_HEIGHT_DP = 36
    const val STATUS_BAR_MARGIN_TOP_DP = 10
    const val STATUS_BAR_BUTTON_HEIGHT_DP = 34
    const val STATUS_BAR_PADDING_VERTICAL_DP = 7
    const val STATUS_BAR_BUTTON_MIN_HEIGHT_ONE_LINE_DP = 48
    const val GRID_MARGIN_TOP_DP = 6
    const val CARD_MARGIN_DP = 5
    const val CARD_PADDING_DP = 12
    const val CARD_CORNER_RADIUS_DP = 20
    const val CARD_ICON_DP = 30
    const val CARD_ICON_TILE_PADDING_DP = 6
    const val CARD_NAME_BLOCK_HEIGHT_DP = 53
    const val CARD_RUN_BUTTON_HEIGHT_DP = 40
    const val CARD_ACTION_BUTTON_HEIGHT_DP = 36

    /** 화면 폭(dp)에 따른 그리드 열 수: 600dp 이상이면 3열, 그 미만이면 2열. */
    fun gridSpanCount(screenWidthDp: Int): Int =
        if (screenWidthDp >= NARROW_WIDTH_THRESHOLD_DP) GRID_COLUMNS else GRID_COLUMNS_NARROW

    /** 조합 개수를 spanCount열 그리드에 놓았을 때 필요한 행 수. */
    fun gridRows(count: Int, spanCount: Int = GRID_COLUMNS): Int {
        if (count <= 0) return 0
        val cols = spanCount.coerceAtLeast(1)
        return (count + cols - 1) / cols
    }

    /** 한 화면(VISIBLE_ROWS 행)에 스크롤 없이 보이는 조합 수. */
    fun combosOnOneScreen(spanCount: Int = GRID_COLUMNS, rows: Int = VISIBLE_ROWS): Int =
        spanCount.coerceAtLeast(1) * rows.coerceAtLeast(0)

    /** 조합이 한 화면(기본 3×2)에 모두 들어가는지. */
    fun fitsOnOneScreen(count: Int, spanCount: Int = GRID_COLUMNS, rows: Int = VISIBLE_ROWS): Boolean =
        gridRows(count, spanCount) <= rows

    // -----------------------------------------------------------------
    // v1.5.1 — 헤더의 「+ 새 조합 추가」 버튼을 없앴으므로 추가 카드는 그리드 끝에 항상 붙는다.
    // 조합이 6개를 넘어도 마지막 카드로 남아 스크롤로 언제든 닿을 수 있다.
    // -----------------------------------------------------------------
    /** 그리드 전체 칸 수 = 저장된 조합 수 + 추가 카드 1칸 */
    fun gridItemCount(presetCount: Int): Int =
        presetCount.coerceAtLeast(0) + ADD_PRESET_CARD_COUNT

    /** 추가 카드의 인덱스 (조합 바로 다음 칸) */
    fun addPresetCardIndex(presetCount: Int): Int = presetCount.coerceAtLeast(0)

    /** 카드 한 장의 대략적인 높이(dp) — 3×2 배치 검증용. */
    fun estimatedCardHeightDp(): Int {
        // 상단 아이콘 타일(30 + 6×2 = 42) vs 이름 2줄(15sp×2) + 앱 이름(12sp) → 이름 블록(53dp)이 더 큼
        val badgeRunRow = 8 + CARD_RUN_BUTTON_HEIGHT_DP
        val actionRow = 6 + CARD_ACTION_BUTTON_HEIGHT_DP
        return CARD_PADDING_DP * 2 + CARD_NAME_BLOCK_HEIGHT_DP + badgeRunRow + actionRow
    }
}

/**
 * v1.4.6 — 콤팩트 상태 바 문구/표시 정책 (순수 로직).
 * 상태 점 옆 문구, ADB/권한 버튼 라벨, 안내 문구 펼침 여부를 한곳에서 결정한다.
 */
object CompactStatusPolicy {
    const val STATUS_ON = "접근성 켜짐"
    const val STATUS_OFF = "접근성 꺼짐"
    const val ADB_BADGE = "ADB 인증됨"
    const val ADB_CONNECTING = "ADB 인증 대기 중…"
    const val ADB_RECONNECT = "ADB 재연결"
    const val ADB_CONNECT = "ADB 인증"
    const val OPEN_SETTINGS = "설정 열기"
    const val GRANT_ACCESSIBILITY = "권한 켜기"

    fun statusLabel(accessibilityOn: Boolean): String = if (accessibilityOn) STATUS_ON else STATUS_OFF

    fun adbButtonLabel(adbVerified: Boolean, connecting: Boolean = false): String = when {
        connecting -> ADB_CONNECTING
        adbVerified -> ADB_RECONNECT
        else -> ADB_CONNECT
    }

    fun accessibilityButtonLabel(accessibilityOn: Boolean): String =
        if (accessibilityOn) OPEN_SETTINGS else GRANT_ACCESSIBILITY

    /** 안내 문구는 접근성이 꺼졌거나 ADB 인증 대기 중일 때만 펼친다 (평소 1줄 유지). */
    fun hintVisible(accessibilityOn: Boolean, connecting: Boolean): Boolean =
        connecting || !accessibilityOn
}
