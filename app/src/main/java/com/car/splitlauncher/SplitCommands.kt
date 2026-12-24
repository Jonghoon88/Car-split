package com.car.splitlauncher

import kotlin.math.roundToInt

/**
 * ADB 셸로 직접 2분할을 실행할 때 쓰는 순수 명령 문자열 빌더 + dumpsys 파서.
 * Android API에 의존하지 않아 JVM 단위 테스트로 검증한다.
 *
 * Android 10(API 29)의 `am start --windowingMode` 는 자동화 테스트에서 분할화면을 띄우는 데
 * 쓰여 온 옵션이다.
 *   - 3 = WINDOWING_MODE_SPLIT_SCREEN_PRIMARY   (왼쪽/위)
 *   - 4 = WINDOWING_MODE_SPLIT_SCREEN_SECONDARY (오른쪽/아래)
 */
object SplitCommands {

    const val WINDOWING_SPLIT_PRIMARY = 3
    const val WINDOWING_SPLIT_SECONDARY = 4

    /** FLAG_ACTIVITY_NEW_TASK */
    const val FLAG_NEW_TASK = "0x10000000"

    /** FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_LAUNCH_ADJACENT (0x10000000 | 0x00001000) */
    const val FLAG_NEW_TASK_ADJACENT = "0x10001000"

    /** FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_MULTIPLE_TASK | FLAG_ACTIVITY_LAUNCH_ADJACENT */
    const val FLAG_NEW_TASK_MULTIPLE_ADJACENT = "0x18001000"

    /** `wm size` 로 읽은 화면 크기 */
    data class ScreenSize(val width: Int, val height: Int)

    /** `dumpsys activity stacks/activities` 에서 읽은 분할 스택별 앱 패키지 목록 */
    data class SplitStacks(
        val primary: Set<String> = emptySet(),
        val secondary: Set<String> = emptySet()
    )

    /** 왼쪽/위 앱을 분할 기본(primary) 창으로 실행 */
    fun launchSplitPrimary(component: String): String =
        "am start -n $component --windowingMode $WINDOWING_SPLIT_PRIMARY -f $FLAG_NEW_TASK"

    /** 일반(전체화면) 실행 — --windowingMode 옵션을 지원하지 않는 경우의 폴백 */
    fun launchPlain(component: String): String =
        "am start -n $component -f $FLAG_NEW_TASK"

    /** 오른쪽/아래 앱을 분할 보조(secondary) 창으로 실행 */
    fun launchSplitSecondary(component: String): String =
        "am start -n $component --windowingMode $WINDOWING_SPLIT_SECONDARY -f $FLAG_NEW_TASK_ADJACENT"

    /** LAUNCH_ADJACENT 플래그만으로 인접 창 실행 — --windowingMode 가 거부될 때의 폴백 */
    fun launchAdjacent(component: String): String =
        "am start -n $component -f $FLAG_NEW_TASK_MULTIPLE_ADJACENT"

    /**
     * 목표 비율(firstRatio%)에 해당하는 분할선 좌표(px).
     * 화면 가장자리 10% 안쪽으로 제한해 시스템 제스처/독 영역을 건드리지 않는다.
     */
    fun targetDividerPx(ratio: Int, vertical: Boolean, width: Int, height: Int): Int {
        val safeRatio = ratio.coerceIn(25, 75)
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        return if (vertical) {
            val minY = (h * 0.10).roundToInt().coerceAtLeast(1)
            val maxY = (h * 0.90).roundToInt().coerceAtMost(h - 1)
            (h * safeRatio / 100.0).roundToInt().coerceIn(minY, maxY)
        } else {
            val minX = (w * 0.10).roundToInt().coerceAtLeast(1)
            val maxX = (w * 0.90).roundToInt().coerceAtMost(w - 1)
            (w * safeRatio / 100.0).roundToInt().coerceIn(minX, maxX)
        }
    }

    /**
     * 분할선을 시작 위치에서 목표 비율 위치까지 끄는 `input swipe` 명령.
     * ratio 는 첫 번째(왼쪽/위) 앱의 비율(%), vertical=true 이면 상하 분할.
     * startCenterPx 가 주어지면(실제 분할선 좌표를 dumpsys 에서 읽은 경우) 그 위치에서 출발하고,
     * 없으면 화면 중앙(50%)에서 출발한다.
     */
    fun swipeForRatio(
        ratio: Int,
        vertical: Boolean,
        width: Int,
        height: Int,
        durationMs: Int,
        startCenterPx: Int? = null
    ): String {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val minX = (w * 0.10).roundToInt().coerceAtLeast(1)
        val maxX = (w * 0.90).roundToInt().coerceAtMost(w - 1)
        val minY = (h * 0.10).roundToInt().coerceAtLeast(1)
        val maxY = (h * 0.90).roundToInt().coerceAtMost(h - 1)
        val targetX = targetDividerPx(ratio, false, w, h).coerceIn(minX, maxX)
        val targetY = targetDividerPx(ratio, true, w, h).coerceIn(minY, maxY)
        val startX = if (vertical) w / 2 else (startCenterPx ?: (w / 2)).coerceIn(minX, maxX)
        val startY = if (vertical) (startCenterPx ?: (h / 2)).coerceIn(minY, maxY) else h / 2
        val endX = if (vertical) startX else targetX
        val endY = if (vertical) targetY else startY
        val duration = durationMs.coerceIn(100, 2000)
        return "input swipe $startX $startY $endX $endY $duration"
    }

    // ---------------------------------------------------------------------
    // dumpsys 파서 (v1.4.3)
    // ---------------------------------------------------------------------

    private val WM_PHYSICAL = Regex("""Physical size:\s*(\d+)x(\d+)""")
    private val WM_OVERRIDE = Regex("""Override size:\s*(\d+)x(\d+)""")

    /** `wm size` 출력에서 화면 크기를 읽는다. Override size 가 있으면 우선한다. */
    fun parseWmSize(output: String?): ScreenSize? {
        if (output.isNullOrBlank()) return null
        val match = WM_OVERRIDE.find(output) ?: WM_PHYSICAL.find(output) ?: return null
        val w = match.groupValues[1].toIntOrNull() ?: return null
        val h = match.groupValues[2].toIntOrNull() ?: return null
        if (w <= 0 || h <= 0) return null
        return ScreenSize(w, h)
    }

    private val DIVIDER_WINDOW_HEADER = Regex("""^\s*Window #\d+\s+Window\{[^}]*\}""")
    private val DIVIDER_NAME =
        Regex("""(dockedstackdivider|splitscreendivider|dockeddivider|splitdivider)""", RegexOption.IGNORE_CASE)
    private val FRAME_PATTERN = Regex("""mFrame=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]""")
    private val RECT_PATTERN =
        Regex("""(?:mDividerRect|dividerRect|mBounds|frame|bounds)=Rect\((-?\d+),\s*(-?\d+)\s*-\s*(-?\d+),\s*(-?\d+)\)""")
    private val ANY_DIVIDER_RECT =
        Regex("""mDividerRect=Rect\((-?\d+),\s*(-?\d+)\s*-\s*(-?\d+),\s*(-?\d+)\)""")

    /**
     * `dumpsys window windows` 출력에서 분할선(divider) 창의 중심 좌표를 읽는다.
     * vertical=false(좌우 분할)이면 x 좌표, vertical=true(상하 분할)이면 y 좌표.
     *
     * Android 10 의 분할선 창 이름은 `DockedStackDivider` 이고 블록 안에
     * `mFrame=[l,t][r,b]` 가 있다. 숨겨진 창처럼 폭/높이가 0이거나 방향이 맞지 않으면 건너뛴다.
     * 못 찾으면 `mDividerRect=Rect(...)` 패턴도 한 번 더 본다.
     */
    fun parseDividerCenter(dumpsys: String?, vertical: Boolean): Int? {
        if (dumpsys.isNullOrBlank()) return null
        val lines = dumpsys.lines()
        var i = 0
        while (i < lines.size) {
            val header = lines[i]
            if (DIVIDER_WINDOW_HEADER.containsMatchIn(header) && DIVIDER_NAME.containsMatchIn(header)) {
                var j = i + 1
                while (j < lines.size && !DIVIDER_WINDOW_HEADER.containsMatchIn(lines[j])) {
                    val line = lines[j]
                    FRAME_PATTERN.find(line)?.let { m ->
                        centerFromRect(
                            m.groupValues[1].toInt(),
                            m.groupValues[2].toInt(),
                            m.groupValues[3].toInt(),
                            m.groupValues[4].toInt(),
                            vertical
                        )?.let { return it }
                    }
                    RECT_PATTERN.find(line)?.let { m ->
                        centerFromRect(
                            m.groupValues[1].toInt(),
                            m.groupValues[2].toInt(),
                            m.groupValues[3].toInt(),
                            m.groupValues[4].toInt(),
                            vertical
                        )?.let { return it }
                    }
                    j++
                }
                i = j
            } else {
                i++
            }
        }
        ANY_DIVIDER_RECT.find(dumpsys)?.let { m ->
            centerFromRect(
                m.groupValues[1].toInt(),
                m.groupValues[2].toInt(),
                m.groupValues[3].toInt(),
                m.groupValues[4].toInt(),
                vertical
            )?.let { return it }
        }
        return null
    }

    private fun centerFromRect(l: Int, t: Int, r: Int, b: Int, vertical: Boolean): Int? {
        val w = r - l
        val h = b - t
        if (w <= 0 || h <= 0) return null
        return if (vertical) {
            // 상하 분할의 분할선은 가로로 길다 (h < w). 세로 막대면 방향 불일치
            if (h >= w) null else (t + b) / 2
        } else {
            // 좌우 분할의 분할선은 세로로 길다 (w < h). 가로 막대면 방향 불일치
            if (w >= h) null else (l + r) / 2
        }
    }

    private val STACK_HEADER = Regex("""^\s*Stack #\d+:""")
    private val STACK_MODE = Regex("""\bmode=(split-screen-[a-z]+)""")
    private val TASK_HEADER = Regex("""^\s*\*?\s*Task\{""")
    private val DISPLAY_HEADER = Regex("""^\s*Display #\d+""")
    private val PKG_AFFINITY = Regex("""\bA=(?:\d+:)?([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)""")
    private val PKG_ACTIVITY = Regex("""\bu\d+\s+([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)/""")

    /**
     * `dumpsys activity stacks` (또는 `dumpsys activity activities`) 출력에서
     * split-screen-primary / split-screen-secondary 스택에 들어 있는 앱 패키지를 읽는다.
     *
     * Android 10: `Stack #7: type=standard mode=split-screen-primary` 블록 안의
     *   `A=com.pkg` / `ActivityRecord{... u0 com.pkg/.Act ...}` 를 수집한다.
     * Android 11+: `* Task{... mode=split-screen-primary}` 헤더도 같은 방식으로 본다.
     */
    fun parseSplitStacks(dumpsys: String?): SplitStacks {
        if (dumpsys.isNullOrBlank()) return SplitStacks()
        val primary = LinkedHashSet<String>()
        val secondary = LinkedHashSet<String>()
        var current: MutableSet<String>? = null

        for (line in dumpsys.lines()) {
            if (DISPLAY_HEADER.containsMatchIn(line)) {
                current = null
                continue
            }
            if (STACK_HEADER.containsMatchIn(line)) {
                current = when (STACK_MODE.find(line)?.groupValues?.get(1)) {
                    "split-screen-primary" -> primary
                    "split-screen-secondary" -> secondary
                    else -> null
                }
                continue
            }
            if (TASK_HEADER.containsMatchIn(line)) {
                val mode = STACK_MODE.find(line)?.groupValues?.get(1)
                if (mode != null) {
                    current = when (mode) {
                        "split-screen-primary" -> primary
                        "split-screen-secondary" -> secondary
                        else -> null
                    }
                }
                // Android 10 의 `* TaskRecord{... A=...}` 는 Stack 블록 안의 내용이라 current 를 유지한다
            }
            val target = current ?: continue
            PKG_AFFINITY.findAll(line).forEach { target.add(it.groupValues[1]) }
            PKG_ACTIVITY.findAll(line).forEach { target.add(it.groupValues[1]) }
        }
        return SplitStacks(primary, secondary)
    }

    /**
     * 왼쪽 앱이 primary 스택에서 밀려났는지 판단한다.
     * - primary 에 leftPackage 가 있으면 false
     * - primary 가 비어 있지 않은데 leftPackage 가 없으면 true
     * - primary 파싱이 비었어도 leftPackage 가 secondary 에 있으면 true
     */
    fun shouldRePromoteLeft(stacks: SplitStacks, leftPackage: String): Boolean {
        if (leftPackage in stacks.primary) return false
        return stacks.primary.isNotEmpty() || leftPackage in stacks.secondary
    }

    /**
     * 오른쪽 앱이 secondary 스택에 없는지 판단한다.
     * (DiLink 기본 앱 선택창이 secondary 에 남아 있는 경우를 다시 secondary 로 실행해 덮는다)
     */
    fun shouldReLaunchSecondary(stacks: SplitStacks, rightPackage: String): Boolean {
        if (rightPackage in stacks.secondary) return false
        if (stacks.primary.isEmpty() && stacks.secondary.isEmpty()) return false
        return true
    }
}
