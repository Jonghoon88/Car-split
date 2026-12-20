package com.car.splitlauncher

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.materialswitch.MaterialSwitch

class MainActivity : AppCompatActivity() {

    companion object {
        private const val MISSING_LABEL = "미설치 앱"
    }

    private lateinit var presetContainer: LinearLayout
    private lateinit var tvAccessibilityStatus: TextView
    private lateinit var tvAccessibilityHint: TextView
    private lateinit var btnOpenAccessibility: TextView
    private lateinit var statusDotContainer: FrameLayout
    private lateinit var statusDot: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        presetContainer = findViewById(R.id.presetContainer)
        tvAccessibilityStatus = findViewById(R.id.tvAccessibilityStatus)
        tvAccessibilityHint = findViewById(R.id.tvAccessibilityHint)
        btnOpenAccessibility = findViewById(R.id.btnOpenAccessibility)
        statusDotContainer = findViewById(R.id.statusDotContainer)
        statusDot = findViewById(R.id.statusDot)

        btnOpenAccessibility.setOnClickListener { openAccessibilitySettings() }
        findViewById<TextView>(R.id.btnAddPreset).setOnClickListener {
            startActivity(Intent(this, PresetEditorActivity::class.java))
        }
        findViewById<TextView>(R.id.btnTiming).setOnClickListener { showTimingDialog() }
    }

    override fun onResume() {
        super.onResume()
        refreshAccessibilityCard()
        renderPresets()
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            Toast.makeText(this, "목록에서 '차량 2분할' 서비스를 찾아 켜 주세요.", Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
            Toast.makeText(this, "접근성 설정 화면을 열 수 없습니다.", Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshAccessibilityCard() {
        if (SplitScreenService.isEnabled(this)) {
            tvAccessibilityStatus.text = "접근성 권한 켜짐"
            tvAccessibilityStatus.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            tvAccessibilityHint.text = "차량 2분할 화면 나누기 서비스가 준비되었습니다."
            btnOpenAccessibility.text = "설정 열기"
            statusDotContainer.setBackgroundResource(R.drawable.bg_status_dot)
            statusDot.setBackgroundResource(R.drawable.dot_on)
        } else {
            tvAccessibilityStatus.text = "접근성 권한 꺼짐"
            tvAccessibilityStatus.setTextColor(ContextCompat.getColor(this, R.color.warning))
            tvAccessibilityHint.text = "분할화면 자동 실행을 위해 '차량 2분할' 접근성 서비스를 켜야 합니다."
            btnOpenAccessibility.text = "권한 켜기"
            statusDotContainer.setBackgroundResource(R.drawable.bg_status_dot_off)
            statusDot.setBackgroundResource(R.drawable.dot_off)
        }
    }

    private fun renderPresets() {
        presetContainer.removeAllViews()
        val presets = PresetStore.loadPresets(this)
        val inflater = LayoutInflater.from(this)
        if (presets.isEmpty()) {
            val empty = TextView(this).apply {
                text = "저장된 조합이 없습니다.\n아래 '+ 새 조합 추가'를 눌러 만들어 보세요."
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                textSize = 16f
                gravity = Gravity.CENTER
                setPadding(0, 48, 0, 48)
            }
            presetContainer.addView(empty)
            return
        }
        presets.forEach { preset ->
            val item = inflater.inflate(R.layout.item_preset, presetContainer, false)
            bindPresetCard(item, preset)
            presetContainer.addView(item)
        }
    }

    private fun bindPresetCard(item: View, preset: Preset) {
        val ivLeft = item.findViewById<ImageView>(R.id.ivLeftIcon)
        val ivRight = item.findViewById<ImageView>(R.id.ivRightIcon)
        val tvPresetName = item.findViewById<TextView>(R.id.tvPresetName)
        val tvAppNames = item.findViewById<TextView>(R.id.tvAppNames)
        val tvRatio = item.findViewById<TextView>(R.id.tvRatio)
        val tvOrientation = item.findViewById<TextView>(R.id.tvOrientation)

        val leftLabel = bindCardIcon(preset.leftPackage, ivLeft)
        val rightLabel = bindCardIcon(preset.rightPackage, ivRight)
        val hasMissing = leftLabel == MISSING_LABEL || rightLabel == MISSING_LABEL

        tvPresetName.text = preset.name.ifBlank { leftLabel + " + " + rightLabel }
        tvAppNames.text = "$leftLabel · $rightLabel"
        tvAppNames.setTextColor(
            ContextCompat.getColor(
                this,
                if (hasMissing) R.color.warning else R.color.text_secondary
            )
        )

        tvRatio.text = preset.ratioLabel()
        tvOrientation.text = if (preset.vertical) "상하" else "좌우"

        item.findViewById<TextView>(R.id.btnRun).setOnClickListener { runPreset(preset) }
        item.findViewById<TextView>(R.id.btnEdit).setOnClickListener {
            startActivity(
                Intent(this, PresetEditorActivity::class.java)
                    .putExtra(PresetEditorActivity.EXTRA_PRESET_ID, preset.id)
            )
        }
        item.findViewById<TextView>(R.id.btnDelete).setOnClickListener { confirmDelete(preset) }
    }

    /** 카드 아이콘을 바인딩하고 카드에 표시할 앱 이름을 돌려준다. */
    private fun bindCardIcon(packageName: String, icon: ImageView): String {
        return if (AppRepository.isInstalled(this, packageName)) {
            icon.setImageDrawable(
                AppRepository.appIcon(this, packageName)
                    ?: ContextCompat.getDrawable(this, R.drawable.ic_placeholder_app)
            )
            AppRepository.appLabel(this, packageName)
        } else {
            icon.setImageDrawable(ContextCompat.getDrawable(this, R.drawable.ic_missing_app))
            MISSING_LABEL
        }
    }

    private fun runPreset(preset: Preset) {
        if (!SplitScreenService.isEnabled(this)) {
            Toast.makeText(this, "먼저 접근성 권한을 켜 주세요.", Toast.LENGTH_LONG).show()
            openAccessibilitySettings()
            return
        }

        val leftOk = AppRepository.isInstalled(this, preset.leftPackage)
        val rightOk = AppRepository.isInstalled(this, preset.rightPackage)
        if (!leftOk || !rightOk) {
            val missing = mutableListOf<String>()
            if (!leftOk) missing.add(AppRepository.appLabel(this, preset.leftPackage))
            if (!rightOk) missing.add(AppRepository.appLabel(this, preset.rightPackage))
            Toast.makeText(
                this,
                "설치되지 않은 앱: ${missing.joinToString(", ")}\n편집에서 설치된 앱으로 바꿔 주세요.",
                Toast.LENGTH_LONG
            ).show()
            startActivity(
                Intent(this, PresetEditorActivity::class.java)
                    .putExtra(PresetEditorActivity.EXTRA_PRESET_ID, preset.id)
            )
            return
        }

        val started = SplitScreenService.requestSplit(this, preset)
        if (!started) {
            Toast.makeText(
                this,
                "접근성 서비스가 준비되지 않았습니다. 접근성 설정에서 '차량 2분할'을 껐다가 다시 켜 주세요.",
                Toast.LENGTH_LONG
            ).show()
        } else {
            Toast.makeText(this, "분할화면 실행 중…", Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmDelete(preset: Preset) {
        AlertDialog.Builder(this, R.style.Theme_CarSplit_GlassAlert)
            .setTitle("조합 삭제")
            .setMessage("'${preset.name}' 조합을 삭제할까요?")
            .setPositiveButton("삭제") { _, _ ->
                PresetStore.deletePreset(this, preset.id)
                Toast.makeText(this, "삭제했습니다.", Toast.LENGTH_SHORT).show()
                renderPresets()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showTimingDialog() {
        val current = PresetStore.loadTiming(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_timing, null)
        val etSplit = view.findViewById<EditText>(R.id.etDelaySplit)
        val etSecond = view.findViewById<EditText>(R.id.etDelaySecond)
        val etDragWait = view.findViewById<EditText>(R.id.etDelayDrag)
        val etDragDuration = view.findViewById<EditText>(R.id.etDragDuration)
        val swAutoDrag = view.findViewById<MaterialSwitch>(R.id.swAutoDrag)

        etSplit.setText(current.delaySplitMs.toString())
        etSecond.setText(current.delaySecondAppMs.toString())
        etDragWait.setText(current.delayDragMs.toString())
        etDragDuration.setText(current.dragDurationMs.toString())
        swAutoDrag.isChecked = current.autoDragRatio

        val dialog = AlertDialog.Builder(this, R.style.Theme_CarSplit_GlassDialog)
            .setView(view)
            .setPositiveButton("저장", null)
            .setNegativeButton("취소", null)
            .setNeutralButton("기본값", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val split = etSplit.text.toString().trim().toIntOrNull()
                val second = etSecond.text.toString().trim().toIntOrNull()
                val dragWait = etDragWait.text.toString().trim().toIntOrNull()
                val dragDuration = etDragDuration.text.toString().trim().toIntOrNull()
                if (split == null || second == null || dragWait == null || dragDuration == null) {
                    Toast.makeText(this, "대기 시간은 숫자로 입력해 주세요.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val settings = TimingSettings(
                    delaySplitMs = TimingSettings.clampWait(split),
                    delaySecondAppMs = TimingSettings.clampWait(second),
                    delayDragMs = TimingSettings.clampWait(dragWait),
                    dragDurationMs = TimingSettings.clampDragDuration(dragDuration),
                    autoDragRatio = swAutoDrag.isChecked
                )
                PresetStore.saveTiming(this, settings)
                Toast.makeText(this, "타이밍 설정을 저장했습니다.", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val defaults = TimingSettings.defaults()
                etSplit.setText(defaults.delaySplitMs.toString())
                etSecond.setText(defaults.delaySecondAppMs.toString())
                etDragWait.setText(defaults.delayDragMs.toString())
                etDragDuration.setText(defaults.dragDurationMs.toString())
                swAutoDrag.isChecked = defaults.autoDragRatio
            }
        }
        dialog.show()
    }
}
