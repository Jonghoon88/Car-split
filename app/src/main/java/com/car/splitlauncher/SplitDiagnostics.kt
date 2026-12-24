package com.car.splitlauncher

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 마지막 분할 실행의 실제 경로·해상도·am start 결과·감지된 분할선 좌표를
 * SharedPreferences 에 저장해 타이밍 설정 다이얼로그에서 짧게 확인·복사할 수 있게 한다. (v1.4.3)
 */
object SplitDiagnostics {
    private const val PREFS = "car_split_prefs"
    private const val KEY_LAST = "last_split_diag"
    private const val MAX_STORED = 6000

    fun save(context: Context, path: String, lines: List<String>) {
        val stamp = try {
            SimpleDateFormat("MM-dd HH:mm:ss", Locale.KOREA).format(Date())
        } catch (_: Throwable) {
            ""
        }
        val text = buildString {
            append('[').append(stamp).append("] 경로=").append(path).append('\n')
            lines.filter { it.isNotBlank() }.forEach { append(it).append('\n') }
        }.trim().take(MAX_STORED)
        try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST, text)
                .apply()
        } catch (_: Throwable) {
            // 진단 로그 저장 실패는 동작에 영향을 주지 않는다
        }
    }

    /**
     * v1.4.5 — 마지막 진단 로그 끝에 한 줄들을 덧붙인다 (360 카메라 복귀 서비스 기록용).
     * 같은 키(`last_split_diag`)를 유지해 타이밍 설정 다이얼로그에서 함께 보인다.
     */
    fun append(context: Context, lines: List<String>) {
        val filtered = lines.filter { it.isNotBlank() }
        if (filtered.isEmpty()) return
        try {
            val prefs = context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val current = prefs.getString(KEY_LAST, "").orEmpty()
            val extra = filtered.joinToString("\n")
            val combined = (if (current.isBlank()) extra else current + "\n" + extra).take(MAX_STORED)
            prefs.edit().putString(KEY_LAST, combined).apply()
        } catch (_: Throwable) {
            // 진단 로그 추가 실패는 동작에 영향을 주지 않는다
        }
    }

    fun load(context: Context): String {
        return try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_LAST, "")
                .orEmpty()
        } catch (_: Throwable) {
            ""
        }
    }

    /** 다이얼로그에 짧게 보여 줄 앞부분만 */
    fun preview(context: Context, maxLines: Int = 4): String {
        val text = load(context)
        if (text.isBlank()) return ""
        val lines = text.lines()
        return if (lines.size <= maxLines) text else lines.take(maxLines).joinToString("\n") + "\n…"
    }
}
