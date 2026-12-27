package com.car.splitlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v1.5.1 — 메인 화면 중복 버튼 제거 · 사이드바 ADB 알약(탭하면 재연결) 단위 테스트.
 * - 헤더의 인라인 `+ 새 조합 추가`·상단 ADB 상태 바(ADB 재연결 · 설정 열기) 제거
 * - 그리드 끝 `+ 새 분할 조합 추가` 카드가 조합이 6개를 넘어도 항상 마지막 칸으로 남는다
 * - 사이드바 하단 ADB 알약: 인증됨 `탭해서 재연결` / 미인증 `탭해서 인증` / 연결 중 `연결 중…`
 * - 사이드바 `설정` 항목에 중복 `업데이트` 배지 없음
 */
class V151FeaturesTest {

    private fun repoRoot(): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            if (File(dir, "app/src/main/res/layout/activity_main.xml").isFile) return dir
            dir = dir.parentFile
        }
        throw AssertionError("Car-split 저장소 루트를 찾지 못했습니다: ${File("").absolutePath}")
    }

    private fun layout(name: String): String =
        File(repoRoot(), "app/src/main/res/layout/$name").readText(Charsets.UTF_8)

    /** 주석(설명 문구)을 빼고 실제 뷰/속성만 남긴다 */
    private fun layoutNoComments(name: String): String =
        layout(name).replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")

    private fun source(name: String): String =
        File(repoRoot(), "app/src/main/java/com/car/splitlauncher/$name").readText(Charsets.UTF_8)

    private fun drawable(name: String): String =
        File(repoRoot(), "app/src/main/res/drawable/$name").readText(Charsets.UTF_8)

    // ---------------------------------------------------------------------
    // 1. 사이드바 하단 ADB 알약 문구/접근성 설명
    // ---------------------------------------------------------------------

    @Test
    fun sidebarAdbPillLabelsForEveryState() {
        assertEquals("ADB 인증됨", SidebarPolicy.adbStatusLabel(true))
        assertEquals("ADB 연결 안 됨", SidebarPolicy.adbStatusLabel(false))

        // 인증됨 → 탭하면 재연결
        assertEquals("탭해서 재연결", SidebarPolicy.adbPillHint(verified = true))
        assertEquals("탭해서 재연결", SidebarPolicy.adbPillHint(verified = true, connecting = false))
        // 미인증 → 탭하면 인증
        assertEquals("탭해서 인증", SidebarPolicy.adbPillHint(verified = false))
        // 연결 중 → 두 경우 모두 연결 중 문구
        assertEquals("연결 중…", SidebarPolicy.adbPillHint(verified = true, connecting = true))
        assertEquals("연결 중…", SidebarPolicy.adbPillHint(verified = false, connecting = true))

        // 접힘(68dp, 점만 보임) 상태에서도 읽히는 접근성 설명
        assertEquals("ADB 인증됨 · 탭해서 재연결", SidebarPolicy.adbPillDescription(true))
        assertEquals("ADB 연결 안 됨 · 탭해서 ADB 인증", SidebarPolicy.adbPillDescription(false))
        assertEquals("ADB 연결 중", SidebarPolicy.adbPillDescription(true, connecting = true))
        assertEquals("ADB 연결 중", SidebarPolicy.adbPillDescription(false, connecting = true))

        // 초록 알약 모양은 인증됨 + 유휴일 때만
        assertTrue(SidebarPolicy.adbPillVerifiedStyle(true, false))
        assertFalse(SidebarPolicy.adbPillVerifiedStyle(true, true))
        assertFalse(SidebarPolicy.adbPillVerifiedStyle(false, false))
        assertFalse(SidebarPolicy.adbPillVerifiedStyle(false, true))
    }

    @Test
    fun sidebarAdbPillFitsBothExpandedAndCollapsedWidths() {
        // 펼침 196dp - 좌우 패딩 20dp = 176dp, 알약 패딩(8+6) + 점 18 + 간격 7 = 39dp → 글자 영역 137dp
        val expandedPill = SidebarPolicy.WIDTH_EXPANDED_DP - SidebarPolicy.SIDEBAR_PADDING_HORIZONTAL_DP * 2
        val textWidth = expandedPill - (8 + 18 + 7 + 6)
        assertTrue("expanded pill text width=$textWidth", textWidth >= 110)
        // 접힘 68dp - 좌우 패딩 20dp = 48dp → 점(18dp)만 가운데에 두고도 여유
        val collapsedPill = SidebarPolicy.WIDTH_COLLAPSED_DP - SidebarPolicy.SIDEBAR_PADDING_HORIZONTAL_DP * 2
        assertTrue("collapsed pill width=$collapsedPill", collapsedPill >= 18 + 8)
    }

    // ---------------------------------------------------------------------
    // 2. 그리드 끝 `+ 새 분할 조합 추가` 카드
    // ---------------------------------------------------------------------

    @Test
    fun addPresetCardAlwaysSitsAtEndOfGrid() {
        assertEquals(1, MainLayoutPolicy.ADD_PRESET_CARD_COUNT)

        // 조합이 없어도 추가 카드 1칸은 있다
        assertEquals(1, MainLayoutPolicy.gridItemCount(0))
        assertEquals(0, MainLayoutPolicy.addPresetCardIndex(0))

        // 조합 5개 + 추가 카드 = 3×2 한 화면(6칸)에 딱 맞는다 (시안과 같은 배치)
        assertEquals(6, MainLayoutPolicy.gridItemCount(5))
        assertEquals(5, MainLayoutPolicy.addPresetCardIndex(5))
        assertEquals(2, MainLayoutPolicy.gridRows(MainLayoutPolicy.gridItemCount(5)))
        assertTrue(MainLayoutPolicy.fitsOnOneScreen(MainLayoutPolicy.gridItemCount(5)))

        // 조합이 6개 이상이어도 잘리지 않고 마지막 칸으로 붙어 스크롤로 닿는다
        assertEquals(7, MainLayoutPolicy.gridItemCount(6))
        assertEquals(6, MainLayoutPolicy.addPresetCardIndex(6))
        assertEquals(3, MainLayoutPolicy.gridRows(MainLayoutPolicy.gridItemCount(6)))
        assertFalse(MainLayoutPolicy.fitsOnOneScreen(MainLayoutPolicy.gridItemCount(6)))
        assertEquals(13, MainLayoutPolicy.gridItemCount(12))
        assertEquals(12, MainLayoutPolicy.addPresetCardIndex(12))

        // 좁은 2열 화면: 조합 3개 + 추가 카드 = 4칸 = 2행
        assertEquals(4, MainLayoutPolicy.gridItemCount(3))
        assertEquals(2, MainLayoutPolicy.gridRows(MainLayoutPolicy.gridItemCount(3), spanCount = 2))
        // 음수 방어
        assertEquals(1, MainLayoutPolicy.gridItemCount(-4))
        assertEquals(0, MainLayoutPolicy.addPresetCardIndex(-4))
    }

    // ---------------------------------------------------------------------
    // 3. 레이아웃 계약 — 중복 버튼/상태 바 제거 · 사이드바 알약 · 추가 카드
    // ---------------------------------------------------------------------

    @Test
    fun mainLayoutRemovesDuplicateHeaderButtonAndAdbStatusBar() {
        val main = layoutNoComments("activity_main.xml")

        // 남아 있어야 할 것: 사이드바 알약(두 줄), 콘텐츠 헤더, 그리드
        listOf(
            "sidebarRoot", "navSettings", "sidebarAdbPill", "sidebarAdbText",
            "tvSidebarAdb", "tvSidebarAdbHint", "sidebarAdbDotContainer", "sidebarAdbDot",
            "tvContentTitle", "tvContentSubtitle", "presetGrid"
        ).forEach { assertTrue("필요한 id 없음: $it", main.contains("@+id/$it")) }

        // v1.5.1 에서 없어진 중복 컨트롤
        listOf(
            "btnAddPreset", "accessibilityCard", "btnAdbConnect", "btnOpenAccessibility",
            "tvAccessibilityStatus", "tvAccessibilityHint", "tvAdbBadge",
            "statusDotContainer", "statusDot", "tvEmptyPresets"
        ).forEach { assertFalse("제거돼야 할 id가 남아 있음: $it", main.contains("@+id/$it")) }
        listOf("+ 새 조합 추가", "ADB 재연결", "설정 열기", "ADB 인증 대기 중").forEach {
            assertFalse("제거돼야 할 문구가 남아 있음: $it", main.contains(it))
        }

        // 깔끔한 콘텐츠 헤더: 제목 + 부제
        assertTrue(main.contains("분할 조합"))
        assertTrue(main.contains("15.6인치 FHD · 3×2 프리셋 그리드"))
        assertTrue(main.contains("v1.5.1"))
    }

    @Test
    fun sidebarAdbPillIsClickableAndHasSecondLineHint() {
        val main = layout("activity_main.xml")
        val pillStart = main.indexOf("@+id/sidebarAdbPill")
        val toggleStart = main.indexOf("@+id/btnSidebarToggle")
        assertTrue("sidebarAdbPill 이 btnSidebarToggle 위에 있어야 함", pillStart in 0 until toggleStart)
        val pillBlock = main.substring(pillStart, toggleStart)

        assertTrue(pillBlock.contains("android:clickable=\"true\""))
        assertTrue(pillBlock.contains("android:focusable=\"true\""))
        assertTrue(pillBlock.contains("android:contentDescription="))
        assertTrue(pillBlock.contains("@drawable/bg_sidebar_adb_pill_off"))
        assertTrue("두 번째 줄 힌트 tvSidebarAdbHint 가 알약 안에 있어야 함", pillBlock.contains("@+id/tvSidebarAdbHint"))
        assertTrue(pillBlock.contains("android:text=\"탭해서 인증\""))
        // 첫 줄(상태 문구)은 12sp 굵게, 두 번째 줄 힌트는 10sp 로 작게
        val labelStart = pillBlock.indexOf("@+id/tvSidebarAdb\"")
        val hintStart = pillBlock.indexOf("@+id/tvSidebarAdbHint")
        assertTrue(labelStart in 0 until hintStart)
        val labelBlock = pillBlock.substring(labelStart, hintStart)
        val hintBlock = pillBlock.substring(hintStart)
        assertTrue(labelBlock.contains("android:textSize=\"12sp\""))
        assertTrue(hintBlock.contains("android:textSize=\"10sp\""))
    }

    @Test
    fun sidebarSettingsItemHasNoUpdateBadge() {
        val main = layoutNoComments("activity_main.xml")
        assertFalse("사이드바 설정 항목에 업데이트 배지/문구가 없어야 함", main.contains("업데이트"))
        val settingsStart = main.indexOf("@+id/navSettings\"")
        val pillStart = main.indexOf("@+id/sidebarAdbPill")
        assertTrue(settingsStart in 0 until pillStart)
        val settingsBlock = main.substring(settingsStart, pillStart)
        assertTrue(settingsBlock.contains("@+id/navSettingsGlyph"))
        assertTrue(settingsBlock.contains("@+id/navSettingsLabel"))
        assertTrue(settingsBlock.contains("android:text=\"설정\""))
    }

    @Test
    fun addPresetCardLayoutAndDrawablesExist() {
        val addCard = layout("item_preset_add.xml")
        assertTrue(addCard.contains("@+id/addPresetCard"))
        assertTrue(addCard.contains("android:text=\"새 분할 조합 추가\""))
        assertTrue(addCard.contains("android:clickable=\"true\""))
        assertTrue(addCard.contains("@drawable/bg_add_preset_card"))
        assertTrue(addCard.contains("android:contentDescription=\"새 분할 조합 추가\""))

        val addBg = drawable("bg_add_preset_card.xml")
        assertTrue(addBg.contains("#FF111419"))
        assertTrue(addBg.contains("#FF2E3340"))

        val pillOn = drawable("bg_sidebar_adb_pill_on.xml")
        assertTrue(pillOn.contains("#FF13291E"))
        assertTrue(pillOn.contains("#FF2D6A49"))
        val pillOff = drawable("bg_sidebar_adb_pill_off.xml")
        assertTrue(pillOff.contains("#FF1F2229"))
        assertTrue(pillOff.contains("#FF323640"))
    }

    // ---------------------------------------------------------------------
    // 4. MainActivity 배선 계약 · 버전
    // ---------------------------------------------------------------------

    @Test
    fun mainActivityWiresPillAndGridAddCard() {
        val activity = source("MainActivity.kt")

        // ADB 알약 탭 = 기존 ADB 재연결 핸들러
        assertTrue(activity.contains("sidebarAdbPill.setOnClickListener { startAdbConnect() }"))
        assertTrue(activity.contains("R.id.sidebarAdbPill"))
        assertTrue(activity.contains("R.id.sidebarAdbText"))
        assertTrue(activity.contains("R.id.tvSidebarAdbHint"))
        assertTrue(activity.contains("SidebarPolicy.adbPillHint("))
        assertTrue(activity.contains("SidebarPolicy.adbPillDescription("))

        // 그리드 어댑터: 조합 + 끝 1칸 추가 카드
        assertTrue(activity.contains("MainLayoutPolicy.gridItemCount("))
        assertTrue(activity.contains("MainLayoutPolicy.addPresetCardIndex("))
        assertTrue(activity.contains("R.layout.item_preset_add"))
        assertTrue(activity.contains("fun bindAddPresetCard("))
        assertTrue(activity.contains("PresetEditorActivity::class.java"))

        // 제거된 뷰 참조가 남아 있으면 안 된다
        listOf(
            "R.id.btnAddPreset", "R.id.accessibilityCard", "R.id.btnAdbConnect",
            "R.id.btnOpenAccessibility", "R.id.tvAccessibilityStatus", "R.id.tvAccessibilityHint",
            "R.id.tvAdbBadge", "R.id.tvEmptyPresets", "refreshAccessibilityCard"
        ).forEach { assertFalse("제거된 뷰 참조가 남아 있음: $it", activity.contains(it)) }
    }

    @Test
    fun buildConfigVersionIs151() {
        val gradle = File(repoRoot(), "app/build.gradle").readText(Charsets.UTF_8)
        assertTrue(gradle.contains("versionCode 16"))
        assertTrue(gradle.contains("versionName \"1.5.1\""))
    }
}
