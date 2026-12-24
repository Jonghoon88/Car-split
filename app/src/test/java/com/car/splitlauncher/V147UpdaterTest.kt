package com.car.splitlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.4.7 — GitHub Releases 기반 앱 내 업데이트 순수 로직 단위 테스트.
 * - 태그/버전 비교 (`v1.4.6` vs `v1.4.7`, `1.4.10` vs `1.4.9`)
 * - 릴리스 본문 SHA-256 추출 정규식·해시 대조
 * - APK 에셋 선택·다운로드 URL 선택·HTTP 오류 안내 문구
 */
class V147UpdaterTest {

    private val hashA = "a".repeat(64)
    private val hashB = "c951c33bc5ca5341ea114229b43b4adbfebbc73c681aec475b77c4c9130da877"

    // ---------------------------------------------------------------------
    // 버전 비교
    // ---------------------------------------------------------------------

    @Test
    fun versionComparisonHandlesPatchAndMultiDigitParts() {
        assertEquals(AppUpdater.Version(1, 4, 6), AppUpdater.Version.parse("v1.4.6"))
        assertEquals(AppUpdater.Version(1, 4, 7), AppUpdater.Version.parse("1.4.7"))
        assertEquals(AppUpdater.Version(1, 4, 10), AppUpdater.Version.parse("v1.4.10"))
        assertEquals(AppUpdater.Version(2, 0, 0), AppUpdater.Version.parse("v2.0"))
        assertEquals(AppUpdater.Version(1, 4, 7), AppUpdater.Version.parse("v1.4.7-rc1"))
        assertNull(AppUpdater.Version.parse("release"))
        assertNull(AppUpdater.Version.parse(""))
        assertNull(AppUpdater.Version.parse(null))

        assertTrue(AppUpdater.isNewer("v1.4.7", "1.4.6"))
        assertFalse(AppUpdater.isNewer("v1.4.6", "1.4.6"))
        assertFalse(AppUpdater.isNewer("v1.4.5", "1.4.6"))
        // 숫자 비교(문자열 비교가 아님): 1.4.10 > 1.4.9
        assertTrue(AppUpdater.isNewer("v1.4.10", "1.4.9"))
        assertFalse(AppUpdater.isNewer("v1.4.9", "1.4.10"))
        assertTrue(AppUpdater.isNewer("1.5.0", "1.4.99"))
        assertTrue(AppUpdater.isNewer("v2.0.0", "v1.9.9"))
        assertFalse(AppUpdater.isNewer("잘못된 태그", "1.4.7"))
        assertFalse(AppUpdater.isNewer("v1.4.8", "unknown"))
    }

    @Test
    fun versionToStringAndOrdering() {
        val ordered = listOf("v1.4.9", "1.4.10", "v1.4.6", "v1.5.0", "v1.4.7")
            .mapNotNull { AppUpdater.Version.parse(it) }
            .sorted()
            .map { it.toString() }
        assertEquals(listOf("1.4.6", "1.4.7", "1.4.9", "1.4.10", "1.5.0"), ordered)
    }

    // ---------------------------------------------------------------------
    // SHA-256 추출·검증
    // ---------------------------------------------------------------------

    @Test
    fun sha256RegexExtractsHashFromReleaseBodyFormats() {
        assertEquals(hashB, AppUpdater.Sha256.extractFromReleaseBody("...\nSHA-256: $hashB\n..."))
        assertEquals(hashB, AppUpdater.Sha256.extractFromReleaseBody("SHA-256:${hashB}"))
        assertEquals(hashB, AppUpdater.Sha256.extractFromReleaseBody("SHA256 : $hashB"))
        // markdown 강조·백틱 허용
        assertEquals(hashB, AppUpdater.Sha256.extractFromReleaseBody("**SHA-256**: `$hashB`"))
        assertEquals(hashB, AppUpdater.Sha256.extractFromReleaseBody("sha-256 = $hashB"))
        // 대문자 hex는 소문자로 정규화
        assertEquals(hashA, AppUpdater.Sha256.extractFromReleaseBody("SHA-256: ${"A".repeat(64)}"))
        // 본문 앞쪽의 debug 인증서 지문(콜론 없음)은 APK 해시로 오인하지 않는다
        val bodyWithCert = "기존 debug 인증서(SHA-256 `${"0".repeat(64)}`)로 서명\n\nSHA-256: $hashB"
        assertEquals(hashB, AppUpdater.Sha256.extractFromReleaseBody(bodyWithCert))
        // 해시가 없거나 64자리가 아니면 null
        assertNull(AppUpdater.Sha256.extractFromReleaseBody("SHA-256: ${"a".repeat(63)}"))
        assertNull(AppUpdater.Sha256.extractFromReleaseBody("SHA-256: ${"g".repeat(64)}"))
        assertNull(AppUpdater.Sha256.extractFromReleaseBody("릴리스 노트만 있습니다."))
        assertNull(AppUpdater.Sha256.extractFromReleaseBody(null))
        assertNull(AppUpdater.Sha256.extractFromReleaseBody(""))
    }

    @Test
    fun sha256OfBytesMatchesKnownVector() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            AppUpdater.Sha256.ofBytes("abc".toByteArray(Charsets.UTF_8))
        )
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            AppUpdater.Sha256.ofBytes(ByteArray(0))
        )
    }

    @Test
    fun verifyResultClassifiesMatchMismatchAndMissingHash() {
        val ok = AppUpdater.verify(hashB, hashB.uppercase())
        assertTrue(ok is AppUpdater.VerifyResult.Verified)
        assertEquals(hashB, (ok as AppUpdater.VerifyResult.Verified).sha256)

        val bad = AppUpdater.verify(hashB, hashA)
        assertTrue(bad is AppUpdater.VerifyResult.Mismatch)
        assertEquals(hashB, (bad as AppUpdater.VerifyResult.Mismatch).expected)
        assertEquals(hashA, bad.actual)

        assertEquals(AppUpdater.VerifyResult.MissingHash, AppUpdater.verify(null, hashA))
        assertEquals(AppUpdater.VerifyResult.MissingHash, AppUpdater.verify("  ", hashA))
    }

    // ---------------------------------------------------------------------
    // 에셋 선택·URL·HTTP 안내
    // ---------------------------------------------------------------------

    @Test
    fun pickApkAssetPrefersCarSplitApk() {
        val assets = listOf(
            AppUpdater.Asset("notes.txt", "u1", "b1", 10),
            AppUpdater.Asset("CarSplit-v1.4.7-dark.apk", "https://api/assets/1", "https://github/dl/1", 6_200_000),
            AppUpdater.Asset("other.apk", "https://api/assets/2", "https://github/dl/2", 100)
        )
        assertEquals("CarSplit-v1.4.7-dark.apk", AppUpdater.pickApkAsset(assets)?.name)
        // CarSplit 이름이 없으면 첫 .apk
        assertEquals("other.apk", AppUpdater.pickApkAsset(listOf(assets[0], assets[2]))?.name)
        assertNull(AppUpdater.pickApkAsset(listOf(assets[0])))
        assertNull(AppUpdater.pickApkAsset(emptyList()))

        val apk = assets[1]
        // 토큰이 있으면(PRIVATE 포함) API 에셋 엔드포인트, 없으면(PUBLIC) 브라우저 다운로드 URL
        assertEquals("https://api/assets/1", AppUpdater.downloadUrlFor(apk, hasToken = true))
        assertEquals("https://github/dl/1", AppUpdater.downloadUrlFor(apk, hasToken = false))
    }

    @Test
    fun httpErrorMessagesGuidePrivateRepoAndToken() {
        assertNull(AppUpdater.userMessageForHttp(200, tokenProvided = false))
        assertEquals(AppUpdater.PRIVATE_NEEDS_TOKEN_MESSAGE, AppUpdater.userMessageForHttp(404, tokenProvided = false))
        assertEquals(AppUpdater.PRIVATE_NEEDS_TOKEN_MESSAGE, AppUpdater.userMessageForHttp(404, tokenProvided = true))
        assertEquals(AppUpdater.PRIVATE_NEEDS_TOKEN_MESSAGE, AppUpdater.userMessageForHttp(401, tokenProvided = false))
        assertEquals(AppUpdater.INVALID_TOKEN_MESSAGE, AppUpdater.userMessageForHttp(401, tokenProvided = true))
        assertEquals(AppUpdater.INVALID_TOKEN_MESSAGE, AppUpdater.userMessageForHttp(403, tokenProvided = true))
        assertTrue(AppUpdater.userMessageForHttp(500, tokenProvided = false)!!.contains("500"))
        // 안내 문구가 요구 문장을 그대로 담는다
        assertEquals(
            "저장소가 비공개이거나 토큰이 필요합니다. 설정에서 토큰을 입력하거나 저장소를 공개로 전환해 주세요.",
            AppUpdater.PRIVATE_NEEDS_TOKEN_MESSAGE
        )
        assertEquals("https://api.github.com/repos/Jonghoon88/Car-split/releases/latest", AppUpdater.LATEST_RELEASE_API)
        assertEquals("application/vnd.android.package-archive", AppUpdater.APK_MIME)
    }
}
