package com.car.splitlauncher

/**
 * v1.5.0 — 프리셋별 「미디어 앱 지정 · 자동 실행 및 재생」 순수 정책.
 *
 * - 앱 1(왼쪽/위) 또는 앱 2(오른쪽/아래) 중 하나만 미디어 앱으로 지정할 수 있고(상호 배타),
 *   둘 다 지정하지 않을 수도 있다.
 * - `지정한 미디어 앱 자동 실행 및 재생` 은 미디어 앱을 지정했을 때만 켤 수 있고,
 *   미디어 앱 지정을 풀면 자동으로 해제된다.
 * - 자동 재생은 분할화면이 자리 잡은 뒤 잠깐(기본 650ms) 기다렸다가
 *   ADB 셸 `input keyevent 126` (KEYCODE_MEDIA_PLAY) 을 한 번 보낸다.
 */
object MediaConfigPolicy {
    /** 미디어 앱 없음 */
    const val SLOT_NONE = 0
    /** 앱 1 (왼쪽/위) */
    const val SLOT_APP1 = 1
    /** 앱 2 (오른쪽/아래) */
    const val SLOT_APP2 = 2

    /** Android KEYCODE_MEDIA_PLAY */
    const val MEDIA_PLAY_KEYCODE = 126

    /** 분할 완료 후 미디어 앱 창이 안정될 때까지 기다리는 시간 (500~800ms 범위) */
    const val SETTLE_DELAY_MS = 650L
    const val MIN_SETTLE_DELAY_MS = 500L
    const val MAX_SETTLE_DELAY_MS = 800L

    const val BADGE_AUTOPLAY = "♪ 자동재생"
    const val BADGE_MEDIA = "♪ 미디어"

    fun normalizeSlot(slot: Int): Int = if (slot in SLOT_APP1..SLOT_APP2) slot else SLOT_NONE

    /**
     * 미디어 앱 체크박스(1 또는 2)를 누른 결과.
     * 하나를 체크하면 다른 쪽은 자동으로 해제된다(상호 배타).
     */
    fun selectSlot(currentSlot: Int, targetSlot: Int, checked: Boolean): Int {
        val target = normalizeSlot(targetSlot)
        if (target == SLOT_NONE) return normalizeSlot(currentSlot)
        val current = normalizeSlot(currentSlot)
        return if (checked) target else if (current == target) SLOT_NONE else current
    }

    fun isSlotSelected(slot: Int, targetSlot: Int): Boolean =
        normalizeSlot(slot) == normalizeSlot(targetSlot) && normalizeSlot(slot) != SLOT_NONE

    /** 자동 재생 체크박스를 켤 수 있는지 (미디어 앱을 지정했을 때만) */
    fun autoPlayAvailable(slot: Int): Boolean = normalizeSlot(slot) != SLOT_NONE

    /** 미디어 앱이 없으면 자동 재생은 항상 해제 */
    fun normalizeAutoPlay(slot: Int, autoPlayChecked: Boolean): Boolean =
        autoPlayAvailable(slot) && autoPlayChecked

    /** 앱 맞바꾸기(⇄) 시 미디어 앱 지정도 함께 자리를 옮긴다 */
    fun swapSlot(slot: Int): Int = when (normalizeSlot(slot)) {
        SLOT_APP1 -> SLOT_APP2
        SLOT_APP2 -> SLOT_APP1
        else -> SLOT_NONE
    }

    /** 프리셋에서 실제로 미디어 재생을 보낼지 */
    fun shouldAutoPlay(slot: Int, autoPlay: Boolean): Boolean =
        normalizeAutoPlay(slot, autoPlay)

    /** 지정된 미디어 앱의 패키지 (없으면 null) */
    fun mediaPackage(slot: Int, leftPackage: String, rightPackage: String): String? =
        when (normalizeSlot(slot)) {
            SLOT_APP1 -> leftPackage.takeIf { it.isNotBlank() }
            SLOT_APP2 -> rightPackage.takeIf { it.isNotBlank() }
            else -> null
        }

    /** 미디어 앱에 보낼 재생 트리거 명령 (ADB 셸) */
    fun mediaPlayCommand(): String = "input keyevent $MEDIA_PLAY_KEYCODE"

    /** 정착 대기 시간 — 500~800ms 범위로 제한 */
    fun settleDelayMs(): Long = SETTLE_DELAY_MS.coerceIn(MIN_SETTLE_DELAY_MS, MAX_SETTLE_DELAY_MS)

    /** 프리셋 카드의 작은 배지 문구 (미디어 앱 미지정이면 null) */
    fun cardBadge(slot: Int, autoPlay: Boolean): String? = when {
        !autoPlayAvailable(slot) -> null
        normalizeAutoPlay(slot, autoPlay) -> BADGE_AUTOPLAY
        else -> BADGE_MEDIA
    }
}
