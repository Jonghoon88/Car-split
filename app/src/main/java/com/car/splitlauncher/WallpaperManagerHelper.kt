package com.car.splitlauncher

import android.app.WallpaperManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

/**
 * v1.4.9 — 배경화면 저장·적용·앨범 열기.
 *
 * - [saveToPictures] : `Pictures/CarSplit/<filename>` 에 PNG 원본을 저장.
 *   Android 10(API 29)+ 은 MediaStore(`RELATIVE_PATH = Pictures/CarSplit`, `IS_PENDING`) 로 저장해
 *   BYD DiLink `앨범` 앱에 즉시 보인다. API 28 이하는 공용 Pictures 폴더 + MediaScanner.
 * - [applyWallpaper] : Pictures 저장 → `WallpaperManager.setBitmap()` 시도.
 *   DiLink 이 막거나 예외가 나면 저장은 유지한 채 [ApplyResult.SavedOnly] 로 돌려주고 앨범 안내를 띄운다.
 * - [openAlbum] : 마지막으로 저장한 사진(content URI)을 갤러리로 열고, 안 되면 기본 갤러리 앱을 연다.
 */
object WallpaperManagerHelper {

    const val PREFS = "car_split_prefs"
    const val KEY_APPLIED_ID = "wallpaper_applied_id"
    const val KEY_LAST_SAVED_URI = "wallpaper_last_saved_uri"
    const val KEY_LAST_CHECKED_MS = "wallpaper_last_checked_ms"
    const val PICTURES_SUBDIR = "CarSplit"
    const val DISPLAY_PATH_PREFIX = "Pictures/CarSplit"
    const val MIME_PNG = "image/png"

    sealed class SaveResult {
        data class Saved(
            val uri: Uri?,
            val displayPath: String,
            val legacy: Boolean = false
        ) : SaveResult()

        data class Failed(val message: String) : SaveResult()
    }

    sealed class ApplyResult {
        data class Applied(val saved: SaveResult.Saved) : ApplyResult()
        data class SavedOnly(val saved: SaveResult.Saved, val reason: String) : ApplyResult()
        data class Failed(val message: String) : ApplyResult()
    }

    // ---------------------------------------------------------------------
    // SharedPreferences (car_split_prefs 공유)
    // ---------------------------------------------------------------------

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun appliedWallpaperId(context: Context): String =
        prefs(context).getString(KEY_APPLIED_ID, "").orEmpty()

    fun lastSavedUri(context: Context): Uri? =
        prefs(context).getString(KEY_LAST_SAVED_URI, null)?.let { runCatching { Uri.parse(it) }.getOrNull() }

    private fun recordSaved(context: Context, uri: Uri?) {
        if (uri != null) prefs(context).edit().putString(KEY_LAST_SAVED_URI, uri.toString()).apply()
    }

    private fun recordApplied(context: Context, id: String, uri: Uri?) {
        val e = prefs(context).edit().putString(KEY_APPLIED_ID, id)
        if (uri != null) e.putString(KEY_LAST_SAVED_URI, uri.toString())
        e.apply()
    }

    fun lastCheckedAt(context: Context): Long = prefs(context).getLong(KEY_LAST_CHECKED_MS, 0L)

    fun setLastCheckedAt(context: Context, ms: Long) {
        prefs(context).edit().putLong(KEY_LAST_CHECKED_MS, ms).apply()
    }

    // ---------------------------------------------------------------------
    // 원본 PNG 스트림 (내장 asset 또는 캐시 파일)
    // ---------------------------------------------------------------------

    fun openSourceStream(context: Context, item: WallpaperItem): InputStream {
        if (item.isBuiltIn) {
            val safe = WallpaperRepository.sanitizeFilename(item.filename)
                ?: throw WallpaperRepository.WallpaperException("파일 이름이 올바르지 않습니다.")
            return try {
                context.assets.open("${WallpaperRepository.ASSETS_DIR}/$safe")
            } catch (e: Exception) {
                throw WallpaperRepository.WallpaperException("내장 배경화면 파일을 열지 못했습니다.", e.toString())
            }
        }
        val file = WallpaperRepository.cachedFile(context, item.filename)
            ?: throw WallpaperRepository.WallpaperException("파일 이름이 올바르지 않습니다.")
        if (!file.isFile || !WallpaperRepository.isPngFile(file)) {
            throw WallpaperRepository.WallpaperException("먼저 『다운로드 후 적용』으로 배경화면을 내려받아 주세요.")
        }
        return file.inputStream()
    }

    /** OOM 방지를 위해 [reqWidth]×[reqHeight] 에 맞는 inSampleSize 로 디코딩 */
    fun decodeBitmap(context: Context, item: WallpaperItem, reqWidth: Int, reqHeight: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openSourceStream(context, item).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw WallpaperRepository.WallpaperException("이미지를 읽을 수 없습니다.")
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = WallpaperRepository.computeInSampleSize(
                bounds.outWidth, bounds.outHeight, reqWidth, reqHeight
            )
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return openSourceStream(context, item).use { BitmapFactory.decodeStream(it, null, opts) }
            ?: throw WallpaperRepository.WallpaperException("이미지를 디코딩하지 못했습니다.")
    }

    // ---------------------------------------------------------------------
    // Pictures/CarSplit 저장
    // ---------------------------------------------------------------------

    fun saveToPictures(context: Context, item: WallpaperItem): SaveResult {
        val safe = WallpaperRepository.sanitizeFilename(item.filename)
            ?: return SaveResult.Failed("파일 이름이 올바르지 않습니다.")
        return try {
            val saved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveMediaStore(context, item, safe)
            } else {
                saveLegacy(context, item, safe)
            }
            recordSaved(context, saved.uri)
            saved
        } catch (e: WallpaperRepository.WallpaperException) {
            SaveResult.Failed(e.userMessage)
        } catch (e: SecurityException) {
            SaveResult.Failed("Pictures 폴더에 저장할 권한이 없습니다.")
        } catch (e: Exception) {
            SaveResult.Failed(e.message ?: "Pictures 폴더에 저장하지 못했습니다.")
        }
    }

    private fun mediaStoreRelativePath(): String =
        "${Environment.DIRECTORY_PICTURES}/$PICTURES_SUBDIR"

    private fun saveMediaStore(context: Context, item: WallpaperItem, safeName: String): SaveResult.Saved {
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val relPath = mediaStoreRelativePath()

        // 같은 이름의 이전 저장본이 있으면 지워 중복 파일을 만들지 않는다
        try {
            val projection = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.RELATIVE_PATH
            )
            val selection = "${MediaStore.MediaColumns.DISPLAY_NAME}=?"
            resolver.query(collection, projection, selection, arrayOf(safeName), null)?.use { c ->
                val idCol = c.getColumnIndex(MediaStore.MediaColumns._ID)
                val relCol = c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                while (c.moveToNext()) {
                    val storedRel = if (relCol >= 0 && !c.isNull(relCol)) c.getString(relCol).orEmpty() else ""
                    if (storedRel.trimEnd('/') == relPath) {
                        val id = if (idCol >= 0) c.getLong(idCol) else continue
                        try {
                            resolver.delete(
                                android.content.ContentUris.withAppendedId(collection, id), null, null
                            )
                        } catch (_: Throwable) {
                            // 지우기 실패해도 새 항목 저장은 계속 시도
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // 조회를 지원하지 않는 기기는 그냥 새로 저장
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, MIME_PNG)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values)
            ?: throw WallpaperRepository.WallpaperException("Pictures/CarSplit에 저장하지 못했습니다.")
        try {
            val out = resolver.openOutputStream(uri)
                ?: throw WallpaperRepository.WallpaperException("저장 스트림을 열지 못했습니다.")
            out.use { os ->
                openSourceStream(context, item).use { input ->
                    input.copyTo(os, 64 * 1024)
                }
            }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        } catch (e: Exception) {
            try {
                resolver.delete(uri, null, null)
            } catch (_: Throwable) {
                // 정리 실패는 무시
            }
            throw e
        }
        return SaveResult.Saved(uri, "$DISPLAY_PATH_PREFIX/$safeName")
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(context: Context, item: WallpaperItem, safeName: String): SaveResult.Saved {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            PICTURES_SUBDIR
        )
        if (!dir.exists() && !dir.mkdirs()) {
            throw WallpaperRepository.WallpaperException("Pictures/CarSplit 폴더를 만들지 못했습니다.")
        }
        val file = WallpaperRepository.safeChildFile(dir, safeName)
            ?: throw WallpaperRepository.WallpaperException("파일 이름이 올바르지 않습니다.")
        openSourceStream(context, item).use { input ->
            FileOutputStream(file).use { out -> input.copyTo(out, 64 * 1024) }
        }
        MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(MIME_PNG), null)
        return SaveResult.Saved(Uri.fromFile(file), "$DISPLAY_PATH_PREFIX/$safeName", legacy = true)
    }

    // ---------------------------------------------------------------------
    // 배경화면 적용
    // ---------------------------------------------------------------------

    /**
     * 1) Pictures/CarSplit 에 저장 → 2) WallpaperManager.setBitmap 시도.
     * 시스템이 거부하거나 예외가 나도 저장 결과는 그대로 돌려준다.
     */
    fun applyWallpaper(context: Context, item: WallpaperItem): ApplyResult {
        val saved = saveToPictures(context, item)
        if (saved is SaveResult.Failed) return ApplyResult.Failed(saved.message)
        val ok = saved as SaveResult.Saved
        var bitmap: Bitmap? = null
        try {
            val dm = context.resources.displayMetrics
            val screenW = if (dm.widthPixels > 0) dm.widthPixels else 1920
            val screenH = if (dm.heightPixels > 0) dm.heightPixels else 1080
            val reqW = minOf(screenW, 1920)
            val reqH = minOf(screenH, 1080)
            bitmap = decodeBitmap(context, item, reqW, reqH)
            val wm = WallpaperManager.getInstance(context)
            wm.setBitmap(bitmap)
            recordApplied(context, item.id, ok.uri)
            return ApplyResult.Applied(ok)
        } catch (e: SecurityException) {
            return ApplyResult.SavedOnly(ok, "배경화면 설정 권한이 거부되었습니다.")
        } catch (e: java.io.IOException) {
            return ApplyResult.SavedOnly(ok, e.message ?: "시스템이 배경화면 적용을 거부했습니다.")
        } catch (e: WallpaperRepository.WallpaperException) {
            return ApplyResult.SavedOnly(ok, e.userMessage)
        } catch (e: OutOfMemoryError) {
            return ApplyResult.SavedOnly(ok, "메모리가 부족해 배경화면을 적용하지 못했습니다.")
        } catch (e: Throwable) {
            return ApplyResult.SavedOnly(ok, e.javaClass.simpleName + (e.message?.let { ": $it" } ?: ""))
        } finally {
            try {
                bitmap?.recycle()
            } catch (_: Throwable) {
                // ignore
            }
        }
    }

    // ---------------------------------------------------------------------
    // 앨범 열기
    // ---------------------------------------------------------------------

    /**
     * 마지막으로 저장한 사진을 갤러리로 열고, 그게 안 되면 기본 갤러리 앱을 연다.
     * 하나도 열지 못하면 false (호출부에서 Pictures/CarSplit 안내 토스트).
     */
    fun openAlbum(context: Context): Boolean {
        val candidates = mutableListOf<Intent>()

        val saved = lastSavedUri(context)
        if (saved != null && saved.scheme == "content") {
            candidates.add(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(saved, "image/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
        candidates.add(
            Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        candidates.add(
            Intent(Intent.ACTION_VIEW).apply {
                type = "image/*"
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )

        for (intent in candidates) {
            try {
                if (intent.resolveActivity(context.packageManager) != null) {
                    context.startActivity(intent)
                    return true
                }
            } catch (_: Throwable) {
                // 다음 후보 시도
            }
        }
        return false
    }
}
