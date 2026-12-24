package com.car.splitlauncher

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/**
 * v1.4.4 — 고스트(Ghost) 트릭용 투명 액티비티.
 *
 * 왼쪽/위 앱이 이미 전체화면 task 로 떠 있을 때는 `--windowingMode 3` 으로 다시 실행해도
 * 분할 primary 스택으로 옮겨지지 않는다. 그래서 먼저 이 투명 액티비티를 분할 primary
 * (`--windowingMode 3`)로 띄워 빈 분할 스택을 만든 뒤,
 * `am stack move-task <taskId> <ghostStackId> true` 로 기존 앱 task 를 그 스택으로 끌어온다.
 *
 * 화면에는 아무것도 그리지 않으며(투명 테마), onResume 후 4500ms 뒤 스스로 finish() 한다.
 */
class SplitGhostActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())

    private val finishTask = Runnable {
        if (!isFinishing) finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(finishTask)
        handler.postDelayed(finishTask, FINISH_DELAY_MS)
    }

    override fun onDestroy() {
        handler.removeCallbacks(finishTask)
        super.onDestroy()
    }

    companion object {
        /** onResume 후 자동 종료까지 기다리는 시간 (BydAutoSplit 1.2.0 과 동일) */
        const val FINISH_DELAY_MS = 4500L
    }
}
