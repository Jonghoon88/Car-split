package com.car.splitlauncher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/**
 * v1.4.7 — GitHub Releases 기반 앱 내 업데이트.
 *
 * 흐름: `releases/latest` 조회 → `tag_name` 버전 비교 → `.apk` 에셋을 `filesDir/updates/`로
 * 스트리밍 다운로드 → 릴리스 본문의 `SHA-256: <64 hex>`와 다운로드 파일 해시 대조 →
 * 통과하면 FileProvider URI로 시스템 설치 화면(`ACTION_VIEW`, `application/vnd.android.package-archive`) 열기.
 *
 * - 저장소가 PUBLIC이면 토큰 없이 조회·다운로드된다.
 * - 저장소가 PRIVATE이면 사용자가 저장한 Fine-grained PAT(Contents: Read)를 `Authorization: Bearer`로 붙인다.
 *   (비공개 + 토큰 없음 → GitHub API가 404를 주므로 친절한 안내 문구로 바꾼다.)
 */
object AppUpdater {
    const val OWNER = "Jonghoon88"
    const val REPO = "Car-split"
    const val LATEST_RELEASE_API = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"
    const val USER_AGENT = "CarSplit-Updater"
    const val UPDATES_DIR = "updates"
    const val FILE_PROVIDER_SUFFIX = ".fileprovider"
    const val APK_MIME = "application/vnd.android.package-archive"

    const val PRIVATE_NEEDS_TOKEN_MESSAGE =
        "저장소가 비공개이거나 토큰이 필요합니다. 설정에서 토큰을 입력하거나 저장소를 공개로 전환해 주세요."
    const val INVALID_TOKEN_MESSAGE =
        "GitHub 토큰이 올바르지 않거나 권한(Contents: Read)이 부족합니다."
    const val MISSING_HASH_MESSAGE =
        "릴리스에 SHA-256 정보가 없어 설치를 진행할 수 없습니다."
    const val HASH_MISMATCH_MESSAGE =
        "다운로드한 파일의 SHA-256이 릴리스와 일치하지 않아 설치를 중단했습니다."

    /** 업데이트 확인/다운로드/설치 흐름에서 사용자에게 그대로 보여 줄 수 있는 오류. */
    class UpdaterException(val userMessage: String, val technical: String? = null) :
        Exception(technical ?: userMessage)

    // ---------------------------------------------------------------------
    // 버전 비교 (순수 로직)
    // ---------------------------------------------------------------------

    data class Version(val major: Int, val minor: Int, val patch: Int) : Comparable<Version> {
        override fun compareTo(other: Version): Int {
            if (major != other.major) return major - other.major
            if (minor != other.minor) return minor - other.minor
            return patch - other.patch
        }

        override fun toString(): String = "$major.$minor.$patch"

        companion object {
            private val LEADING = Regex("^(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?")

            /** "v1.4.7", "1.4.10", "v1.4.7-rc1", "1.4" → Version. 숫자로 시작하지 않으면 null. */
            fun parse(raw: String?): Version? {
                val s = raw?.trim()?.trimStart('v', 'V') ?: return null
                val m = LEADING.find(s) ?: return null
                val major = m.groupValues[1].toIntOrNull() ?: return null
                val minor = m.groupValues[2].toIntOrNull() ?: 0
                val patch = m.groupValues[3].toIntOrNull() ?: 0
                return Version(major, minor, patch)
            }
        }
    }

    /** 릴리스 태그가 현재 앱 버전보다 새 버전인지. */
    fun isNewer(remoteTag: String?, currentVersionName: String?): Boolean {
        val remote = Version.parse(remoteTag) ?: return false
        val current = Version.parse(currentVersionName) ?: return false
        return remote > current
    }

    // ---------------------------------------------------------------------
    // SHA-256 (순수 로직 + 파일 스트리밍 해시)
    // ---------------------------------------------------------------------

    object Sha256 {
        /**
         * 릴리스 본문에서 `SHA-256: <64 hex>` 추출 (markdown 강조·백틱·`=` 구분자 허용). 없으면 null.
         * 구분자 `:`/`：`/`=`를 반드시 요구해, 본문에 "debug 인증서(SHA-256 `039c…`)" 처럼
         * 콜론 없이 적힌 다른 지문을 APK 해시로 잘못 읽지 않는다.
         */
        private val BODY_REGEX = Regex("""(?i)SHA-?256[\s*`_]*[:：=]\s*`?([0-9a-f]{64})""")

        fun extractFromReleaseBody(body: String?): String? {
            if (body.isNullOrBlank()) return null
            return BODY_REGEX.find(body)?.groupValues?.get(1)?.lowercase(Locale.US)
        }

        fun ofBytes(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        fun ofFile(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }

    sealed class VerifyResult {
        data class Verified(val sha256: String) : VerifyResult()
        data class Mismatch(val expected: String, val actual: String) : VerifyResult()
        object MissingHash : VerifyResult()
    }

    /** 릴리스 본문 해시(없으면 null)와 내려받은 파일 해시를 대조한다. */
    fun verify(expectedSha256: String?, actualSha256: String): VerifyResult {
        val exp = expectedSha256?.trim()?.lowercase(Locale.US).orEmpty()
        if (exp.isEmpty()) return VerifyResult.MissingHash
        val act = actualSha256.trim().lowercase(Locale.US)
        return if (exp == act) VerifyResult.Verified(act) else VerifyResult.Mismatch(exp, act)
    }

    // ---------------------------------------------------------------------
    // 릴리스/에셋 모델
    // ---------------------------------------------------------------------

    data class Asset(
        val name: String,
        val apiUrl: String,
        val browserUrl: String,
        val size: Long
    )

    data class ReleaseInfo(
        val tagName: String,
        val title: String,
        val body: String,
        val asset: Asset
    ) {
        val sha256: String? get() = Sha256.extractFromReleaseBody(body)
    }

    /** 릴리스 에셋 중 설치할 APK 선택: 이름에 CarSplit이 들어간 .apk 우선, 없으면 첫 .apk. */
    fun pickApkAsset(assets: List<Asset>): Asset? =
        assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) && it.name.contains("CarSplit", ignoreCase = true) }
            ?: assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }

    /**
     * 다운로드 URL 선택.
     * - 토큰이 있으면(PUBLIC/PRIVATE 모두) API 에셋 엔드포인트(`asset.url`) + `Accept: application/octet-stream`.
     * - 토큰이 없으면(PUBLIC 전용) `browser_download_url`.
     */
    fun downloadUrlFor(asset: Asset, hasToken: Boolean): String =
        if (hasToken && asset.apiUrl.isNotBlank()) asset.apiUrl else asset.browserUrl

    /** HTTP 오류 코드를 사용자 안내 문구로 바꾼다. 성공(2xx)이면 null. */
    fun userMessageForHttp(code: Int, tokenProvided: Boolean): String? = when {
        code in 200..299 -> null
        // 비공개 저장소는 인증 없이 조회하면 GitHub이 404로 숨긴다
        code == 404 || code == 410 -> PRIVATE_NEEDS_TOKEN_MESSAGE
        code == 401 || code == 403 ->
            if (tokenProvided) INVALID_TOKEN_MESSAGE else PRIVATE_NEEDS_TOKEN_MESSAGE
        else -> "업데이트 정보를 가져오지 못했습니다 (HTTP $code)."
    }

    // ---------------------------------------------------------------------
    // 네트워크: 최신 릴리스 조회
    // ---------------------------------------------------------------------

    fun fetchLatestRelease(token: String?): ReleaseInfo {
        val trimmed = token?.trim().orEmpty()
        val hasToken = trimmed.isNotEmpty()
        val conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", USER_AGENT)
            if (hasToken) setRequestProperty("Authorization", "Bearer $trimmed")
        }
        try {
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            userMessageForHttp(code, hasToken)?.let { message ->
                throw UpdaterException(message, "HTTP $code: ${text.take(200)}")
            }
            val json = JSONObject(text)
            val tag = json.optString("tag_name").trim()
            if (tag.isEmpty()) throw UpdaterException("릴리스 정보에 버전 태그가 없습니다.")
            val assets = mutableListOf<Asset>()
            val arr = json.optJSONArray("assets")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val a = arr.optJSONObject(i) ?: continue
                    assets.add(
                        Asset(
                            name = a.optString("name"),
                            apiUrl = a.optString("url"),
                            browserUrl = a.optString("browser_download_url"),
                            size = a.optLong("size")
                        )
                    )
                }
            }
            val apk = pickApkAsset(assets) ?: throw UpdaterException("릴리스에 APK 파일이 없습니다.")
            return ReleaseInfo(
                tagName = tag,
                title = json.optString("name"),
                body = json.optString("body"),
                asset = apk
            )
        } catch (e: UpdaterException) {
            throw e
        } catch (e: Exception) {
            throw UpdaterException("업데이트 정보를 확인하지 못했습니다. 네트워크 연결을 확인해 주세요.", e.toString())
        } finally {
            conn.disconnect()
        }
    }

    // ---------------------------------------------------------------------
    // 네트워크: APK 스트리밍 다운로드
    // ---------------------------------------------------------------------

    /**
     * 릴리스 APK를 `filesDir/updates/<assetName>`으로 스트리밍 다운로드한다.
     * `.part` 파일에 받은 뒤 완료되면 이름을 바꾼다. 실패 시 `.part`를 지운다.
     */
    fun downloadApk(
        context: Context,
        release: ReleaseInfo,
        token: String?,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): File {
        val dir = File(context.filesDir, UPDATES_DIR)
        if (!dir.exists()) dir.mkdirs()
        val safeName = release.asset.name
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifEmpty { "CarSplit-update.apk" }
        val target = File(dir, safeName)
        val part = File(dir, "$safeName.part")

        val trimmed = token?.trim().orEmpty()
        val hasToken = trimmed.isNotEmpty()
        val url = downloadUrlFor(release.asset, hasToken)
        val isApiAsset = hasToken && release.asset.apiUrl.isNotBlank() && url == release.asset.apiUrl

        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15_000
            readTimeout = 30_000
            requestMethod = "GET"
            setRequestProperty("User-Agent", USER_AGENT)
            if (hasToken) setRequestProperty("Authorization", "Bearer $trimmed")
            // PRIVATE API 에셋 엔드포인트는 application/octet-stream을 받아야 실제 파일이 온다
            setRequestProperty("Accept", if (isApiAsset) "application/octet-stream" else "application/octet-stream, */*")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw UpdaterException(
                    userMessageForHttp(code, hasToken) ?: "APK를 다운로드하지 못했습니다 (HTTP $code).",
                    "download HTTP $code ($url)"
                )
            }
            val contentLength = conn.contentLengthLong
            val total = if (contentLength > 0) contentLength else release.asset.size
            conn.inputStream.use { input ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                }
            }
            if (part.length() <= 0L) throw UpdaterException("다운로드한 파일이 비어 있습니다.")
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            return target
        } catch (e: UpdaterException) {
            part.delete()
            throw e
        } catch (e: Exception) {
            part.delete()
            throw UpdaterException(
                "APK 다운로드 중 오류가 발생했습니다. 네트워크 연결을 확인해 주세요.",
                e.toString()
            )
        } finally {
            conn.disconnect()
        }
    }

    // ---------------------------------------------------------------------
    // 설치 화면 열기 (FileProvider)
    // ---------------------------------------------------------------------

    sealed class InstallResult {
        object InstallerOpened : InstallResult()
        object NeedUnknownSourcesPermission : InstallResult()
        data class Failed(val reason: String) : InstallResult()
    }

    fun canInstallPackages(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun unknownSourcesSettingsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** FileProvider URI + `application/vnd.android.package-archive` + 읽기 권한 임시 부여. */
    fun installIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            context.packageName + FILE_PROVIDER_SUFFIX,
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * 검증을 마친 APK를 시스템 설치 화면으로 연다.
     * `알 수 없는 앱 설치` 권한이 없으면 허용 설정 화면으로 보내고 NeedUnknownSourcesPermission을 돌려준다.
     */
    fun installApk(context: Context, apkFile: File): InstallResult {
        return try {
            if (!canInstallPackages(context)) {
                context.startActivity(unknownSourcesSettingsIntent(context))
                InstallResult.NeedUnknownSourcesPermission
            } else {
                context.startActivity(installIntent(context, apkFile))
                InstallResult.InstallerOpened
            }
        } catch (e: Exception) {
            InstallResult.Failed(e.toString())
        }
    }
}
