package com.car.splitlauncher

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import java.util.Locale

enum class VoltageStatus { OK, LOW, UNKNOWN }

data class VoltageReading(
    val volts: Double?,
    val source: String,
    val threshold: Double
) {
    val status: VoltageStatus
        get() = when {
            !BatteryVoltagePolicy.isValidVehicleVoltage(volts) -> VoltageStatus.UNKNOWN
            volts!! <= threshold -> VoltageStatus.LOW
            else -> VoltageStatus.OK
        }

    val isLow: Boolean get() = status == VoltageStatus.LOW
    val isValid: Boolean get() = status != VoltageStatus.UNKNOWN

    /** 화면·PWA에 보여 줄 문구. 실차 12V 전압을 읽지 못하면 절대 수치를 지어내지 않는다. */
    val label: String
        get() = if (isValid) {
            BatteryVoltagePolicy.format(volts!!) + when (source) { "" -> ""; else -> " ($source)" }
        } else {
            BatteryVoltagePolicy.UNKNOWN_LABEL
        }
}

/**
 * v1.4.8 — 12V 저전압 컷오프 정책 (순수 로직, JVM 단위 테스트 대상).
 *
 * 읽을 수 없는 값은 절대 전압으로 만들지 않는다:
 * - `dumpsys battery` 의 voltage 는 mV 단위다. 8.0~16.0V 범위일 때만 12V 차량 배터리 값으로 인정한다.
 *   (휴대폰처럼 4.0V 급이면 12V 수치가 아니므로 null → "실차 확인 필요")
 * - sysfs `voltage_now` 는 µV 단위(예: 12400000 = 12.4V)다. 8~16V 범위만 인정한다.
 */
object BatteryVoltagePolicy {
    const val DEFAULT_THRESHOLD = 12.0
    const val MIN_VALID_VOLT = 8.0
    const val MAX_VALID_VOLT = 16.0
    const val UNKNOWN_LABEL = "실차 확인 필요"
    const val CUTOFF_NOTIFICATION_TITLE = "12V 저전압 감지 — 센트리 모드를 자동 종료했습니다"

    private val VOLTAGE_LINE = Regex("(?m)^\\s*voltage:\\s*(\\d+)")
    private val VALUE_LINE = Regex("^\\s*([^=]+?)\\s*=\\s*(\\d+)\\s*$")

    fun isValidVehicleVoltage(volts: Double?): Boolean {
        if (volts == null) return false
        if (volts.isNaN() || volts.isInfinite()) return false
        return volts >= MIN_VALID_VOLT && volts <= MAX_VALID_VOLT
    }

    /** mV 정수 → V (12V 차량 범위일 때만) */
    fun fromMillivolts(raw: Long?): Double? {
        if (raw == null) return null
        val volts = raw.toDouble() / 1000.0
        return if (isValidVehicleVoltage(volts)) volts else null
    }

    /** µV 정수 → V (12V 차량 범위일 때만). 값이 1000 미만이면 mV 로 간주해 재시도. */
    fun fromMicrovolts(raw: Long?): Double? {
        if (raw == null) return null
        val asMicro = raw.toDouble() / 1_000_000.0
        if (isValidVehicleVoltage(asMicro)) return asMicro
        if (raw in 8_000L..16_000L) return fromMillivolts(raw)
        return null
    }

    /** `dumpsys battery` 출력에서 voltage(mV) 추출 */
    fun parseDumpsysBattery(output: String?): Double? {
        if (output.isNullOrBlank()) return null
        val match = VOLTAGE_LINE.find(output) ?: return null
        val mv = match.groupValues[1].toLongOrNull() ?: return null
        return fromMillivolts(mv)
    }

    /**
     * `for f in /sys/class/power_supply/<name>/voltage_now; do echo "$f=$(cat $f...)"; done`
     * 형태의 출력에서 `경로=값` 줄을 읽어 유효한 12V 전압만 돌려준다.
     */
    fun parseSysfsVoltages(output: String?): List<Pair<String, Double>> {
        if (output.isNullOrBlank()) return emptyList()
        val result = mutableListOf<Pair<String, Double>>()
        for (line in output.lineSequence()) {
            val m = VALUE_LINE.matchEntire(line) ?: continue
            val path = m.groupValues[1].trim()
            val raw = m.groupValues[2].toLongOrNull() ?: continue
            val volts = fromMicrovolts(raw) ?: continue
            result.add(path to volts)
        }
        return result
    }

    fun evaluate(volts: Double?, threshold: Double, source: String = ""): VoltageReading =
        VoltageReading(volts = if (isValidVehicleVoltage(volts)) volts else null, source = source, threshold = threshold)

    fun isLow(volts: Double?, threshold: Double): Boolean {
        if (!isValidVehicleVoltage(volts)) return false
        return volts!! <= threshold
    }

    /** 유효한 12V 측정값이 임계값 이하이고 센트리가 무장 상태일 때만 자동 종료한다 */
    fun shouldCutoff(armed: Boolean, reading: VoltageReading): Boolean =
        armed && reading.isValid && reading.volts!! <= reading.threshold

    fun format(volts: Double): String = String.format(Locale.US, "%.1fV", volts)
}

/**
 * v1.4.8 — 12V 저전압 모니터 (Android BatteryManager + ADB 읽기 전용 프로브).
 */
object BatteryVoltageMonitor {

    fun probeCommands(): List<String> = listOf(
        "dumpsys battery",
        "ls /sys/class/power_supply",
        "for f in /sys/class/power_supply/*/voltage_now; do echo \"\$f=\$(cat \$f 2>/dev/null)\"; done"
    )

    /** BatteryManager 의 BATTERY_CHANGED sticky broadcast voltage(mV). 12V 범위가 아니면 null. */
    fun readDeviceVoltage(context: Context): Double? {
        return try {
            val intent = context.applicationContext.registerReceiver(
                null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            ) ?: return null
            val mV = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
            BatteryVoltagePolicy.fromMillivolts(if (mV > 0) mV.toLong() else null)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * ADB 읽기 전용 프로브 + BatteryManager 순으로 12V 전압을 읽는다.
     * 읽지 못하면 volts=null, label "실차 확인 필요" 를 돌려주고 프로브 원문은 진단에 저장한다.
     */
    fun read(
        context: Context,
        adbShell: ((String) -> AutoStartManager.ShellResult)? = null
    ): VoltageReading {
        val config = SentryConfigStore.load(context)
        val threshold = config.lowVoltageThreshold
        val diag = StringBuilder()
        var volts: Double? = null
        var source = ""

        if (adbShell != null) {
            var adbProbeVolts: Double? = null
            var adbSource = ""
            for (cmd in probeCommands().take(1)) {
                val r = safeShell(adbShell, cmd)
                diag.append("$ ").append(cmd).append(" → exit=").append(r.exitCode).append('\n')
                diag.append(r.output.trim().take(1200)).append('\n')
                val parsed = BatteryVoltagePolicy.parseDumpsysBattery(r.output)
                if (parsed != null) {
                    adbProbeVolts = parsed
                    adbSource = "dumpsys battery"
                }
            }
            val sysfs = safeShell(adbShell, probeCommands()[2])
            diag.append("$ ").append(probeCommands()[2]).append(" → exit=").append(sysfs.exitCode).append('\n')
            diag.append(sysfs.output.trim().take(1200)).append('\n')
            val sysfsList = BatteryVoltagePolicy.parseSysfsVoltages(sysfs.output)
            if (sysfsList.isNotEmpty()) {
                // 첫 유효 항목 사용
                val (path, v) = sysfsList.first()
                if (adbProbeVolts == null) {
                    adbProbeVolts = v
                    adbSource = "sysfs:" + path.substringAfterLast('/')
                } else {
                    diag.append("sysfs 유효값: ").append(path).append('=').append(BatteryVoltagePolicy.format(v)).append('\n')
                }
            }
            if (adbProbeVolts != null) {
                volts = adbProbeVolts
                source = adbSource
            }
        }

        val deviceVolts = readDeviceVoltage(context)
        diag.append("BatteryManager EXTRA_VOLTAGE → ").append(deviceVolts?.let { BatteryVoltagePolicy.format(it) } ?: "null")
            .append('\n')
        if (volts == null && deviceVolts != null) {
            volts = deviceVolts
            source = "BatteryManager"
        }

        val reading = BatteryVoltagePolicy.evaluate(volts, threshold, source)
        SentryConfigStore.saveVoltage(context.applicationContext, reading.volts, source, diag.toString())
        return reading
    }

    private fun safeShell(adbShell: (String) -> AutoStartManager.ShellResult, cmd: String): AutoStartManager.ShellResult {
        return try {
            adbShell(cmd)
        } catch (e: Throwable) {
            AutoStartManager.ShellResult(false, -1, "", "${e.javaClass.simpleName}: ${e.message ?: ""}")
        }
    }

    /**
     * 주기 점검(또는 화면 열기)에서 호출: 저전압이면 경고 배너를 켜고 센트리를 자동 종료 + 알림.
     * @return 이번에 자동 종료가 일어났는지
     */
    fun checkAndCutoffIfNeeded(
        context: Context,
        adbShell: ((String) -> AutoStartManager.ShellResult)? = null,
        armed: Boolean = SentryConfigStore.isArmed(context)
    ): Pair<VoltageReading, Boolean> {
        val app = context.applicationContext
        val reading = read(app, adbShell)
        if (reading.status == VoltageStatus.OK) {
            SentryConfigStore.setLowVoltageWarning(app, false)
            return reading to false
        }
        if (BatteryVoltagePolicy.shouldCutoff(armed, reading)) {
            SentryConfigStore.setLowVoltageWarning(app, true)
            SentryConfigStore.setArmed(app, false)
            SentryService.stopForLowVoltage(app)
            SentryService.notifyLowVoltageCutoff(app, reading.volts ?: 0.0, reading.threshold)
            return reading to true
        }
        return reading to false
    }
}
