package com.car.splitlauncher

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v1.5.0 — 사이드바 · 타이밍/설정 분리 · 미디어 앱 지정 · 바로가기 줄바꿈 개선 단위 테스트.
 * - 바로가기 라벨: 앱 이름 사이 명시적 줄바꿈(단어 중간 줄바꿈 방지) · 18자 short label
 * - 프리셋 미디어 설정 직렬화/역직렬화 및 구버전 JSON 기본값
 * - 앱 1 / 앱 2 미디어 지정 상호 배타 · 자동 재생 활성/비활성 규칙
 * - 사이드바 접힘 상태/메뉴 라우팅 · 1920×1080(1280×720dp) 3×2 그리드 유지
 * - 타이밍 설정과 설정 다이얼로그 분리(레이아웃 계약)
 */
class V150FeaturesTest {

    private fun samplePreset(
        name: String = "네이버지도 + 유튜브뮤직",
        slot: Int = 0,
        auto: Boolean = false
    ) = Preset(
        id = "p1",
        name = name,
        leftPackage = "com.nhn.android.nmap",
        rightPackage = "app.revanced.android.apps.youtube.music",
        ratio = 70,
        mediaAppSlot = slot,
        autoPlayMedia = auto
    )

    // ---------------------------------------------------------------------
    // 1. 바로가기 라벨 줄바꿈
    // ---------------------------------------------------------------------

    @Test
    fun lineBreakLabelSplitsTwoAppNamesBetweenWords() {
        assertEquals("네이버지도\n유튜브뮤직", ShortcutHelper.lineBreakLabel("네이버지도 + 유튜브뮤직"))
        assertEquals("네이버지도\n유튜브", ShortcutHelper.lineBreakLabel("네이버지도 + 유튜브"))
        assertEquals("네이버지도\n유튜브뮤직", ShortcutHelper.lineBreakLabel("  네이버지도  +  유튜브뮤직  "))
        assertEquals("네이버지도\nYouTube Music", ShortcutHelper.lineBreakLabel("네이버지도 + YouTube Music"))
        // 이미 줄바꿈이 있으면 그대로 두고 줄 앞뒤 공백만 정리
        assertEquals("네이버지도\n유튜브뮤직", ShortcutHelper.lineBreakLabel("네이버지도\n 유튜브뮤직 "))
        // 사용자가 직접 붙인 이름 / '+' 가 셋 이상인 이름은 건드리지 않는다
        assertEquals("출근길", ShortcutHelper.lineBreakLabel("출근길"))
        assertEquals("A + B + C", ShortcutHelper.lineBreakLabel("A + B + C"))
        assertEquals("", ShortcutHelper.lineBreakLabel("   "))
    }

    @Test
    fun shortcutLineLabelNeverSplitsMidWord() {
        val label = ShortcutHelper.shortcutLineLabel(samplePreset(), "네이버지도", "유튜브뮤직")
        assertEquals("네이버지도\n유튜브뮤직", label)
        assertEquals(2, label.lines().size)
        assertFalse(label.contains(" + "))
        assertTrue(label.lines().all { it == it.trim() && it.isNotEmpty() })
        // 이름이 비면 앱 이름을 두 줄로
        assertEquals(
            "네이버지도\n유튜브뮤직",
            ShortcutHelper.shortcutLineLabel(samplePreset(name = "   "), "네이버지도", "유튜브뮤직")
        )
        // 이름·앱 이름 모두 비면 CarSplit
        assertEquals("CarSplit", ShortcutHelper.shortcutLineLabel(samplePreset(name = ""), " ", ""))
        // 긴 영문 앱 이름도 단어 안에서 잘리지 않는다
        assertEquals(
            "카카오내비\nYouTube Music ReVanced",
            ShortcutHelper.shortcutLineLabel(samplePreset(name = "   "), "카카오내비", "YouTube Music ReVanced")
        )
    }

    @Test
    fun shortLabelKeepsWholeLinesUnder18Chars() {
        assertEquals("네이버지도\n유튜브뮤직", ShortcutHelper.shortLabelFor("네이버지도\n유튜브뮤직"))
        assertEquals("출근길", ShortcutHelper.shortLabelFor("출근길"))
        // 18자를 넘으면 두 번째 줄을 중간에서 자르지 않고 통째로 뺀다
        val long = "네이버지도\nYouTube Music ReVanced"
        val short = ShortcutHelper.shortLabelFor(long)
        assertTrue(short.length <= 18)
        assertEquals("네이버지도", short)
        // 첫 줄 자체가 18자를 넘으면 … 로 줄이고 줄바꿈 없이 한 줄
        val huge = "아주아주아주아주아주아주아주긴이름의음악앱\n유튜브"
        val shortened = ShortcutHelper.shortLabelFor(huge)
        assertTrue(shortened.length <= 18)
        assertTrue(shortened.endsWith("…"))
        assertFalse(shortened.contains("\n"))
        // 빈 라벨
        assertEquals("CarSplit", ShortcutHelper.shortLabelFor("   "))
    }

    // ---------------------------------------------------------------------
    // 2. 프리셋 미디어 설정 직렬화 · 구버전 호환
    // ---------------------------------------------------------------------

    @Test
    fun oldPresetJsonWithoutMediaFieldsDefaultsSafely() {
        val old = JSONObject(
            """{"id":"old","name":"네이버지도 + 유튜브뮤직","leftPackage":"com.nhn.android.nmap",""" +
                """"rightPackage":"app.revanced.android.apps.youtube.music","ratio":70,"vertical":false}"""
        )
        val p = Preset.fromJson(old)
        assertEquals(MediaConfigPolicy.SLOT_NONE, p.mediaAppSlot)
        assertFalse(p.autoPlayMedia)
        assertFalse(p.hasMediaApp)
        assertFalse(p.shouldAutoPlayMedia)
        assertNull(p.mediaPackage)
        assertEquals("7:3 · 좌우", p.badgeLabel())
    }

    @Test
    fun mediaFieldsRoundTripThroughJson() {
        val p = samplePreset(slot = 2, auto = true)
        val json = p.toJson()
        assertEquals(2, json.getInt("mediaAppSlot"))
        assertTrue(json.getBoolean("autoPlayMedia"))
        val restored = Preset.fromJson(JSONObject(json.toString()))
        assertEquals(2, restored.mediaSlot)
        assertTrue(restored.shouldAutoPlayMedia)
        assertEquals("app.revanced.android.apps.youtube.music", restored.mediaPackage)
        // 앱1 지정(자동 재생 꺼짐)
        val p1 = Preset.fromJson(samplePreset(slot = 1, auto = false).toJson())
        assertEquals(1, p1.mediaSlot)
        assertEquals("com.nhn.android.nmap", p1.mediaPackage)
        assertFalse(p1.shouldAutoPlayMedia)
        assertTrue(p1.hasMediaApp)
    }

    @Test
    fun invalidMediaConfigIsNormalized() {
        val badSlot = Preset.fromJson(JSONObject("""{"id":"x","mediaAppSlot":9,"autoPlayMedia":true}"""))
        assertEquals(0, badSlot.mediaSlot)
        assertFalse(badSlot.shouldAutoPlayMedia)
        val negSlot = Preset.fromJson(JSONObject("""{"id":"x","mediaAppSlot":-3,"autoPlayMedia":true}"""))
        assertEquals(0, negSlot.mediaSlot)
        val autoWithoutMedia = Preset.fromJson(JSONObject("""{"id":"x","mediaAppSlot":0,"autoPlayMedia":true}"""))
        assertEquals(0, autoWithoutMedia.mediaSlot)
        assertFalse(autoWithoutMedia.autoPlayMedia)
        assertFalse(autoWithoutMedia.toJson().getBoolean("autoPlayMedia"))
        // 미디어 앱 없이 autoPlayMedia=true 로 만든 Preset 도 저장 시 false 로 정규화
        val p = samplePreset(slot = 0, auto = true)
        assertFalse(p.shouldAutoPlayMedia)
        assertFalse(p.toJson().getBoolean("autoPlayMedia"))
    }

    // ---------------------------------------------------------------------
    // 3. 미디어 앱 상호 배타 · 자동 재생 규칙 · 실행 트리거
    // ---------------------------------------------------------------------

    @Test
    fun mediaSlotSelectionIsMutuallyExclusive() {
        assertEquals(1, MediaConfigPolicy.selectSlot(0, 1, true))
        assertEquals(2, MediaConfigPolicy.selectSlot(1, 2, true)) // 앱1 켜진 상태에서 앱2 체크 → 앱2만
        assertEquals(1, MediaConfigPolicy.selectSlot(2, 1, true))
        assertEquals(0, MediaConfigPolicy.selectSlot(1, 1, false)) // 체크 해제 → 없음
        assertEquals(2, MediaConfigPolicy.selectSlot(2, 1, false)) // 다른 쪽 해제는 무시
        assertEquals(0, MediaConfigPolicy.selectSlot(0, 1, false))
        assertTrue(MediaConfigPolicy.isSlotSelected(1, 1))
        assertFalse(MediaConfigPolicy.isSlotSelected(1, 2))
        assertFalse(MediaConfigPolicy.isSlotSelected(0, 0)) // 0 은 "선택 없음"
    }

    @Test
    fun autoPlayOnlyEnabledWhenMediaSlotSelected() {
        assertFalse(MediaConfigPolicy.autoPlayAvailable(0))
        assertTrue(MediaConfigPolicy.autoPlayAvailable(1))
        assertTrue(MediaConfigPolicy.autoPlayAvailable(2))
        assertFalse(MediaConfigPolicy.normalizeAutoPlay(0, true))
        assertTrue(MediaConfigPolicy.normalizeAutoPlay(1, true))
        assertFalse(MediaConfigPolicy.normalizeAutoPlay(2, false))
        assertFalse(MediaConfigPolicy.shouldAutoPlay(0, true))
        assertTrue(MediaConfigPolicy.shouldAutoPlay(2, true))
        // 앱 맞바꾸기 시 미디어 지정도 함께 자리를 옮긴다
        assertEquals(2, MediaConfigPolicy.swapSlot(1))
        assertEquals(1, MediaConfigPolicy.swapSlot(2))
        assertEquals(0, MediaConfigPolicy.swapSlot(0))
    }

    @Test
    fun mediaPlayCommandDelayAndCardBadge() {
        assertEquals("input keyevent 126", MediaConfigPolicy.mediaPlayCommand())
        assertEquals(126, MediaConfigPolicy.MEDIA_PLAY_KEYCODE)
        assertTrue("settle delay=${MediaConfigPolicy.SETTLE_DELAY_MS}", MediaConfigPolicy.SETTLE_DELAY_MS in 500..800)
        assertEquals(MediaConfigPolicy.SETTLE_DELAY_MS, MediaConfigPolicy.settleDelayMs())
        assertNull(MediaConfigPolicy.cardBadge(0, false))
        assertNull(MediaConfigPolicy.cardBadge(0, true))
        assertEquals("♪ 미디어", MediaConfigPolicy.cardBadge(1, false))
        assertEquals("♪ 자동재생", MediaConfigPolicy.cardBadge(2, true))
        val preset = Preset(mediaAppSlot = 1, autoPlayMedia = true)
        assertEquals(
            "♪ 자동재생",
            MediaConfigPolicy.cardBadge(preset.mediaSlot, preset.shouldAutoPlayMedia)
        )
        // 지정된 미디어 앱 패키지
        assertEquals("L", MediaConfigPolicy.mediaPackage(1, "L", "R"))
        assertEquals("R", MediaConfigPolicy.mediaPackage(2, "L", "R"))
        assertNull(MediaConfigPolicy.mediaPackage(0, "L", "R"))
        assertNull(MediaConfigPolicy.mediaPackage(1, "  ", "R"))
    }

    // ---------------------------------------------------------------------
    // 4. 사이드바 상태 · 메뉴 라우팅 · 3×2 그리드
    // ---------------------------------------------------------------------

    @Test
    fun sidebarCollapseWidthsLabelsAndToggle() {
        assertEquals(196, SidebarPolicy.WIDTH_EXPANDED_DP)
        assertEquals(68, SidebarPolicy.WIDTH_COLLAPSED_DP)
        assertEquals(196, SidebarPolicy.widthDp(false))
        assertEquals(68, SidebarPolicy.widthDp(true))
        assertTrue(SidebarPolicy.labelsVisible(false))
        assertFalse(SidebarPolicy.labelsVisible(true))
        assertTrue(SidebarPolicy.sectionLabelsVisible(false))
        assertFalse(SidebarPolicy.sectionLabelsVisible(true))
        assertEquals("‹ 접기", SidebarPolicy.toggleLabel(false))
        assertEquals("› 펼치기", SidebarPolicy.toggleLabel(true))
        assertEquals("‹", SidebarPolicy.toggleGlyph(false))
        assertEquals("›", SidebarPolicy.toggleGlyph(true))
        assertTrue(SidebarPolicy.toggleCollapsed(false))
        assertFalse(SidebarPolicy.toggleCollapsed(true))
        assertTrue(SidebarPolicy.glyphOnly(true))
        assertEquals("ADB 인증됨", SidebarPolicy.adbStatusLabel(true))
        assertEquals("ADB 연결 안 됨", SidebarPolicy.adbStatusLabel(false))
    }

    @Test
    fun sidebarMenuRoutingSeparatesTimingAndSettings() {
        val menus = SidebarPolicy.Menu.values().toList()
        assertEquals(
            listOf(
                SidebarPolicy.Menu.PRESETS,
                SidebarPolicy.Menu.SENTRY,
                SidebarPolicy.Menu.WALLPAPER,
                SidebarPolicy.Menu.TIMING,
                SidebarPolicy.Menu.SETTINGS
            ),
            menus
        )
        assertEquals(
            listOf(SidebarPolicy.Menu.SENTRY, SidebarPolicy.Menu.WALLPAPER),
            SidebarPolicy.featureItems()
        )
        assertEquals(
            listOf(SidebarPolicy.Menu.TIMING, SidebarPolicy.Menu.SETTINGS),
            SidebarPolicy.systemItems()
        )
        assertEquals(SidebarPolicy.Destination.STAY, SidebarPolicy.destination(SidebarPolicy.Menu.PRESETS))
        assertEquals(
            SidebarPolicy.Destination.SENTRY_ACTIVITY,
            SidebarPolicy.destination(SidebarPolicy.Menu.SENTRY)
        )
        assertEquals(
            SidebarPolicy.Destination.WALLPAPER_ACTIVITY,
            SidebarPolicy.destination(SidebarPolicy.Menu.WALLPAPER)
        )
        assertEquals(
            SidebarPolicy.Destination.TIMING_DIALOG,
            SidebarPolicy.destination(SidebarPolicy.Menu.TIMING)
        )
        assertEquals(
            SidebarPolicy.Destination.SETTINGS_DIALOG,
            SidebarPolicy.destination(SidebarPolicy.Menu.SETTINGS)
        )
        assertTrue(SidebarPolicy.isActive(SidebarPolicy.Menu.PRESETS, SidebarPolicy.Menu.PRESETS))
        assertFalse(SidebarPolicy.isActive(SidebarPolicy.Menu.TIMING, SidebarPolicy.Menu.PRESETS))
    }

    @Test
    fun sidebarKeepsThreeByTwoGridOn1920x1080() {
        // 1920×1080 @ 240dpi = 1280×720dp (15.6인치 DiLink 가로)
        assertEquals(1084, SidebarPolicy.contentWidthDp(1280, false))
        assertEquals(1212, SidebarPolicy.contentWidthDp(1280, true))
        assertEquals(3, SidebarPolicy.contentGridColumns(1280, false))
        assertEquals(3, SidebarPolicy.contentGridColumns(1280, true))
        // 작은 가로 태블릿(720dp)은 펼치면 2열로 줄고, 접으면 3열로 돌아온다
        assertEquals(2, SidebarPolicy.contentGridColumns(720, false))
        assertEquals(3, SidebarPolicy.contentGridColumns(720, true))
        // 3열 카드 내부 폭이 비율 배지 + 미디어 배지 + ▶ 실행 버튼을 담기에 충분한지
        val content = 1280 - SidebarPolicy.WIDTH_EXPANDED_DP - 32
        val cardWidth = content / 3f
        val innerWidth = cardWidth - 10 - 24
        assertTrue("card inner width=$innerWidth", innerWidth >= 290f)
        // 2행(3×2) + 상단 크롬이 720dp 높이 안에 들어간다
        val cardH = MainLayoutPolicy.estimatedCardHeightDp()
        val totalH = 10 + 44 + 10 + 48 + 6 + 2 * (cardH + 10) + 14 + 30
        assertTrue("totalH=$totalH", totalH <= 720)
        assertTrue(MainLayoutPolicy.fitsOnOneScreen(6, spanCount = 3))
    }

    // ---------------------------------------------------------------------
    // 5. 레이아웃 계약 — 타이밍 설정 / 설정 분리 · 사이드바 · 편집기 체크박스
    // ---------------------------------------------------------------------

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

    @Test
    fun timingDialogContainsOnlyTimingControls() {
        val timing = layout("dialog_timing.xml")
        listOf(
            "etDelaySplit", "etDelaySecond", "etDelayDrag", "etDragDuration",
            "swAutoDrag", "swCameraRestore"
        ).forEach { assertTrue("타이밍 항목 없음: $it", timing.contains("@+id/$it")) }
        listOf(
            "tvCurrentVersion", "etGithubToken", "btnCheckUpdate", "tvUpdateStatus",
            "progressUpdate", "btnDownloadInstall", "tvAutoStartBadge", "tvAutoStartStatus",
            "tvAutoStartTip", "btnOpenBydAutostart", "btnRetryAutostart", "tvDiagLog"
        ).forEach {
            assertFalse("타이밍 설정에 남아 있으면 안 됨: $it", timing.contains("@+id/$it"))
        }
    }

    @Test
    fun settingsDialogHoldsUpdaterAutoStartAndFooter() {
        val settings = layout("dialog_settings.xml")
        listOf(
            "tvCurrentVersion", "etGithubToken", "btnCheckUpdate", "tvUpdateStatus",
            "progressUpdate", "btnDownloadInstall", "tvAutoStartBadge", "tvAutoStartStatus",
            "tvAutoStartTip", "btnOpenBydAutostart", "btnRetryAutostart", "tvDiagLog",
            "tvVersionFooter"
        ).forEach { assertTrue("설정에 없음: $it", settings.contains("@+id/$it")) }
        assertTrue(settings.contains("앱 업데이트"))
        assertTrue(settings.contains("오토스타트"))
        listOf("etDelaySplit", "swAutoDrag", "swCameraRestore").forEach {
            assertFalse("설정에 타이밍 입력칸이 있으면 안 됨: $it", settings.contains("@+id/$it"))
        }
    }

    @Test
    fun mainLayoutHasSidebarRailAndNoTopPillButtons() {
        val main = layout("activity_main.xml")
        listOf(
            "sidebarRoot", "navPresets", "navSentry", "navWallpaper", "navTiming", "navSettings",
            "btnSidebarToggle", "sidebarAdbDot", "btnAddPreset", "presetGrid", "accessibilityCard"
        ).forEach { assertTrue("사이드바/메인 id 없음: $it", main.contains("@+id/$it")) }
        listOf("btnTiming", "btnSentry", "btnWallpaper").forEach {
            assertFalse("상단 필 버튼이 남아 있음: $it", main.contains("@+id/$it"))
        }
        assertTrue(main.contains("분할 조합"))
        assertTrue(main.contains("센트리 모드"))
        assertTrue(main.contains("배경화면"))
        assertTrue(main.contains("타이밍 설정"))
        assertTrue(main.contains("설정"))
        assertTrue(main.contains("v1.5.0"))
    }

    @Test
    fun editorLayoutHasMediaCheckboxesInBothOrientations() {
        for (path in listOf("layout/activity_editor.xml", "layout-land/activity_editor.xml")) {
            val xml = File(repoRoot(), "app/src/main/res/$path").readText(Charsets.UTF_8)
            assertTrue(path, xml.contains("@+id/cbMediaApp1"))
            assertTrue(path, xml.contains("@+id/cbMediaApp2"))
            assertTrue(path, xml.contains("@+id/cbAutoPlayMedia"))
            assertTrue(path, xml.contains("앱 1을 미디어 앱으로 지정"))
            assertTrue(path, xml.contains("앱 2를 미디어 앱으로 지정"))
            assertTrue(path, xml.contains("지정한 미디어 앱 자동 실행 및 재생"))
        }
        assertTrue(layout("item_preset.xml").contains("@+id/tvMediaBadge"))
    }

    @Test
    fun buildConfigVersionIs150() {
        val gradle = File(repoRoot(), "app/build.gradle").readText(Charsets.UTF_8)
        assertTrue(gradle.contains("versionCode 15"))
        assertTrue(gradle.contains("versionName \"1.5.0\""))
    }
}
