package com.car.splitlauncher

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

/**
 * SharedPreferences 기반 영구 저장소.
 * - 프리셋 목록은 JSON 배열 문자열로 저장한다.
 * - 타이밍 설정은 각각의 키로 저장한다.
 */
object PresetStore {
    private const val PREFS = "car_split_prefs"

    private const val KEY_PRESETS = "presets"
    private const val KEY_INITIALIZED = "presets_initialized"

    private const val KEY_DELAY_SPLIT = "delay_split_ms"
    private const val KEY_DELAY_SECOND_APP = "delay_second_app_ms"
    private const val KEY_DELAY_DRAG = "delay_drag_ms"
    private const val KEY_DRAG_DURATION = "drag_duration_ms"
    private const val KEY_AUTO_DRAG_RATIO = "auto_drag_ratio"

    // v1.3.0 첫 실행 안내(접근성 설정 폴백 다이얼로그)를 한 번만 보여 주기 위한 키
    private const val KEY_SEEN_V13_ONBOARDING = "seen_v13_onboarding"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 최초 실행 시 넣어 주는 기본 샘플 프리셋 */
    fun defaultSamplePreset(): Preset = Preset(
        id = "sample-naver-youtube-music",
        name = "네이버지도 + 유튜브뮤직",
        leftPackage = "com.nhn.android.nmap",
        rightPackage = "com.google.android.apps.youtube.music",
        ratio = 60,
        vertical = false
    )

    fun loadPresets(context: Context): MutableList<Preset> {
        val p = prefs(context)
        if (!p.getBoolean(KEY_INITIALIZED, false)) {
            val initial = mutableListOf(defaultSamplePreset())
            savePresets(context, initial)
            return initial
        }
        val raw = p.getString(KEY_PRESETS, "[]") ?: "[]"
        val list = mutableListOf<Preset>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(Preset.fromJson(obj))
            }
        } catch (_: Exception) {
            // 손상된 JSON 이면 빈 목록으로 복구
        }
        return list
    }

    fun savePresets(context: Context, presets: List<Preset>) {
        val arr = JSONArray()
        presets.forEach { arr.put(it.toJson()) }
        prefs(context).edit()
            .putString(KEY_PRESETS, arr.toString())
            .putBoolean(KEY_INITIALIZED, true)
            .apply()
    }

    fun upsertPreset(context: Context, preset: Preset) {
        val list = loadPresets(context).toMutableList()
        val index = list.indexOfFirst { it.id == preset.id }
        if (index >= 0) list[index] = preset else list.add(preset)
        savePresets(context, list)
    }

    fun deletePreset(context: Context, id: String) {
        val list = loadPresets(context).filterNot { it.id == id }
        savePresets(context, list)
    }

    fun findPreset(context: Context, id: String): Preset? =
        loadPresets(context).firstOrNull { it.id == id }

    fun hasSeenV13Onboarding(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SEEN_V13_ONBOARDING, false)

    fun markV13OnboardingSeen(context: Context) {
        prefs(context).edit().putBoolean(KEY_SEEN_V13_ONBOARDING, true).apply()
    }

    fun loadTiming(context: Context): TimingSettings {
        val p = prefs(context)
        val d = TimingSettings.defaults()
        return TimingSettings(
            delaySplitMs = TimingSettings.clampWait(p.getInt(KEY_DELAY_SPLIT, d.delaySplitMs)),
            delaySecondAppMs = TimingSettings.clampWait(p.getInt(KEY_DELAY_SECOND_APP, d.delaySecondAppMs)),
            delayDragMs = TimingSettings.clampWait(p.getInt(KEY_DELAY_DRAG, d.delayDragMs)),
            dragDurationMs = TimingSettings.clampDragDuration(p.getInt(KEY_DRAG_DURATION, d.dragDurationMs)),
            autoDragRatio = p.getBoolean(KEY_AUTO_DRAG_RATIO, d.autoDragRatio)
        )
    }

    fun saveTiming(context: Context, timing: TimingSettings) {
        prefs(context).edit()
            .putInt(KEY_DELAY_SPLIT, TimingSettings.clampWait(timing.delaySplitMs))
            .putInt(KEY_DELAY_SECOND_APP, TimingSettings.clampWait(timing.delaySecondAppMs))
            .putInt(KEY_DELAY_DRAG, TimingSettings.clampWait(timing.delayDragMs))
            .putInt(KEY_DRAG_DURATION, TimingSettings.clampDragDuration(timing.dragDurationMs))
            .putBoolean(KEY_AUTO_DRAG_RATIO, timing.autoDragRatio)
            .apply()
    }
}
