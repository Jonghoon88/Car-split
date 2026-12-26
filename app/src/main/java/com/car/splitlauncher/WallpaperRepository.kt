package com.car.splitlauncher

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** 배경화면 출처 */
enum class WallpaperSource { BUILT_IN, REMOTE }

/** 배경화면 목록 필터 */
enum class WallpaperFilter { ALL, BUILT_IN, REMOTE }

/**
 * v1.4.9 — 배경화면 한 장의 메타데이터.
 * [isPlaceholder] 는 GitHub 원격 항목이 없을 때 목록 끝에 보여 주는 안내 카드다.
 */
data class WallpaperItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val filename: String,
    val url: String,
    val sizeBytes: Long,
    val resolution: String,
    val source: WallpaperSource,
    val isPlaceholder: Boolean = false
) {
    val isBuiltIn: Boolean get() = source == WallpaperSource.BUILT_IN
    val assetPath: String get() = "${WallpaperRepository.ASSETS_DIR}/$filename"
}

/**
 * v1.4.9 — 배경화면 카탈로그(내장 2종 + GitHub 원격 manifest.json)와 안전한 다운로드/캐시.
 *
 * 순수 로직(manifest 파싱·id 중복 제거·파일명 검증·PNG 매직 바이트·필터·inSampleSize)은
 * Android API 없이 동작해 JVM 단위 테스트([V149WallpaperTest])로 검증한다.
 *
 * - 내장: `assets/wallpapers/<name>.png` (오프라인 즉시 사용, APK에 포함)
 * - 원격: `https://raw.githubusercontent.com/Jonghoon88/Car-split/main/wallpapers/manifest.json`
 *   → 항목 URL을 내려받아 `filesDir/wallpapers/<filename>`에 캐시. APK 리빌드 없이 추가 가능.
 */
object WallpaperRepository {

    const val OWNER = "Jonghoon88"
    const val REPO = "Car-split"
    const val WALLPAPER_PATH = "wallpapers"
    const val ASSETS_DIR = "wallpapers"
    const val CACHE_DIR = "wallpapers"
    const val MANIFEST_FILENAME = "manifest.json"
    const val RAW_BASE_URL =
        "https://raw.githubusercontent.com/$OWNER/$REPO/main/$WALLPAPER_PATH"
    const val MANIFEST_URL = "$RAW_BASE_URL/$MANIFEST_FILENAME"
    const val REPO_PATH_LABEL = "$OWNER/$REPO/$WALLPAPER_PATH"
    const val USER_AGENT = "CarSplit-Wallpaper"

    /** 다운로드 상한 (디스크·메모리 보호) */
    const val MAX_DOWNLOAD_BYTES = 30L * 1024L * 1024L
    /** manifest.json 최대 크기 */
    const val MAX_MANIFEST_BYTES = 256 * 1024
    const val MAX_REMOTE_ITEMS = 30
    const val MAX_FILENAME_LENGTH = 100
    const val MAX_ID_LENGTH = 64

    val PNG_MAGIC = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)

    const val PLACEHOLDER_ID = "__remote_placeholder__"
    const val PLACEHOLDER_TITLE = "새 배경화면 자동 추가"
    const val PLACEHOLDER_SUBTITLE = "wallpapers/manifest.json 연동"
    const val PLACEHOLDER_META = "탭 한 번으로 내려받고 바로 적용"

    /** 사용자에게 그대로 보여 줄 수 있는 오류 */
    class WallpaperException(val userMessage: String, val technical: String? = null) :
        Exception(technical ?: userMessage)

    // ---------------------------------------------------------------------
    // 내장 카탈로그 (assets/wallpapers)
    // ---------------------------------------------------------------------

    fun builtInItems(): List<WallpaperItem> = listOf(
        WallpaperItem(
            id = "seal-and-ray-night",
            title = "BYD 씰 & 레이 (야경 피클)",
            subtitle = "52나 2489 · 263마 8962 | 1920×1080 PNG",
            filename = "byd-seal-and-ray-pickle-fhd-1920x1080.png",
            url = "$RAW_BASE_URL/byd-seal-and-ray-pickle-fhd-1920x1080.png",
            sizeBytes = 2553967L,
            resolution = "1920x1080",
            source = WallpaperSource.BUILT_IN
        ),
        WallpaperItem(
            id = "seal-white-night",
            title = "BYD 씰 화이트 (야경 피클)",
            subtitle = "52나 2489 단독 | 1920×1080 PNG",
            filename = "byd-seal-pickle-white-night-fhd-1920x1080.png",
            url = "$RAW_BASE_URL/byd-seal-pickle-white-night-fhd-1920x1080.png",
            sizeBytes = 2549916L,
            resolution = "1920x1080",
            source = WallpaperSource.BUILT_IN
        )
    )

    /** 원격 항목이 하나도 없을 때 『GitHub 원격』 자리에 보여 주는 안내 카드 */
    fun placeholderItem(): WallpaperItem = WallpaperItem(
        id = PLACEHOLDER_ID,
        title = PLACEHOLDER_TITLE,
        subtitle = PLACEHOLDER_SUBTITLE,
        filename = "",
        url = MANIFEST_URL,
        sizeBytes = 0L,
        resolution = "",
        source = WallpaperSource.REMOTE,
        isPlaceholder = true
    )

    // ---------------------------------------------------------------------
    // 순수 로직: 파일명·PNG·manifest·병합·필터
    // ---------------------------------------------------------------------

    /**
     * 원격·저장 파일명 검증. ASCII 영숫자·`.`·`_`·`-`만 허용하고 `.png`로 끝나야 한다.
     * 경로 구분자·`..`·숨김 파일·확장자 위장은 모두 거부(null).
     */
    fun sanitizeFilename(raw: String?): String? {
        val s = raw?.trim() ?: return null
        if (s.isEmpty() || s.length > MAX_FILENAME_LENGTH) return null
        if (s.startsWith(".")) return null
        if (!s.endsWith(".png", ignoreCase = true)) return null
        if (s.contains("..") || s.contains('/') || s.contains('\\')) return null
        for (c in s) {
            val ok = (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') || c == '.' || c == '_' || c == '-'
            if (!ok) return null
        }
        if (s.substringBeforeLast('.').isEmpty()) return null
        return s
    }

    /** id 검증: ASCII 영숫자·`.`·`_`·`-`, 1~64자 */
    fun sanitizeId(raw: String?): String? {
        val s = raw?.trim() ?: return null
        if (s.isEmpty() || s.length > MAX_ID_LENGTH || s.startsWith(".")) return null
        if (s.contains("..")) return null
        for (c in s) {
            val ok = (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') || c == '.' || c == '_' || c == '-'
            if (!ok) return null
        }
        return s
    }

    /** PNG 시그니처 앞 4바이트(`89 50 4E 47`) 검사 */
    fun hasPngMagic(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.size < PNG_MAGIC.size) return false
        for (i in PNG_MAGIC.indices) {
            if (bytes[i] != PNG_MAGIC[i]) return false
        }
        return true
    }

    /** 파일 앞 4바이트로 PNG 여부 확인 (빈 파일·없는 파일은 false) */
    fun isPngFile(file: File?): Boolean {
        if (file == null || !file.isFile || file.length() < PNG_MAGIC.size.toLong()) return false
        return try {
            file.inputStream().use { input ->
                val head = ByteArray(PNG_MAGIC.size)
                var read = 0
                while (read < head.size) {
                    val n = input.read(head, read, head.size - read)
                    if (n <= 0) break
                    read += n
                }
                read == head.size && hasPngMagic(head)
            }
        } catch (_: Throwable) {
            false
        }
    }

    /** PNG 매직 바이트까지 확인한 다운로드 파일 검증 */
    fun validateDownloadedFile(file: File?) {
        if (file == null || !file.isFile || file.length() <= 0L) {
            throw WallpaperException("내려받은 파일이 비어 있습니다.")
        }
        if (!isPngFile(file)) {
            throw WallpaperException("PNG 이미지가 아닙니다. 배경화면 파일을 확인해 주세요.")
        }
    }

    /** `dir` 바로 아래의 안전한 파일만 돌려준다 (경로 탐색 차단). 아니면 null. */
    fun safeChildFile(dir: File, rawFilename: String?): File? {
        val safe = sanitizeFilename(rawFilename) ?: return null
        return try {
            val base = dir.canonicalFile
            val child = File(base, safe).canonicalFile
            if (child.parentFile == base) child else null
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * manifest.json 텍스트를 원격 항목 목록으로 변환한다.
     * 구조가 잘못됐거나 항목이 하나도 유효하지 않으면 빈 목록.
     * 잘못된 항목(경로 탐색 파일명·빈 id·http(s)가 아닌 URL 등)은 조용히 건너뛴다.
     */
    fun parseManifest(jsonText: String?): List<WallpaperItem> {
        val root = parseManifestRoot(jsonText) ?: return emptyList()
        val arr = root["wallpapers"] as? List<*> ?: return emptyList()
        val byId = LinkedHashMap<String, WallpaperItem>()
        for (raw in arr) {
            if (byId.size >= MAX_REMOTE_ITEMS) break
            val obj = raw as? Map<*, *> ?: continue
            val item = remoteItemFrom(obj) ?: continue
            if (!byId.containsKey(item.id)) byId[item.id] = item
        }
        return byId.values.toList()
    }

    /** manifest.json 으로 볼 수 있는 JSON인지 (객체 + wallpapers 배열) */
    fun isValidManifest(jsonText: String?): Boolean {
        val root = parseManifestRoot(jsonText) ?: return false
        return root["wallpapers"] is List<*>
    }

    private fun parseManifestRoot(jsonText: String?): Map<*, *>? {
        if (jsonText.isNullOrBlank()) return null
        return try {
            MiniJson.parse(jsonText) as? Map<*, *>
        } catch (_: Throwable) {
            null
        }
    }

    private fun remoteItemFrom(obj: Map<*, *>): WallpaperItem? {
        val id = sanitizeId(obj["id"] as? String) ?: return null
        val filename = sanitizeFilename(obj["filename"] as? String) ?: return null
        val urlRaw = (obj["url"] as? String)?.trim().orEmpty()
        val url = when {
            urlRaw.isEmpty() -> "$RAW_BASE_URL/$filename"
            urlRaw.startsWith("https://", ignoreCase = true) || urlRaw.startsWith("http://", ignoreCase = true) -> {
                if (urlRaw.any { it.isWhitespace() } || urlRaw.length > 500) return null
                urlRaw
            }
            else -> return null
        }
        val title = (obj["title"] as? String)?.trim().orEmpty().ifEmpty { filename.substringBeforeLast('.') }
        val subtitle = (obj["subtitle"] as? String)?.trim().orEmpty()
        val resolution = (obj["resolution"] as? String)?.trim().orEmpty()
        val size = (obj["sizeBytes"] as? Number)?.toLong() ?: 0L
        return WallpaperItem(
            id = id,
            title = title.take(80),
            subtitle = subtitle.take(120),
            filename = filename,
            url = url,
            sizeBytes = if (size > 0L) size else 0L,
            resolution = resolution.take(20),
            source = WallpaperSource.REMOTE
        )
    }

    /**
     * 내장 목록 + 원격 목록 병합. 같은 id 는 내장이 우선(오프라인 즉시 사용)이고,
     * 내장에 없는 원격 항목만 뒤에 붙인다. 원격 중복 id 는 먼저 나온 항목이 이긴다.
     */
    fun mergeCatalog(builtIns: List<WallpaperItem>, remote: List<WallpaperItem>): List<WallpaperItem> {
        val out = ArrayList<WallpaperItem>(builtIns.size + remote.size)
        val seen = HashSet<String>()
        for (b in builtIns) {
            if (b.isPlaceholder) continue
            if (seen.add(b.id)) out.add(b)
        }
        for (r in remote) {
            if (r.isPlaceholder) continue
            if (sanitizeId(r.id) == null || sanitizeFilename(r.filename) == null) continue
            if (seen.add(r.id)) out.add(r.copy(source = WallpaperSource.REMOTE))
        }
        return out
    }

    fun filterItems(items: List<WallpaperItem>, filter: WallpaperFilter): List<WallpaperItem> = when (filter) {
        WallpaperFilter.ALL -> items
        WallpaperFilter.BUILT_IN -> items.filter { it.source == WallpaperSource.BUILT_IN }
        WallpaperFilter.REMOTE -> items.filter { it.source == WallpaperSource.REMOTE && !it.isPlaceholder }
    }

    /**
     * 화면에 실제로 그릴 목록.
     * 병합된 목록에 원격 전용 항목이 없으면 『전체』『GitHub 원격』에 안내 placeholder 카드를 붙인다.
     * (시안의 `전체 (3) / 앱 내장 (2) / GitHub 원격 (1)` 과 같은 개수 규칙)
     */
    fun displayItems(items: List<WallpaperItem>, filter: WallpaperFilter): List<WallpaperItem> {
        val filtered = filterItems(items, filter)
        val hasRemote = items.any { it.source == WallpaperSource.REMOTE && !it.isPlaceholder }
        if (filter != WallpaperFilter.BUILT_IN && !hasRemote) {
            return filtered + placeholderItem()
        }
        return filtered
    }

    fun countFor(items: List<WallpaperItem>, filter: WallpaperFilter): Int =
        displayItems(items, filter).size

    /** 1920×1080 원본을 화면에 그릴 때 OOM 이 나지 않도록 2의 거듭제곱 inSampleSize 계산 */
    fun computeInSampleSize(srcWidth: Int, srcHeight: Int, reqWidth: Int, reqHeight: Int): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || reqWidth <= 0 || reqHeight <= 0) return 1
        var sample = 1
        while (srcWidth / (sample * 2) >= reqWidth && srcHeight / (sample * 2) >= reqHeight) {
            sample *= 2
        }
        return sample
    }

    fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return "크기 미상"
        val kb = 1024.0
        val mb = kb * 1024.0
        return when {
            bytes < kb -> "$bytes B"
            bytes < mb -> String.format(Locale.US, "%.0f KB", bytes / kb)
            else -> String.format(Locale.US, "%.1f MB", bytes / mb)
        }
    }

    /** 카드 메타 줄: `2.4 MB · 오프라인 즉시 사용 가능` 등 */
    fun metaLine(item: WallpaperItem, cached: Boolean = false): String {
        if (item.isPlaceholder) return PLACEHOLDER_META
        val hint = when {
            item.isBuiltIn -> "오프라인 즉시 사용 가능"
            cached -> "오프라인 캐시됨"
            else -> "GitHub에서 내려받아 캐시 저장"
        }
        val size = if (item.sizeBytes > 0L) formatSize(item.sizeBytes) else "크기 미상"
        return "$size · $hint"
    }

    /** `마지막 확인: 방금 전` 등 상대 시각 문구 */
    fun formatLastChecked(lastCheckedMs: Long, nowMs: Long): String {
        if (lastCheckedMs <= 0L) return "아직 없음"
        val diff = nowMs - lastCheckedMs
        if (diff < 60_000L) return "방금 전"
        val min = diff / 60_000L
        if (min < 60L) return "${min}분 전"
        val hours = min / 60L
        if (hours < 24L) return "${hours}시간 전"
        return "${hours / 24L}일 전"
    }

    // ---------------------------------------------------------------------
    // 캐시 파일 (context 필요)
    // ---------------------------------------------------------------------

    fun cacheDir(context: Context): File = File(context.filesDir, CACHE_DIR)

    fun cachedFile(context: Context, filename: String?): File? =
        safeChildFile(cacheDir(context), filename)

    fun isCached(context: Context, item: WallpaperItem): Boolean {
        if (item.isBuiltIn) return true
        val f = cachedFile(context, item.filename) ?: return false
        return f.isFile && f.length() > 0L && isPngFile(f)
    }

    private fun manifestCacheFile(context: Context): File =
        File(context.applicationContext.filesDir, "$CACHE_DIR/$MANIFEST_FILENAME")

    fun loadCachedManifest(context: Context): List<WallpaperItem> {
        val f = manifestCacheFile(context)
        if (!f.isFile) return emptyList()
        return try {
            parseManifest(f.readText(Charsets.UTF_8))
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun saveManifestCache(context: Context, text: String) {
        try {
            val f = manifestCacheFile(context)
            f.parentFile?.mkdirs()
            f.writeText(text, Charsets.UTF_8)
        } catch (_: Throwable) {
            // 캐시 실패는 치명적이지 않음
        }
    }

    // ---------------------------------------------------------------------
    // 네트워크: manifest 조회·PNG 다운로드
    // ---------------------------------------------------------------------

    /** GitHub raw 에서 wallpapers/manifest.json 을 내려받아 파싱하고 캐시에 저장한다 */
    fun fetchManifest(context: Context): List<WallpaperItem> {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(MANIFEST_URL).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 10_000
                readTimeout = 15_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json, text/plain;q=0.8, */*;q=0.5")
                setRequestProperty("Cache-Control", "no-cache")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw WallpaperException("GitHub에서 배경화면 목록을 가져오지 못했습니다 (HTTP $code).")
            }
            val text = conn.inputStream.use { input ->
                val bytes = readLimited(input, MAX_MANIFEST_BYTES)
                String(bytes, Charsets.UTF_8)
            }
            if (!isValidManifest(text)) {
                throw WallpaperException("배경화면 목록(manifest.json) 형식이 올바르지 않습니다.")
            }
            val items = parseManifest(text)
            saveManifestCache(context, text)
            return items
        } catch (e: WallpaperException) {
            throw e
        } catch (e: Exception) {
            throw WallpaperException(
                "GitHub에 연결하지 못했습니다. 네트워크 연결을 확인해 주세요.",
                e.toString()
            )
        } finally {
            conn?.disconnect()
        }
    }

    private fun readLimited(input: InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > max) throw WallpaperException("목록 파일이 너무 큽니다.")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /**
     * 원격 PNG 를 `filesDir/wallpapers/<filename>` 로 스트리밍 다운로드한다.
     * 이미 정상 PNG 로 캐시돼 있으면 다시 받지 않는다.
     * 실패 시 `.part` 파일을 지우고 [WallpaperException] 을 던진다.
     */
    fun downloadRemote(context: Context, item: WallpaperItem): File {
        if (item.isBuiltIn || item.isPlaceholder) {
            throw WallpaperException("원격 배경화면이 아닙니다.")
        }
        val dir = cacheDir(context)
        val target = safeChildFile(dir, item.filename)
            ?: throw WallpaperException("파일 이름이 올바르지 않습니다.")
        if (target.isFile && target.length() > 0L && isPngFile(target)) return target
        if (!dir.exists() && !dir.mkdirs()) {
            throw WallpaperException("배경화면 캐시 폴더를 만들지 못했습니다.")
        }
        val part = File(dir, "${target.name}.part")
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(item.url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15_000
                readTimeout = 25_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "image/png,image/*;q=0.8,*/*;q=0.5")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw WallpaperException("배경화면을 내려받지 못했습니다 (HTTP $code).")
            }
            var total = 0L
            conn.inputStream.use { input ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_DOWNLOAD_BYTES) {
                            throw WallpaperException("파일이 너무 큽니다 (최대 ${MAX_DOWNLOAD_BYTES / (1024 * 1024)}MB).")
                        }
                        out.write(buf, 0, n)
                    }
                }
            }
            validateDownloadedFile(part)
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            return target
        } catch (e: WallpaperException) {
            part.delete()
            throw e
        } catch (e: Exception) {
            part.delete()
            throw WallpaperException(
                "배경화면 다운로드 중 오류가 발생했습니다. 네트워크 연결을 확인해 주세요.",
                e.toString()
            )
        } finally {
            conn?.disconnect()
        }
    }
}

/**
 * manifest.json 전용 아주 작은 JSON 파서 (org.json 은 JVM 단위 테스트에서 동작하지 않으므로 순수 Kotlin).
 * 지원: object, array, string(이스케이프 포함), number, true/false/null.
 */
internal object MiniJson {
    class ParseException : Exception()

    fun parse(text: String?): Any? {
        if (text == null) throw ParseException()
        val p = Parser(text)
        p.skipWs()
        val value = p.readValue()
        p.skipWs()
        if (!p.atEnd()) throw ParseException()
        return value
    }

    private class Parser(private val s: String) {
        private var i = 0

        fun atEnd(): Boolean = i >= s.length

        fun skipWs() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
        }

        fun readValue(): Any? {
            skipWs()
            if (i >= s.length) throw ParseException()
            return when (val c = s[i]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> {
                    expectLiteral("true")
                    true
                }
                'f' -> {
                    expectLiteral("false")
                    false
                }
                'n' -> {
                    expectLiteral("null")
                    null
                }
                else -> if (c == '-' || (c in '0'..'9')) readNumber() else throw ParseException()
            }
        }

        private fun expectLiteral(lit: String) {
            if (!s.startsWith(lit, i)) throw ParseException()
            i += lit.length
        }

        private fun readObject(): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            i++ // {
            skipWs()
            if (i < s.length && s[i] == '}') {
                i++
                return map
            }
            while (true) {
                skipWs()
                if (i >= s.length || s[i] != '"') throw ParseException()
                val key = readString()
                skipWs()
                if (i >= s.length || s[i] != ':') throw ParseException()
                i++
                val value = readValue()
                map[key] = value
                skipWs()
                if (i >= s.length) throw ParseException()
                when (s[i]) {
                    ',' -> {
                        i++
                        continue
                    }
                    '}' -> {
                        i++
                        return map
                    }
                    else -> throw ParseException()
                }
            }
        }

        private fun readArray(): List<Any?> {
            val list = ArrayList<Any?>()
            i++ // [
            skipWs()
            if (i < s.length && s[i] == ']') {
                i++
                return list
            }
            while (true) {
                val value = readValue()
                list.add(value)
                skipWs()
                if (i >= s.length) throw ParseException()
                when (s[i]) {
                    ',' -> {
                        i++
                        continue
                    }
                    ']' -> {
                        i++
                        return list
                    }
                    else -> throw ParseException()
                }
            }
        }

        private fun readString(): String {
            i++ // opening quote
            val sb = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (i >= s.length) throw ParseException()
                        when (val e = s[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw ParseException()
                                val hex = s.substring(i, i + 4)
                                val code = hex.toIntOrNull(16) ?: throw ParseException()
                                sb.append(code.toChar())
                                i += 4
                            }
                            else -> throw ParseException()
                        }
                    }
                    c < ' ' -> throw ParseException()
                    else -> sb.append(c)
                }
            }
            throw ParseException()
        }

        private fun readNumber(): Any {
            val start = i
            if (s[i] == '-') i++
            while (i < s.length && ((s[i] in '0'..'9') || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '+' || s[i] == '-')) {
                // 부호는 지수 뒤에만 오지만, 엄격 검증은 toDoubleOrNull/parseLong 이 맡는다
                i++
            }
            val token = s.substring(start, i)
            if (token.isEmpty() || token == "-") throw ParseException()
            val asLong = if (!token.contains('.') && !token.contains('e') && !token.contains('E')) {
                token.toLongOrNull()
            } else null
            if (asLong != null) return asLong
            return token.toDoubleOrNull() ?: throw ParseException()
        }
    }
}
