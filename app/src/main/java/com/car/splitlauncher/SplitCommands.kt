package com.car.splitlauncher

import java.util.Locale
import kotlin.math.abs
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

    /** v1.5.4 — 전체화면 (mode=1) */
    const val WINDOWING_FULLSCREEN = 1

    /** v1.5.4 — `modeFromLine()` 이 전체화면(fullscreen)에 돌려주는 값 */
    const val WINDOWING_MODE_FULLSCREEN_STATE = -1

    /** FLAG_ACTIVITY_NEW_TASK */
    const val FLAG_NEW_TASK = "0x10000000"

    /** FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_LAUNCH_ADJACENT (0x10000000 | 0x00001000) */
    const val FLAG_NEW_TASK_ADJACENT = "0x10001000"

    /** FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_MULTIPLE_TASK | FLAG_ACTIVITY_LAUNCH_ADJACENT */
    const val FLAG_NEW_TASK_MULTIPLE_ADJACENT = "0x18001000"

    /** `wm size` 로 읽은 화면 크기 */
    data class ScreenSize(val width: Int, val height: Int)

    /**
     * `dumpsys activity stacks/activities` 에서 읽은 분할 스택별 앱 패키지 목록.
     * v1.5.3 — `primaryChooser`: 도킹 스택에 BYD 분할 선택창(앱 선택/런처 화면) 기록이 있음,
     * `primaryChooserOnTop`: 그 선택창이 primary 스택의 맨 위 task 임(왼쪽 앱이 가려짐),
     * `primaryTop`: primary 스택 맨 위 기록의 패키지.
     */
    data class SplitStacks(
        val primary: Set<String> = emptySet(),
        val secondary: Set<String> = emptySet(),
        val primaryChooser: Boolean = false,
        val primaryChooserOnTop: Boolean = false,
        val primaryTop: String? = null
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
        var primaryChooser = false
        var primaryChooserOnTop = false
        var primaryTop: String? = null
        var primaryHasRecord = false
        var current: MutableSet<String>? = null

        for (line in dumpsys.lines()) {
            if (DISPLAY_HEADER.containsMatchIn(line)) {
                current = null
                continue
            }
            // v1.5.3 — `Stack #7: ...` 헤더와 `ActivityStack{...}` 헤더를 모두 인식한다
            if (STACK_HEADER.containsMatchIn(line) || line.contains("ActivityStack{")) {
                current = when (modeFromLine(line)) {
                    WINDOWING_SPLIT_PRIMARY -> primary
                    WINDOWING_SPLIT_SECONDARY -> secondary
                    else -> null
                }
                continue
            }
            if (TASK_HEADER.containsMatchIn(line)) {
                val mode = modeFromLine(line)
                if (mode == WINDOWING_SPLIT_PRIMARY) current = primary
                else if (mode == WINDOWING_SPLIT_SECONDARY) current = secondary
                // 모드 표기가 없는 `* TaskRecord{... A=...}` 는 Stack 블록 안의 내용이라 current 를 유지한다
            }
            val target = current ?: continue
            val recordPackages = recordPackages(line)
            if (recordPackages.isEmpty()) continue
            if (target === primary) {
                // 스택 덤프는 위(task)에서 아래 순서 — 맨 처음 나오는 기록이 그 분할 칸의 맨 위 task 다
                if (!primaryHasRecord) {
                    primaryHasRecord = true
                    primaryTop = recordPackages.first()
                    if (isSplitChooserRecord(line)) primaryChooserOnTop = true
                }
                if (isSplitChooserRecord(line)) primaryChooser = true
            }
            target.addAll(recordPackages)
        }
        return SplitStacks(primary, secondary, primaryChooser, primaryChooserOnTop, primaryTop)
    }

    private fun recordPackages(line: String): List<String> {
        val out = ArrayList<String>(2)
        PKG_AFFINITY.findAll(line).forEach { m ->
            val pkg = m.groupValues[1]
            if (pkg !in out) out.add(pkg)
        }
        PKG_ACTIVITY.findAll(line).forEach { m ->
            val pkg = m.groupValues[1]
            if (pkg !in out) out.add(pkg)
        }
        return out
    }

    /** 우리 앱 패키지 — 고스트(SplitGhostActivity) 등은 선택창으로 보지 않는다 */
    const val OWN_PACKAGE = "com.car.splitlauncher"

    /** BYD 기본 분할 선택창(`분할 화면 앱만 표시됩니다. 선택하세요`)·런처 선택 화면을 나타내는 단서 */
    private val CHOOSER_TOKENS = listOf(
        "splitscreen", "split_screen", "split-screen", "splitapp", "split_app",
        "splitpick", "split_pick", "splitselect", "split_select", "splitchooser", "split_chooser",
        "divider", "chooser", "apppicker", "app_picker", "appselector", "app_selector",
        "appselect", "app_select", "selectapp", "select_app", "applist", "app_list"
    )

    /**
     * task/activity 기록 줄이 분할 선택창(도킹 스택의 앱 선택·런처 화면)인지 판단한다.
     * Stack 헤더 줄(`mode=split-screen-primary`)은 기록 줄이 아니어서 대상에서 빠지고,
     * 우리 앱(투명 고스트 등)도 제외한다.
     */
    fun isSplitChooserRecord(line: String): Boolean {
        val lower = line.lowercase(Locale.US)
        if (!(lower.contains("taskrecord{") || lower.contains("task{") || lower.contains("activityrecord{"))) {
            return false
        }
        if (lower.contains(OWN_PACKAGE) || lower.contains("splitghostactivity")) return false
        if (lower.contains("launcher")) return true
        return CHOOSER_TOKENS.any { lower.contains(it) }
    }

    // ---------------------------------------------------------------------
    // v1.5.3 — 양쪽 도킹 스택 검증 · 빠진 쪽만 재투입
    // ---------------------------------------------------------------------

    /** 왼쪽(도킹) 앱이 실제 split primary 스택에 있고, 그 위를 선택창이 가리지 않았는지 */
    fun leftPaneDocked(stacks: SplitStacks, leftPackage: String): Boolean {
        if (leftPackage.isBlank() || leftPackage !in stacks.primary) return false
        if (!stacks.primaryChooserOnTop) return true
        // 맨 위 기록이 선택창으로 분류돼도 그 패키지가 왼쪽 앱 자신이면(예: 런처 앱을 왼쪽에 지정) 도킹된 것
        return stacks.primaryTop == leftPackage
    }

    /** 오른쪽(보조) 앱이 실제 split secondary 스택에 있는지 */
    fun rightPaneDocked(stacks: SplitStacks, rightPackage: String): Boolean =
        rightPackage.isNotBlank() && rightPackage in stacks.secondary

    fun leftPaneNeedsReinject(stacks: SplitStacks, leftPackage: String): Boolean =
        !leftPaneDocked(stacks, leftPackage)

    fun rightPaneNeedsReinject(stacks: SplitStacks, rightPackage: String): Boolean =
        !rightPaneDocked(stacks, rightPackage)

    fun splitPanesOk(stacks: SplitStacks, leftPackage: String, rightPackage: String): Boolean =
        leftPaneDocked(stacks, leftPackage) && rightPaneDocked(stacks, rightPackage)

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

    // ---------------------------------------------------------------------
    // v1.4.4 — BydAutoSplit 1.2.0 순수 ADB 분할 엔진 이식 (순수 JVM 테스트 대상)
    // ---------------------------------------------------------------------

    /**
     * 상태 폴링 횟수/간격 — BydAutoSplit `SplitScreenController` 와 동일한 구조.
     * v1.5.2 — 체감 실행 속도를 높이려고 폴링을 단축했다.
     * 첫 확인은 40ms 뒤에 바로 하고, 이후 80ms 간격으로 최대 18회(약 1.4초)까지 확인한다.
     * (v1.5.1: 250ms × 12회 = 최대 3.0초)
     */
    const val POLL_ATTEMPTS = 18
    const val POLL_MS = 80L
    const val FIRST_POLL_MS = 40L

    /** 1-based 시도 번째의 다음 대기 시간 — 첫 시도만 40ms, 나머지는 80ms */
    fun pollDelayMs(attempt: Int): Long = if (attempt <= 1) FIRST_POLL_MS else POLL_MS

    /** 최악의 경우 총 폴링 대기 시간(ms) — 40 + 80 × 17 = 1400ms */
    fun maxPollWaitMs(): Long =
        FIRST_POLL_MS + POLL_MS * (POLL_ATTEMPTS - 1).coerceAtLeast(0)

    /**
     * v1.5.3 — 콜드 스타트 앱(티맵 등)이 첫 분할 스택에 올라올 때까지 기다리는 폴링 횟수.
     * 빠른 폴링(40ms → 80ms)은 그대로 두고 상한만 넉넉하게 늘린다: 40 + 80×49 = 3960ms ≈ 4.0초.
     * (v1.5.2 는 콜드 스타트도 18회=1.4초에서 끊겨 첫 앱이 도킹되기 전에 포기했다)
     */
    const val COLD_POLL_ATTEMPTS = 50

    /**
     * v1.5.3 — 첫 앱 도킹 확인 · 두 번째 앱 투입 전 확인 · 재투입 확인 상한.
     * 40 + 80×29 = 2360ms ≈ 2.4초.
     */
    const val DOCK_CONFIRM_ATTEMPTS = 30

    /** v1.5.3 — 한쪽이 빠졌을 때 빠진 앱만 다시 투입하는 최대 횟수 */
    const val MAX_REINJECT_RETRIES = 2

    /** 1-based 시도 n번까지 기다렸을 때의 총 대기 시간(ms) */
    fun waitUpperBoundMs(attempts: Int): Long =
        FIRST_POLL_MS + POLL_MS * (attempts - 1).coerceAtLeast(0)

    /** 콜드 스타트 첫 진입 대기 상한(ms) — 약 4.0초 */
    fun maxColdWaitMs(): Long = waitUpperBoundMs(COLD_POLL_ATTEMPTS)

    /** 도킹 확인 대기 상한(ms) — 약 2.4초 */
    fun maxDockConfirmWaitMs(): Long = waitUpperBoundMs(DOCK_CONFIRM_ATTEMPTS)

    /**
     * v1.5.3 — 도킹 스택 검증용 dumpsys. primary/secondary 스택의 task·activity 기록을 모두 읽어
     * 양쪽 분할 칸에 실제 대상 패키지가 올라왔는지, BYD 분할 선택창이 남아 있는지 확인한다.
     */
    fun splitStacksDumpCommand(): String =
        "dumpsys activity activities | grep -E 'Stack #|ActivityStack|mWindowingMode=|TaskRecord\\{|Task\\{|Hist #|ActivityRecord\\{'"

    /** v1.5.3 — 실제 창이 보이는지(mHasSurface=true · mViewVisibility=0x0) 진단용으로 추리는 dumpsys */
    const val WINDOW_VISIBILITY_DUMP_COMMAND =
        "dumpsys window windows | grep -E 'Window #|mHasSurface|mViewVisibility'"

    private val WINDOW_BLOCK_HEADER = Regex(
        """^\s*Window #\d+\s+Window\{[^}]*?\bu\d+\s+([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)/"""
    )

    /**
     * `dumpsys window windows` 에서 표시 중인 창(mHasSurface=true 이고 mViewVisibility=0x0)의 패키지 집합.
     * 분할 검증의 보조 진단용 — 파싱이 안 되면 빈 집합을 돌려준다.
     */
    fun parseVisibleWindowPackages(dumpsys: String?): Set<String> {
        if (dumpsys.isNullOrBlank()) return emptySet()
        val visible = LinkedHashSet<String>()
        var pkg: String? = null
        var hasSurface = false
        var viewVisible = false
        fun flush() {
            val p = pkg
            if (p != null && hasSurface && viewVisible) visible.add(p)
        }
        for (raw in dumpsys.lines()) {
            if (raw.trimStart().startsWith("Window #")) {
                flush()
                pkg = WINDOW_BLOCK_HEADER.find(raw)?.groupValues?.get(1)
                hasSurface = false
                viewVisible = false
                continue
            }
            if (pkg == null) continue
            if (raw.contains("mHasSurface=true")) hasSurface = true
            if (raw.contains("mViewVisibility=0x0")) viewVisible = true
        }
        flush()
        return visible
    }

    /** `wm size` 명령 */
    const val WM_SIZE_COMMAND = "wm size"

    /**
     * v1.5.2 — `WindowManager` 의 realScreenSize 가 유효(>0)하면 `wm size` 셸 왕복을 생략한다.
     * 둘 중 하나라도 0 이하일 때만 `wm size` 로 폴백한다.
     */
    fun shouldQueryWmSize(realWidth: Int, realHeight: Int): Boolean =
        realWidth <= 0 || realHeight <= 0

    /** 화면 크기 결정: realScreenSize 우선, 0 일 때만 wm size 출력을 파싱한다 */
    fun resolveScreenSize(realWidth: Int, realHeight: Int, wmOutput: String? = null): ScreenSize? {
        if (!shouldQueryWmSize(realWidth, realHeight)) return ScreenSize(realWidth, realHeight)
        return parseWmSize(wmOutput)
    }

    /** 고스트 트릭에 쓰는 투명 액티비티 컴포넌트 */
    const val GHOST_ACTIVITY_COMPONENT =
        "com.car.splitlauncher/com.car.splitlauncher.SplitGhostActivity"

    /** `am stack list` 명령 */
    const val AM_STACK_LIST = "am stack list"

    /** `am stack`/`dumpsys` 에서 읽은 화면 사각형 [left,top][right,bottom] */
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top

        /** `am stack resize-docked-stack` 에 넘기는 "l t r b" */
        fun rectArgs(): String = "$left $top $right $bottom"

        override fun toString(): String = "[$left,$top][$right,$bottom]"
    }

    /** `dumpsys activity activities` 에서 읽은 앱 task 의 id 와 분할 모드(3/4, 전체화면=-1) */
    data class TaskState(val taskId: Int = -1, val mode: Int = -1)

    /**
     * v1.5.4 — 앱 task 가 split-screen-secondary(오른쪽, mode=4)에 남아 있는지.
     * 실차 진단(`primary-initial task=18 mode=4`)처럼 왼쪽 앱이 이전 분할의 오른쪽에 남아 있으면
     * `am start --windowingMode 3` 으로는 primary 로 옮겨지지 않아 승격(move-task/전체화면 경유)이 필요하다.
     */
    fun stuckInSecondary(state: TaskState): Boolean =
        state.taskId >= 0 && state.mode == WINDOWING_SPLIT_SECONDARY

    /** v1.5.4 — 앱 task 가 primary(mode=3)가 아니라 승격이 필요한 상태인지 (mode=4 또는 전체화면 등) */
    fun needsPrimaryPromotion(state: TaskState): Boolean =
        state.taskId >= 0 && state.mode != WINDOWING_SPLIT_PRIMARY

    /** `am stack list` 에서 읽은 분할 스택 두 개의 bounds */
    data class StackBounds(val primary: Bounds? = null, val secondary: Bounds? = null)

    /** resize-docked-stack 으로 만들 목표 primary 사각형 */
    data class RatioPlan(
        val axis: String,
        val dividerPx: Int,
        val target: Bounds
    )

    /** 비율 적용 후 `am stack list` 재확인 결과 */
    data class RatioCheck(
        val ok: Boolean,
        val expectedPercent: Int,
        val actualPercent: Int,
        val axis: String?,
        val detail: String
    )

    /** 셸 인용 (mksh/sh 용 작은따옴표) */
    fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    /**
     * v1.4.4 주 경로: `am start --user 0 --windowingMode <mode> -n '<component>'`
     * — `-f` 플래그 없이 windowingMode 만 지정한다 (BydAutoSplit 1.2.0 방식).
     */
    fun launchInWindowingMode(component: String, mode: Int): String =
        "am start --user 0 --windowingMode $mode -n ${quote(component)}"

    /**
     * v1.5.4 — 전체화면(mode=1)으로 잠깐 빼기.
     * 분할 세션이 살아 있으면 시스템이 fullscreen 요청을 secondary 로 보정할 수 있어서,
     * 실제 전체화면 이동은 `am stack move-task <taskId> <전체화면 스택 id> true` 를 먼저 쓴다.
     */
    fun launchInFullscreen(component: String): String =
        launchInWindowingMode(component, WINDOWING_FULLSCREEN)

    /**
     * v1.5.4 — 이미 떠 있는 task 를 LAUNCH_ADJACENT 와 함께 다시 요청해 분할 스택으로 재배치한다.
     * Android 10 `ActivityStarter.setTargetStackAndMoveToFrontIfNeeded()` 는 LAUNCH_ADJACENT 가 없으면
     * `--windowingMode 3` 이어도 기존 task 를 다른 스택으로 옮기지 않고 "bringToFrontInsteadOfAdjacentLaunch" 로
     * 현재 스택만 앞으로 가져온다. LAUNCH_ADJACENT 가 있으면 `launchToSide` 로 reparent 한다.
     */
    fun relaunchAdjacentInWindowingMode(component: String, mode: Int): String =
        "am start --user 0 --windowingMode $mode -f $FLAG_NEW_TASK_ADJACENT -n ${quote(component)}"

    /** 고스트 트릭: 투명 액티비티를 분할 primary(mode 3)로 띄워 빈 분할 스택을 만든다 */
    fun launchGhost(): String =
        launchInWindowingMode(GHOST_ACTIVITY_COMPONENT, WINDOWING_SPLIT_PRIMARY)

    /** 기존 task 를 지정한 스택으로 끌어온다 */
    fun moveTaskToStack(taskId: Int, stackId: Int): String =
        "am stack move-task $taskId $stackId true"

    /** `dumpsys activity activities | grep ...` — 대상 패키지의 task/mode 만 추린다 */
    fun taskStateDumpCommand(packageName: String): String {
        val pkg = packageName.replace("'", "")
        return "dumpsys activity activities | grep -E " +
            "'Stack #|ActivityStack|mWindowingMode=|TaskRecord\\{|Task\\{|$pkg/'"
    }

    /** 고스트 스택 id 를 찾기 위한 dumpsys */
    fun ghostStackDumpCommand(): String =
        "dumpsys activity activities | grep -E 'Stack #|ActivityStack|SplitGhostActivity'"

    /** mode(3/4) 스택 id 를 찾기 위한 dumpsys */
    fun stackModeDumpCommand(): String =
        "dumpsys activity activities | grep -E 'Stack #|ActivityStack|mWindowingMode='"

    /** 비율 직접 제어: `am stack resize-docked-stack <l> <t> <r> <b> <l> <t> <r> <b>` */
    fun resizeDockedStack(target: Bounds): String =
        "am stack resize-docked-stack ${target.rectArgs()} ${target.rectArgs()}"

    /** 정수 좌표로 직접 만들 때 */
    fun resizeDockedStack(left: Int, top: Int, right: Int, bottom: Int): String =
        resizeDockedStack(Bounds(left, top, right, bottom))

    private val HASH_NUMBER = Regex("""#(\d+)""")
    private val WINDOWING_EQ = Regex("""(?:m)?windowingmode=(\d+)""", RegexOption.IGNORE_CASE)
    private val MODE_FULLSCREEN = Regex("""(?:^|\s)(?:m)?mode=fullscreen\b""", RegexOption.IGNORE_CASE)

    private fun firstHashNumber(text: String): Int {
        HASH_NUMBER.find(text)?.let { m ->
            return m.groupValues[1].toIntOrNull() ?: -1
        }
        return -1
    }

    /** `Stack #7:` / `ActivityStack{... #7}` 줄에서 스택 id 추출 */
    fun extractStackId(line: String): Int {
        val t = line.trim()
        if (t.contains("Stack #") || t.contains("ActivityStack")) return firstHashNumber(t)
        return -1
    }

    /** `TaskRecord{... #41 ...}` / `Task{... #41 ...}` 줄에서 task id 추출 */
    fun extractTaskId(line: String): Int {
        val t = line.trim()
        if (t.contains("Task{") || t.contains("TaskRecord{")) return firstHashNumber(t)
        return -1
    }

    /**
     * 한 줄에서 분할 윈도잉 모드를 읽는다.
     * @return 3=split-screen-primary, 4=split-screen-secondary, -1=전체화면 명시, null=모드 정보 없음
     */
    fun modeFromLine(line: String): Int? {
        val lower = line.lowercase(Locale.US)
        if (lower.contains("split-screen-primary")) return WINDOWING_SPLIT_PRIMARY
        if (lower.contains("split-screen-secondary")) return WINDOWING_SPLIT_SECONDARY
        WINDOWING_EQ.find(lower)?.let { m ->
            val v = m.groupValues[1].toIntOrNull() ?: return -1
            return when (v) {
                WINDOWING_SPLIT_PRIMARY -> WINDOWING_SPLIT_PRIMARY
                WINDOWING_SPLIT_SECONDARY -> WINDOWING_SPLIT_SECONDARY
                else -> -1
            }
        }
        if (MODE_FULLSCREEN.containsMatchIn(lower)) return -1
        return null
    }

    /**
     * `dumpsys activity activities | grep ...` 출력에서 대상 앱 task 의 (taskId, mode) 를 찾는다.
     *
     * Android 10 출력 예:
     *   Stack #7: type=standard mode=split-screen-primary
     *   mWindowingMode=split-screen-primary mDisplayWindowingMode=fullscreen
     *     * TaskRecord{bbb #41 A=com.nhn.android.nmap U=0 StackId=7 sz=1}
     *       * Hist #0: ActivityRecord{ccc u0 com.nhn.android.nmap/.MapActivity t41}
     *
     * 스택 헤더/모드 줄에서 현재 스택의 모드를 기억하고, TaskRecord 줄의 affinity(A=pkg) 나
     * 하위 ActivityRecord 줄(pkg/)이 대상과 맞으면 그 task 를 돌려준다.
     * 못 찾으면 taskId=-1, mode=-1.
     */
    fun parseTaskState(output: String?, packageName: String, component: String? = null): TaskState {
        if (output.isNullOrBlank() || packageName.isBlank()) return TaskState()
        val pkg = packageName.trim()
        val normalizedComponent = component?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { normalizeComponent(it) }
        val shortComponent = component?.trim()?.takeIf { it.isNotEmpty() }
        val affinity = Regex("""\bA=(?:\d+:)?${Regex.escape(pkg)}(?=[\s/},]|$)""")

        var currentMode = -1
        var pendingTaskId = -1
        for (raw in output.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (extractStackId(line) >= 0) {
                currentMode = modeFromLine(line) ?: -1
                pendingTaskId = -1
                continue
            }
            modeFromLine(line)?.let { currentMode = it }
            val taskId = extractTaskId(line)
            if (taskId >= 0) {
                if (matchesTarget(line, pkg, normalizedComponent, shortComponent, affinity)) {
                    return TaskState(taskId, currentMode)
                }
                pendingTaskId = taskId
                continue
            }
            if (pendingTaskId >= 0 && matchesTarget(line, pkg, normalizedComponent, shortComponent, affinity)) {
                return TaskState(pendingTaskId, currentMode)
            }
        }
        return TaskState()
    }

    private fun normalizeComponent(item: String): String {
        val trimmed = item.trim()
        val slash = trimmed.indexOf('/')
        if (slash <= 0 || slash == trimmed.length - 1) return trimmed
        val pkg = trimmed.substring(0, slash)
        val cls = trimmed.substring(slash + 1)
        val fullCls = if (cls.startsWith(".")) pkg + cls else cls
        return "$pkg/$fullCls"
    }

    private fun matchesTarget(
        line: String,
        pkg: String,
        normalizedComponent: String?,
        shortComponent: String?,
        affinity: Regex
    ): Boolean {
        if (affinity.containsMatchIn(line)) return true
        if (line.contains("$pkg/")) return true
        if (normalizedComponent != null && line.contains(normalizedComponent)) return true
        if (shortComponent != null && line.contains(shortComponent)) return true
        return false
    }

    /** 고스트 액티비티가 들어 있는 스택 id 를 찾는다 (못 찾으면 -1) */
    fun findGhostStackId(output: String?, ghostName: String = "SplitGhostActivity"): Int {
        if (output.isNullOrBlank()) return -1
        var stackId = -1
        for (raw in output.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val sid = extractStackId(line)
            if (sid >= 0) {
                stackId = sid
                continue
            }
            if (stackId >= 0 && line.contains(ghostName)) return stackId
        }
        return -1
    }

    /** 지정한 windowingMode(3/4) 스택 id 를 찾는다 (못 찾으면 -1) */
    fun findStackIdForMode(output: String?, mode: Int): Int {
        if (output.isNullOrBlank()) return -1
        var stackId = -1
        for (raw in output.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val sid = stackIdFromHeader(line)
            if (sid >= 0) stackId = sid
            if (stackId >= 0 && modeFromLine(line) == mode) return stackId
        }
        return -1
    }

    private val STACK_ID_EQ = Regex("""\bstackId=(\d+)""")

    /**
     * 스택 헤더 줄 (`Stack #7: ...` 또는 `ActivityStack{4f2a stackId=7 ...}`) 에서 스택 id 를 읽는다.
     * v1.5.4 — ActivityStack{...} 형식은 `#N` 이 없고 `stackId=N` 으로 적히므로 둘 다 지원한다.
     */
    fun stackIdFromHeader(line: String): Int {
        val direct = extractStackId(line)
        if (direct >= 0) return direct
        if (line.contains("ActivityStack")) {
            STACK_ID_EQ.find(line)?.let { m -> return m.groupValues[1].toIntOrNull() ?: -1 }
        }
        return -1
    }

    /**
     * v1.5.4 — **standard 타입** 전체화면(mode=fullscreen) 스택 id 를 찾는다. 홈 스택(`type=home`)은 건너뛴다.
     * split-screen-secondary 에 고착된 왼쪽 앱을 전체화면으로 잠깐 뺐다가 다시 primary 로 재진입할 때 쓴다.
     * `dumpsys activity activities | grep -E 'Stack #|ActivityStack|mWindowingMode='` 출력을 받는다.
     */
    fun findFullscreenStackId(output: String?): Int {
        if (output.isNullOrBlank()) return -1
        var stackId = -1
        var standardType = false
        var candidate = -1
        for (raw in output.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val sid = stackIdFromHeader(line)
            if (sid >= 0) {
                if (candidate >= 0) return candidate
                stackId = sid
                standardType = !line.contains("type=") ||
                    line.contains("type=standard") || line.contains("type=undefined")
                if (standardType && modeFromLine(line) == WINDOWING_MODE_FULLSCREEN_STATE) candidate = stackId
                continue
            }
            if (stackId < 0 || candidate >= 0) continue
            if (standardType && modeFromLine(line) == WINDOWING_MODE_FULLSCREEN_STATE) candidate = stackId
        }
        return candidate
    }

    private val STACK_ID_PREFIX = "Stack id="
    private val STACK_BOUNDS = Regex("""bounds=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]""")
    private val WINDOWING_MODE = Regex("""mWindowingMode=([A-Za-z0-9_-]+)""")

    /**
     * `am stack list` 출력에서 split-screen-primary / secondary 스택의 bounds 를 읽는다.
     *
     *   Stack id=7 bounds=[0,0][1152,1080] displayId=0 userId=0
     *    configuration={... winConfig={ ... mWindowingMode=split-screen-primary mDisplayWindowingMode=fullscreen ...}}
     *
     * `Stack id=` 줄의 bounds 를 그 스택 블록의 bounds 로 두고, 블록 안에서 읽은
     * `mWindowingMode=split-screen-primary|secondary` 로 어느 쪽 스택인지 구분한다.
     */
    fun parseStackBounds(output: String?): StackBounds {
        if (output.isNullOrBlank()) return StackBounds()
        var current: Bounds? = null
        var currentMode: String? = null
        var primary: Bounds? = null
        var secondary: Bounds? = null

        fun flush() {
            val mode = currentMode
            val bounds = current
            if (bounds != null && mode != null) {
                if (mode.contains("split-screen-primary")) primary = bounds
                if (mode.contains("split-screen-secondary")) secondary = bounds
            }
            currentMode = null
        }

        for (raw in output.lines()) {
            val line = raw.trim()
            if (line.startsWith(STACK_ID_PREFIX)) {
                flush()
                current = STACK_BOUNDS.find(line)?.let { m ->
                    Bounds(
                        m.groupValues[1].toInt(),
                        m.groupValues[2].toInt(),
                        m.groupValues[3].toInt(),
                        m.groupValues[4].toInt()
                    )
                }
                continue
            }
            if (current == null) continue
            WINDOWING_MODE.find(line)?.let { m -> currentMode = m.groupValues[1] }
        }
        flush()
        return StackBounds(primary, secondary)
    }

    /**
     * primary/secondary bounds 와 목표 비율(%)로 `resize-docked-stack` 에 넘길 primary 목표 사각형을 계산한다.
     * 분할선(divider) 폭/높이는 제외하고, primary 의 시작 변에서 (전체 - divider) * percent 지점까지 확장한다.
     *
     * @return 지원하지 않는 배치이거나 크기가 이상하면 null
     */
    fun planRatio(primary: Bounds?, secondary: Bounds?, percent: Int): RatioPlan? {
        if (primary == null || secondary == null) return null
        val pct = percent.coerceIn(10, 90)

        // 상하 분할(위/아래): 좌우 변이 같고 primary 가 secondary 위
        if (primary.left == secondary.left && primary.right == secondary.right && primary.bottom <= secondary.top) {
            val divider = secondary.top - primary.bottom
            val total = (secondary.bottom - primary.top) - divider
            if (total <= 0) return null
            val bottom = primary.top + (total * pct / 100.0).roundToInt()
            return RatioPlan("Y", divider, Bounds(primary.left, primary.top, primary.right, bottom))
        }

        // 좌우 분할(왼쪽/오른쪽): 위/아래 변이 같고 primary 가 secondary 왼쪽
        if (primary.top == secondary.top && primary.bottom == secondary.bottom && primary.right <= secondary.left) {
            val divider = secondary.left - primary.right
            val total = (secondary.right - primary.left) - divider
            if (total <= 0) return null
            val right = primary.left + (total * pct / 100.0).roundToInt()
            return RatioPlan("X", divider, Bounds(primary.left, primary.top, right, primary.bottom))
        }
        return null
    }

    /**
     * `am stack list` 재조회 결과로 실제 primary 비율(%)을 계산해 목표와 ±tolerance% 이내인지 확인한다.
     */
    fun verifyRatio(
        primary: Bounds?,
        secondary: Bounds?,
        expectedPercent: Int,
        tolerance: Int = 3
    ): RatioCheck {
        val expected = expectedPercent.coerceIn(10, 90)
        if (primary == null || secondary == null) {
            return RatioCheck(false, expected, -1, null, "split bounds not found")
        }
        if (primary.left == secondary.left && primary.right == secondary.right && primary.bottom <= secondary.top) {
            val divider = secondary.top - primary.bottom
            val total = (secondary.bottom - primary.top) - divider
            if (total <= 0) return RatioCheck(false, expected, -1, "Y", "invalid total=$total")
            val actual = (primary.height * 100.0 / total).roundToInt()
            val ok = abs(actual - expected) <= tolerance
            return RatioCheck(
                ok, expected, actual, "Y",
                "verify expected=$expected actual=$actual axis=Y divider=$divider primary=$primary secondary=$secondary"
            )
        }
        if (primary.top == secondary.top && primary.bottom == secondary.bottom && primary.right <= secondary.left) {
            val divider = secondary.left - primary.right
            val total = (secondary.right - primary.left) - divider
            if (total <= 0) return RatioCheck(false, expected, -1, "X", "invalid total=$total")
            val actual = (primary.width * 100.0 / total).roundToInt()
            val ok = abs(actual - expected) <= tolerance
            return RatioCheck(
                ok, expected, actual, "X",
                "verify expected=$expected actual=$actual axis=X divider=$divider primary=$primary secondary=$secondary"
            )
        }
        return RatioCheck(false, expected, -1, null, "verify unsupported primary=$primary secondary=$secondary")
    }
}
