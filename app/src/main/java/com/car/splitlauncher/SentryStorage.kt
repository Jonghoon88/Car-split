package com.car.splitlauncher

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 센트리 클립 1개 정보 */
data class SentryClip(
    val name: String,
    val sizeBytes: Long,
    val modifiedAt: Long,
    val durationMs: Long = 0L,
    val trigger: String = ""
)

/**
 * v1.4.8 — 센트리 클립 저장소 (앱 전용 `filesDir/sentry_clips/`, 순수 java.io).
 *
 * - 파일명 검증으로 경로 탐색(`../`, `/`, `\`)을 차단한다 (`/api/clips/<name>` 보호).
 * - 용량 상한 초과 시 오래된 클립부터 FIFO 로 삭제한다.
 * - 클립 길이/트리거는 `<name>.meta` 사이드카에 저장한다.
 */
class SentryStorage(val dir: File) {

    init {
        try {
            if (!dir.exists()) dir.mkdirs()
        } catch (_: Throwable) {
            // 디렉터리 생성 실패는 호출부의 list/쓰기에서 처리
        }
    }

    fun listClips(): List<SentryClip> {
        val files = dir.listFiles() ?: return emptyList()
        return files.filter { it.isFile && it.name.endsWith(".mp4", ignoreCase = true) && sanitizeName(it.name) != null }
            .map { f ->
                val meta = readMeta(f.name)
                SentryClip(
                    name = f.name,
                    sizeBytes = f.length(),
                    modifiedAt = f.lastModified(),
                    durationMs = meta.first,
                    trigger = meta.second
                )
            }
            .sortedWith(compareByDescending<SentryClip> { it.modifiedAt }.thenByDescending { it.name })
    }

    fun totalBytes(): Long {
        val files = dir.listFiles() ?: return 0L
        return files.filter { it.isFile }.sumOf { it.length() }
    }

    fun clipCount(): Int = (dir.listFiles() ?: emptyArray()).count { it.isFile && it.name.endsWith(".mp4", true) }

    /** 안전한 파일명이면 클립 File, 아니면 null (경로 탐색·디렉터리 탈출 차단) */
    fun clipFile(raw: String?): File? {
        val name = sanitizeName(raw) ?: return null
        val candidate = File(dir, name)
        return try {
            val canonicalDir = dir.canonicalFile
            val canonical = candidate.canonicalFile
            if (canonical.parentFile == canonicalDir) candidate else null
        } catch (_: Throwable) {
            null
        }
    }

    fun delete(raw: String?): Boolean {
        val file = clipFile(raw) ?: return false
        val removed = file.delete()
        if (removed) File(dir, "${file.name}.meta").delete()
        return removed
    }

    fun clearAll(): Int {
        var count = 0
        for (clip in listClips()) {
            if (delete(clip.name)) count++
        }
        return count
    }

    /**
     * 전체 용량이 maxBytes 를 넘지 않도록 오래된 클립부터 삭제한다 (FIFO).
     * @param keepName 지금 녹화 중이라 지우면 안 되는 파일명
     * @return 삭제한 클립 이름 목록
     */
    fun pruneToQuota(maxBytes: Long, keepName: String? = null): List<String> {
        val deleted = mutableListOf<String>()
        if (maxBytes <= 0L) return deleted
        val all = dir.listFiles() ?: return deleted
        var total = all.filter { it.isFile }.sumOf { it.length() }
        if (total <= maxBytes) return deleted
        // 오래된 순: 이름(타임스탬프 포함) 오름차순 → lastModified 오름차순
        val clips = listClips().sortedWith(compareBy<SentryClip> { it.name }.thenBy { it.modifiedAt })
        for (clip in clips) {
            if (total <= maxBytes) break
            if (clip.name == keepName) continue
            val file = File(dir, clip.name)
            val size = file.length()
            val metaFile = File(dir, "${clip.name}.meta")
            val metaSize = if (metaFile.exists()) metaFile.length() else 0L
            if (file.delete()) {
                metaFile.delete()
                total -= (size + metaSize)
                deleted.add(clip.name)
            }
        }
        return deleted
    }

    fun newClipFile(now: Long = System.currentTimeMillis()): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
        var candidate = File(dir, "sentry_$stamp.mp4")
        var suffix = 1
        while (candidate.exists()) {
            candidate = File(dir, "sentry_${stamp}_$suffix.mp4")
            suffix++
        }
        return candidate
    }

    fun writeMeta(name: String, durationMs: Long, trigger: String) {
        val safe = sanitizeName(name) ?: return
        try {
            File(dir, "$safe.meta").writeText("durationMs=$durationMs\ntrigger=$trigger\n", Charsets.UTF_8)
        } catch (_: Throwable) {
            // 메타 기록 실패는 클립 자체에 영향 없음
        }
    }

    private fun readMeta(name: String): Pair<Long, String> {
        val f = File(dir, "$name.meta")
        if (!f.exists()) return 0L to ""
        return try {
            var duration = 0L
            var trigger = ""
            f.readLines(Charsets.UTF_8).forEach { line ->
                if (line.startsWith("durationMs=")) duration = line.substringAfter('=').trim().toLongOrNull() ?: 0L
                if (line.startsWith("trigger=")) trigger = line.substringAfter('=').trim()
            }
            duration to trigger
        } catch (_: Throwable) {
            0L to ""
        }
    }

    /** 스냅샷 JPEG 경로 (listClips 대상 아님) */
    val snapshotFile: File get() = File(dir, SNAPSHOT_NAME)

    fun saveSnapshot(bytes: ByteArray): File? {
        return try {
            val f = snapshotFile
            f.writeBytes(bytes)
            f
        } catch (_: Throwable) {
            null
        }
    }

    fun latestSnapshot(): ByteArray? {
        return try {
            val f = snapshotFile
            if (f.exists() && f.length() > 0) f.readBytes() else null
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        const val CLIPS_DIR = "sentry_clips"
        const val SNAPSHOT_NAME = "latest_snapshot.jpg"
        const val MAX_NAME_LENGTH = 96
        private val SAFE_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,80}\\.(mp4|jpg)$")

        /**
         * `/api/clips/<name>` 등 외부 입력 파일명 검증.
         * 경로 구분자·상위 폴더·숨김 파일·허용 외 확장자를 모두 거부한다.
         */
        fun sanitizeName(raw: String?): String? {
            val s = raw?.trim() ?: return null
            if (s.isEmpty() || s.length > MAX_NAME_LENGTH) return null
            if (s.contains('/') || s.contains('\\') || s.contains("..") || s.contains('\u0000')) return null
            if (s.startsWith(".")) return null
            if (!SAFE_NAME.matches(s)) return null
            return s
        }

        fun formatSize(bytes: Long): String = when {
            bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
            bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
            else -> "$bytes B"
        }

        fun formatDuration(ms: Long): String {
            if (ms <= 0L) return "-"
            val totalSec = ms / 1000L
            val m = totalSec / 60L
            val s = totalSec % 60L
            return if (m > 0) "${m}분 ${s}초" else "${s}초"
        }
    }
}
