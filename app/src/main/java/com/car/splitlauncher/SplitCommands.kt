package com.car.splitlauncher

import kotlin.math.roundToInt

/**
 * ADB 셸로 직접 2분할을 실행할 때 쓰는 순수 명령 문자열 빌더.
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
     * 분할선을 화면 중앙에서 목표 비율 위치까지 끄는 `input swipe` 명령.
     * ratio 는 첫 번째(왼쪽/위) 앱의 비율(%), vertical=true 이면 상하 분할.
     * 화면 가장자리 10% 안쪽으로 목표를 제한해 시스템 제스처/독 영역을 건드리지 않는다.
     */
    fun swipeForRatio(ratio: Int, vertical: Boolean, width: Int, height: Int, durationMs: Int): String {
        val safeRatio = ratio.coerceIn(25, 75)
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val startX = w / 2
        val startY = h / 2
        val minX = (w * 0.10).roundToInt().coerceAtLeast(1)
        val maxX = (w * 0.90).roundToInt().coerceAtMost(w - 1)
        val minY = (h * 0.10).roundToInt().coerceAtLeast(1)
        val maxY = (h * 0.90).roundToInt().coerceAtMost(h - 1)
        val targetX = (w * safeRatio / 100.0).roundToInt().coerceIn(minX, maxX)
        val targetY = (h * safeRatio / 100.0).roundToInt().coerceIn(minY, maxY)
        val endX = if (vertical) startX else targetX
        val endY = if (vertical) targetY else startY
        val duration = durationMs.coerceIn(100, 2000)
        return "input swipe $startX $startY $endX $endY $duration"
    }
}
