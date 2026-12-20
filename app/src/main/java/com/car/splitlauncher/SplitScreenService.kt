package com.car.splitlauncher

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Point
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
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

        // 1) 첫 번째 앱 실행
        if (!launchApp(leftPackage, 0)) {
            toast("첫 번째 앱을 실행할 수 없습니다: $leftPackage")
            return
        }

        // 2) 분할화면 진입
        handler.postDelayed({
            val toggled = performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
            if (!toggled) {
                toast("분할화면 전환을 요청하지 못했습니다.")
            }

            // 3) 두 번째 앱 실행 (인접 창)
            handler.postDelayed({
                if (!launchApp(rightPackage, Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)) {
                    toast("두 번째 앱을 실행할 수 없습니다: $rightPackage")
                }

                // 4) 분할 비율 자동 드래그
                if (timing.autoDragRatio && abs(ratio - 50) >= 2) {
                    handler.postDelayed({
                        dragSplitter(ratio, vertical, timing.dragDurationMs)
                    }, timing.delayDragMs.toLong())
                }
            }, timing.delaySecondAppMs.toLong())
        }, timing.delaySplitMs.toLong())
    }

    private fun launchApp(packageName: String, extraFlags: Int): Boolean {
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or extraFlags)
        return try {
            startActivity(launch)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 화면 중앙 (W/2, H/2)에서 목표 좌표로 분할선을 끄는 제스처.
     * 좌우 분할: 가로 위치를 W * ratio 로 → (W * ratio, H/2)
     * 상하 분할: 세로 위치를 H * ratio 로 → (W/2, H * ratio)
     */
    private fun dragSplitter(ratio: Int, vertical: Boolean, durationMs: Int) {
        val size = realScreenSize()
        val w = size.x.toFloat()
        val h = size.y.toFloat()
        if (w <= 0f || h <= 0f) return

        val startX = w / 2f
        val startY = h / 2f
        val endX = if (vertical) startX else w * ratio / 100f
        val endY = if (vertical) h * ratio / 100f else startY

        val path = Path().apply {
            moveTo(startX, startY)
            // 일부 기기에서 드래그로 인식되도록 여러 점으로 보간
            val steps = 12
            for (i in 1..steps) {
                val t = i / steps.toFloat()
                lineTo(startX + (endX - startX) * t, startY + (endY - startY) * t)
            }
        }

        val duration = durationMs.coerceIn(50, 5000).toLong()
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, duration))
            .build()

        if (!dispatchGesture(gesture, null, null)) {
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
