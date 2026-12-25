package com.car.splitlauncher

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * v1.4.8 — 센트리 클립 저장소 단위 테스트.
 * - FIFO 용량 상한 삭제
 * - 파일명 검증(경로 탐색 차단)
 * - 목록·메타·삭제·전체 삭제
 */
class V148SentryStorageTest {

    private fun tempStorage(): SentryStorage {
        val dir = Files.createTempDirectory("sentry-storage-test").toFile()
        return SentryStorage(dir)
    }

    private fun writeClip(storage: SentryStorage, name: String, size: Int, modified: Long) {
        val f = File(storage.dir, name)
        f.writeBytes(ByteArray(size) { 1 })
        f.setLastModified(modified)
    }

    // ---------------------------------------------------------------------
    // 파일명 검증 / 경로 탐색 차단
    // ---------------------------------------------------------------------

    @Test
    fun sanitizeNameAcceptsOnlySafeClipNames() {
        assertEquals("sentry_20261225_231500.mp4", SentryStorage.sanitizeName("sentry_20261225_231500.mp4"))
        assertEquals("latest_snapshot.jpg", SentryStorage.sanitizeName("latest_snapshot.jpg"))
        assertEquals("a-b_c.1.mp4", SentryStorage.sanitizeName("  a-b_c.1.mp4  "))

        // 경로 탐색·구분자·숨김 파일·허용 외 확장자 거부
        assertNull(SentryStorage.sanitizeName("../secret.mp4"))
        assertNull(SentryStorage.sanitizeName("..\\secret.mp4"))
        assertNull(SentryStorage.sanitizeName("sub/dir.mp4"))
        assertNull(SentryStorage.sanitizeName("/etc/passwd.mp4"))
        assertNull(SentryStorage.sanitizeName("..%2fsecret.mp4"))
        assertNull(SentryStorage.sanitizeName(".hidden.mp4"))
        assertNull(SentryStorage.sanitizeName("script.sh"))
        assertNull(SentryStorage.sanitizeName("video.mp4.exe"))
        assertNull(SentryStorage.sanitizeName(""))
        assertNull(SentryStorage.sanitizeName("   "))
        assertNull(SentryStorage.sanitizeName(null))
        assertNull(SentryStorage.sanitizeName("a".repeat(120) + ".mp4"))
        assertNull(SentryStorage.sanitizeName("bad\u0000name.mp4"))
    }

    @Test
    fun clipFileRejectsTraversalAndStaysInsideDirectory() {
        val storage = tempStorage()
        writeClip(storage, "sentry_ok.mp4", 10, 1000L)
        // 디렉터리 바깥에 파일을 만들어 두고 탈출 시도
        val outside = File(storage.dir.parentFile, "outside.mp4")
        outside.writeBytes(ByteArray(5))

        val ok = storage.clipFile("sentry_ok.mp4")
        assertNotNull(ok)
        assertEquals(storage.dir.canonicalFile, ok!!.canonicalFile.parentFile)

        assertNull(storage.clipFile("../outside.mp4"))
        assertNull(storage.clipFile(outside.absolutePath))
        assertNull(storage.clipFile("/data/data/com.car.splitlauncher/secret.mp4"))
        assertNull(storage.clipFile("sentry_ok.mp4/../../outside.mp4"))
        assertNull(storage.clipFile(null))
        assertFalse(storage.delete("../outside.mp4"))
        assertTrue(outside.exists())
    }

    // ---------------------------------------------------------------------
    // FIFO 용량 상한 삭제
    // ---------------------------------------------------------------------

    @Test
    fun pruneToQuotaDeletesOldestClipsFirst() {
        val storage = tempStorage()
        // 이름순으로 오래된 클립 5개 × 100 bytes
        val names = listOf(
            "sentry_20261225_000001.mp4",
            "sentry_20261225_000002.mp4",
            "sentry_20261225_000003.mp4",
            "sentry_20261225_000004.mp4",
            "sentry_20261225_000005.mp4"
        )
        names.forEachIndexed { i, n -> writeClip(storage, n, 100, 1000L + i) }
        assertEquals(500L, storage.totalBytes())

        val deleted = storage.pruneToQuota(250L)
        // 250 이하가 될 때까지 오래된 것부터 3개 삭제 → 2개(200) 남음
        assertEquals(names.take(3), deleted)
        val left = storage.listClips().map { it.name }.sorted()
        assertEquals(names.drop(3), left)
        assertEquals(200L, storage.totalBytes())
    }

    @Test
    fun pruneToQuotaKeepsProtectedFileAndDoesNothingUnderQuota() {
        val storage = tempStorage()
        writeClip(storage, "sentry_20261225_000001.mp4", 100, 1000L)
        writeClip(storage, "sentry_20261225_000002.mp4", 100, 2000L)

        // 상한 이하면 삭제 없음
        assertTrue(storage.pruneToQuota(1000L).isEmpty())

        // keepName 으로 보호하면 그 파일은 건너뛰고 나머지에서 삭제
        val deleted = storage.pruneToQuota(150L, keepName = "sentry_20261225_000001.mp4")
        assertEquals(listOf("sentry_20261225_000002.mp4"), deleted)
        assertTrue(storage.clipFile("sentry_20261225_000001.mp4")!!.exists())
        // 0 이하 상한은 아무것도 지우지 않는다
        writeClip(storage, "sentry_20261225_000003.mp4", 100, 3000L)
        assertTrue(storage.pruneToQuota(0L).isEmpty())
    }

    // ---------------------------------------------------------------------
    // 목록 · 메타 · 삭제 · 전체 삭제
    // ---------------------------------------------------------------------

    @Test
    fun listClipsReturnsNewestFirstWithMetaAndDeleteClearsMeta() {
        val storage = tempStorage()
        writeClip(storage, "sentry_20261225_000001.mp4", 100, 1000L)
        writeClip(storage, "sentry_20261225_000002.mp4", 200, 5000L)
        storage.writeMeta("sentry_20261225_000002.mp4", 12_000L, "motion")
        // mp4 가 아닌 파일은 목록에서 제외
        File(storage.dir, "notes.txt").writeText("x")

        val clips = storage.listClips()
        assertEquals(2, clips.size)
        assertEquals("sentry_20261225_000002.mp4", clips[0].name)
        assertEquals(200L, clips[0].sizeBytes)
        assertEquals(12_000L, clips[0].durationMs)
        assertEquals("motion", clips[0].trigger)
        assertEquals("sentry_20261225_000001.mp4", clips[1].name)
        assertEquals(0L, clips[1].durationMs)
        assertEquals(2, storage.clipCount())

        assertTrue(storage.delete("sentry_20261225_000002.mp4"))
        assertFalse(File(storage.dir, "sentry_20261225_000002.mp4.meta").exists())
        assertEquals(1, storage.clipCount())

        assertEquals(1, storage.clearAll())
        assertEquals(0, storage.clipCount())
        assertTrue(storage.listClips().isEmpty())
    }

    @Test
    fun newClipFileIsUniqueAndStampFormatted() {
        val storage = tempStorage()
        val first = storage.newClipFile(1_792_000_000_000L)
        assertTrue(first.name.matches(Regex("sentry_\\d{8}_\\d{6}\\.mp4")))
        first.writeBytes(byteArrayOf(1))
        val second = storage.newClipFile(1_792_000_000_000L)
        assertTrue(second.name != first.name)
        assertNotNull(SentryStorage.sanitizeName(second.name))
    }

    @Test
    fun snapshotSaveAndLatestRoundTrip() {
        val storage = tempStorage()
        assertNull(storage.latestSnapshot())
        storage.saveSnapshot(byteArrayOf(1, 2, 3, 4))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), storage.latestSnapshot())
        // 스냅샷은 클립 목록에 포함되지 않는다
        assertTrue(storage.listClips().isEmpty())
    }

    @Test
    fun formatHelpersAreHumanReadable() {
        assertEquals("100 B", SentryStorage.formatSize(100))
        assertEquals("2 KB", SentryStorage.formatSize(2048))
        assertEquals("1.5 MB", SentryStorage.formatSize(1024L * 1024L * 3 / 2))
        assertEquals("2.00 GB", SentryStorage.formatSize(2L * 1024 * 1024 * 1024))
        assertEquals("12초", SentryStorage.formatDuration(12_000))
        assertEquals("2분 5초", SentryStorage.formatDuration(125_000))
        assertEquals("-", SentryStorage.formatDuration(0))
    }
}
