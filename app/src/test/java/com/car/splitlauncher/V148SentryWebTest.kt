package com.car.splitlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.Socket
import java.nio.file.Files

/**
 * v1.4.8 — 센트리 웹 서버(PIN 인증·라우팅·경로 탐색 거부) + 모션 감지 정책 단위 테스트.
 */
class V148SentryWebTest {

    private val pin = "482913"

    private class FakeBackend : SentryWebBackend {
        var armed = false
        var armCalls = 0
        var disarmCalls = 0
        var snapshot: ByteArray? = null
        var clipFile: File? = null
        override fun statusJson(): String = """{"armed":$armed,"cameraState":"모니터링 중"}"""
        override fun clipsJson(): String = """[{"name":"sentry_20261225_000001.mp4","sizeBytes":1234}]"""
        override fun clipFile(name: String): File? = if (name == "sentry_20261225_000001.mp4") clipFile else null
        override fun snapshotJpeg(): ByteArray? = snapshot
        override fun arm(): Boolean {
            armCalls++
            armed = true
            return true
        }

        override fun disarm(): Boolean {
            disarmCalls++
            armed = false
            return true
        }

        override fun iconPng(): ByteArray? = null
    }

    private fun req(
        method: String = "GET",
        target: String = "/",
        headers: Map<String, String> = emptyMap(),
        body: String = ""
    ): HttpRequest {
        val (path, query) = SentryWebRouter.parseTarget(target)
        return HttpRequest(method, path, target, query, headers.mapKeys { it.key.lowercase() }, body)
    }

    // ---------------------------------------------------------------------
    // PIN 인증
    // ---------------------------------------------------------------------

    @Test
    fun pinAuthAcceptsQueryHeaderCookieAndBearerOnlyWhenMatching() {
        val expected = pin
        assertFalse(SentryWebAuth.isAuthorized(req(target = "/api/status"), expected))
        assertTrue(SentryWebAuth.isAuthorized(req(target = "/api/status?pin=$expected"), expected))
        assertTrue(SentryWebAuth.isAuthorized(req(headers = mapOf("X-Sentry-Pin" to expected)), expected))
        assertTrue(SentryWebAuth.isAuthorized(req(headers = mapOf("Cookie" to "a=1; sentry_pin=$expected")), expected))
        assertTrue(SentryWebAuth.isAuthorized(req(headers = mapOf("Authorization" to "Bearer $expected")), expected))

        // 틀린 PIN / 부분 일치 / 빈 기대값 거부
        assertFalse(SentryWebAuth.isAuthorized(req(target = "/api/status?pin=000000"), expected))
        assertFalse(SentryWebAuth.isAuthorized(req(headers = mapOf("X-Sentry-Pin" to "48291")), expected))
        assertFalse(SentryWebAuth.isAuthorized(req(target = "/?pin="), expected))
        assertFalse(SentryWebAuth.isAuthorized(req(target = "/?pin=$expected"), ""))
        assertFalse(SentryWebAuth.constantTimeEquals("482913", "482914"))
        assertTrue(SentryWebAuth.constantTimeEquals("482913", "482913"))
    }

    // ---------------------------------------------------------------------
    // 라우팅 · 경로 탐색 거부
    // ---------------------------------------------------------------------

    @Test
    fun routerResolvesRoutesAndRejectsTraversal() {
        assertEquals(SentryRoute.Root, SentryWebRouter.route(req(target = "/")))
        assertEquals(SentryRoute.Manifest, SentryWebRouter.route(req(target = "/manifest.json")))
        assertEquals(SentryRoute.Status, SentryWebRouter.route(req(target = "/api/status")))
        assertEquals(SentryRoute.Clips, SentryWebRouter.route(req(target = "/api/clips")))
        assertEquals(
            SentryRoute.Clip("sentry_20261225_000001.mp4"),
            SentryWebRouter.route(req(target = "/api/clips/sentry_20261225_000001.mp4"))
        )
        assertEquals(SentryRoute.Snapshot, SentryWebRouter.route(req(target = "/api/snapshot.jpg")))
        assertEquals(SentryRoute.Arm, SentryWebRouter.route(req(method = "POST", target = "/api/arm")))
        assertEquals(SentryRoute.Disarm, SentryWebRouter.route(req(method = "POST", target = "/api/disarm")))
        assertEquals(SentryRoute.NotFound, SentryWebRouter.route(req(target = "/nope")))
        assertEquals(SentryRoute.MethodNotAllowed("POST"), SentryWebRouter.route(req(method = "GET", target = "/api/arm")))
        assertEquals(SentryRoute.MethodNotAllowed("GET"), SentryWebRouter.route(req(method = "POST", target = "/api/status")))

        // 경로 탐색: 인코딩 여부 모두 400
        assertTrue(SentryWebRouter.route(req(target = "/api/clips/..%2fsecret.mp4")) is SentryRoute.BadRequest)
        assertTrue(SentryWebRouter.route(req(target = "/api/clips/%2e%2e%2fsecret.mp4")) is SentryRoute.BadRequest)
        assertTrue(SentryWebRouter.route(req(target = "/api/clips/..%5csecret.mp4")) is SentryRoute.BadRequest)
        assertTrue(SentryWebRouter.route(req(target = "/api/clips/%2e%2e/secret.mp4")) is SentryRoute.BadRequest)
        assertTrue(SentryWebRouter.route(req(target = "/api/clips/a/b.mp4")) is SentryRoute.BadRequest)
        assertTrue(SentryWebRouter.route(req(target = "/api/clips/evil.txt")) is SentryRoute.BadRequest)
        // 쿼리 문자열은 파일 경로에 쓰이지 않는다
        assertEquals(SentryRoute.Clip("sentry_ok.mp4"), SentryWebRouter.route(req(target = "/api/clips/sentry_ok.mp4?x=1")))
    }

    // ---------------------------------------------------------------------
    // handle(): 인증 · 응답
    // ---------------------------------------------------------------------

    @Test
    fun handleRequiresAuthForApiAndServesLoginPageWithoutPin() {
        val backend = FakeBackend()
        val server = SentryWebServer(0, { pin }, backend)

        val unauth = server.handle(req(target = "/api/status"))
        assertEquals(401, unauth.status)
        assertTrue(String(unauth.body).contains("pin_required"))
        assertEquals(401, server.handle(req(target = "/api/clips")).status)
        assertEquals(401, server.handle(req(method = "POST", target = "/api/arm")).status)
        assertEquals(0, backend.armCalls)

        val login = server.handle(req(target = "/"))
        assertEquals(200, login.status)
        val loginHtml = String(login.body)
        assertTrue(loginHtml.contains("name=\"pin\""))
        assertFalse(loginHtml.contains("클립 라이브러리"))

        val wrong = server.handle(req(target = "/?pin=111111"))
        assertTrue(String(wrong.body).contains("PIN 이 맞지 않습니다"))

        val withPin = server.handle(req(target = "/?pin=$pin"))
        assertEquals(200, withPin.status)
        val pwa = String(withPin.body)
        assertTrue(pwa.contains("센트리 모드"))
        assertTrue(pwa.contains("홈 화면에 추가"))
        assertTrue(pwa.contains("/api/arm"))
        // 로그인 성공 시 PIN 쿠키를 내려 준다
        assertTrue(withPin.extraHeaders["Set-Cookie"]?.contains("sentry_pin=$pin") == true)
    }

    @Test
    fun handleServesStatusClipsClipSnapshotAndArmDisarm() {
        val backend = FakeBackend()
        val server = SentryWebServer(0, { pin }, backend)
        val auth = mapOf("X-Sentry-Pin" to pin)

        val status = server.handle(req(target = "/api/status", headers = auth))
        assertEquals(200, status.status)
        assertTrue(String(status.body).startsWith("{\"ok\":true,\"data\":"))
        assertTrue(String(status.body).contains("\"cameraState\":\"모니터링 중\""))

        val clips = server.handle(req(target = "/api/clips", headers = auth))
        assertEquals(200, clips.status)
        assertTrue(String(clips.body).contains("sentry_20261225_000001.mp4"))

        // 클립 파일 없음 → 404
        assertEquals(404, server.handle(req(target = "/api/clips/sentry_20261225_000001.mp4", headers = auth)).status)
        val dir = Files.createTempDirectory("sentry-web-clip").toFile()
        val clip = File(dir, "sentry_20261225_000001.mp4").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5)) }
        backend.clipFile = clip
        val clipRes = server.handle(req(target = "/api/clips/sentry_20261225_000001.mp4", headers = auth))
        assertEquals(200, clipRes.status)
        assertEquals("video/mp4", clipRes.contentType)
        assertEquals(listOf<Byte>(1, 2, 3, 4, 5), clipRes.body.toList())

        // 스냅샷 없음 → 204 (가짜 이미지 만들지 않음)
        val noSnap = server.handle(req(target = "/api/snapshot.jpg", headers = auth))
        assertEquals(204, noSnap.status)
        assertEquals(0, noSnap.body.size)
        backend.snapshot = byteArrayOf(9, 8, 7)
        val snap = server.handle(req(target = "/api/snapshot.jpg", headers = auth))
        assertEquals(200, snap.status)
        assertEquals("image/jpeg", snap.contentType)
        assertEquals(listOf<Byte>(9, 8, 7), snap.body.toList())

        // 무장/해제는 POST + PIN
        val arm = server.handle(req(method = "POST", target = "/api/arm", headers = auth))
        assertEquals(200, arm.status)
        assertEquals(1, backend.armCalls)
        assertTrue(String(arm.body).contains("\"ok\":true"))
        val disarm = server.handle(req(method = "POST", target = "/api/disarm", headers = auth))
        assertEquals(1, backend.disarmCalls)

        // 매니페스트는 공개(시크릿 없음)
        val manifest = server.handle(req(target = "/manifest.json"))
        assertEquals(200, manifest.status)
        assertTrue(String(manifest.body).contains("CarSplit 센트리"))
    }

    @Test
    fun handleRejectsTraversalBeforeTouchingBackend() {
        val backend = FakeBackend()
        val server = SentryWebServer(0, { pin }, backend)
        val auth = mapOf("X-Sentry-Pin" to pin)
        val res = server.handle(req(target = "/api/clips/..%2fsecret.mp4", headers = auth))
        assertEquals(400, res.status)
        assertTrue(String(res.body).contains("invalid path"))
        assertNull(backend.clipFile("..%2fsecret.mp4"))
        assertFalse(backend.clipFile != null)
    }

    // ---------------------------------------------------------------------
    // 실제 소켓 왕복
    // ---------------------------------------------------------------------

    @Test
    fun socketServerServesHttpRequestsWithPin() {
        val backend = FakeBackend()
        val server = SentryWebServer(0, { pin }, backend, bindAddress = "127.0.0.1")
        assertTrue(server.start())
        try {
            val port = server.actualPort
            assertTrue(port > 0)

            fun exchange(request: String): String {
                Socket("127.0.0.1", port).use { s ->
                    s.soTimeout = 4000
                    s.getOutputStream().write(request.toByteArray(Charsets.UTF_8))
                    s.getOutputStream().flush()
                    return s.getInputStream().readBytes().toString(Charsets.UTF_8)
                }
            }

            val unauth = exchange("GET /api/status HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
            assertTrue(unauth.startsWith("HTTP/1.1 401"))

            val authed = exchange(
                "GET /api/status HTTP/1.1\r\nHost: 127.0.0.1\r\nX-Sentry-Pin: $pin\r\nConnection: close\r\n\r\n"
            )
            assertTrue(authed.startsWith("HTTP/1.1 200"))
            assertTrue(authed.contains("\"ok\":true"))
            assertTrue(authed.contains("모니터링 중"))

            val traversal = exchange(
                "GET /api/clips/..%2fetc%2fpasswd.mp4 HTTP/1.1\r\nHost: 127.0.0.1\r\nX-Sentry-Pin: $pin\r\n\r\n"
            )
            assertTrue(traversal.startsWith("HTTP/1.1 400"))
        } finally {
            server.stop()
        }
        assertFalse(server.isRunning)
    }

    // ---------------------------------------------------------------------
    // 모션 감지 정책
    // ---------------------------------------------------------------------

    @Test
    fun motionThresholdDecreasesAsSensitivityIncreases() {
        val low = SentryPolicy.motionThreshold(1)
        val mid = SentryPolicy.motionThreshold(60)
        val high = SentryPolicy.motionThreshold(100)
        assertTrue(low > mid)
        assertTrue(mid > high)
        assertEquals(SentryPolicy.MOTION_MIN_DELTA, high, 0.0001)
        assertEquals(SentryPolicy.MOTION_MAX_DELTA, low, 0.0001)
        // 민감도 범위 밖은 보정
        assertEquals(low, SentryPolicy.motionThreshold(0), 0.0001)
        assertEquals(high, SentryPolicy.motionThreshold(999), 0.0001)
    }

    @Test
    fun frameMotionDownsamplesAndMeasuresMeanAbsDiff() {
        val w = 8
        val h = 8
        val rowStride = 8
        val plane = ByteArray(w * h) { 100.toByte() }
        val grid = FrameMotion.downsampleLuma(plane, w, h, rowStride, 1, 4, 4)
        assertEquals(16, grid.size)
        assertTrue(grid.all { it == 100 })

        assertEquals(0.0, FrameMotion.meanAbsDiff(grid, grid), 0.0001)
        val brighter = grid.map { it + 40 }.toIntArray()
        assertEquals(40.0, FrameMotion.meanAbsDiff(grid, brighter), 0.0001)
        assertEquals(0.0, FrameMotion.meanAbsDiff(IntArray(0), IntArray(0)), 0.0001)
        assertEquals(0.0, FrameMotion.meanAbsDiff(grid, IntArray(3)), 0.0001)
    }

    @Test
    fun motionDetectorTriggersAfterStreakAndHonorsCooldown() {
        val detector = MotionDetector(sensitivity = 60, streakNeeded = 2, cooldownMs = 5000L)
        val dark = IntArray(16) { 50 }
        val bright = IntArray(16) { 200 } // delta 150 >> threshold

        // 첫 프레임은 기준 프레임만 저장
        assertFalse(detector.onGrid(dark, 1000L))
        // 큰 변화 1프레임째 — streak 1 (아직 미트리거)
        assertFalse(detector.onGrid(bright, 1100L))
        // 같은 밝기가 계속되면 변화가 없다 → 리셋
        assertFalse(detector.onGrid(bright, 1200L))

        // 다시 큰 변화 2프레임 연속 → 트리거
        assertFalse(detector.onGrid(dark, 1300L))
        assertTrue(detector.onGrid(bright, 1400L))

        // 쿨다운 안의 큰 변화는 무시
        assertFalse(detector.onGrid(dark, 1500L))
        assertFalse(detector.onGrid(bright, 1600L))

        // 쿨다운(5000ms) 후에는 다시 트리거
        assertFalse(detector.onGrid(dark, 6500L))
        assertTrue(detector.onGrid(bright, 6600L))
    }

    @Test
    fun motionDetectorIgnoresSmallChangesAndReactsToSensitivityChange() {
        val stable = MotionDetector(sensitivity = 100) // 가장 민감 (임계값 ≈ 2)
        val base = IntArray(16) { 100 }
        val slight = IntArray(16) { 101 } // delta 1 < 2
        assertFalse(stable.onGrid(base, 0L))
        assertFalse(stable.onGrid(slight, 100L))
        assertFalse(stable.onGrid(slight, 200L))

        // 민감도를 낮추면 임계값이 높아진다
        val before = stable.threshold
        stable.updateSensitivity(10)
        assertTrue(stable.threshold > before)
        stable.reset()
        val changed = IntArray(16) { 110 } // delta 10, 낮은 민감도(≈19.8)에선 미트리거
        assertFalse(stable.onGrid(base, 300L))
        assertFalse(stable.onGrid(changed, 400L))
        assertFalse(stable.onGrid(changed, 500L))
    }

    @Test
    fun sentryStatusJsonCarriesHonestVoltageAndWarningFields() {
        val status = SentryStatus(
            armed = true,
            cameraState = "모니터링 중",
            webRunning = true,
            webPort = 8765,
            voltageText = "실차 확인 필요",
            lowVoltageWarning = true,
            storageBytes = 1024L * 1024L,
            storageCapBytes = 2048L * 1024L * 1024L
        )
        val json = status.toJson(1_792_000_000_000L)
        assertTrue(json.contains("\"armed\":true"))
        assertTrue(json.contains("\"voltageText\":\"실차 확인 필요\""))
        assertTrue(json.contains("\"lowVoltageWarning\":true"))
        assertTrue(json.contains("\"storageText\":\"1.0 MB / 2048 MB\""))
        assertNotNull(SentryWebServer.PWA_MANIFEST)
        assertTrue(SentryWebServer.PWA_MANIFEST.contains("#0D0F12"))
    }
}
