package com.car.splitlauncher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat

/**
 * v1.4.5 — 홈 화면 바로가기 아이콘.
 *
 * 왼쪽·오른쪽 앱 아이콘을 어두운 라운드 배경 위에 나란히 합성한 192×192 비트맵을 만든다.
 * 두 앱 아이콘 중 하나라도 없으면 CarSplit 런처 아이콘으로 대체한다.
 */
object ShortcutIconFactory {

    const val SIZE = 192
    private const val CORNER_RADIUS = 38f
    private const val ICON_CORNER_RADIUS = 16f

    private const val COLOR_BG = 0xFF0F1620.toInt()
    private const val COLOR_STROKE = 0xFF23262E.toInt()
    private const val COLOR_DIVIDER = 0xFF34D399.toInt()

    fun create(context: Context, preset: Preset): Bitmap {
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val size = SIZE.toFloat()

        // 1) 다크 라운드 배경
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_BG }
        canvas.drawRoundRect(0f, 0f, size, size, CORNER_RADIUS, CORNER_RADIUS, bg)

        val left = AppRepository.appIcon(context, preset.leftPackage)
        val right = AppRepository.appIcon(context, preset.rightPackage)

        if (left != null && right != null) {
            // 2) 왼쪽 + 오른쪽 앱 아이콘을 나란히 합성
            canvas.save()
            canvas.clipPath(roundRectPath(0f, 0f, size, size, CORNER_RADIUS))
            drawIcon(canvas, left, RectF(14f, 54f, 88f, 128f))
            drawIcon(canvas, right, RectF(104f, 54f, 178f, 128f))
            // 가운데 네온 민트 구분선 (분할 느낌)
            val divider = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_DIVIDER
                strokeWidth = 3f
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(96f, 70f, 96f, 112f, divider)
            canvas.restore()
        } else {
            // 3) 앱 아이콘이 없으면 CarSplit 아이콘
            drawCarSplitFallback(context, canvas)
        }

        // 4) 카드 테두리와 어울리는 얇은 스트로크
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = COLOR_STROKE
        }
        canvas.drawRoundRect(1f, 1f, size - 1f, size - 1f, CORNER_RADIUS, CORNER_RADIUS, stroke)
        return bitmap
    }

    private fun roundRectPath(left: Float, top: Float, right: Float, bottom: Float, radius: Float): Path =
        Path().apply {
            addRoundRect(RectF(left, top, right, bottom), radius, radius, Path.Direction.CW)
        }

    private fun drawIcon(canvas: Canvas, drawable: Drawable, rect: RectF) {
        canvas.save()
        canvas.clipPath(
            roundRectPath(rect.left, rect.top, rect.right, rect.bottom, ICON_CORNER_RADIUS)
        )
        drawable.setBounds(rect.left.toInt(), rect.top.toInt(), rect.right.toInt(), rect.bottom.toInt())
        drawable.draw(canvas)
        canvas.restore()
    }

    private fun drawCarSplitFallback(context: Context, canvas: Canvas) {
        val fg = ContextCompat.getDrawable(context, R.drawable.ic_launcher_foreground) ?: return
        val size = SIZE.toFloat()
        canvas.save()
        canvas.clipPath(roundRectPath(0f, 0f, size, size, CORNER_RADIUS))
        val inset = 36
        fg.setBounds(inset, inset, SIZE - inset, SIZE - inset)
        fg.draw(canvas)
        canvas.restore()
    }
}
