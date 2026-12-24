package com.car.splitlauncher

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Point
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import kotlin.math.abs

/**
 * 프리셋 실행을 처리하는 접근성 서비스.
 *
 * 1) 첫 번째 앱 실행
 * 2) delaySplitMs 후 분할화면 전환 (GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
 * 3) delaySecondAppMs 후 두 번째 앱을 인접 창으로 실행 (FLAG_ACTIVITY_LAUNCH_ADJACENT)
 * 4) autoDragRatio 가 켜져 있고 비율이 50%와 2% 이상 차이 나면
 *    delayDragMs 후 분할선을 dispatchGesture() 로 끌어 목표 비율에 맞춘다.
 */
class SplitScreenService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        val pending = pendingPreset
        pendingPreset = null
        if (pending != null) {
            startSplit(pending)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 화면 내용은 읽지 않습니다.
    }

    override fun onInterrupt() {
        handler.removeCallbacksAndMessages(null)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun startSplit(preset: Preset) {
        handler.removeCallbacksAndMessages(null)

        val timing = PresetStore.loadTiming(applicationContext)
        val leftPackage = preset.leftPackage
        val rightPackage = preset.rightPackage
        val ratio = preset.firstRatio
        val vertical = preset.vertical
        val diag = mutableListOf<String>()
        val screenNow = realScreenSize()
        diag.add("해상도: ${screenNow.x}x${screenNow.y}")
        diag.add("left=$leftPackage right=$rightPackage ratio=$ratio% vertical=$vertical")
        fun flushDiag() {
            SplitDiagnostics.save(applicationContext, "accessibility-service", diag)
        }
        Log.i(
            TAG,
            "startSplit: left=$leftPackage right=$rightPackage ratio=$ratio% vertical=$vertical " +
                "delaySplit=${timing.delaySplitMs} delaySecond=${timing.delaySecondAppMs} " +
                "autoDrag=${timing.autoDragRatio} delayDrag=${timing.delayDragMs} dragDuration=${timing.dragDurationMs}"
        )

        // 1) 첫 번째 앱 실행 (왼쪽/위 — NEW_TASK | CLEAR_TOP)
        val leftLaunched = launchApp(leftPackage, Intent.FLAG_ACTIVITY_CLEAR_TOP)
        diag.add("am start 좌: $leftPackage " + if (leftLaunched) "✓" else "✗")
        flushDiag()
        if (!leftLaunched) {
            toast("첫 번째 앱을 실행할 수 없습니다: $leftPackage")
            return
        }

        // 2) 분할화면 진입
        handler.postDelayed({
            val toggled = performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
            Log.i(TAG, "startSplit: TOGGLE_SPLIT_SCREEN toggled=$toggled")
            diag.add("TOGGLE_SPLIT_SCREEN toggled=$toggled")
            flushDiag()
            if (!toggled) {
                toast("분할화면 전환을 요청하지 못했습니다.")
            }

            // 3) 두 번째 앱 실행 (보조 창 — v1.4.3: CLEAR_TOP 제거 + NEW_TASK | LAUNCH_ADJACENT + ActivityOptions)
            handler.postDelayed({
                val rightLaunched = launchApp(
                    rightPackage,
                    Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT,
                    withBasicOptions = true
                )
                diag.add("am start 우: $rightPackage " + if (rightLaunched) "✓" else "✗")
                if (!rightLaunched) {
                    Log.w(TAG, "startSplit: 두 번째 앱 실행 실패 $rightPackage")
                    toast("두 번째 앱을 실행할 수 없습니다: $rightPackage")
                }

                // 4) 분할 비율 자동 드래그
                if (timing.autoDragRatio && abs(ratio - 50) >= 2) {
                    handler.postDelayed({
                        diag.add("분할선 드래그: ratio=$ratio% vertical=$vertical (화면 중앙 50% 출발)")
                        dragSplitter(ratio, vertical, timing.dragDurationMs)
                        flushDiag()
                    }, timing.delayDragMs.toLong())
                } else {
                    flushDiag()
                }
            }, timing.delaySecondAppMs.toLong())
        }, timing.delaySplitMs.toLong())
    }

    /**
     * extraFlags 에 더해 항상 FLAG_ACTIVITY_NEW_TASK 만 붙인다.
     * v1.4.3: 오른쪽 앱은 FLAG_ACTIVITY_CLEAR_TOP 을 붙이지 않고
     * (NEW_TASK | LAUNCH_ADJACENT) + ActivityOptions.makeBasic() 으로 보조 창에 띄운다.
     */
    private fun launchApp(packageName: String, extraFlags: Int, withBasicOptions: Boolean = false): Boolean {
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or extraFlags)
        return try {
            if (withBasicOptions) {
                startActivity(launch, ActivityOptions.makeBasic().toBundle())
            } else {
                startActivity(launch)
            }
            true
        } catch (_: Exception) {
            try {
                startActivity(launch)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    /**
     * 화면 중앙 (W/2, H/2)에서 목표 좌표로 분할선을 끄는 제스처.
     * 좌우 분할: 가로 위치를 W * ratio 로 → (W * ratio, H/2)
     * 상하 분할: 세로 위치를 H * ratio 로 → (W/2, H * ratio)
     * realScreenSize() 기준으로 안전 여백(가장자리 8%) 안쪽으로 목표를 제한한다.
     */
    private fun dragSplitter(ratio: Int, vertical: Boolean, durationMs: Int) {
        val size = realScreenSize()
        val w = size.x.toFloat()
        val h = size.y.toFloat()
        if (w <= 0f || h <= 0f) {
            Log.w(TAG, "dragSplitter: 화면 크기를 얻지 못해 건너뜀 (${size.x}x${size.y})")
            return
        }

        val startX = w / 2f
        val startY = h / 2f
        val marginX = w * SAFE_EDGE_FRACTION
        val marginY = h * SAFE_EDGE_FRACTION
        val endX = if (vertical) startX else (w * ratio / 100f).coerceIn(marginX, w - marginX)
        val endY = if (vertical) (h * ratio / 100f).coerceIn(marginY, h - marginY) else startY
        val duration = durationMs.coerceIn(50, 5000).toLong()
        Log.i(
            TAG,
            "dragSplitter: ratio=$ratio% vertical=$vertical screen=${size.x}x${size.y} " +
                "start=($startX,$startY) end=($endX,$endY) duration=$duration"
        )

        val path = Path().apply {
            moveTo(startX, startY)
            // 일부 기기에서 드래그로 인식되도록 여러 점으로 보간
            val steps = DRAG_STEPS
            for (i in 1..steps) {
                val t = i / steps.toFloat()
                lineTo(startX + (endX - startX) * t, startY + (endY - startY) * t)
            }
        }

        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, duration))
            .build()

        val dispatched = dispatchGesture(gesture, null, null)
        Log.i(TAG, "dragSplitter: dispatchGesture=$dispatched")
        if (!dispatched) {
            toast("분할선 드래그 제스처를 실행하지 못했습니다.")
        }
    }

    @Suppress("DEPRECATION")
    private fun realScreenSize(): Point {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val point = Point()
        wm.defaultDisplay.getRealSize(point)
        return point
    }

    private fun toast(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val TAG = "SplitScreenService"

        /** 드래그 경로 보간 점 개수 */
        private const val DRAG_STEPS = 12

        /** 화면 가장자리에서 피할 안전 여백 비율 (시스템 제스처·독 영역 보호) */
        private const val SAFE_EDGE_FRACTION = 0.08f

        @Volatile
        var instance: SplitScreenService? = null
            private set

        @Volatile
        private var pendingPreset: Preset? = null

        /**
         * MainActivity 에서 프리셋 실행을 요청할 때 호출.
         * 서비스가 아직 연결 전이면 예약해 두고, onServiceConnected 에서 실행한다.
         * 접근성 서비스가 꺼져 있으면 false.
         */
        fun requestSplit(context: Context, preset: Preset): Boolean {
            val service = instance
            if (service != null) {
                service.startSplit(preset)
                return true
            }
            if (!isEnabled(context)) return false
            pendingPreset = preset
            return true
        }

        /** 설정에서 '차량 2분할' 접근성 서비스가 켜져 있는지 확인 */
        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val expected = ComponentName(context.packageName, SplitScreenService::class.java.name)
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
            if (!enabled.isNullOrBlank()) {
                val splitter = TextUtils.SimpleStringSplitter(':')
                splitter.setString(enabled)
                while (splitter.hasNext()) {
                    val item = splitter.next().trim()
                    if (item.equals(expected.flattenToString(), ignoreCase = true) ||
                        item.equals(expected.flattenToShortString(), ignoreCase = true)
                    ) {
                        return true
                    }
                }
            }
            return false
        }
    }
}
