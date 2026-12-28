package com.car.splitlauncher

/**
 * 분할화면 자동 실행 타이밍 값.
 * 단위는 모두 밀리초(ms).
 *
 * v1.5.2 — 사용자가 앱 안에서 수치를 직접 맞추던 「타이밍 설정」 메뉴를 없애고,
 * 기기·앱 반응에 맞춰 미리 튜닝한 빠른 기본값을 코드 상수로 고정한다.
 * v1.5.1 이하 SharedPreferences 에 예전의 느린 값이 남아 있어도 무시하고 항상 이 값을 쓴다.
 * (v1.5.1 기본값: 900 / 1000 / 900 / 350ms)
 */
data class TimingSettings(
    val delaySplitMs: Int = DEFAULT_DELAY_SPLIT_MS,
    val delaySecondAppMs: Int = DEFAULT_DELAY_SECOND_APP_MS,
    val delayDragMs: Int = DEFAULT_DELAY_DRAG_MS,
    val dragDurationMs: Int = DEFAULT_DRAG_DURATION_MS,
    val autoDragRatio: Boolean = true
) {
    companion object {
        const val MIN_WAIT = 0
        const val MAX_WAIT = 6000
        const val MIN_DRAG_DURATION = 100
        const val MAX_DRAG_DURATION = 2000

        /** 첫 앱 → 분할화면 진입(또는 연결용 폴백에서 두 번째 앱 실행)까지의 대기 (v1.5.1: 900ms) */
        const val DEFAULT_DELAY_SPLIT_MS = 300

        /** 분할화면 진입 → 두 번째 앱 실행까지의 대기 (v1.5.1: 1000ms) */
        const val DEFAULT_DELAY_SECOND_APP_MS = 350

        /** 두 번째 앱 실행 → 분할선 드래그까지의 대기 (v1.5.1: 900ms) */
        const val DEFAULT_DELAY_DRAG_MS = 250

        /** 분할선 드래그 동작 시간 (v1.5.1: 350ms) */
        const val DEFAULT_DRAG_DURATION_MS = 180

        fun defaults() = TimingSettings()

        /**
         * v1.5.2 — 예전에 저장된 타이밍 값이 무엇이든(느린 값 포함) 무시하고
         * 항상 최적 고정값을 돌려준다.
         */
        @Suppress("UNUSED_PARAMETER")
        fun resolvedFrom(stored: TimingSettings?): TimingSettings = TimingSettings()

        fun clampWait(value: Int): Int = value.coerceIn(MIN_WAIT, MAX_WAIT)
        fun clampDragDuration(value: Int): Int = value.coerceIn(MIN_DRAG_DURATION, MAX_DRAG_DURATION)
    }
}
