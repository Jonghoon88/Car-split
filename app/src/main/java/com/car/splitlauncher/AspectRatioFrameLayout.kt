package com.car.splitlauncher

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/**
 * v1.4.9 — 배경화면 카드 썸네일용 16:9 비율 컨테이너.
 * 폭을 기준으로 높이를 `width / aspectRatio` 로 맞춘다 (레이아웃 XML 에서 비율 유지).
 */
class AspectRatioFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    /** 가로 / 세로 비율. 기본 16:9 */
    var aspectRatio: Float = 16f / 9f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = if (width > 0 && aspectRatio > 0f) {
            (width / aspectRatio).toInt().coerceAtLeast(1)
        } else {
            MeasureSpec.getSize(heightMeasureSpec)
        }
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
        )
    }
}
