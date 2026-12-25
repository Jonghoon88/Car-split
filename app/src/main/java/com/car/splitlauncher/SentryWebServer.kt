package com.car.splitlauncher

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v1.4.8 — 센트리 웹 서버가 데이터를 가져가는 백엔드 인터페이스 (Android 구현은 SentryService).
 */
interface SentryWebBackend {
    /** 상태 JSON 객체 문자열 (예: {"armed":true,...}) */
    fun statusJson(): String
    /** 클립 배열 JSON 문자열 (예: [{"name":"...","size":123,...}]) */
    fun clipsJson(): String
    fun clipFile(name: String): File?
    fun snapshotJpeg(): ByteArray?
    fun arm(): Boolean
    fun disarm(): Boolean
    fun iconPng(): ByteArray?
}

data class HttpRequest(
    val method: String,
    val path: String,
    val rawTarget: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: String = ""
)

data class HttpResponse(
    val status: Int,
    val contentType: String,
    val body: ByteArray,
    val extraHeaders: Map<String, String> = emptyMap()
) {
    fun toBytes(headOnly: Boolean = false, includeBody: Boolean = false): ByteArray {
        val reason = reasonPhrase(status)
        val header = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            if (contentType.isNotEmpty()) append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Connection: close\r\n")
            append("Cache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            extraHeaders.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
            append("\r\n")
        }.toByteArray(Charsets.UTF_8)
        if (includeBody) return header + body
        return header
    }

    companion object {
        fun reasonPhrase(status: Int): String = when (status) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            500 -> "Internal Server Error"
            else -> "Status"
        }
    }
}

sealed class SentryRoute {
    object Root : SentryRoute()
    object Manifest : SentryRoute()
    object Icon : SentryRoute()
    object Status : SentryRoute()
    object Clips : SentryRoute()
    data class Clip(val name: String) : SentryRoute()
    object Snapshot : SentryRoute()
    object Arm : SentryRoute()
    object Disarm : SentryRoute()
    object NotFound : SentryRoute()
    data class BadRequest(val reason: String) : SentryRoute()
    data class MethodNotAllowed(val allow: String) : SentryRoute()
}

object SentryWebAuth {
    const val PIN_HEADER = "x-sentry-pin"
    const val PIN_COOKIE = "sentry_pin"
    const val PIN_QUERY = "pin"
    const val COOKIE_MAX_AGE = 2592000 // 30 days

    fun extractPin(request: HttpRequest): String? {
        request.headers[PIN_HEADER]?.let { if (it.isNotBlank()) return it.trim() }
        request.headers["authorization"]?.let { auth ->
            val t = auth.trim()
            if (t.startsWith("Bearer ", ignoreCase = true)) return t.substring(7).trim()
        }
        request.query[PIN_QUERY]?.let { if (it.isNotBlank()) return it.trim() }
        val cookie = request.headers["cookie"] ?: ""
        cookie.split(';').forEach { part ->
            val kv = part.trim().split('=', limit = 2)
            if (kv.size == 2 && kv[0].trim() == PIN_COOKIE) return kv[1].trim()
        }
        return null
    }

    fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }

    fun isAuthorized(request: HttpRequest, expectedPin: String): Boolean {
        if (expectedPin.isEmpty()) return false
        val provided = extractPin(request) ?: return false
        return constantTimeEquals(provided, expectedPin)
    }

    fun pinCookieHeader(pin: String): String =
        "$PIN_COOKIE=$pin; Path=/; HttpOnly; SameSite=Lax; Max-Age=$COOKIE_MAX_AGE"
}

/**
 * 순수 라우터: HTTP 메서드·경로를 해석하고 경로 탐색을 거부한다.
 */
object SentryWebRouter {

    fun decodePart(raw: String): String = try {
        URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
    } catch (_: Throwable) {
        raw
    }

    fun parseTarget(rawTarget: String): Pair<String, Map<String, String>> {
        val target = rawTarget.substringBefore(' ')
        val pathRaw = target.substringBefore('?')
        val path = decodePart(pathRaw)
        val query = linkedMapOf<String, String>()
        val q = target.substringAfter('?', "")
        if (q.isNotEmpty()) {
            for (pair in q.split('&')) {
                if (pair.isEmpty()) continue
                val k = decodePart(pair.substringBefore('='))
                val v = decodePart(pair.substringAfter('=', ""))
                query[k] = v
            }
        }
        return path to query
    }

    fun hasTraversal(rawTarget: String, decodedPath: String): Boolean {
        val rawPath = rawTarget.substringBefore(' ').substringBefore('?')
        val rawLower = rawPath.lowercase(Locale.US)
        if (rawLower.contains("%2e") || rawLower.contains("%2f") || rawLower.contains("%5c")) return true
        if (decodedPath.contains("..") || decodedPath.contains("\\") || decodedPath.contains('\u0000')) return true
        return false
    }

    fun route(request: HttpRequest): SentryRoute {
        val method = request.method.uppercase(Locale.US)
        val path = request.path
        if (hasTraversal(request.rawTarget, path)) return SentryRoute.BadRequest("invalid path")
        if (path.any { it.code < 0x20 }) return SentryRoute.BadRequest("invalid path")

        return when {
            path == "/" || path == "/index.html" ->
                if (method == "GET") SentryRoute.Root else SentryRoute.MethodNotAllowed("GET")
            path == "/manifest.json" ->
                if (method == "GET") SentryRoute.Manifest else SentryRoute.MethodNotAllowed("GET")
            path == "/icon.png" ->
                if (method == "GET") SentryRoute.Icon else SentryRoute.MethodNotAllowed("GET")
            path == "/api/status" ->
                if (method == "GET") SentryRoute.Status else SentryRoute.MethodNotAllowed("GET")
            path == "/api/clips" ->
                if (method == "GET") SentryRoute.Clips else SentryRoute.MethodNotAllowed("GET")
            path.startsWith("/api/clips/") -> {
                if (method != "GET") return SentryRoute.MethodNotAllowed("GET")
                val rawName = path.substring("/api/clips/".length)
                if (rawName.isEmpty() || rawName.contains('/')) return SentryRoute.BadRequest("invalid clip name")
                val name = SentryStorage.sanitizeName(rawName) ?: return SentryRoute.BadRequest("invalid clip name")
                SentryRoute.Clip(name)
            }
            path == "/api/snapshot.jpg" ->
                if (method == "GET") SentryRoute.Snapshot else SentryRoute.MethodNotAllowed("GET")
            path == "/api/arm" ->
                if (method == "POST") SentryRoute.Arm else SentryRoute.MethodNotAllowed("POST")
            path == "/api/disarm" ->
                if (method == "POST") SentryRoute.Disarm else SentryRoute.MethodNotAllowed("POST")
            else -> SentryRoute.NotFound
        }
    }
}

/**
 * v1.4.8 — 경량 순수 Kotlin HTTP 서버 (ServerSocket). 안드로이드 API에 의존하지 않는다.
 *
 * PIN 보호: `/api/...` 경로는 `X-Sentry-Pin` 헤더, `?pin=`, `Authorization: Bearer`, 또는
 * 로그인 후 내려 주는 `sentry_pin` 쿠키가 맞아야 한다. `/` 는 PIN 로그인 페이지를 먼저 보여 준다.
 */
class SentryWebServer(
    @Volatile var port: Int,
    private val pinProvider: () -> String,
    private val backend: SentryWebBackend,
    private val bindAddress: String = "0.0.0.0"
) {
    @Volatile
    private var serverSocket: ServerSocket? = null
    private val running = AtomicBoolean(false)
    private var acceptThread: Thread? = null
    private var clients: ExecutorService? = null

    val actualPort: Int get() = serverSocket?.localPort ?: port
    val isRunning: Boolean get() = running.get()

    fun start(): Boolean {
        if (running.get()) return true
        return try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(bindAddress, port), 16)
            serverSocket = ss
            running.set(true)
            clients = Executors.newCachedThreadPool { r ->
                Thread(r, "carsplit-sentry-web-client").apply { isDaemon = true }
            }
            acceptThread = Thread({ acceptLoop(ss) }, "carsplit-sentry-web").apply {
                isDaemon = true
                start()
            }
            true
        } catch (_: Throwable) {
            try {
                serverSocket?.close()
            } catch (_: Throwable) {
                // ignore
            }
            serverSocket = null
            running.set(false)
            false
        }
    }

    fun stop() {
        running.set(false)
        try {
            serverSocket?.close()
        } catch (_: Throwable) {
            // ignore
        }
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null
        clients?.shutdownNow()
        clients = null
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running.get()) {
            val socket = try {
                ss.accept()
            } catch (_: Throwable) {
                if (!running.get()) break else continue
            }
            try {
                clients?.submit { handleSocket(socket) } ?: socket.close()
            } catch (_: Throwable) {
                try {
                    socket.close()
                } catch (_: Throwable) {
                    // ignore
                }
            }
        }
    }

    private fun handleSocket(socket: Socket) {
        try {
            socket.soTimeout = 8000
            val request = readRequest(socket.getInputStream())
            val response = if (request == null) {
                jsonError(400, "bad_request")
            } else {
                val headOnly = request.method.equals("HEAD", ignoreCase = true)
                val fixed = if (headOnly) request.copy(method = "GET") else request
                handle(fixed)
            }
            socket.getOutputStream().use { out ->
                out.write(response.toBytes(includeBody = true))
                out.flush()
            }
        } catch (_: Throwable) {
            // 개별 연결 오류는 서버를 중단시키지 않는다
        } finally {
            try {
                socket.close()
            } catch (_: Throwable) {
                // ignore
            }
        }
    }

    private fun readRequest(input: InputStream): HttpRequest? {
        val buf = ByteArrayOutputStream()
        var state = 0 // 0..3 for \r\n\r\n
        while (buf.size() < 16 * 1024) {
            val b = input.read()
            if (b < 0) break
            buf.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (state == 4) break
        }
        val headerText = buf.toString("UTF-8")
        if (headerText.isBlank()) return null
        val lines = headerText.split("\r\n")
        val requestLine = lines.firstOrNull()?.trim().orEmpty()
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val method = parts[0].uppercase(Locale.US)
        val rawTarget = parts[1]
        val headers = linkedMapOf<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            headers[line.substring(0, idx).trim().lowercase(Locale.US)] = line.substring(idx + 1).trim()
        }
        val (path, query) = SentryWebRouter.parseTarget(rawTarget)
        var body = ""
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength in 1..4096) {
            val bodyBuf = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(bodyBuf, read, contentLength - read)
                if (n <= 0) break
                read += n
            }
            body = String(bodyBuf, 0, read, Charsets.UTF_8)
        }
        return HttpRequest(method, path, rawTarget, query, headers, body)
    }

    /** 요청 처리의 핵심 (단위 테스트에서 직접 호출 가능) */
    fun handle(request: HttpRequest): HttpResponse {
        val route = SentryWebRouter.route(request)
        val expectedPin = try {
            pinProvider()
        } catch (_: Throwable) {
            ""
        }
        val authorized = SentryWebAuth.isAuthorized(request, expectedPin)
        val cookieHeaders = if (authorized) {
            val providedPin = SentryWebAuth.extractPin(request)
            val fromCookie = providedPin == expectedPin &&
                request.headers["cookie"]?.contains("${SentryWebAuth.PIN_COOKIE}=$expectedPin") == true &&
                request.query[SentryWebAuth.PIN_QUERY] == null &&
                request.headers[SentryWebAuth.PIN_HEADER] == null
            if (fromCookie) emptyMap() else mapOf("Set-Cookie" to SentryWebAuth.pinCookieHeader(expectedPin))
        } else emptyMap()

        return try {
            when (route) {
                is SentryRoute.BadRequest -> jsonError(400, route.reason)
                is SentryRoute.MethodNotAllowed -> HttpResponse(
                    405, "application/json; charset=utf-8",
                    "{\"ok\":false,\"error\":\"method_not_allowed\"}".toByteArray(),
                    mapOf("Allow" to route.allow)
                )
                SentryRoute.NotFound -> jsonError(404, "not_found")
                SentryRoute.Manifest -> HttpResponse(200, "application/manifest+json; charset=utf-8", PWA_MANIFEST.toByteArray())
                SentryRoute.Icon -> {
                    val icon = try {
                        backend.iconPng()
                    } catch (_: Throwable) {
                        null
                    }
                    if (icon != null) HttpResponse(200, "image/png", icon) else HttpResponse(204, "", ByteArray(0))
                }
                SentryRoute.Root -> {
                    if (authorized) {
                        HttpResponse(200, "text/html; charset=utf-8", PWA_HTML.toByteArray(), cookieHeaders)
                    } else {
                        val pinEntered = request.query[SentryWebAuth.PIN_QUERY] != null
                        val html = if (pinEntered) LOGIN_HTML_ERROR else LOGIN_HTML
                        HttpResponse(200, "text/html; charset=utf-8", html.toByteArray())
                    }
                }
                else -> {
                    if (!authorized) return jsonError(401, "pin_required")
                    when (route) {
                        SentryRoute.Status -> {
                            val data = try {
                                backend.statusJson()
                            } catch (e: Throwable) {
                                return jsonError(500, "status_failed")
                            }
                            HttpResponse(
                                200, "application/json; charset=utf-8",
                                "{\"ok\":true,\"data\":$data}".toByteArray(), cookieHeaders
                            )
                        }
                        SentryRoute.Clips -> {
                            val data = try {
                                backend.clipsJson()
                            } catch (_: Throwable) {
                                return jsonError(500, "clips_failed")
                            }
                            HttpResponse(
                                200, "application/json; charset=utf-8",
                                "{\"ok\":true,\"clips\":$data}".toByteArray(), cookieHeaders
                            )
                        }
                        is SentryRoute.Clip -> {
                            val file = try {
                                backend.clipFile(route.name)
                            } catch (_: Throwable) {
                                null
                            }
                            if (file == null || !file.exists()) {
                                jsonError(404, "clip_not_found")
                            } else {
                                HttpResponse(
                                    200, "video/mp4",
                                    file.readBytes(),
                                    cookieHeaders + mapOf("Content-Disposition" to "inline; filename=\"${route.name}\"")
                                )
                            }
                        }
                        SentryRoute.Snapshot -> {
                            val jpg = try {
                                backend.snapshotJpeg()
                            } catch (_: Throwable) {
                                null
                            }
                            if (jpg != null && jpg.isNotEmpty()) {
                                HttpResponse(200, "image/jpeg", jpg, cookieHeaders + mapOf("Cache-Control" to "no-store"))
                            } else {
                                // 카메라 비활성/스냅샷 없음 — 가짜 이미지를 만들지 않는다
                                HttpResponse(204, "", ByteArray(0), cookieHeaders + mapOf("X-Sentry-Snapshot" to "unavailable"))
                            }
                        }
                        SentryRoute.Arm -> {
                            val ok = try {
                                backend.arm()
                            } catch (_: Throwable) {
                                false
                            }
                            HttpResponse(200, "application/json; charset=utf-8", "{\"ok\":$ok}".toByteArray(), cookieHeaders)
                        }
                        SentryRoute.Disarm -> {
                            val ok = try {
                                backend.disarm()
                            } catch (_: Throwable) {
                                false
                            }
                            HttpResponse(200, "application/json; charset=utf-8", "{\"ok\":$ok}".toByteArray(), cookieHeaders)
                        }
                        else -> jsonError(404, "not_found")
                    }
                }
            }
        } catch (e: Throwable) {
            jsonError(500, "internal_error")
        }
    }

    private fun jsonError(status: Int, code: String): HttpResponse =
        HttpResponse(status, "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"$code\"}".toByteArray())

    companion object {
        const val DEFAULT_PORT = 8765
        const val MANIFEST_PATH = "/manifest.json"

        val PWA_MANIFEST: String = """
            {
              "name": "CarSplit 센트리",
              "short_name": "센트리",
              "start_url": "/",
              "display": "standalone",
              "background_color": "#0D0F12",
              "theme_color": "#0D0F12",
              "lang": "ko"
            }
        """.trimIndent()

        private val SHARED_CSS = """
            :root{color-scheme:dark}
            *{box-sizing:border-box}
            body{margin:0;background:#0D0F12;color:#F3F4F6;font-family:-apple-system,BlinkMacSystemFont,'Apple SD Gothic Neo','Noto Sans KR',sans-serif}
            .wrap{max-width:560px;margin:0 auto;padding:18px 16px 40px}
            .title{font-size:20px;font-weight:800;letter-spacing:.01em}
            .sub{color:#8B929E;font-size:12px;margin-top:4px}
            .card{background:#16181D;border:1px solid #23262E;border-radius:20px;padding:14px;margin-top:12px}
            .row{display:flex;align-items:center;gap:10px}
            .grow{flex:1}
            .dot{width:10px;height:10px;border-radius:999px;background:#636A76;display:inline-block}
            .dot.on{background:#34D399}
            .dot.warn{background:#E0B15C}
            .chip{background:#23262E;border:1px solid #323640;color:#E5E7EB;border-radius:999px;padding:4px 10px;font-size:11px;font-weight:700}
            .chip.ok{background:#172B22;border-color:#172B22;color:#34D399}
            .chip.warn{background:#3A2E17;border-color:#3A2E17;color:#E0B15C}
            .kv{display:flex;justify-content:space-between;padding:7px 0;border-bottom:1px solid #1F2229;font-size:13px}
            .kv:last-child{border-bottom:none}
            .k{color:#8B929E}
            .v{font-weight:600;text-align:right}
            button,.btn{appearance:none;border:none;border-radius:999px;height:42px;padding:0 18px;font-size:14px;font-weight:800;cursor:pointer;display:inline-flex;align-items:center;justify-content:center;text-decoration:none}
            .primary{background:#F3F4F6;color:#111317}
            .secondary{background:#23262E;color:#E5E7EB;border:1px solid #323640}
            .danger{background:#26191B;color:#F28B82;border:1px solid #3D2427}
            .btns{display:flex;gap:8px;margin-top:12px;flex-wrap:wrap}
            input{width:100%;height:46px;border-radius:16px;border:1px solid #2B2F38;background:#1F2229;color:#F3F4F6;padding:0 14px;font-size:16px;outline:none}
            .warnbox{background:#3A2E17;border:1px solid #5A4620;color:#E0B15C;border-radius:16px;padding:12px;font-size:13px;font-weight:600;margin-top:12px}
            .clip{display:flex;align-items:center;gap:8px;padding:10px 0;border-bottom:1px solid #1F2229}
            .clip:last-child{border-bottom:none}
            .clipname{font-size:13px;font-weight:700;word-break:break-all}
            .clipmeta{font-size:11px;color:#8B929E;margin-top:2px}
            a.small{font-size:12px;color:#F3F4F6;background:#23262E;border:1px solid #323640;border-radius:999px;padding:6px 12px;text-decoration:none;font-weight:700}
            img.snap{width:100%;border-radius:14px;background:#1F2229;min-height:120px;display:block;margin-top:10px;object-fit:cover}
            .empty{color:#8B929E;font-size:13px;padding:10px 0}
            form{margin-top:14px}
        """.trimIndent()

        val LOGIN_HTML: String = """
            <!doctype html><html lang="ko"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
            <meta name="theme-color" content="#0D0F12">
            <link rel="manifest" href="/manifest.json">
            <title>CarSplit 센트리</title><style>$SHARED_CSS</style></head>
            <body><div class="wrap">
            <div class="title">CarSplit 센트리</div>
            <div class="sub">차량에서 설정한 PIN 을 입력해 주세요.</div>
            <div class="card">
            <form method="GET" action="/">
            <input type="password" name="pin" inputmode="numeric" autocomplete="one-time-code" maxlength="8" placeholder="PIN (4~8자리)" required>
            <div class="btns"><button class="primary" type="submit" style="width:100%">열기</button></div>
            </form>
            </div>
            <div class="sub" style="margin-top:14px">PIN 을 맞추면 Safari 에서 공유 → 『홈 화면에 추가』로 앱처럼 쓸 수 있어요.</div>
            </div></body></html>
        """.trimIndent()

        val LOGIN_HTML_ERROR: String = LOGIN_HTML.replace(
            "<div class=\"card\">",
            "<div class=\"warnbox\">PIN 이 맞지 않습니다. 다시 입력해 주세요.</div>\n<div class=\"card\">"
        )

        val PWA_HTML: String = """
            <!doctype html><html lang="ko"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
            <meta name="theme-color" content="#0D0F12">
            <meta name="apple-mobile-web-app-capable" content="yes">
            <meta name="apple-mobile-web-app-status-bar-style" content="black-translucent">
            <link rel="manifest" href="/manifest.json">
            <link rel="apple-touch-icon" href="/icon.png">
            <title>CarSplit 센트리</title><style>$SHARED_CSS</style></head>
            <body><div class="wrap">
            <div class="row"><div class="grow"><div class="title">센트리 모드</div>
            <div class="sub" id="conn">연결 확인 중…</div></div>
            <span class="chip" id="armChip">…</span></div>
            <div id="warn"></div>
            <div class="card">
              <div class="kv"><span class="k">상태</span><span class="v" id="stArmed">-</span></div>
              <div class="kv"><span class="k">카메라</span><span class="v" id="stCam">-</span></div>
              <div class="kv"><span class="k">12V 전압</span><span class="v" id="stVolt">-</span></div>
              <div class="kv"><span class="k">저장 공간</span><span class="v" id="stStore">-</span></div>
              <div class="kv"><span class="k">웹 서버</span><span class="v" id="stWeb">-</span></div>
              <div class="btns">
                <button class="primary" id="btnArm" type="button">센트리 켜기</button>
                <button class="secondary" id="btnOff" type="button">끄기</button>
              </div>
            </div>
            <div class="card">
              <div class="row"><div class="grow" style="font-weight:800;font-size:14px">최근 스냅샷</div>
              <button class="secondary" id="btnSnap" type="button" style="height:34px;font-size:12px;padding:0 14px">새로고침</button></div>
              <img class="snap" id="snap" alt="스냅샷 없음">
              <div class="sub" id="snapMsg">카메라가 켜져 있을 때 스냅샷을 가져옵니다.</div>
            </div>
            <div class="card">
              <div class="row"><div class="grow" style="font-weight:800;font-size:14px">클립 라이브러리</div>
              <button class="danger" id="btnReload" type="button" style="height:34px;font-size:12px;padding:0 14px">새로고침</button></div>
              <div id="clips"><div class="empty">불러오는 중…</div></div>
            </div>
            <div class="sub" style="margin-top:14px">Safari 공유 → 『홈 화면에 추가』 후 앱처럼 열 수 있어요.</div>
            </div>
            <script>
            function $(id){return document.getElementById(id)}
            function fmtSize(b){if(b>=1048576)return (b/1048576).toFixed(1)+' MB';if(b>=1024)return Math.round(b/1024)+' KB';return b+' B'}
            function esc(s){return String(s).replace(/[&<>"']/g,function(c){return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]})}
            async function api(path,opt){var r=await fetch(path,Object.assign({credentials:'same-origin'},opt||{}));return r}
            async function refresh(){
              try{
                var r=await api('/api/status');var j=await r.json();
                if(!j.ok){$('conn').textContent='인증이 필요합니다. PIN 을 다시 입력해 주세요.';return}
                var d=j.data;
                $('conn').textContent='차량 연결됨 · '+(d.serverTime||'');
                $('armChip').textContent=d.armed?'무장 중':'꺼짐';
                $('armChip').className='chip'+(d.armed?' ok':'');
                $('stArmed').innerHTML='<span class="dot'+(d.armed?' on':'')+'"></span> '+(d.armed?'무장 중':'꺼짐');
                $('stCam').textContent=d.cameraState||'-';
                $('stVolt').textContent=d.voltageText||'-';
                $('stStore').textContent=d.storageText||'-';
                $('stWeb').textContent=d.webText||'-';
                $('btnArm').textContent=d.armed?'무장 중':'센트리 켜기';
                var w=$('warn');w.innerHTML='';
                if(d.lowVoltageWarning){w.innerHTML='<div class="warnbox">12V 저전압 감지 — 센트리 모드를 자동 종료했습니다.</div>'}
              }catch(e){$('conn').textContent='차량에 연결할 수 없습니다'}
            }
            async function loadClips(){
              try{
                var r=await api('/api/clips');var j=await r.json();
                if(!j.ok){return}
                var box=$('clips');
                if(!j.clips.length){box.innerHTML='<div class="empty">저장된 클립이 없습니다.</div>';return}
                box.innerHTML=j.clips.map(function(c){
                  return '<div class="clip"><div class="grow"><div class="clipname">'+esc(c.name)+'</div>'+
                  '<div class="clipmeta">'+fmtSize(c.sizeBytes)+' · '+(c.timeText||'')+'</div></div>'+
                  '<a class="small" href="/api/clips/'+encodeURIComponent(c.name)+'" target="_blank" rel="noopener">재생</a></div>'
                }).join('');
              }catch(e){$('clips').innerHTML='<div class="empty">클립을 불러오지 못했습니다.</div>'}
            }
            function loadSnap(){
              var img=$('snap');var url='/api/snapshot.jpg?t='+Date.now();
              fetch(url,{credentials:'same-origin'}).then(function(r){
                if(r.status===204){img.removeAttribute('src');$('snapMsg').textContent='카메라가 비활성 상태라 스냅샷이 없습니다.';return null}
                if(!r.ok){$('snapMsg').textContent='스냅샷을 가져오지 못했습니다.';return null}
                return r.blob();
              }).then(function(b){if(b){img.src=URL.createObjectURL(b);$('snapMsg').textContent='최신 스냅샷'}}).catch(function(){});
            }
            $('btnArm').onclick=function(){api('/api/arm',{method:'POST'}).then(refresh)};
            $('btnOff').onclick=function(){api('/api/disarm',{method:'POST'}).then(refresh)};
            $('btnReload').onclick=loadClips;
            $('btnSnap').onclick=loadSnap;
            refresh();loadClips();setInterval(refresh,3000);
            </script></body></html>
        """.trimIndent()
    }
}
