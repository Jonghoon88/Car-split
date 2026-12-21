package com.car.splitlauncher

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.WindowManager

/**
 * 접근성 서비스가 꺼져 있을 때(또는 연결되지 않았을 때) 사용하는
 * 다중창 인텐트 기반 2분할 실행 폴백.
 *
 * 1단계: 왼쪽/위 앱을 FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TOP 으로 실행
 * 2단계: 짧은 지연 후 오른쪽/아래 앱을
 *        FLAG_ACTIVITY_LAUNCH_ADJACENT | FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_MULTIPLE_TASK 로 실행
 *        (ActivityOptions.makeBasic() 을 함께 전달)
 * 3단계: launchBounds 가 지원되는 기기(자유창/멀티윈도우)에서는 비율에 맞는
 *        좌/우 또는 상/하 Rect 를 ActivityOptions.setLaunchBounds() 로 보조 전달 (try/catch)
 *
 * 접근성 서비스가 켜져 있으면 사용하지 않는다(SplitScreenService 흐름 유지).
 */
object FallbackSplitLauncher {

    private const val MIN_GAP_MS = 150
    private const val MAX_GAP_MS = 4000

    private val handler = Handler(Looper.getMainLooper())

    /**
     * 두 앱을 직접 다중창 인텐트로 실행한다.
     * 두 앱의 실행 인텐트를 찾을 수 없거나 첫 앱 실행에 실패하면 false.
     */
    fun launch(context: Context, preset: Preset): Boolean {
        val appContext = context.applicationContext
        val leftIntent = AppRepository.launchIntent(appContext, preset.leftPackage) ?: return false
        val rightIntent = AppRepository.launchIntent(appContext, preset.rightPackage) ?: return false

        handler.removeCallbacksAndMessages(null)

        val timing = PresetStore.loadTiming(appContext)
        // 접근성 흐름의 '분할화면 진입 대기' 값을 첫 앱 → 두 번째 앱 사이 짧은 지연으로 재사용한다.
        val gapMs = timing.delaySplitMs.coerceIn(MIN_GAP_MS, MAX_GAP_MS).toLong()

        // 비율에 맞는 좌/우 또는 상/하 패널 영역 (launchBounds 보조 옵션용)
        val paneRects = computePaneRects(appContext, preset)

        // 1단계: 왼쪽/위 앱
        if (!launchFirst(appContext, leftIntent, paneRects?.first)) {
            return false
        }

        // 2단계(+3단계 보조): 짧은 지연 후 오른쪽/아래 앱을 인접 창으로
        handler.postDelayed({
            launchAdjacent(appContext, rightIntent, paneRects?.second)
        }, gapMs)
        return true
    }

    private fun launchFirst(context: Context, intent: Intent, bounds: Rect?): Boolean {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (bounds != null && tryLaunchWithBounds(context, intent, bounds)) return true
        return try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun launchAdjacent(context: Context, intent: Intent, bounds: Rect?) {
        intent.addFlags(
            Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or
                Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_MULTIPLE_TASK
        )
        if (bounds != null && tryLaunchWithBounds(context, intent, bounds)) return
        try {
            val options = basicOptions()
            if (options != null) {
                context.startActivity(intent, options.toBundle())
            } else {
                context.startActivity(intent)
            }
        } catch (_: Exception) {
            try {
                context.startActivity(intent)
            } catch (_: Exception) {
                // 두 번째 앱 실행 실패는 조용히 무시한다(첫 앱은 이미 떠 있음).
            }
        }
    }

    /** launchBounds 보조 시도. 기기가 지원하지 않거나 예외가 나면 false 를 돌려준다. */
    private fun tryLaunchWithBounds(context: Context, intent: Intent, bounds: Rect): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        return try {
            val options = ActivityOptions.makeBasic()
            options.setLaunchBounds(bounds)
            context.startActivity(intent, options.toBundle())
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun basicOptions(): ActivityOptions? = try {
        ActivityOptions.makeBasic()
    } catch (_: Exception) {
        null
    }

    private fun computePaneRects(context: Context, preset: Preset): Pair<Rect, Rect>? {
        return try {
            val size = realScreenSize(context)
            val w = size.x
            val h = size.y
            if (w <= 0 || h <= 0) return null
            val ratio = preset.firstRatio
            if (preset.vertical) {
                val splitY = h * ratio / 100
                Pair(Rect(0, 0, w, splitY), Rect(0, splitY, w, h))
            } else {
                val splitX = w * ratio / 100
                Pair(Rect(0, 0, splitX, h), Rect(splitX, 0, w, h))
            }
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun realScreenSize(context: Context): Point {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val point = Point()
        wm.defaultDisplay.getRealSize(point)
        return point
    }
}
