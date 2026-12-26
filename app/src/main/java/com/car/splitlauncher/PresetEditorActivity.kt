package com.car.splitlauncher

import android.content.res.Configuration
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.checkbox.MaterialCheckBox
import java.util.UUID

class PresetEditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PRESET_ID = "preset_id"
    }

    private var existingPreset: Preset? = null

    private lateinit var etName: EditText
    private lateinit var tvEditorTitle: TextView
    private lateinit var btnOrientation: TextView
    private lateinit var paneLeft: LinearLayout
    private lateinit var paneRight: LinearLayout
    private lateinit var tvPaneLeftLabel: TextView
    private lateinit var tvPaneRightLabel: TextView
    private lateinit var ivLeftIcon: ImageView
    private lateinit var ivRightIcon: ImageView
    private lateinit var tvLeftName: TextView
    private lateinit var tvRightName: TextView
    private lateinit var tvLeftPackage: TextView
    private lateinit var tvRightPackage: TextView
    private lateinit var tvRatioTitle: TextView
    private lateinit var tvRatioHeader: TextView
    private lateinit var seekRatio: SeekBar
    private lateinit var previewContainer: LinearLayout
    private lateinit var previewFirst: FrameLayout
    private lateinit var previewHandleWrap: FrameLayout
    private lateinit var previewHandle: View
    private lateinit var previewSecond: FrameLayout
    private lateinit var tvPreviewFirstName: TextView
    private lateinit var tvPreviewFirst: TextView
    private lateinit var tvPreviewSecondName: TextView
    private lateinit var tvPreviewSecond: TextView
    private lateinit var btnDelete: TextView
    private lateinit var cbMediaApp1: MaterialCheckBox
    private lateinit var cbMediaApp2: MaterialCheckBox
    private lateinit var cbAutoPlayMedia: MaterialCheckBox

    private val quickButtons = LinkedHashMap<Int, TextView>()

    private var leftPackage: String = ""
    private var rightPackage: String = ""
    private var ratio: Int = 50
    private var vertical: Boolean = false
    // v1.5.0 — 미디어 앱 지정(0=없음, 1=앱1, 2=앱2) · 자동 실행 및 재생
    private var mediaAppSlot: Int = MediaConfigPolicy.SLOT_NONE
    private var autoPlayMedia: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_editor)

        etName = findViewById(R.id.etName)
        tvEditorTitle = findViewById(R.id.tvEditorTitle)
        btnOrientation = findViewById(R.id.btnOrientation)
        paneLeft = findViewById(R.id.paneLeft)
        paneRight = findViewById(R.id.paneRight)
        tvPaneLeftLabel = findViewById(R.id.tvPaneLeftLabel)
        tvPaneRightLabel = findViewById(R.id.tvPaneRightLabel)
        ivLeftIcon = findViewById(R.id.ivLeftIcon)
        ivRightIcon = findViewById(R.id.ivRightIcon)
        tvLeftName = findViewById(R.id.tvLeftName)
        tvRightName = findViewById(R.id.tvRightName)
        tvLeftPackage = findViewById(R.id.tvLeftPackage)
        tvRightPackage = findViewById(R.id.tvRightPackage)
        tvRatioTitle = findViewById(R.id.tvRatioTitle)
        tvRatioHeader = findViewById(R.id.tvRatioHeader)
        seekRatio = findViewById(R.id.seekRatio)
        previewContainer = findViewById(R.id.previewContainer)
        previewFirst = findViewById(R.id.previewFirst)
        previewHandleWrap = findViewById(R.id.previewHandleWrap)
        previewHandle = findViewById(R.id.previewHandle)
        previewSecond = findViewById(R.id.previewSecond)
        tvPreviewFirstName = findViewById(R.id.tvPreviewFirstName)
        tvPreviewFirst = findViewById(R.id.tvPreviewFirst)
        tvPreviewSecondName = findViewById(R.id.tvPreviewSecondName)
        tvPreviewSecond = findViewById(R.id.tvPreviewSecond)
        btnDelete = findViewById(R.id.btnDelete)
        cbMediaApp1 = findViewById(R.id.cbMediaApp1)
        cbMediaApp2 = findViewById(R.id.cbMediaApp2)
        cbAutoPlayMedia = findViewById(R.id.cbAutoPlayMedia)

        val presetId = intent.getStringExtra(EXTRA_PRESET_ID)
        val loaded = presetId?.let { PresetStore.findPreset(this, it) }
        if (loaded != null) {
            existingPreset = loaded
            etName.setText(loaded.name)
            leftPackage = loaded.leftPackage
            rightPackage = loaded.rightPackage
            ratio = loaded.ratio.coerceIn(Preset.MIN_RATIO, Preset.MAX_RATIO)
            vertical = loaded.vertical
            mediaAppSlot = loaded.mediaSlot
            autoPlayMedia = loaded.shouldAutoPlayMedia
            tvEditorTitle.text = "조합 편집"
            btnDelete.visibility = View.VISIBLE
        } else {
            tvEditorTitle.text = "새 조합 만들기"
            btnDelete.visibility = View.GONE
        }

        seekRatio.max = Preset.MAX_RATIO - Preset.MIN_RATIO
        seekRatio.progress = ratio - Preset.MIN_RATIO

        quickButtons[30] = findViewById(R.id.btnRatio37)
        quickButtons[40] = findViewById(R.id.btnRatio46)
        quickButtons[50] = findViewById(R.id.btnRatio55)
        quickButtons[60] = findViewById(R.id.btnRatio64)
        quickButtons[70] = findViewById(R.id.btnRatio73)
        quickButtons.forEach { (value, button) ->
            button.setOnClickListener { setRatio(value) }
        }

        seekRatio.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                ratio = Preset.MIN_RATIO + progress
                updateRatioUi()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        btnOrientation.setOnClickListener {
            vertical = !vertical
            updateAll()
        }
        // v1.5.0 — 미디어 앱 체크박스: 앱 1 / 앱 2 상호 배타, 자동 재생은 미디어 앱 지정 시에만
        cbMediaApp1.setOnClickListener {
            mediaAppSlot = MediaConfigPolicy.selectSlot(
                mediaAppSlot, MediaConfigPolicy.SLOT_APP1, cbMediaApp1.isChecked
            )
            if (!MediaConfigPolicy.autoPlayAvailable(mediaAppSlot)) autoPlayMedia = false
            renderMediaUi()
        }
        cbMediaApp2.setOnClickListener {
            mediaAppSlot = MediaConfigPolicy.selectSlot(
                mediaAppSlot, MediaConfigPolicy.SLOT_APP2, cbMediaApp2.isChecked
            )
            if (!MediaConfigPolicy.autoPlayAvailable(mediaAppSlot)) autoPlayMedia = false
            renderMediaUi()
        }
        cbAutoPlayMedia.setOnClickListener {
            autoPlayMedia = MediaConfigPolicy.normalizeAutoPlay(mediaAppSlot, cbAutoPlayMedia.isChecked)
            renderMediaUi()
        }
        paneLeft.setOnClickListener { pickApp(isLeft = true) }
        paneRight.setOnClickListener { pickApp(isLeft = false) }
        findViewById<TextView>(R.id.btnSwap).setOnClickListener {
            val temp = leftPackage
            leftPackage = rightPackage
            rightPackage = temp
            // 미디어 앱 지정도 함께 자리를 옮긴다 (앱1 ↔ 앱2)
            mediaAppSlot = MediaConfigPolicy.swapSlot(mediaAppSlot)
            updateAppPanes()
            renderMediaUi()
        }
        findViewById<TextView>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.btnSave).setOnClickListener { savePreset() }
        btnDelete.setOnClickListener { confirmDelete() }

        updateAll()
        renderMediaUi()
    }

    /** v1.5.0 — 미디어 앱 체크박스 상태 반영: 상호 배타 · 미디어 앱 미지정 시 자동 재생 비활성 */
    private fun renderMediaUi() {
        cbMediaApp1.isChecked = MediaConfigPolicy.isSlotSelected(mediaAppSlot, MediaConfigPolicy.SLOT_APP1)
        cbMediaApp2.isChecked = MediaConfigPolicy.isSlotSelected(mediaAppSlot, MediaConfigPolicy.SLOT_APP2)
        val canAutoPlay = MediaConfigPolicy.autoPlayAvailable(mediaAppSlot)
        if (!canAutoPlay) autoPlayMedia = false
        cbAutoPlayMedia.isEnabled = canAutoPlay
        cbAutoPlayMedia.isChecked = canAutoPlay && autoPlayMedia
        cbAutoPlayMedia.alpha = if (canAutoPlay) 1f else 0.45f
    }

    private fun setRatio(value: Int) {
        ratio = value.coerceIn(Preset.MIN_RATIO, Preset.MAX_RATIO)
        val progress = ratio - Preset.MIN_RATIO
        if (seekRatio.progress != progress) {
            seekRatio.progress = progress
        }
        updateRatioUi()
    }

    private fun updateAll() {
        updateOrientationUi()
        updateAppPanes()
        updateRatioUi()
    }

    private fun updateOrientationUi() {
        btnOrientation.text = if (vertical) "상하 ↕ 좌우" else "좌우 ↔ 상하"
        tvPaneLeftLabel.text = if (vertical) "위 / 상단 앱" else "왼쪽 / 상단 앱"
        tvPaneRightLabel.text = if (vertical) "아래 / 하단 앱" else "오른쪽 / 하단 앱"
    }

    private fun updateAppPanes() {
        bindPane(ivLeftIcon, tvLeftName, tvLeftPackage, leftPackage)
        bindPane(ivRightIcon, tvRightName, tvRightPackage, rightPackage)
        val firstLabel = if (vertical) "위" else "왼쪽"
        val secondLabel = if (vertical) "아래" else "오른쪽"
        tvPreviewFirstName.text = previewLabel(leftPackage, firstLabel)
        tvPreviewSecondName.text = previewLabel(rightPackage, secondLabel)
    }

    private fun bindPane(icon: ImageView, name: TextView, pkg: TextView, packageName: String) {
        when {
            packageName.isBlank() -> {
                icon.setImageDrawable(ContextCompat.getDrawable(this, R.drawable.ic_placeholder_app))
                name.text = "앱 선택"
                name.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
                pkg.text = "눌러서 선택"
                pkg.setTextColor(ContextCompat.getColor(this, R.color.text_caption))
            }
            AppRepository.isInstalled(this, packageName) -> {
                icon.setImageDrawable(
                    AppRepository.appIcon(this, packageName)
                        ?: ContextCompat.getDrawable(this, R.drawable.ic_placeholder_app)
                )
                name.text = AppRepository.appLabel(this, packageName)
                name.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
                pkg.text = packageName
                pkg.setTextColor(ContextCompat.getColor(this, R.color.text_caption))
            }
            else -> {
                icon.setImageDrawable(ContextCompat.getDrawable(this, R.drawable.ic_missing_app))
                name.text = "미설치 앱"
                name.setTextColor(ContextCompat.getColor(this, R.color.warning))
                pkg.text = packageName
                pkg.setTextColor(ContextCompat.getColor(this, R.color.warning))
            }
        }
    }

    private fun updateRatioUi() {
        val firstLabel = if (vertical) "위" else "왼쪽"
        val secondLabel = if (vertical) "아래" else "오른쪽"
        tvRatioTitle.text = "${ratio}% / ${100 - ratio}%"
        val ratioBadge = if (ratio % 10 == 0) {
            "${ratio / 10}:${(100 - ratio) / 10}"
        } else {
            "$ratio:${100 - ratio}"
        }
        tvRatioHeader.text = "$ratioBadge · ${if (vertical) "상하" else "좌우"}"

        val expectedProgress = ratio - Preset.MIN_RATIO
        if (seekRatio.progress != expectedProgress) {
            seekRatio.progress = expectedProgress
        }

        quickButtons.forEach { (value, button) ->
            val selected = value == ratio
            button.isSelected = selected
            button.setBackgroundResource(
                if (selected) R.drawable.bg_glass_chip_selected else R.drawable.bg_glass_chip
            )
            button.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (selected) R.color.chip_selected_text else R.color.btn_secondary_text
                )
            )
        }

        tvPreviewFirstName.text = previewLabel(leftPackage, firstLabel)
        tvPreviewSecondName.text = previewLabel(rightPackage, secondLabel)
        tvPreviewFirst.text = "${ratio}%"
        tvPreviewSecond.text = "${100 - ratio}%"

        previewContainer.orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        previewContainer.layoutParams = previewContainer.layoutParams.apply {
            height = dp(
                when {
                    vertical -> 210
                    landscape -> 150
                    else -> 110
                }
            )
        }

        val lp1 = previewFirst.layoutParams as LinearLayout.LayoutParams
        val lph = previewHandleWrap.layoutParams as LinearLayout.LayoutParams
        val lp2 = previewSecond.layoutParams as LinearLayout.LayoutParams
        val hlp = previewHandle.layoutParams as FrameLayout.LayoutParams
        if (vertical) {
            lp1.width = LinearLayout.LayoutParams.MATCH_PARENT
            lp1.height = 0
            lp1.weight = ratio.toFloat()
            lp1.setMargins(0, 0, 0, 0)

            lph.width = LinearLayout.LayoutParams.MATCH_PARENT
            lph.height = dp(12)
            lph.weight = 0f
            lph.setMargins(0, 0, 0, 0)

            lp2.width = LinearLayout.LayoutParams.MATCH_PARENT
            lp2.height = 0
            lp2.weight = (100 - ratio).toFloat()
            lp2.setMargins(0, 0, 0, 0)

            hlp.width = dp(44)
            hlp.height = dp(4)
            hlp.gravity = Gravity.CENTER
        } else {
            lp1.width = 0
            lp1.height = LinearLayout.LayoutParams.MATCH_PARENT
            lp1.weight = ratio.toFloat()
            lp1.setMargins(0, 0, 0, 0)

            lph.width = dp(12)
            lph.height = LinearLayout.LayoutParams.MATCH_PARENT
            lph.weight = 0f
            lph.setMargins(0, 0, 0, 0)

            lp2.width = 0
            lp2.height = LinearLayout.LayoutParams.MATCH_PARENT
            lp2.weight = (100 - ratio).toFloat()
            lp2.setMargins(0, 0, 0, 0)

            hlp.width = dp(4)
            hlp.height = dp(44)
            hlp.gravity = Gravity.CENTER
        }
        previewFirst.layoutParams = lp1
        previewHandleWrap.layoutParams = lph
        previewSecond.layoutParams = lp2
        previewHandle.layoutParams = hlp
    }

    private fun previewLabel(packageName: String, fallback: String): String =
        if (packageName.isBlank()) fallback else AppRepository.appLabel(this, packageName)

    private fun pickApp(isLeft: Boolean) {
        val current = if (isLeft) leftPackage else rightPackage
        AppPickerDialog.show(this, current) { app ->
            if (isLeft) {
                leftPackage = app.packageName
            } else {
                rightPackage = app.packageName
            }
            updateAppPanes()
        }
    }

    private fun savePreset() {
        if (leftPackage.isBlank() || rightPackage.isBlank()) {
            Toast.makeText(this, "왼쪽과 오른쪽 앱을 모두 선택해 주세요.", Toast.LENGTH_SHORT).show()
            return
        }
        if (leftPackage == rightPackage) {
            Toast.makeText(this, "서로 다른 앱을 선택해 주세요.", Toast.LENGTH_SHORT).show()
            return
        }
        val leftLabel = AppRepository.appLabel(this, leftPackage)
        val rightLabel = AppRepository.appLabel(this, rightPackage)
        val autoName = "$leftLabel + $rightLabel"
        val name = etName.text.toString().trim().ifEmpty { autoName }

        val saved = Preset(
            id = existingPreset?.id ?: UUID.randomUUID().toString(),
            name = name,
            leftPackage = leftPackage,
            rightPackage = rightPackage,
            ratio = ratio.coerceIn(Preset.MIN_RATIO, Preset.MAX_RATIO),
            vertical = vertical,
            mediaAppSlot = MediaConfigPolicy.normalizeSlot(mediaAppSlot),
            autoPlayMedia = MediaConfigPolicy.normalizeAutoPlay(mediaAppSlot, autoPlayMedia)
        )
        PresetStore.upsertPreset(this, saved)
        Toast.makeText(this, "저장했습니다.", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun confirmDelete() {
        val preset = existingPreset ?: return
        AlertDialog.Builder(this, R.style.Theme_CarSplit_GlassAlert)
            .setTitle("조합 삭제")
            .setMessage("'${preset.name}' 조합을 삭제할까요?")
            .setPositiveButton("삭제") { _, _ ->
                PresetStore.deletePreset(this, preset.id)
                Toast.makeText(this, "삭제했습니다.", Toast.LENGTH_SHORT).show()
                finish()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
