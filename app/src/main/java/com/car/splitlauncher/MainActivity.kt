package com.car.splitlauncher

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch

class MainActivity : AppCompatActivity() {

    private lateinit var presetContainer: LinearLayout
    private lateinit var tvAccessibilityStatus: TextView
    private lateinit var tvAccessibilityHint: TextView
    private lateinit var btnOpenAccessibility: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        presetContainer = findViewById(R.id.presetContainer)
        tvAccessibilityStatus = findViewById(R.id.tvAccessibilityStatus)
        tvAccessibilityHint = findViewById(R.id.tvAccessibilityHint)
        btnOpenAccessibility = findViewById(R.id.btnOpenAccessibility)

        btnOpenAccessibility.setOnClickListener { openAccessibilitySettings() }
        findViewById<MaterialButton>(R.id.btnAddPreset).setOnClickListener {
            startActivity(Intent(this, PresetEditorActivity::class.java))
        }
        findViewById<MaterialButton>(R.id.btnTiming).setOnClickListener { showTimingDialog() }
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
            tvAccessibilityStatus.text = "접근성 서비스: 켜짐 ✓"
            tvAccessibilityStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_green))
            tvAccessibilityHint.text = "준비됐습니다. 실행 버튼을 누르면 분할화면이 시작됩니다."
            btnOpenAccessibility.text = "접근성 설정 열기"
        } else {
            tvAccessibilityStatus.text = "접근성 서비스: 꺼짐"
            tvAccessibilityStatus.setTextColor(ContextCompat.getColor(this, R.color.warning))
            tvAccessibilityHint.text = "분할화면 자동 실행을 위해 '차량 2분할' 접근성 서비스를 켜야 합니다."
            btnOpenAccessibility.text = "접근성 권한 켜기"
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
        val tvLeftName = item.findViewById<TextView>(R.id.tvLeftName)
        val tvLeftPkg = item.findViewById<TextView>(R.id.tvLeftPkg)
        val ivRight = item.findViewById<ImageView>(R.id.ivRightIcon)
        val tvRightName = item.findViewById<TextView>(R.id.tvRightName)
        val tvRightPkg = item.findViewById<TextView>(R.id.tvRightPkg)
        val tvRatio = item.findViewById<TextView>(R.id.tvRatio)
        val tvOrientation = item.findViewById<TextView>(R.id.tvOrientation)

        bindCardApp(preset.leftPackage, ivLeft, tvLeftName, tvLeftPkg)
        bindCardApp(preset.rightPackage, ivRight, tvRightName, tvRightPkg)

        tvRatio.text = preset.ratioLabel()
        tvOrientation.text = if (preset.vertical) "상하" else "좌우"

        item.findViewById<MaterialButton>(R.id.btnRun).setOnClickListener { runPreset(preset) }
        item.findViewById<MaterialButton>(R.id.btnEdit).setOnClickListener {
            startActivity(
                Intent(this, PresetEditorActivity::class.java)
                    .putExtra(PresetEditorActivity.EXTRA_PRESET_ID, preset.id)
            )
        }
        item.findViewById<MaterialButton>(R.id.btnDelete).setOnClickListener { confirmDelete(preset) }
    }

    private fun bindCardApp(packageName: String, icon: ImageView, name: TextView, pkg: TextView) {
        val installed = AppRepository.isInstalled(this, packageName)
        if (installed) {
            icon.setImageDrawable(
                AppRepository.appIcon(this, packageName)
                    ?: ContextCompat.getDrawable(this, R.drawable.ic_placeholder_app)
            )
            name.text = AppRepository.appLabel(this, packageName)
            name.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        } else {
            icon.setImageDrawable(ContextCompat.getDrawable(this, R.drawable.ic_missing_app))
            name.text = "미설치 앱"
            name.setTextColor(ContextCompat.getColor(this, R.color.warning))
        }
        pkg.text = packageName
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
        AlertDialog.Builder(this)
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

        val dialog = AlertDialog.Builder(this)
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
