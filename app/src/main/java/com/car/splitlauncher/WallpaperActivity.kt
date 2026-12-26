package com.car.splitlauncher

import android.Manifest
import android.app.Dialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.GestureDetector
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * v1.4.9 — 배경화면 화면 (Pickle Matte Dark, 15.6인치 FHD 가로).
 *
 * - 상단 바: ← 홈으로 · 배경화면 · GitHub 새로고침 · 앨범 열기
 * - 필터: 전체 / 앱 내장 / GitHub 원격 + 마지막 확인 문구
 * - 3열 카드 그리드: 16:9 썸네일(inSampleSize 디코딩으로 OOM 방지) · 출처 배지 · 적용 중 배지
 *   · 배경화면 적용(미캐시 원격은 다운로드 후 적용) · 미리보기(전체 화면 핀치 확대/탭 닫기) · Pictures 저장
 * - 원격 항목은 `wallpapers/manifest.json` 에 추가하면 APK 리빌드 없이 나타난다.
 */
class WallpaperActivity : AppCompatActivity() {

    companion object {
        private const val REQ_STORAGE = 1490
        private const val THUMB_REQ_W = 640
        private const val THUMB_REQ_H = 360
        private const val THUMB_CACHE_ENTRIES = 12
        private const val GRID_SPAN = 3
    }

    private lateinit var rvWallpapers: RecyclerView
    private lateinit var chipAll: TextView
    private lateinit var chipBuiltIn: TextView
    private lateinit var chipRemote: TextView
    private lateinit var tvLastChecked: TextView
    private lateinit var btnRefresh: TextView
    private lateinit var btnAlbum: TextView
    private lateinit var adapter: WallpaperAdapter

    private var items: List<WallpaperItem> = emptyList()
    private var filter: WallpaperFilter = WallpaperFilter.ALL
    private var appliedId: String = ""
    private var refreshing = false
    private var busyItemId: String? = null
    private var pendingPermissionItem: WallpaperItem? = null
    private var pendingPermissionSaveOnly = false

    private val handler = Handler(Looper.getMainLooper())
    private val thumbCache = LruCache<String, android.graphics.Bitmap>(THUMB_CACHE_ENTRIES)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_wallpaper)

        rvWallpapers = findViewById(R.id.rvWallpapers)
        chipAll = findViewById(R.id.chipWallpaperAll)
        chipBuiltIn = findViewById(R.id.chipWallpaperBuiltIn)
        chipRemote = findViewById(R.id.chipWallpaperRemote)
        tvLastChecked = findViewById(R.id.tvWallpaperLastChecked)
        btnRefresh = findViewById(R.id.btnWallpaperRefresh)
        btnAlbum = findViewById(R.id.btnWallpaperAlbum)

        appliedId = WallpaperManagerHelper.appliedWallpaperId(this)

        val builtIns = WallpaperRepository.builtInItems()
        val cachedRemote = WallpaperRepository.loadCachedManifest(this)
        items = WallpaperRepository.mergeCatalog(builtIns, cachedRemote)

        adapter = WallpaperAdapter()
        rvWallpapers.layoutManager = GridLayoutManager(this, GRID_SPAN)
        rvWallpapers.adapter = adapter
        rvWallpapers.setHasFixedSize(false)

        findViewById<TextView>(R.id.btnWallpaperBack).setOnClickListener { finish() }
        btnRefresh.setOnClickListener { refreshFromGitHub(auto = false) }
        btnAlbum.setOnClickListener { openAlbumOrToast() }
        chipAll.setOnClickListener { selectFilter(WallpaperFilter.ALL) }
        chipBuiltIn.setOnClickListener { selectFilter(WallpaperFilter.BUILT_IN) }
        chipRemote.setOnClickListener { selectFilter(WallpaperFilter.REMOTE) }

        selectFilter(WallpaperFilter.ALL)
        updateLastCheckedText()

        // 한 번도 GitHub 확인을 안 했으면 화면을 열 때 자동으로 한 번 조회한다
        if (WallpaperManagerHelper.lastCheckedAt(this) == 0L) {
            refreshFromGitHub(auto = true)
        }
    }

    override fun onResume() {
        super.onResume()
        val latest = WallpaperManagerHelper.appliedWallpaperId(this)
        if (latest != appliedId) {
            appliedId = latest
        }
        adapter.notifyDataSetChanged()
        updateLastCheckedText()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------------------------------------------------------------------
    // 필터 · 렌더링
    // ---------------------------------------------------------------------

    private fun selectFilter(newFilter: WallpaperFilter) {
        filter = newFilter
        styleChip(chipAll, filter == WallpaperFilter.ALL)
        styleChip(chipBuiltIn, filter == WallpaperFilter.BUILT_IN)
        styleChip(chipRemote, filter == WallpaperFilter.REMOTE)
        render()
    }

    private fun styleChip(tv: TextView, selected: Boolean) {
        tv.setBackgroundResource(
            if (selected) R.drawable.bg_glass_chip_selected else R.drawable.bg_glass_chip
        )
        tv.setTextColor(
            ContextCompat.getColor(
                this,
                if (selected) R.color.chip_selected_text else R.color.btn_secondary_text
            )
        )
    }

    private fun render() {
        chipAll.text = "전체 (${WallpaperRepository.countFor(items, WallpaperFilter.ALL)})"
        chipBuiltIn.text = "앱 내장 (${WallpaperRepository.countFor(items, WallpaperFilter.BUILT_IN)})"
        chipRemote.text = "GitHub 원격 (${WallpaperRepository.countFor(items, WallpaperFilter.REMOTE)})"
        adapter.submit(WallpaperRepository.displayItems(items, filter))
    }

    private fun updateLastCheckedText() {
        val ms = WallpaperManagerHelper.lastCheckedAt(this)
        tvLastChecked.text = "마지막 확인: ${WallpaperRepository.formatLastChecked(ms, System.currentTimeMillis())}" +
            " · ${WallpaperRepository.REPO_PATH_LABEL}"
    }

    // ---------------------------------------------------------------------
    // GitHub 새로고침
    // ---------------------------------------------------------------------

    private fun refreshFromGitHub(auto: Boolean) {
        if (refreshing) return
        refreshing = true
        btnRefresh.isEnabled = false
        btnRefresh.alpha = 0.55f
        btnRefresh.text = "확인 중…"
        val app = applicationContext
        Thread({
            try {
                val remote = WallpaperRepository.fetchManifest(app)
                handler.post {
                    refreshing = false
                    if (isFinishing || isDestroyed) return@post
                    resetRefreshButton()
                    WallpaperManagerHelper.setLastCheckedAt(app, System.currentTimeMillis())
                    val before = items.count { it.source == WallpaperSource.REMOTE }
                    items = WallpaperRepository.mergeCatalog(WallpaperRepository.builtInItems(), remote)
                    val after = items.count { it.source == WallpaperSource.REMOTE }
                    if (!auto) {
                        val added = (after - before).coerceAtLeast(0)
                        val msg = if (added > 0) {
                            "GitHub에서 새 배경화면 ${added}개를 확인했습니다."
                        } else {
                            "GitHub 배경화면 목록을 확인했습니다 (원격 신규 없음)."
                        }
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    }
                    render()
                    updateLastCheckedText()
                }
            } catch (e: Throwable) {
                val msg = (e as? WallpaperRepository.WallpaperException)?.userMessage
                    ?: "GitHub 확인 중 오류가 발생했습니다."
                handler.post {
                    refreshing = false
                    if (isFinishing || isDestroyed) return@post
                    resetRefreshButton()
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            }
        }, "carsplit-wallpaper-manifest").start()
    }

    private fun resetRefreshButton() {
        btnRefresh.isEnabled = true
        btnRefresh.alpha = 1f
        btnRefresh.text = "GitHub 새로고침"
    }

    // ---------------------------------------------------------------------
    // 적용 · 저장 · 미리보기
    // ---------------------------------------------------------------------

    private fun onApplyClicked(item: WallpaperItem) {
        if (item.isPlaceholder) {
            showManifestHintDialog()
            return
        }
        if (busyItemId != null) {
            Toast.makeText(this, "다른 배경화면을 처리하는 중입니다.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!ensureLegacyStoragePermission(item, saveOnly = false)) return
        startApply(item)
    }

    private fun startApply(item: WallpaperItem) {
        busyItemId = item.id
        adapter.notifyDataSetChanged()
        val app = applicationContext
        Thread({
            try {
                if (!item.isBuiltIn) WallpaperRepository.downloadRemote(app, item)
                val result = WallpaperManagerHelper.applyWallpaper(app, item)
                handler.post {
                    busyItemId = null
                    if (isFinishing || isDestroyed) return@post
                    handleApplyResult(item, result)
                }
            } catch (e: WallpaperRepository.WallpaperException) {
                postBusyError(e.userMessage)
            } catch (e: Throwable) {
                postBusyError("배경화면 적용 중 오류가 발생했습니다 (${e.javaClass.simpleName}).")
            }
        }, "carsplit-wallpaper-apply").start()
    }

    private fun postBusyError(message: String) {
        handler.post {
            busyItemId = null
            if (isFinishing || isDestroyed) return@post
            adapter.notifyDataSetChanged()
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun handleApplyResult(item: WallpaperItem, result: WallpaperManagerHelper.ApplyResult) {
        when (result) {
            is WallpaperManagerHelper.ApplyResult.Applied -> {
                appliedId = item.id
                // 새로 내려받은 원격 배경화면은 이제 썸네일을 디코딩할 수 있으므로 다시 그리게 한다
                if (!item.isBuiltIn) thumbCache.remove(item.id)
                adapter.notifyDataSetChanged()
                Toast.makeText(this, "배경화면 적용 완료 · Pictures/CarSplit/에도 저장됨", Toast.LENGTH_LONG).show()
            }
            is WallpaperManagerHelper.ApplyResult.SavedOnly -> {
                adapter.notifyDataSetChanged()
                AlertDialog.Builder(this, R.style.Theme_CarSplit_GlassAlert)
                    .setTitle("배경화면 자동 적용 실패")
                    .setMessage(
                        "Pictures/CarSplit/${item.filename} 에는 저장했습니다.\n\n" +
                            "사유: ${result.reason}\n\n" +
                            "『앨범 열기』에서 방금 저장한 사진을 선택해 배경화면으로 지정해 주세요."
                    )
                    .setPositiveButton("앨범 열기") { _, _ -> openAlbumOrToast() }
                    .setNegativeButton("닫기", null)
                    .show()
            }
            is WallpaperManagerHelper.ApplyResult.Failed -> {
                adapter.notifyDataSetChanged()
                Toast.makeText(this, "배경화면 적용 실패: ${result.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun onSaveClicked(item: WallpaperItem) {
        if (item.isPlaceholder) return
        if (busyItemId != null) {
            Toast.makeText(this, "다른 배경화면을 처리하는 중입니다.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!ensureLegacyStoragePermission(item, saveOnly = true)) return
        startSave(item)
    }

    private fun startSave(item: WallpaperItem) {
        busyItemId = item.id
        adapter.notifyDataSetChanged()
        val app = applicationContext
        Thread({
            try {
                if (!item.isBuiltIn) WallpaperRepository.downloadRemote(app, item)
                val result = WallpaperManagerHelper.saveToPictures(app, item)
                handler.post {
                    busyItemId = null
                    if (isFinishing || isDestroyed) return@post
                    adapter.notifyDataSetChanged()
                    when (result) {
                        is WallpaperManagerHelper.SaveResult.Saved ->
                            Toast.makeText(
                                this,
                                "${result.displayPath} 에 저장했습니다.",
                                Toast.LENGTH_LONG
                            ).show()
                        is WallpaperManagerHelper.SaveResult.Failed ->
                            Toast.makeText(this, "저장 실패: ${result.message}", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: WallpaperRepository.WallpaperException) {
                postBusyError(e.userMessage)
            } catch (e: Throwable) {
                postBusyError("Pictures 저장 중 오류가 발생했습니다 (${e.javaClass.simpleName}).")
            }
        }, "carsplit-wallpaper-save").start()
    }

    private fun onPreviewClicked(item: WallpaperItem) {
        if (item.isPlaceholder) {
            Toast.makeText(
                this,
                "미리보기할 배경화면이 없습니다. wallpapers/manifest.json 에 새 항목을 추가해 주세요.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (!WallpaperRepository.isCached(this, item)) {
            Toast.makeText(this, "『다운로드 후 적용』으로 먼저 내려받아 주세요.", Toast.LENGTH_SHORT).show()
            return
        }
        openPreviewDialog(item)
    }

    private fun openPreviewDialog(item: WallpaperItem) {
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = FrameLayout(this)
        root.setBackgroundColor(ContextCompat.getColor(this, R.color.bg))

        val iv = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        root.addView(iv)

        val tvLoading = TextView(this).apply {
            text = "불러오는 중…"
            setTextColor(ContextCompat.getColor(this@WallpaperActivity, R.color.text_secondary))
            textSize = 14f
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        root.addView(tvLoading)

        val btnClose = TextView(this).apply {
            text = "✕ 닫기"
            setTextColor(ContextCompat.getColor(this@WallpaperActivity, R.color.btn_secondary_text))
            textSize = 12f
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_glass_pill_button)
            setPadding(dp(14), 0, dp(14), 0)
            layoutParams = FrameLayout.LayoutParams(dp(84), dp(36), Gravity.TOP or Gravity.END).apply {
                setMargins(0, dp(14), dp(16), 0)
            }
            setOnClickListener { dialog.dismiss() }
        }
        root.addView(btnClose)

        val tvHint = TextView(this).apply {
            text = "두 손가락으로 확대 · 화면을 탭하면 닫기"
            setTextColor(ContextCompat.getColor(this@WallpaperActivity, R.color.text_caption))
            textSize = 11f
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                setMargins(0, 0, 0, dp(12))
            }
        }
        root.addView(tvHint)

        dialog.setContentView(root)
        dialog.window?.setLayout(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.parseColor("#FF0D0F12")))

        var scale = 1f
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                scale = (scale * detector.scaleFactor).coerceIn(1f, 4f)
                iv.scaleX = scale
                iv.scaleY = scale
                return true
            }
        })
        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                dialog.dismiss()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                scale = 1f
                iv.scaleX = 1f
                iv.scaleY = 1f
                return true
            }
        })
        root.setOnTouchListener { _, ev ->
            gestureDetector.onTouchEvent(ev)
            scaleDetector.onTouchEvent(ev)
            true
        }
        dialog.setOnDismissListener {
            iv.setImageDrawable(null)
        }
        dialog.show()

        val app = applicationContext
        Thread({
            try {
                val dm = resources.displayMetrics
                val w = if (dm.widthPixels > 0) dm.widthPixels else 1920
                val h = if (dm.heightPixels > 0) dm.heightPixels else 1080
                val bmp = WallpaperManagerHelper.decodeBitmap(app, item, w, h)
                handler.post {
                    if (dialog.isShowing) {
                        iv.setImageBitmap(bmp)
                        tvLoading.visibility = View.GONE
                    } else {
                        bmp.recycle()
                    }
                }
            } catch (e: Throwable) {
                handler.post {
                    if (dialog.isShowing) tvLoading.text = "미리보기를 불러오지 못했습니다."
                }
            }
        }, "carsplit-wallpaper-preview").start()
    }

    private fun showManifestHintDialog() {
        AlertDialog.Builder(this, R.style.Theme_CarSplit_GlassAlert)
            .setTitle("새 배경화면 자동 추가 방법")
            .setMessage(
                "GitHub 저장소 ${WallpaperRepository.OWNER}/${WallpaperRepository.REPO} 의 " +
                    "${WallpaperRepository.WALLPAPER_PATH} 폴더에 1920×1080 PNG 파일을 올리고 " +
                    "${WallpaperRepository.MANIFEST_FILENAME} 에 항목(id·title·subtitle·filename·url·sizeBytes·resolution)을 " +
                    "추가한 뒤 『GitHub 새로고침』을 누르면 APK 리빌드 없이 여기에 나타납니다.\n\n" +
                    "manifest 주소:\n${WallpaperRepository.MANIFEST_URL}"
            )
            .setPositiveButton("확인", null)
            .show()
    }

    private fun openAlbumOrToast() {
        if (!WallpaperManagerHelper.openAlbum(this)) {
            Toast.makeText(
                this,
                "앨범 앱을 열 수 없습니다. Pictures/CarSplit 폴더를 확인해 주세요.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // ---------------------------------------------------------------------
    // Android 9 이하 저장소 권한 (Android 10+ MediaStore 는 권한 불필요)
    // ---------------------------------------------------------------------

    private fun ensureLegacyStoragePermission(item: WallpaperItem, saveOnly: Boolean): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return true
        val granted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) return true
        pendingPermissionItem = item
        pendingPermissionSaveOnly = saveOnly
        ActivityCompat.requestPermissions(
            this, arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), REQ_STORAGE
        )
        return false
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_STORAGE) return
        val item = pendingPermissionItem
        val saveOnly = pendingPermissionSaveOnly
        pendingPermissionItem = null
        pendingPermissionSaveOnly = false
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            Toast.makeText(
                this,
                "Pictures/CarSplit 에 저장하려면 저장소 권한이 필요합니다.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (item != null) {
            if (saveOnly) startSave(item) else startApply(item)
        }
    }

    // ---------------------------------------------------------------------
    // 썸네일 로딩 (백그라운드 + inSampleSize)
    // ---------------------------------------------------------------------

    private fun loadThumb(item: WallpaperItem, iv: ImageView) {
        iv.tag = item.id
        iv.setImageBitmap(null)
        val app = applicationContext
        Thread({
            try {
                val bmp = WallpaperManagerHelper.decodeBitmap(app, item, THUMB_REQ_W, THUMB_REQ_H)
                thumbCache.put(item.id, bmp)
                handler.post {
                    if (isFinishing || isDestroyed) return@post
                    if (iv.tag == item.id) {
                        iv.setImageBitmap(thumbCache.get(item.id) ?: bmp)
                        iv.visibility = View.VISIBLE
                    }
                }
            } catch (_: Throwable) {
                // 썸네일 실패 시 빈 카드 표면만 보인다
            }
        }, "carsplit-wallpaper-thumb").start()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // ---------------------------------------------------------------------
    // 어댑터
    // ---------------------------------------------------------------------

    private inner class WallpaperAdapter : RecyclerView.Adapter<WallpaperAdapter.ViewHolder>() {

        private var list: List<WallpaperItem> = emptyList()

        fun submit(newList: List<WallpaperItem>) {
            list = newList
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = list.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_wallpaper, parent, false)
            return ViewHolder(v)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            bind(holder, list[position])
        }

        inner class ViewHolder(v: View) : RecyclerView.ViewHolder(v) {
            val thumbFrame: FrameLayout = v.findViewById(R.id.thumbFrame)
            val ivThumb: ImageView = v.findViewById(R.id.ivWallpaperThumb)
            val placeholderBox: View = v.findViewById(R.id.placeholderBox)
            val tvPlaceholderTitle: TextView = v.findViewById(R.id.tvPlaceholderTitle)
            val tvPlaceholderDesc: TextView = v.findViewById(R.id.tvPlaceholderDesc)
            val tvSourceBadge: TextView = v.findViewById(R.id.tvSourceBadge)
            val tvAppliedBadge: TextView = v.findViewById(R.id.tvAppliedBadge)
            val tvTitle: TextView = v.findViewById(R.id.tvWallpaperTitle)
            val tvSubtitle: TextView = v.findViewById(R.id.tvWallpaperSubtitle)
            val tvMeta: TextView = v.findViewById(R.id.tvWallpaperMeta)
            val btnApply: TextView = v.findViewById(R.id.btnWallpaperApply)
            val btnPreview: TextView = v.findViewById(R.id.btnWallpaperPreview)
            val btnSave: TextView = v.findViewById(R.id.btnWallpaperSave)

            init {
                thumbFrame.clipToOutline = true
            }
        }
    }

    private fun bind(holder: WallpaperAdapter.ViewHolder, item: WallpaperItem) {
        val ctx = this
        val cached = WallpaperRepository.isCached(ctx, item)

        holder.tvTitle.text = item.title
        holder.tvSubtitle.text = item.subtitle
        holder.tvSubtitle.visibility = if (item.subtitle.isBlank()) View.GONE else View.VISIBLE
        holder.tvMeta.text = WallpaperRepository.metaLine(item, cached)
        holder.tvAppliedBadge.visibility =
            if (!item.isPlaceholder && item.id == appliedId) View.VISIBLE else View.GONE

        holder.btnApply.setOnClickListener { onApplyClicked(item) }
        holder.btnPreview.setOnClickListener { onPreviewClicked(item) }
        holder.btnSave.setOnClickListener { onSaveClicked(item) }
        holder.ivThumb.setOnClickListener { onPreviewClicked(item) }

        if (item.isPlaceholder) {
            bindSourceBadge(holder, builtIn = false)
            holder.ivThumb.tag = null
            holder.ivThumb.setImageBitmap(null)
            holder.ivThumb.visibility = View.GONE
            holder.tvPlaceholderTitle.text = "GitHub 원격 추가 예시"
            holder.tvPlaceholderTitle.visibility = View.VISIBLE
            holder.tvPlaceholderDesc.text = "새 배경화면을 올리면\nAPK 리빌드 없이 여기에 자동 표시"
            holder.tvPlaceholderDesc.visibility = View.VISIBLE

            holder.btnApply.text = "다운로드 후 적용"
            holder.btnApply.setBackgroundResource(R.drawable.bg_glass_pill_button)
            holder.btnApply.setTextColor(ContextCompat.getColor(ctx, R.color.btn_secondary_text))
            holder.btnApply.alpha = 1f
            holder.btnApply.isEnabled = true

            holder.btnPreview.setTextColor(ContextCompat.getColor(ctx, R.color.text_caption))
            holder.btnPreview.visibility = View.VISIBLE
            holder.btnSave.visibility = View.GONE
            return
        }

        bindSourceBadge(holder, builtIn = item.isBuiltIn)

        // 기본 버튼 상태
        val busy = busyItemId == item.id
        holder.btnApply.setBackgroundResource(R.drawable.bg_glass_run_pill)
        holder.btnApply.setTextColor(ContextCompat.getColor(ctx, R.color.btn_primary_text))
        holder.btnApply.isEnabled = !busy
        holder.btnApply.alpha = if (busy) 0.6f else 1f
        holder.btnApply.text = when {
            busy && !item.isBuiltIn && !cached -> "내려받는 중…"
            busy -> "적용 중…"
            item.isBuiltIn || cached -> "배경화면 적용"
            else -> "다운로드 후 적용"
        }
        holder.btnPreview.setTextColor(ContextCompat.getColor(ctx, R.color.btn_secondary_text))
        holder.btnPreview.visibility = View.VISIBLE
        holder.btnSave.visibility = View.VISIBLE

        // 썸네일
        val cachedBmp = thumbCache.get(item.id)
        when {
            cachedBmp != null -> {
                holder.ivThumb.tag = item.id
                holder.ivThumb.visibility = View.VISIBLE
                holder.ivThumb.setImageBitmap(cachedBmp)
                holder.tvPlaceholderTitle.visibility = View.GONE
                holder.tvPlaceholderDesc.visibility = View.GONE
            }
            !item.isBuiltIn && !cached -> {
                holder.ivThumb.tag = null
                holder.ivThumb.setImageBitmap(null)
                holder.ivThumb.visibility = View.GONE
                holder.tvPlaceholderTitle.text = "아직 내려받지 않음"
                holder.tvPlaceholderTitle.visibility = View.VISIBLE
                holder.tvPlaceholderDesc.text = "『다운로드 후 적용』을 눌러 주세요"
                holder.tvPlaceholderDesc.visibility = View.VISIBLE
            }
            else -> {
                holder.ivThumb.visibility = View.VISIBLE
                holder.tvPlaceholderTitle.visibility = View.GONE
                holder.tvPlaceholderDesc.visibility = View.GONE
                loadThumb(item, holder.ivThumb)
            }
        }
    }

    private fun bindSourceBadge(holder: WallpaperAdapter.ViewHolder, builtIn: Boolean) {
        if (builtIn) {
            holder.tvSourceBadge.text = "내장됨"
            holder.tvSourceBadge.setBackgroundResource(R.drawable.bg_badge_green)
            holder.tvSourceBadge.setTextColor(ContextCompat.getColor(this, R.color.badge_builtin_text))
        } else {
            holder.tvSourceBadge.text = "GitHub 원격"
            holder.tvSourceBadge.setBackgroundResource(R.drawable.bg_badge_blue)
            holder.tvSourceBadge.setTextColor(ContextCompat.getColor(this, R.color.badge_remote_text))
        }
    }
}
