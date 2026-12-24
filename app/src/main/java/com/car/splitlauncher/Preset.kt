package com.car.splitlauncher

import org.json.JSONObject
import java.util.UUID

/**
 * 저장된 2분할 조합.
 * ratio 는 첫 번째(왼쪽/위) 앱이 차지하는 비율(%)이며 25~75 범위이다.
 * vertical = false 이면 좌우 분할, true 이면 상하 분할.
 */
data class Preset(
    var id: String = UUID.randomUUID().toString(),
    var name: String = "",
    var leftPackage: String = "",
    var rightPackage: String = "",
    var ratio: Int = 50,
    var vertical: Boolean = false
) {
    val firstRatio: Int get() = ratio.coerceIn(MIN_RATIO, MAX_RATIO)
    val secondRatio: Int get() = 100 - firstRatio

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
    }

    companion object {
        const val MIN_RATIO = 25
        const val MAX_RATIO = 75

        fun fromJson(o: JSONObject): Preset = Preset(
            id = o.optString("id", UUID.randomUUID().toString()),
            name = o.optString("name", ""),
            leftPackage = o.optString("leftPackage", ""),
            rightPackage = o.optString("rightPackage", ""),
            ratio = o.optInt("ratio", 50).coerceIn(MIN_RATIO, MAX_RATIO),
            vertical = o.optBoolean("vertical", false)
        )
    }
}
