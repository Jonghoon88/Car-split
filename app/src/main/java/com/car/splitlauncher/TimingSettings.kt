package com.car.splitlauncher

/**
 * 분할화면 자동 실행 타이밍 설정.
 * 단위는 모두 밀리초(ms).
 */
data class TimingSettings(
    var delaySplitMs: Int = 900,
    var delaySecondAppMs: Int = 1000,
    var delayDragMs: Int = 900,
    var dragDurationMs: Int = 350,
    var autoDragRatio: Boolean = true
) {
    companion object {
        const val MIN_WAIT = 0
        const val MAX_WAIT = 6000
        const val MIN_DRAG_DURATION = 100
        const val MAX_DRAG_DURATION = 2000

        fun defaults() = TimingSettings()

        fun clampWait(value: Int): Int = value.coerceIn(MIN_WAIT, MAX_WAIT)
        fun clampDragDuration(value: Int): Int = value.coerceIn(MIN_DRAG_DURATION, MAX_DRAG_DURATION)
    }
}
