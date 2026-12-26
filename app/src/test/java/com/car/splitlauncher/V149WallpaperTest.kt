package com.car.splitlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * v1.4.9 — 배경화면 메뉴 단위 테스트.
 * - manifest.json 파싱(정상·부분 오류·깨진 JSON)
 * - 내장 vs 원격 id 중복 제거(내장 우선)
 * - 파일명 경로 탐색 정리(sanitize) · PNG 매직 바이트
 * - 필터·안내 카드 개수 규칙(전체 3 / 내장 2 / 원격 1)
 * - inSampleSize(OOM 방지) · 크기/상대 시각 문구
 * - 저장소에 실제로 들어 있는 내장 PNG 2종·wallpapers/manifest.json 자체 검증
 */
class V149WallpaperTest {

    // ---------------------------------------------------------------------
    // 실제 저장소 자산 검증
    // ---------------------------------------------------------------------

    private fun repoRoot(): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            if (File(dir, "app/src/main/assets/wallpapers").isDirectory) return dir
            dir = dir.parentFile
        }
        throw AssertionError("Car-split 저장소 루트를 찾지 못했습니다: ${File("").absolutePath}")
    }

    private fun pngWidth(file: File): Int {
        val b = file.readBytes()
        assertTrue("PNG 시그니처가 아닙니다: ${file.name}", WallpaperRepository.hasPngMagic(b))
        return ((b[16].toInt() and 0xFF) shl 24) or ((b[17].toInt() and 0xFF) shl 16) or
            ((b[18].toInt() and 0xFF) shl 8) or (b[19].toInt() and 0xFF)
    }

    private fun pngHeight(file: File): Int {
        val b = file.readBytes()
        return ((b[20].toInt() and 0xFF) shl 24) or ((b[21].toInt() and 0xFF) shl 16) or
            ((b[22].toInt() and 0xFF) shl 8) or (b[23].toInt() and 0xFF)
    }

    @Test
    fun builtInCatalogHasTwoFhdPngAssets() {
        val builtIns = WallpaperRepository.builtInItems()
        assertEquals(2, builtIns.size)
        assertEquals(listOf("seal-and-ray-night", "seal-white-night"), builtIns.map { it.id })
        assertEquals("BYD 씰 & 레이 (야경 피클)", builtIns[0].title)
        assertEquals("52나 2489 · 263마 8962 | 1920×1080 PNG", builtIns[0].subtitle)
        assertEquals("BYD 씰 화이트 (야경 피클)", builtIns[1].title)
        assertEquals("52나 2489 단독 | 1920×1080 PNG", builtIns[1].subtitle)
        assertTrue(builtIns.all { it.isBuiltIn && it.source == WallpaperSource.BUILT_IN })
        assertTrue(builtIns.all { it.resolution == "1920x1080" })
        assertEquals(2553967L, builtIns[0].sizeBytes)
        assertEquals(2549916L, builtIns[1].sizeBytes)

        val root = repoRoot()
        val assetsDir = File(root, "app/src/main/assets/wallpapers")
        val repoWallpapers = File(root, "wallpapers")
        for (item in builtIns) {
            assertNotNull(WallpaperRepository.sanitizeFilename(item.filename))
            val asset = File(assetsDir, item.filename)
            val repoCopy = File(repoWallpapers, item.filename)
            assertTrue("내장 asset 누락: ${asset.path}", asset.isFile)
            assertTrue("wallpapers/ 사본 누락: ${repoCopy.path}", repoCopy.isFile)
            assertEquals("sizeBytes 불일치: ${item.filename}", item.sizeBytes, asset.length())
            assertEquals(asset.length(), repoCopy.length())
            assertEquals(item.sizeBytes, repoCopy.length())
            assertTrue(WallpaperRepository.isPngFile(asset))
            assertEquals(1920, pngWidth(asset))
            assertEquals(1080, pngHeight(asset))
            assertEquals("${WallpaperRepository.RAW_BASE_URL}/${item.filename}", item.url)
        }
    }

    @Test
    fun repoManifestIsValidAndReferencesBothBuiltIns() {
        val manifestFile = File(repoRoot(), "wallpapers/manifest.json")
        assertTrue("wallpapers/manifest.json 누락", manifestFile.isFile)
        val text = manifestFile.readText(Charsets.UTF_8)
        assertTrue(WallpaperRepository.isValidManifest(text))

        val remote = WallpaperRepository.parseManifest(text)
        assertEquals(2, remote.size)
        val builtIns = WallpaperRepository.builtInItems()
        assertEquals(builtIns.map { it.id }, remote.map { it.id })
        for (r in remote) {
            val b = builtIns.first { it.id == r.id }
            assertEquals(b.filename, r.filename)
            assertEquals(b.title, r.title)
            assertEquals(b.subtitle, r.subtitle)
            assertEquals(b.sizeBytes, r.sizeBytes)
            assertEquals(b.resolution, r.resolution)
            assertEquals(b.url, r.url)
            assertEquals(WallpaperSource.REMOTE, r.source)
            assertTrue(r.url.startsWith("https://raw.githubusercontent.com/Jonghoon88/Car-split/main/wallpapers/"))
        }
        assertEquals(WallpaperRepository.MANIFEST_URL, "https://raw.githubusercontent.com/Jonghoon88/Car-split/main/wallpapers/manifest.json")
    }

    // ---------------------------------------------------------------------
    // manifest 파싱
    // ---------------------------------------------------------------------

    @Test
    fun manifestParsingHandlesValidAndInvalidEntries() {
        val json = """
            {
              "version": 1,
              "wallpapers": [
                {
                  "id": "night-city",
                  "title": "야경",
                  "subtitle": "1920×1080",
                  "filename": "night-city.png",
                  "url": "https://raw.githubusercontent.com/Jonghoon88/Car-split/main/wallpapers/night-city.png",
                  "sizeBytes": 1234567,
                  "resolution": "1920x1080"
                },
                {
                  "id": "no-url",
                  "title": "URL 생략",
                  "filename": "no-url.png",
                  "sizeBytes": 100
                },
                { "id": "../escape", "filename": "escape.png", "url": "https://x.example/a.png" },
                { "id": "traversal", "filename": "../secret.png", "url": "https://x.example/a.png" },
                { "id": "slash", "filename": "sub/dir.png", "url": "https://x.example/a.png" },
                { "id": "bad-url", "filename": "bad-url.png", "url": "javascript:alert(1)" },
                { "id": "not-png", "filename": "photo.jpg", "url": "https://x.example/a.jpg" },
                { "id": "night-city", "filename": "duplicate.png", "url": "https://x.example/dup.png" },
                "not-an-object"
              ]
            }
        """.trimIndent()

        val items = WallpaperRepository.parseManifest(json)
        assertEquals(2, items.size)

        val first = items[0]
        assertEquals("night-city", first.id)
        assertEquals("야경", first.title)
        assertEquals("night-city.png", first.filename)
        assertEquals(1234567L, first.sizeBytes)
        assertEquals(WallpaperSource.REMOTE, first.source)
        assertFalse(first.isBuiltIn)

        // url 이 비어 있으면 저장소 raw 기본 경로로 채운다
        val second = items[1]
        assertEquals("no-url", second.id)
        assertEquals("URL 생략", second.title)
        assertEquals("https://raw.githubusercontent.com/Jonghoon88/Car-split/main/wallpapers/no-url.png", second.url)
        assertEquals(100L, second.sizeBytes)
    }

    @Test
    fun manifestParsingRejectsMalformedOrForeignJson() {
        assertTrue(WallpaperRepository.parseManifest(null).isEmpty())
        assertTrue(WallpaperRepository.parseManifest("").isEmpty())
        assertTrue(WallpaperRepository.parseManifest("{not json").isEmpty())
        assertTrue(WallpaperRepository.parseManifest("[]").isEmpty())
        assertTrue(WallpaperRepository.parseManifest("{\"version\":1}").isEmpty())
        assertTrue(WallpaperRepository.parseManifest("{\"wallpapers\":\"oops\"}").isEmpty())
        assertTrue(WallpaperRepository.parseManifest("{\"wallpapers\":[1,2,3]}").isEmpty())
        assertTrue(WallpaperRepository.parseManifest("{\"wallpapers\":[]}").isEmpty())
        // 뒤에 쓰레기가 붙은 JSON 도 거부
        assertTrue(WallpaperRepository.parseManifest("{\"wallpapers\":[]} trailing").isEmpty())

        assertFalse(WallpaperRepository.isValidManifest(null))
        assertFalse(WallpaperRepository.isValidManifest("{not json"))
        assertFalse(WallpaperRepository.isValidManifest("<html>404</html>"))
        assertTrue(WallpaperRepository.isValidManifest("{\"wallpapers\":[]}"))
    }

    @Test
    fun miniJsonHandlesEscapesAndNumbers() {
        val parsed = MiniJson.parse(
            """{"s":"a\"b\\c\/d\n\uD55C\uAE00","i":42,"neg":-7,"d":2.5,"t":true,"f":false,"n":null,"arr":[1,"x"]}"""
        ) as Map<*, *>
        assertEquals("a\"b\\c/d\n한글", parsed["s"])
        assertEquals(42L, parsed["i"])
        assertEquals(-7L, parsed["neg"])
        assertEquals(2.5, parsed["d"])
        assertEquals(true, parsed["t"])
        assertEquals(false, parsed["f"])
        assertNull(parsed["n"])
        assertEquals(listOf(1L, "x"), parsed["arr"])
    }

    // ---------------------------------------------------------------------
    // 중복 제거 · 병합
    // ---------------------------------------------------------------------

    @Test
    fun mergeCatalogPrefersBuiltInById() {
        val builtIns = WallpaperRepository.builtInItems()
        val remote = listOf(
            // 내장과 같은 id → 내장이 이긴다
            WallpaperItem(
                id = "seal-and-ray-night",
                title = "원격이 덮어쓰려는 중복",
                subtitle = "",
                filename = "byd-seal-and-ray-pickle-fhd-1920x1080.png",
                url = "https://example.com/dup.png",
                sizeBytes = 1L,
                resolution = "1920x1080",
                source = WallpaperSource.REMOTE
            ),
            WallpaperItem(
                id = "new-sunset",
                title = "노을",
                subtitle = "원격 신규",
                filename = "new-sunset.png",
                url = "https://example.com/new-sunset.png",
                sizeBytes = 500L,
                resolution = "1920x1080",
                source = WallpaperSource.REMOTE
            ),
            // 원격 중복 id → 먼저 나온 항목 유지
            WallpaperItem(
                id = "new-sunset",
                title = "다른 노을",
                subtitle = "",
                filename = "new-sunset-2.png",
                url = "https://example.com/new-sunset-2.png",
                sizeBytes = 600L,
                resolution = "1920x1080",
                source = WallpaperSource.REMOTE
            ),
            // 잘못된 파일명 → 버림
            WallpaperItem(
                id = "bad-file",
                title = "경로 탐색",
                subtitle = "",
                filename = "../evil.png",
                url = "https://example.com/evil.png",
                sizeBytes = 1L,
                resolution = "",
                source = WallpaperSource.REMOTE
            )
        )

        val merged = WallpaperRepository.mergeCatalog(builtIns, remote)
        assertEquals(listOf("seal-and-ray-night", "seal-white-night", "new-sunset"), merged.map { it.id })
        assertEquals("BYD 씰 & 레이 (야경 피클)", merged[0].title)
        assertEquals(WallpaperSource.BUILT_IN, merged[0].source)
        assertEquals("노을", merged[2].title)
        assertEquals(WallpaperSource.REMOTE, merged[2].source)

        // 내장만 있고 원격은 전부 중복이면 원격 전용 항목 0개
        val mergedOnlyDup = WallpaperRepository.mergeCatalog(builtIns, remote.take(1))
        assertEquals(2, mergedOnlyDup.size)
        assertTrue(mergedOnlyDup.all { it.isBuiltIn })
    }

    // ---------------------------------------------------------------------
    // 파일명 검증 · PNG 매직 바이트
    // ---------------------------------------------------------------------

    @Test
    fun sanitizeFilenameBlocksTraversalAndBadExtensions() {
        assertEquals("byd-seal-and-ray-pickle-fhd-1920x1080.png", WallpaperRepository.sanitizeFilename("  byd-seal-and-ray-pickle-fhd-1920x1080.png  "))
        assertEquals("a_b-1.PNG", WallpaperRepository.sanitizeFilename("a_b-1.PNG"))
        assertEquals("x.png", WallpaperRepository.sanitizeFilename("x.png"))

        assertNull(WallpaperRepository.sanitizeFilename("../secret.png"))
        assertNull(WallpaperRepository.sanitizeFilename("..\\secret.png"))
        assertNull(WallpaperRepository.sanitizeFilename("sub/dir.png"))
        assertNull(WallpaperRepository.sanitizeFilename("/etc/passwd.png"))
        assertNull(WallpaperRepository.sanitizeFilename("..%2fsecret.png"))
        assertNull(WallpaperRepository.sanitizeFilename(".hidden.png"))
        assertNull(WallpaperRepository.sanitizeFilename("photo.jpg"))
        assertNull(WallpaperRepository.sanitizeFilename("photo.png.exe"))
        assertNull(WallpaperRepository.sanitizeFilename(".png"))
        assertNull(WallpaperRepository.sanitizeFilename(""))
        assertNull(WallpaperRepository.sanitizeFilename("   "))
        assertNull(WallpaperRepository.sanitizeFilename(null))
        assertNull(WallpaperRepository.sanitizeFilename("a b.png"))
        assertNull(WallpaperRepository.sanitizeFilename("한글.png"))
        assertNull(WallpaperRepository.sanitizeFilename("bad\u0000name.png"))
        assertNull(WallpaperRepository.sanitizeFilename("a".repeat(120) + ".png"))

        assertEquals("night-1", WallpaperRepository.sanitizeId("night-1"))
        assertNull(WallpaperRepository.sanitizeId("../x"))
        assertNull(WallpaperRepository.sanitizeId(""))
        assertNull(WallpaperRepository.sanitizeId(null))
    }

    @Test
    fun safeChildFileStaysInsideDirectory() {
        val dir = Files.createTempDirectory("wallpaper-cache-test").toFile()
        val ok = WallpaperRepository.safeChildFile(dir, "night.png")
        assertNotNull(ok)
        assertEquals(File(dir.canonicalFile, "night.png"), ok)
        assertNull(WallpaperRepository.safeChildFile(dir, "../outside.png"))
        assertNull(WallpaperRepository.safeChildFile(dir, "sub/night.png"))
        assertNull(WallpaperRepository.safeChildFile(dir, "/data/data/secret.png"))
        assertNull(WallpaperRepository.safeChildFile(dir, null))
    }

    @Test
    fun pngMagicByteCheckAndFileValidation() {
        assertTrue(WallpaperRepository.hasPngMagic(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)))
        assertTrue(WallpaperRepository.hasPngMagic(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)))
        assertFalse(WallpaperRepository.hasPngMagic(byteArrayOf(0x89.toByte(), 0x50, 0x4E)))
        assertFalse(WallpaperRepository.hasPngMagic(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())))
        assertFalse(WallpaperRepository.hasPngMagic(byteArrayOf(0x3C, 0x68, 0x74, 0x6D))) // "<htm"
        assertFalse(WallpaperRepository.hasPngMagic(ByteArray(0)))
        assertFalse(WallpaperRepository.hasPngMagic(null))

        val dir = Files.createTempDirectory("wallpaper-validate-test").toFile()
        val good = File(dir, "good.png")
        good.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3))
        assertTrue(WallpaperRepository.isPngFile(good))
        WallpaperRepository.validateDownloadedFile(good) // 예외 없음

        val html = File(dir, "404.png").apply { writeText("<html>404 Not Found</html>") }
        assertFalse(WallpaperRepository.isPngFile(html))
        var threw = false
        try {
            WallpaperRepository.validateDownloadedFile(html)
        } catch (e: WallpaperRepository.WallpaperException) {
            threw = true
            assertTrue(e.userMessage.contains("PNG"))
        }
        assertTrue("PNG가 아닌 파일은 거부해야 합니다", threw)

        val empty = File(dir, "empty.png").apply { writeBytes(ByteArray(0)) }
        assertFalse(WallpaperRepository.isPngFile(empty))
        threw = false
        try {
            WallpaperRepository.validateDownloadedFile(empty)
        } catch (e: WallpaperRepository.WallpaperException) {
            threw = true
        }
        assertTrue(threw)
        assertTrue(!WallpaperRepository.isPngFile(File(dir, "missing.png")))
        assertTrue(!WallpaperRepository.isPngFile(null))
    }

    // ---------------------------------------------------------------------
    // 필터 · 안내 카드 개수 규칙
    // ---------------------------------------------------------------------

    private fun remoteItem(id: String, title: String) = WallpaperItem(
        id = id,
        title = title,
        subtitle = "원격",
        filename = "$id.png",
        url = "https://raw.githubusercontent.com/Jonghoon88/Car-split/main/wallpapers/$id.png",
        sizeBytes = 1000L,
        resolution = "1920x1080",
        source = WallpaperSource.REMOTE
    )

    @Test
    fun filterAndPlaceholderCountsMatchPreview() {
        val builtIns = WallpaperRepository.builtInItems()

        // 원격 전용 항목이 없을 때: 전체 3 (내장 2 + 안내 카드 1), 내장 2, GitHub 원격 1
        assertEquals(3, WallpaperRepository.countFor(builtIns, WallpaperFilter.ALL))
        assertEquals(2, WallpaperRepository.countFor(builtIns, WallpaperFilter.BUILT_IN))
        assertEquals(1, WallpaperRepository.countFor(builtIns, WallpaperFilter.REMOTE))

        val allShown = WallpaperRepository.displayItems(builtIns, WallpaperFilter.ALL)
        assertEquals(3, allShown.size)
        assertTrue(allShown[0].isBuiltIn)
        assertTrue(allShown[1].isBuiltIn)
        assertTrue(allShown[2].isPlaceholder)
        assertEquals(WallpaperRepository.PLACEHOLDER_ID, allShown[2].id)
        assertEquals(WallpaperRepository.PLACEHOLDER_TITLE, allShown[2].title)
        assertEquals(WallpaperRepository.PLACEHOLDER_SUBTITLE, allShown[2].subtitle)
        assertEquals(WallpaperRepository.PLACEHOLDER_META, allShown[2].metaLineText())

        val builtInShown = WallpaperRepository.displayItems(builtIns, WallpaperFilter.BUILT_IN)
        assertEquals(2, builtInShown.size)
        assertTrue(builtInShown.none { it.isPlaceholder })

        val remoteShown = WallpaperRepository.displayItems(builtIns, WallpaperFilter.REMOTE)
        assertEquals(1, remoteShown.size)
        assertTrue(remoteShown[0].isPlaceholder)

        // 원격 신규 항목이 생기면: 전체 3 (내장 2 + 원격 1), 안내 카드 없음
        val merged = WallpaperRepository.mergeCatalog(builtIns, listOf(remoteItem("new-sunset", "노을")))
        assertEquals(3, WallpaperRepository.countFor(merged, WallpaperFilter.ALL))
        assertEquals(2, WallpaperRepository.countFor(merged, WallpaperFilter.BUILT_IN))
        assertEquals(1, WallpaperRepository.countFor(merged, WallpaperFilter.REMOTE))
        val allWithRemote = WallpaperRepository.displayItems(merged, WallpaperFilter.ALL)
        assertEquals(3, allWithRemote.size)
        assertTrue(allWithRemote.none { it.isPlaceholder })
        assertEquals("new-sunset", allWithRemote[2].id)
        val remoteOnly = WallpaperRepository.displayItems(merged, WallpaperFilter.REMOTE)
        assertEquals(listOf("new-sunset"), remoteOnly.map { it.id })

        // 원격이 2개면 전체 4, 원격 2
        val merged2 = WallpaperRepository.mergeCatalog(
            builtIns, listOf(remoteItem("new-sunset", "노을"), remoteItem("night-city", "야경"))
        )
        assertEquals(4, WallpaperRepository.countFor(merged2, WallpaperFilter.ALL))
        assertEquals(2, WallpaperRepository.countFor(merged2, WallpaperFilter.REMOTE))
        assertEquals(2, WallpaperRepository.filterItems(merged2, WallpaperFilter.REMOTE).size)
        assertEquals(2, WallpaperRepository.filterItems(merged2, WallpaperFilter.BUILT_IN).size)
    }

    private fun WallpaperItem.metaLineText(): String = WallpaperRepository.metaLine(this)

    // ---------------------------------------------------------------------
    // inSampleSize · 문구
    // ---------------------------------------------------------------------

    @Test
    fun computeInSampleSizeAvoidsOom() {
        assertEquals(1, WallpaperRepository.computeInSampleSize(1920, 1080, 1920, 1080))
        assertEquals(2, WallpaperRepository.computeInSampleSize(1920, 1080, 640, 360))
        assertEquals(1, WallpaperRepository.computeInSampleSize(320, 180, 640, 360))
        assertEquals(4, WallpaperRepository.computeInSampleSize(3840, 2160, 640, 360))
        assertEquals(8, WallpaperRepository.computeInSampleSize(7680, 4320, 640, 360))
        // 비정상 값은 1
        assertEquals(1, WallpaperRepository.computeInSampleSize(0, 1080, 640, 360))
        assertEquals(1, WallpaperRepository.computeInSampleSize(1920, 1080, 0, 0))
    }

    @Test
    fun formatSizeMetaLineAndLastChecked() {
        assertEquals("2.4 MB", WallpaperRepository.formatSize(2553967L))
        assertEquals("2.4 MB", WallpaperRepository.formatSize(2549916L))
        assertEquals("1.0 MB", WallpaperRepository.formatSize(1024L * 1024L))
        assertEquals("512 KB", WallpaperRepository.formatSize(512L * 1024L))
        assertEquals("100 B", WallpaperRepository.formatSize(100L))
        assertEquals("크기 미상", WallpaperRepository.formatSize(0L))

        val builtIn = WallpaperRepository.builtInItems()[0]
        assertEquals("2.4 MB · 오프라인 즉시 사용 가능", WallpaperRepository.metaLine(builtIn))
        val remote = remoteItem("new-sunset", "노을").copy(sizeBytes = 2553967L)
        assertEquals("2.4 MB · GitHub에서 내려받아 캐시 저장", WallpaperRepository.metaLine(remote, cached = false))
        assertEquals("2.4 MB · 오프라인 캐시됨", WallpaperRepository.metaLine(remote, cached = true))
        assertEquals(WallpaperRepository.PLACEHOLDER_META, WallpaperRepository.metaLine(WallpaperRepository.placeholderItem()))

        val now = 1_800_000_000_000L
        assertEquals("아직 없음", WallpaperRepository.formatLastChecked(0L, now))
        assertEquals("방금 전", WallpaperRepository.formatLastChecked(now - 20_000L, now))
        assertEquals("방금 전", WallpaperRepository.formatLastChecked(now + 5_000L, now))
        assertEquals("5분 전", WallpaperRepository.formatLastChecked(now - 5 * 60_000L, now))
        assertEquals("2시간 전", WallpaperRepository.formatLastChecked(now - 2 * 3_600_000L, now))
        assertEquals("3일 전", WallpaperRepository.formatLastChecked(now - 3 * 86_400_000L, now))
    }
}
