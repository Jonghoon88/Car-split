package com.car.splitlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.4.8 — 12V 저전압 컷오프 정책 + 센트리 설정 정규화 단위 테스트.
 * - dumpsys battery(mV)·sysfs(µV) 파싱, 12V 범위 밖 값은 null (거짓 수치 금지)
 * - 임계값 이하(<=) 판정과 자동 종료 트리거 조건
 * - 알 수 없는 전압은 절대 LOW/컷오프로 취급하지 않음
 */
class V148BatteryVoltageTest {

    // ---------------------------------------------------------------------
    // 파싱 — 정직성
    // ---------------------------------------------------------------------

    @Test
    fun dumpsysBatteryVoltageIsParsedInMillivolts() {
        val dump = """
            Current Battery Service state:
              AC powered: false
              USB powered: true
              status: 2
              health: 2
              level: 80
              voltage: 12450
              temperature: 280
        """.trimIndent()
        assertEquals(12.45, BatteryVoltagePolicy.parseDumpsysBattery(dump)!!, 0.0001)
        assertEquals(12.0, BatteryVoltagePolicy.parseDumpsysBattery("voltage: 12000")!!, 0.0001)
        // 12V 범위 밖(휴대폰 배터리 4.0V 급)은 12V 전압으로 인정하지 않는다
        assertNull(BatteryVoltagePolicy.parseDumpsysBattery("voltage: 4000"))
        assertNull(BatteryVoltagePolicy.parseDumpsysBattery("voltage: 20000"))
        assertNull(BatteryVoltagePolicy.parseDumpsysBattery("voltage: 500"))
        assertNull(BatteryVoltagePolicy.parseDumpsysBattery("level: 80"))
        assertNull(BatteryVoltagePolicy.parseDumpsysBattery(""))
        assertNull(BatteryVoltagePolicy.parseDumpsysBattery(null))
    }

    @Test
    fun sysfsVoltageNowIsParsedInMicrovoltsAndFilteredTo12VRange() {
        val out = """
            /sys/class/power_supply/battery/voltage_now=12400000
            /sys/class/power_supply/usb/voltage_now=5000000
            /sys/class/power_supply/ac/voltage_now=12000
            /sys/class/power_supply/bad/voltage_now=notanumber
            some unrelated line
        """.trimIndent()
        val parsed = BatteryVoltagePolicy.parseSysfsVoltages(out)
        assertEquals(2, parsed.size)
        assertEquals("/sys/class/power_supply/battery/voltage_now", parsed[0].first)
        assertEquals(12.4, parsed[0].second, 0.0001)
        // 12000 은 mV 로 해석 (12.0V)
        assertEquals(12.0, parsed[1].second, 0.0001)
        assertTrue(BatteryVoltagePolicy.parseSysfsVoltages("").isEmpty())
        assertTrue(BatteryVoltagePolicy.parseSysfsVoltages(null).isEmpty())
    }

    @Test
    fun invalidVoltagesBecomeUnknownNeverAFakeNumber() {
        assertNull(BatteryVoltagePolicy.fromMillivolts(null))
        assertNull(BatteryVoltagePolicy.fromMillivolts(0))
        assertNull(BatteryVoltagePolicy.fromMillivolts(4200))
        assertEquals(9.0, BatteryVoltagePolicy.fromMillivolts(9000)!!, 0.0001)
        assertNull(BatteryVoltagePolicy.fromMicrovolts(4000000))
        assertNull(BatteryVoltagePolicy.fromMicrovolts(-1))
        assertFalse(BatteryVoltagePolicy.isValidVehicleVoltage(null))
        assertFalse(BatteryVoltagePolicy.isValidVehicleVoltage(Double.NaN))
        assertFalse(BatteryVoltagePolicy.isValidVehicleVoltage(7.99))
        assertFalse(BatteryVoltagePolicy.isValidVehicleVoltage(16.01))
        assertTrue(BatteryVoltagePolicy.isValidVehicleVoltage(12.0))
        assertTrue(BatteryVoltagePolicy.isValidVehicleVoltage(8.0))
        assertTrue(BatteryVoltagePolicy.isValidVehicleVoltage(16.0))
    }

    // ---------------------------------------------------------------------
    // 임계값 판정 / 컷오프
    // ---------------------------------------------------------------------

    @Test
    fun evaluateClassifiesOkLowAndUnknown() {
        val threshold = 12.0
        val low = BatteryVoltagePolicy.evaluate(11.9, threshold, "dumpsys battery")
        assertEquals(VoltageStatus.LOW, low.status)
        assertTrue(low.isLow)
        assertTrue(low.label.startsWith("11.9V"))
        assertTrue(low.label.contains("dumpsys battery"))

        // 경계값: 임계값과 같으면(<=) 저전압
        val equal = BatteryVoltagePolicy.evaluate(12.0, threshold)
        assertEquals(VoltageStatus.LOW, equal.status)

        val ok = BatteryVoltagePolicy.evaluate(12.6, threshold)
        assertEquals(VoltageStatus.OK, ok.status)
        assertFalse(ok.isLow)
        assertTrue(ok.label.startsWith("12.6V"))

        // 읽지 못한 값은 "실차 확인 필요" 이고 OK/LOW 가 아니다
        val unknown = BatteryVoltagePolicy.evaluate(null, threshold)
        assertEquals(VoltageStatus.UNKNOWN, unknown.status)
        assertFalse(unknown.isLow)
        assertFalse(unknown.isValid)
        assertEquals("실차 확인 필요", unknown.label)

        // 범위 밖 수치는 null 로 정규화되어 unknown
        val bogus = BatteryVoltagePolicy.evaluate(4.0, threshold)
        assertEquals(VoltageStatus.UNKNOWN, bogus.status)
        assertNull(bogus.volts)
    }

    @Test
    fun cutoffTriggersOnlyWhenArmedAndValidLowReading() {
        val threshold = 12.0
        val low = BatteryVoltagePolicy.evaluate(11.8, threshold)
        val ok = BatteryVoltagePolicy.evaluate(12.5, threshold)
        val unknown = BatteryVoltagePolicy.evaluate(null, threshold)

        assertTrue(BatteryVoltagePolicy.shouldCutoff(armed = true, reading = low))
        assertFalse(BatteryVoltagePolicy.shouldCutoff(armed = false, reading = low))
        assertFalse(BatteryVoltagePolicy.shouldCutoff(armed = true, reading = ok))
        // 알 수 없는 전압으로는 절대 자동 종료하지 않는다
        assertFalse(BatteryVoltagePolicy.shouldCutoff(armed = true, reading = unknown))
        assertFalse(BatteryVoltagePolicy.shouldCutoff(armed = false, reading = unknown))

        assertTrue(BatteryVoltagePolicy.isLow(12.0, threshold))
        assertTrue(BatteryVoltagePolicy.isLow(11.99, threshold))
        assertFalse(BatteryVoltagePolicy.isLow(12.01, threshold))
        assertFalse(BatteryVoltagePolicy.isLow(null, threshold))
        assertFalse(BatteryVoltagePolicy.isLow(4.0, threshold))
    }

    @Test
    fun notificationTitleMatchesRequirement() {
        assertEquals("12V 저전압 감지 — 센트리 모드를 자동 종료했습니다", BatteryVoltagePolicy.CUTOFF_NOTIFICATION_TITLE)
        assertEquals("실차 확인 필요", BatteryVoltagePolicy.UNKNOWN_LABEL)
        assertEquals("12.4V", BatteryVoltagePolicy.format(12.44))
    }

    // ---------------------------------------------------------------------
    // 센트리 설정 정규화
    // ---------------------------------------------------------------------

    @Test
    fun sentryConfigNormalizesPinAndValues() {
        // PIN: 4~8자리 숫자만
        assertEquals("123456", SentryConfig.normalizePin(" 123456 "))
        assertEquals("1234", SentryConfig.normalizePin("1234"))
        assertEquals("12345678", SentryConfig.normalizePin("12345678"))
        assertNull(SentryConfig.normalizePin("123"))
        assertNull(SentryConfig.normalizePin("123456789"))
        assertNull(SentryConfig.normalizePin("12ab56"))
        assertNull(SentryConfig.normalizePin(""))
        assertNull(SentryConfig.normalizePin(null))
        assertTrue(SentryConfig.isValidPin("123456"))
        assertFalse(SentryConfig.isValidPin("12"))

        val pin = SentryConfig.generatePin(java.util.Random(42))
        assertEquals(6, pin.length)
        assertTrue(pin.all { it in '0'..'9' })
        assertTrue(SentryConfig.isValidPin(pin))

        // 포트: 1024~65535
        assertEquals(8765, SentryConfig.normalizePort(8765))
        assertNull(SentryConfig.normalizePort(80))
        assertNull(SentryConfig.normalizePort(70000))
        assertNull(SentryConfig.normalizePort(null))

        // 터널 URL: http/https 만
        assertEquals("https://abc.zrok.io", SentryConfig.sanitizeTunnelUrl(" https://abc.zrok.io/ "))
        assertEquals("", SentryConfig.sanitizeTunnelUrl("abc.zrok.io"))
        assertEquals("", SentryConfig.sanitizeTunnelUrl("ftp://x"))
        assertEquals("", SentryConfig.sanitizeTunnelUrl("https://a b"))
        assertEquals("", SentryConfig.sanitizeTunnelUrl(""))

        // 범위 보정
        assertEquals(SentryConfig.DEFAULT_STORAGE_CAP_MB, SentryConfig().storageCapMb)
        assertEquals(2048L * 1024L * 1024L, SentryConfig().storageCapBytes)
        assertEquals(100, SentryConfig.clampSensitivity(500))
        assertEquals(1, SentryConfig.clampSensitivity(0))
        assertEquals(13.5, SentryConfig.clampThreshold(20.0), 0.0001)
        assertEquals(10.0, SentryConfig.clampThreshold(1.0), 0.0001)
        assertEquals(SentryConfig.DEFAULT_LOW_VOLTAGE, SentryConfig.clampThreshold(Double.NaN), 0.0001)

        val normalized = SentryConfig(
            sensitivity = 0,
            storageCapMb = 1,
            webPort = 80,
            pin = "12",
            tunnelUrl = "not-a-url",
            lowVoltageThreshold = 99.0,
            clipSeconds = 1,
            motionCooldownMs = 1L
        ).normalized()
        assertEquals(SentryConfig.MIN_SENSITIVITY, normalized.sensitivity)
        assertEquals(SentryConfig.MIN_STORAGE_CAP_MB, normalized.storageCapMb)
        assertEquals(SentryConfig.DEFAULT_WEB_PORT, normalized.webPort)
        assertEquals("", normalized.tunnelUrl)
        assertEquals(SentryConfig.MAX_LOW_VOLTAGE, normalized.lowVoltageThreshold, 0.0001)
        assertEquals(SentryConfig.MIN_CLIP_SECONDS, normalized.clipSeconds)
        assertEquals(SentryConfig.MIN_COOLDOWN_MS, normalized.motionCooldownMs)
        assertNotNull(normalized.pin)
    }
}
