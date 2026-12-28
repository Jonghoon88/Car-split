package com.car.splitlauncher

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

/**
 * SharedPreferences 기반 영구 저장소.
 * - 프리셋 목록은 JSON 배열 문자열로 저장한다.
 * - v1.5.2부터 타이밍 값은 최적 고정값을 쓰고, 예전 타이밍 키는 덮어쓰기만 한다.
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

    // v1.4.0 자체 ADB 연결 설정 (주소·포트, 마지막 인증 성공 여부)
    private const val KEY_ADB_HOST = "adb_host"
    private const val KEY_ADB_PORT = "adb_port"
    private const val KEY_ADB_VERIFIED = "adb_verified"

    // v1.4.5 360 카메라 분할 자동 복귀 (v1.5.2부터 항상 ON 고정, 감시 중인 마지막 실행 프리셋)
    private const val KEY_CAMERA_RESTORE_ARMED = "camera_restore_armed"
    private const val KEY_CAMERA_RESTORE_PRESET = "camera_restore_preset"

    // v1.4.7 앱 내 업데이트용 선택적 GitHub 토큰 (Fine-grained PAT, Contents: Read)
    private const val KEY_GITHUB_TOKEN = "github_update_token"

    // v1.5.0 왼쪽 사이드바 접힘 상태 (기본 펼침)
    private const val KEY_SIDEBAR_COLLAPSED = "sidebar_collapsed"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * 최초 실행 시 넣어 주는 기본 샘플 프리셋.
     * ReVanced 유튜브뮤직이 설치돼 있으면 일반 유튜브뮤직보다 먼저 고른다 (v1.4.2).
     * 이미 저장된 프리셋이 있는 경우에는 호출되지 않으므로 기존 조합은 그대로 보존된다.
     */
    fun defaultSamplePreset(context: Context): Preset {
        val musicPackage = AppRepository.preferredPackage(
            context,
            AppRepository.REVANCED_YOUTUBE_MUSIC,
            AppRepository.STANDARD_YOUTUBE_MUSIC
        )
        return Preset(
            id = "sample-naver-youtube-music",
            name = "네이버지도 + 유튜브뮤직",
            leftPackage = "com.nhn.android.nmap",
            rightPackage = musicPackage,
            ratio = 60,
            vertical = false
        )
    }

    fun loadPresets(context: Context): MutableList<Preset> {
        val p = prefs(context)
        if (!p.getBoolean(KEY_INITIALIZED, false)) {
            val initial = mutableListOf(defaultSamplePreset(context))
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

    /** ADB 연결에 쓸 마지막 주소(기본 127.0.0.1) */
    fun loadAdbHost(context: Context): String {
        val host = prefs(context).getString(KEY_ADB_HOST, AdbConnector.DEFAULT_HOST)
        return host?.trim()?.takeIf { it.isNotEmpty() } ?: AdbConnector.DEFAULT_HOST
    }

    /** ADB 연결에 쓸 마지막 포트(기본 5555) */
    fun loadAdbPort(context: Context): Int {
        val port = prefs(context).getInt(KEY_ADB_PORT, AdbConnector.DEFAULT_PORT)
        return if (port in 1..65535) port else AdbConnector.DEFAULT_PORT
    }

    fun loadAdbEndpoint(context: Context): AdbConnector.Endpoint =
        AdbConnector.Endpoint(loadAdbHost(context), loadAdbPort(context))

    fun saveAdbEndpoint(context: Context, host: String, port: Int) {
        prefs(context).edit()
            .putString(KEY_ADB_HOST, host)
            .putInt(KEY_ADB_PORT, port)
            .apply()
    }

    /** ADB 인증에 성공한 적이 있는지 (상태 배지 'ADB 인증됨' 표시용) */
    fun isAdbVerified(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ADB_VERIFIED, false)

    fun setAdbVerified(context: Context, verified: Boolean) {
        prefs(context).edit().putBoolean(KEY_ADB_VERIFIED, verified).apply()
    }

    // ---------------------------------------------------------------------
    // v1.4.5 — 360 카메라 후 분할 자동 복귀
    // ---------------------------------------------------------------------

    /**
     * v1.5.2 — `360 카메라 후 분할 자동 복귀`는 항상 ON으로 고정한다.
     * (v1.5.1 이하에서 스위치를 꺼 두었던 저장값이 있어도 무시한다)
     */
    @Suppress("UNUSED_PARAMETER")
    fun isCameraRestoreEnabled(context: Context): Boolean = CameraRestorePolicy.ALWAYS_ON

    /** 마지막 실행한 프리셋 스냅샷을 저장하고 감시 상태로 표시한다 */
    fun armCameraRestore(context: Context, preset: Preset) {
        prefs(context).edit()
            .putString(KEY_CAMERA_RESTORE_PRESET, preset.toJson().toString())
            .putBoolean(KEY_CAMERA_RESTORE_ARMED, true)
            .apply()
    }

    fun disarmCameraRestore(context: Context) {
        prefs(context).edit().putBoolean(KEY_CAMERA_RESTORE_ARMED, false).apply()
    }

    fun isCameraRestoreArmed(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CAMERA_RESTORE_ARMED, false)

    fun loadCameraRestorePreset(context: Context): Preset? {
        val raw = prefs(context).getString(KEY_CAMERA_RESTORE_PRESET, null) ?: return null
        return try {
            Preset.fromJson(org.json.JSONObject(raw))
        } catch (_: Exception) {
            null
        }
    }

    // ---------------------------------------------------------------------
    // v1.4.7 — 앱 내 업데이트
    // ---------------------------------------------------------------------

    /** 선택적 GitHub 토큰 (비공개 저장소용 Fine-grained PAT). 비어 있으면 토큰 없이 조회한다. */
    fun loadGithubToken(context: Context): String =
        prefs(context).getString(KEY_GITHUB_TOKEN, "")?.trim().orEmpty()

    fun saveGithubToken(context: Context, token: String) {
        prefs(context).edit().putString(KEY_GITHUB_TOKEN, token.trim()).apply()
    }

    // ---------------------------------------------------------------------
    // v1.5.0 — 왼쪽 사이드바 접힘 상태
    // ---------------------------------------------------------------------

    fun isSidebarCollapsed(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SIDEBAR_COLLAPSED, false)

    fun setSidebarCollapsed(context: Context, collapsed: Boolean) {
        prefs(context).edit().putBoolean(KEY_SIDEBAR_COLLAPSED, collapsed).apply()
    }

    /**
     * v1.5.2 — 타이밍 값은 최적 고정값만 쓴다.
     * v1.5.1 이하에서 사용자가 맞춘(느린 값 포함) SharedPreferences 값은 무시하고,
     * 남아 있는 예전 키를 최적 고정값으로 한 번 덮어쓴다.
     */
    fun loadTiming(context: Context): TimingSettings {
        val p = prefs(context)
        val stored = TimingSettings(
            delaySplitMs = p.getInt(KEY_DELAY_SPLIT, TimingSettings.DEFAULT_DELAY_SPLIT_MS),
            delaySecondAppMs = p.getInt(KEY_DELAY_SECOND_APP, TimingSettings.DEFAULT_DELAY_SECOND_APP_MS),
            delayDragMs = p.getInt(KEY_DELAY_DRAG, TimingSettings.DEFAULT_DELAY_DRAG_MS),
            dragDurationMs = p.getInt(KEY_DRAG_DURATION, TimingSettings.DEFAULT_DRAG_DURATION_MS),
            autoDragRatio = p.getBoolean(KEY_AUTO_DRAG_RATIO, true)
        )
        val fixed = TimingSettings.resolvedFrom(stored)
        if (stored != fixed) {
            p.edit()
                .putInt(KEY_DELAY_SPLIT, fixed.delaySplitMs)
                .putInt(KEY_DELAY_SECOND_APP, fixed.delaySecondAppMs)
                .putInt(KEY_DELAY_DRAG, fixed.delayDragMs)
                .putInt(KEY_DRAG_DURATION, fixed.dragDurationMs)
                .putBoolean(KEY_AUTO_DRAG_RATIO, fixed.autoDragRatio)
                .apply()
        }
        return fixed
    }
}
