package com.car.splitlauncher

import android.os.Bundle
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
    private lateinit var seekRatio: SeekBar
    private lateinit var previewContainer: LinearLayout
    private lateinit var previewFirst: FrameLayout
    private lateinit var previewHandle: View
    private lateinit var previewSecond: FrameLayout
    private lateinit var tvPreviewFirst: TextView
    private lateinit var tvPreviewSecond: TextView
    private lateinit var btnDelete: TextView

    private val quickButtons = LinkedHashMap<Int, TextView>()

    private var leftPackage: String = ""
    private var rightPackage: String = ""
    private var ratio: Int = 50
    private var vertical: Boolean = false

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
        seekRatio = findViewById(R.id.seekRatio)
        previewContainer = findViewById(R.id.previewContainer)
        previewFirst = findViewById(R.id.previewFirst)
        previewHandle = findViewById(R.id.previewHandle)
        previewSecond = findViewById(R.id.previewSecond)
        tvPreviewFirst = findViewById(R.id.tvPreviewFirst)
        tvPreviewSecond = findViewById(R.id.tvPreviewSecond)
        btnDelete = findViewById(R.id.btnDelete)

        val presetId = intent.getStringExtra(EXTRA_PRESET_ID)
        val loaded = presetId?.let { PresetStore.findPreset(this, it) }
        if (loaded != null) {
            existingPreset = loaded
            etName.setText(loaded.name)
            leftPackage = loaded.leftPackage
            rightPackage = loaded.rightPackage
            ratio = loaded.ratio.coerceIn(Preset.MIN_RATIO, Preset.MAX_RATIO)
            vertical = loaded.vertical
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
        paneLeft.setOnClickListener { pickApp(isLeft = true) }
        paneRight.setOnClickListener { pickApp(isLeft = false) }
        findViewById<TextView>(R.id.btnSwap).setOnClickListener {
            val temp = leftPackage
            leftPackage = rightPackage
            rightPackage = temp
            updateAppPanes()
        }
        findViewById<TextView>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.btnSave).setOnClickListener { savePreset() }
        btnDelete.setOnClickListener { confirmDelete() }

        updateAll()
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
        btnOrientation.text = if (vertical) {
            "방향: 상하 분할 ↕ (눌러서 좌우로)"
        } else {
            "방향: 좌우 분할 ↔ (눌러서 상하로)"
        }
        tvPaneLeftLabel.text = if (vertical) "위쪽 앱" else "왼쪽 앱"
        tvPaneRightLabel.text = if (vertical) "아래쪽 앱" else "오른쪽 앱"
    }

    private fun updateAppPanes() {
        bindPane(ivLeftIcon, tvLeftName, tvLeftPackage, leftPackage)
        bindPane(ivRightIcon, tvRightName, tvRightPackage, rightPackage)
    }

    private fun bindPane(icon: ImageView, name: TextView, pkg: TextView, packageName: String) {
        when {
            packageName.isBlank() -> {
                icon.setImageDrawable(ContextCompat.getDrawable(this, R.drawable.ic_placeholder_app))
                name.text = "앱 선택"
                name.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
                pkg.text = "눌러서 선택"
            }
            AppRepository.isInstalled(this, packageName) -> {
                icon.setImageDrawable(
                    AppRepository.appIcon(this, packageName)
                        ?: ContextCompat.getDrawable(this, R.drawable.ic_placeholder_app)
                )
                name.text = AppRepository.appLabel(this, packageName)
                name.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
                pkg.text = packageName
            }
            else -> {
                icon.setImageDrawable(ContextCompat.getDrawable(this, R.drawable.ic_missing_app))
                name.text = "미설치 앱"
                name.setTextColor(ContextCompat.getColor(this, R.color.warning))
                pkg.text = packageName
            }
        }
    }

    private fun updateRatioUi() {
        val firstLabel = if (vertical) "위" else "왼쪽"
        val secondLabel = if (vertical) "아래" else "오른쪽"
        tvRatioTitle.text = "분할 비율: $firstLabel ${ratio}% · $secondLabel ${100 - ratio}%"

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
                    if (selected) R.color.chip_selected_text else R.color.text_primary
                )
            )
        }

        tvPreviewFirst.text = "$firstLabel\n${ratio}%"
        tvPreviewSecond.text = "$secondLabel\n${100 - ratio}%"

        previewContainer.orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        previewContainer.layoutParams = previewContainer.layoutParams.apply {
            height = dp(if (vertical) 210 else 110)
        }

        val lp1 = previewFirst.layoutParams as LinearLayout.LayoutParams
        val lph = previewHandle.layoutParams as LinearLayout.LayoutParams
        val lp2 = previewSecond.layoutParams as LinearLayout.LayoutParams
        if (vertical) {
            lp1.width = LinearLayout.LayoutParams.MATCH_PARENT
            lp1.height = 0
            lp1.weight = ratio.toFloat()
            lp1.setMargins(0, 0, 0, 0)

            lph.width = LinearLayout.LayoutParams.MATCH_PARENT
            lph.height = dp(4)
            lph.weight = 0f
            lph.setMargins(0, dp(2), 0, dp(2))

            lp2.width = LinearLayout.LayoutParams.MATCH_PARENT
            lp2.height = 0
            lp2.weight = (100 - ratio).toFloat()
            lp2.setMargins(0, 0, 0, 0)
        } else {
            lp1.width = 0
            lp1.height = LinearLayout.LayoutParams.MATCH_PARENT
            lp1.weight = ratio.toFloat()
            lp1.setMargins(0, 0, 0, 0)

            lph.width = dp(4)
            lph.height = LinearLayout.LayoutParams.MATCH_PARENT
            lph.weight = 0f
            lph.setMargins(dp(2), 0, dp(2), 0)

            lp2.width = 0
            lp2.height = LinearLayout.LayoutParams.MATCH_PARENT
            lp2.weight = (100 - ratio).toFloat()
            lp2.setMargins(0, 0, 0, 0)
        }
        previewFirst.layoutParams = lp1
        previewHandle.layoutParams = lph
        previewSecond.layoutParams = lp2
    }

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
            vertical = vertical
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
