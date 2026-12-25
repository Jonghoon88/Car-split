package com.car.splitlauncher

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom
import java.util.Locale
import java.util.Random

/**
 * v1.4.8 — 센트리 모드 설정 값.
 *
 * 순수 데이터 + 검증/정규화 함수만 둔다 (JVM 단위 테스트 대상).
 * 실제 SharedPreferences 저장은 [SentryConfigStore] 가 맡는다.
 */
data class SentryConfig(
    val sensitivity: Int = DEFAULT_SENSITIVITY,
    val storageCapMb: Int = DEFAULT_STORAGE_CAP_MB,
    val webPort: Int = DEFAULT_WEB_PORT,
    val pin: String = "",
    val tunnelUrl: String = "",
    val lowVoltageThreshold: Double = DEFAULT_LOW_VOLTAGE,
    val clipSeconds: Int = DEFAULT_CLIP_SECONDS,
    val motionCooldownMs: Long = DEFAULT_COOLDOWN_MS
) {
    val storageCapBytes: Long get() = storageCapMb.toLong() * 1024L * 1024L

    fun normalized(): SentryConfig = copy(
        sensitivity = clampSensitivity(sensitivity),
        storageCapMb = clampStorageCapMb(storageCapMb),
        webPort = normalizePort(webPort) ?: DEFAULT_WEB_PORT,
        pin = normalizePin(pin) ?: pin,
        tunnelUrl = sanitizeTunnelUrl(tunnelUrl),
        lowVoltageThreshold = clampThreshold(lowVoltageThreshold),
        clipSeconds = clipSeconds.coerceIn(MIN_CLIP_SECONDS, MAX_CLIP_SECONDS),
        motionCooldownMs = motionCooldownMs.coerceIn(MIN_COOLDOWN_MS, MAX_COOLDOWN_MS)
    )

    companion object {
        const val DEFAULT_SENSITIVITY = 60
        const val MIN_SENSITIVITY = 1
        const val MAX_SENSITIVITY = 100

        const val DEFAULT_STORAGE_CAP_MB = 2048
        const val MIN_STORAGE_CAP_MB = 64
        const val MAX_STORAGE_CAP_MB = 32768

        const val DEFAULT_WEB_PORT = 8765
        const val MIN_WEB_PORT = 1024
        const val MAX_WEB_PORT = 65535

        const val DEFAULT_LOW_VOLTAGE = 12.0
        const val MIN_LOW_VOLTAGE = 10.0
        const val MAX_LOW_VOLTAGE = 13.5

        const val DEFAULT_CLIP_SECONDS = 20
        const val MIN_CLIP_SECONDS = 5
        const val MAX_CLIP_SECONDS = 120

        const val DEFAULT_COOLDOWN_MS = 15_000L
        const val MIN_COOLDOWN_MS = 2_000L
        const val MAX_COOLDOWN_MS = 120_000L

        const val PIN_MIN_LEN = 4
        const val PIN_MAX_LEN = 8
        const val PIN_DIGITS = 6

        fun clampSensitivity(v: Int): Int = v.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY)

        fun clampStorageCapMb(v: Int): Int = v.coerceIn(MIN_STORAGE_CAP_MB, MAX_STORAGE_CAP_MB)

        fun clampThreshold(v: Double): Double {
            if (v.isNaN() || v.isInfinite()) return DEFAULT_LOW_VOLTAGE
            return v.coerceIn(MIN_LOW_VOLTAGE, MAX_LOW_VOLTAGE)
        }

        /** 4~8자리 숫자만 PIN 으로 인정한다. 아니면 null. */
        fun normalizePin(raw: String?): String? {
            val s = raw?.trim() ?: return null
            if (s.length !in PIN_MIN_LEN..PIN_MAX_LEN) return null
            if (!s.all { it in '0'..'9' }) return null
            return s
        }

        fun isValidPin(pin: String?): Boolean = normalizePin(pin) != null

        /** 무작위 6자리 PIN 생성 (기본 SecureRandom) */
        fun generatePin(random: Random = SecureRandom()): String {
            val value = 100_000 + random.nextInt(900_000)
            return value.toString().padStart(PIN_DIGITS, '0')
        }

        /** 1024~65535 범위 포트만 허용 */
        fun normalizePort(raw: Int?): Int? {
            if (raw == null) return null
            return if (raw in MIN_WEB_PORT..MAX_WEB_PORT) raw else null
        }

        /** http/https URL 만 보관, 나머지는 빈 문자열 */
        fun sanitizeTunnelUrl(raw: String?): String {
            val s = raw?.trim().orEmpty()
            if (s.isEmpty()) return ""
            if (!s.startsWith("http://", ignoreCase = true) && !s.startsWith("https://", ignoreCase = true)) {
                return ""
            }
            if (s.any { it.isWhitespace() } || s.length > 300) return ""
            return s.trimEnd('/')
        }

        fun formatVoltage(volts: Double): String =
            String.format(Locale.US, "%.1fV", volts)

        fun formatMb(bytes: Long): String {
            val mb = bytes.toDouble() / (1024.0 * 1024.0)
            return String.format(Locale.US, "%.1f MB", mb)
        }
    }
}

/**
 * 센트리 설정·상태 저장소 (car_split_prefs 공유).
 */
object SentryConfigStore {
    private const val PREFS = "car_split_prefs"

    private const val KEY_SENSITIVITY = "sentry_sensitivity"
    private const val KEY_STORAGE_CAP = "sentry_storage_cap_mb"
    private const val KEY_WEB_PORT = "sentry_web_port"
    private const val KEY_PIN = "sentry_pin"
    private const val KEY_TUNNEL_URL = "sentry_tunnel_url"
    private const val KEY_LOW_VOLTAGE = "sentry_low_voltage_threshold"
    private const val KEY_CLIP_SECONDS = "sentry_clip_seconds"
    private const val KEY_ARMED = "sentry_armed"
    private const val KEY_LAST_VOLTAGE = "sentry_last_voltage"
    private const val KEY_LAST_VOLTAGE_SOURCE = "sentry_last_voltage_source"
    private const val KEY_VOLTAGE_DIAG = "sentry_voltage_diag"
    private const val KEY_LOW_VOLTAGE_WARNING = "sentry_low_voltage_warning"
    private const val KEY_CAMERA_DIAG = "sentry_camera_diag"
    private const val KEY_LAST_ERROR = "sentry_last_error"
    private const val KEY_SENSITIVITY_RELOAD = "sentry_config_reload_token"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): SentryConfig {
        val p = prefs(context)
        val d = SentryConfig()
        val pin = SentryConfig.normalizePin(p.getString(KEY_PIN, null)) ?: ensurePin(context)
        val loaded = SentryConfig(
            sensitivity = SentryConfig.clampSensitivity(p.getInt(KEY_SENSITIVITY, d.sensitivity)),
            storageCapMb = SentryConfig.clampStorageCapMb(p.getInt(KEY_STORAGE_CAP, d.storageCapMb)),
            webPort = SentryConfig.normalizePort(p.getInt(KEY_WEB_PORT, d.webPort)) ?: d.webPort,
            pin = pin,
            tunnelUrl = SentryConfig.sanitizeTunnelUrl(p.getString(KEY_TUNNEL_URL, "")),
            lowVoltageThreshold = SentryConfig.clampThreshold(
                p.getFloat(KEY_LOW_VOLTAGE, d.lowVoltageThreshold.toFloat()).toDouble()
            ),
            clipSeconds = p.getInt(KEY_CLIP_SECONDS, d.clipSeconds)
                .coerceIn(SentryConfig.MIN_CLIP_SECONDS, SentryConfig.MAX_CLIP_SECONDS),
            motionCooldownMs = d.motionCooldownMs
        )
        return loaded
    }

    /** 저장된 PIN 이 없으면 6자리 PIN 을 만들어 저장하고 반환한다 */
    fun ensurePin(context: Context): String {
        val p = prefs(context)
        val existing = SentryConfig.normalizePin(p.getString(KEY_PIN, null))
        if (existing != null) return existing
        val generated = SentryConfig.generatePin()
        p.edit().putString(KEY_PIN, generated).apply()
        return generated
    }

    fun save(context: Context, config: SentryConfig) {
        val c = config.normalized()
        prefs(context).edit()
            .putInt(KEY_SENSITIVITY, c.sensitivity)
            .putInt(KEY_STORAGE_CAP, c.storageCapMb)
            .putInt(KEY_WEB_PORT, c.webPort)
            .putString(KEY_PIN, c.pin)
            .putString(KEY_TUNNEL_URL, c.tunnelUrl)
            .putFloat(KEY_LOW_VOLTAGE, c.lowVoltageThreshold.toFloat())
            .putInt(KEY_CLIP_SECONDS, c.clipSeconds)
            .putLong(KEY_SENSITIVITY_RELOAD, System.currentTimeMillis())
            .apply()
    }

    fun configReloadToken(context: Context): Long = prefs(context).getLong(KEY_SENSITIVITY_RELOAD, 0L)

    fun isArmed(context: Context): Boolean = prefs(context).getBoolean(KEY_ARMED, false)

    fun setArmed(context: Context, armed: Boolean) {
        prefs(context).edit().putBoolean(KEY_ARMED, armed).apply()
    }

    fun lastVoltage(context: Context): Double? {
        val v = prefs(context).getFloat(KEY_LAST_VOLTAGE, Float.NaN)
        return if (v.isNaN()) null else v.toDouble()
    }

    fun lastVoltageSource(context: Context): String =
        prefs(context).getString(KEY_LAST_VOLTAGE_SOURCE, "").orEmpty()

    fun saveVoltage(context: Context, volts: Double?, source: String, diag: String) {
        val e = prefs(context).edit()
            .putString(KEY_LAST_VOLTAGE_SOURCE, source)
            .putString(KEY_VOLTAGE_DIAG, diag.take(6000))
        if (volts != null) e.putFloat(KEY_LAST_VOLTAGE, volts.toFloat()) else e.remove(KEY_LAST_VOLTAGE)
        e.apply()
    }

    fun voltageDiag(context: Context): String =
        prefs(context).getString(KEY_VOLTAGE_DIAG, "").orEmpty()

    fun isLowVoltageWarning(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LOW_VOLTAGE_WARNING, false)

    fun setLowVoltageWarning(context: Context, warning: Boolean) {
        prefs(context).edit().putBoolean(KEY_LOW_VOLTAGE_WARNING, warning).apply()
    }

    fun cameraDiag(context: Context): String =
        prefs(context).getString(KEY_CAMERA_DIAG, "").orEmpty()

    fun saveCameraDiag(context: Context, text: String) {
        prefs(context).edit().putString(KEY_CAMERA_DIAG, text.take(8000)).apply()
    }

    fun lastError(context: Context): String =
        prefs(context).getString(KEY_LAST_ERROR, "").orEmpty()

    fun saveLastError(context: Context, text: String) {
        prefs(context).edit().putString(KEY_LAST_ERROR, text.take(600)).apply()
    }
}
