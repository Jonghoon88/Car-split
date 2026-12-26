package com.car.splitlauncher

import org.json.JSONObject
import java.util.UUID

/**
 * 저장된 2분할 조합.
 * ratio 는 첫 번째(왼쪽/위) 앱이 차지하는 비율(%)이며 25~75 범위이다.
 * vertical = false 이면 좌우 분할, true 이면 상하 분할.
 *
 * v1.5.0 — mediaAppSlot(0=없음, 1=앱1, 2=앱2) · autoPlayMedia 를 추가했다.
 * v1.4.9 이전 JSON 에는 이 필드가 없어도 기본값(0, false)으로 안전하게 읽는다.
 */
data class Preset(
    var id: String = UUID.randomUUID().toString(),
    var name: String = "",
    var leftPackage: String = "",
    var rightPackage: String = "",
    var ratio: Int = 50,
    var vertical: Boolean = false,
    var mediaAppSlot: Int = MediaConfigPolicy.SLOT_NONE,
    var autoPlayMedia: Boolean = false
) {
    val firstRatio: Int get() = ratio.coerceIn(MIN_RATIO, MAX_RATIO)
    val secondRatio: Int get() = 100 - firstRatio

    /** 범위를 벗어난 값은 0(없음)으로 정규화한 미디어 앱 슬롯 */
    val mediaSlot: Int get() = MediaConfigPolicy.normalizeSlot(mediaAppSlot)

    /** 미디어 앱이 지정돼 있는지 */
    val hasMediaApp: Boolean get() = mediaSlot != MediaConfigPolicy.SLOT_NONE

    /** 분할 실행 후 미디어 재생을 보낼지 (미디어 앱 미지정이면 항상 false) */
    val shouldAutoPlayMedia: Boolean get() = MediaConfigPolicy.shouldAutoPlay(mediaSlot, autoPlayMedia)

    /** 지정된 미디어 앱의 패키지 */
    val mediaPackage: String? get() = MediaConfigPolicy.mediaPackage(mediaSlot, leftPackage, rightPackage)

    /** 카드에 표시할 비율 라벨: 60 -> "6:4", 그 외 57 -> "57:43" */
    fun ratioLabel(): String {
        val r = firstRatio
        return if (r % 10 == 0) "${r / 10}:${(100 - r) / 10}" else "$r:${100 - r}"
    }

    /** 방향 라벨: 가로 분할 -> "좌우", 세로 분할 -> "상하" */
    fun orientationLabel(): String = if (vertical) "상하" else "좌우"

    /** v1.4.6 그리드 카드 배지: 예) "7:3 · 좌우" */
    fun badgeLabel(): String = "${ratioLabel()} · ${orientationLabel()}"

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("leftPackage", leftPackage)
        put("rightPackage", rightPackage)
        put("ratio", ratio)
        put("vertical", vertical)
        put("mediaAppSlot", mediaSlot)
        put("autoPlayMedia", shouldAutoPlayMedia)
    }

    companion object {
        const val MIN_RATIO = 25
        const val MAX_RATIO = 75

        fun fromJson(o: JSONObject): Preset {
            val slot = MediaConfigPolicy.normalizeSlot(o.optInt("mediaAppSlot", MediaConfigPolicy.SLOT_NONE))
            val autoPlay = MediaConfigPolicy.normalizeAutoPlay(slot, o.optBoolean("autoPlayMedia", false))
            return Preset(
                id = o.optString("id", UUID.randomUUID().toString()),
                name = o.optString("name", ""),
                leftPackage = o.optString("leftPackage", ""),
                rightPackage = o.optString("rightPackage", ""),
                ratio = o.optInt("ratio", 50).coerceIn(MIN_RATIO, MAX_RATIO),
                vertical = o.optBoolean("vertical", false),
                mediaAppSlot = slot,
                autoPlayMedia = autoPlay
            )
        }
    }
}
