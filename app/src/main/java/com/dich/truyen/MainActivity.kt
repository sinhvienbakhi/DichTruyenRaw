package com.dich.truyen

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.ChipGroup

class MainActivity : AppCompatActivity() {

    private lateinit var btnToggleService: MaterialButton
    private lateinit var tvServiceStatus: TextView
    private lateinit var tvPermissionHint: TextView
    private lateinit var chipGroupLang: ChipGroup
    private lateinit var edtApiKey: EditText
    private lateinit var layoutApiSection: LinearLayout
    private lateinit var tvToggleApi: TextView
    private lateinit var tvApiStatus: TextView

    private val prefs by lazy { getSharedPreferences("DichTruyenPrefs", Context.MODE_PRIVATE) }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, OverlayTranslateService::class.java).apply {
                putExtra("resultCode", result.resultCode)
                putExtra("resultData", result.data)
                putExtra("langCode", getSelectedLangCode())
                putExtra("apiKey", getEffectiveApiKey())
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            Toast.makeText(
                this,
                "Đã bật! Mở app đọc truyện và bấm nút Dịch ở mép màn hình.",
                Toast.LENGTH_LONG
            ).show()
            updateUiState(forceRunning = true)
            moveTaskToBack(true)
        } else {
            Toast.makeText(this, "Bạn cần cho phép chụp màn hình để dịch truyện.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        btnToggleService = findViewById(R.id.btnToggleService)
        tvServiceStatus = findViewById(R.id.tvServiceStatus)
        tvPermissionHint = findViewById(R.id.tvPermissionHint)
        chipGroupLang = findViewById(R.id.chipGroupLang)
        edtApiKey = findViewById(R.id.edtApiKey)
        layoutApiSection = findViewById(R.id.layoutApiSection)
        tvToggleApi = findViewById(R.id.tvToggleApi)
        tvApiStatus = findViewById(R.id.tvApiStatus)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        }

        val savedLang = prefs.getString("lang_code", "ja") ?: "ja"
        when (savedLang) {
            "zh" -> chipGroupLang.check(R.id.chipZh)
            "ko" -> chipGroupLang.check(R.id.chipKo)
            "en" -> chipGroupLang.check(R.id.chipEn)
            else -> chipGroupLang.check(R.id.chipJa)
        }

        chipGroupLang.setOnCheckedStateChangeListener { _, _ ->
            val code = getSelectedLangCode()
            prefs.edit().putString("lang_code", code).apply()
            OverlayTranslateService.currentLangCode = code
        }

        edtApiKey.setText(prefs.getString("custom_api_key", ""))
        updateApiStatusLabel()

        tvToggleApi.setOnClickListener {
            layoutApiSection.visibility =
                if (layoutApiSection.visibility == View.GONE) View.VISIBLE else View.GONE
        }

        findViewById<MaterialButton>(R.id.btnSaveApi).setOnClickListener {
            val customKey = edtApiKey.text.toString().trim()
            prefs.edit().putString("custom_api_key", customKey).apply()
            OverlayTranslateService.currentApiKey = getEffectiveApiKey()
            updateApiStatusLabel()
            Toast.makeText(this, "Đã lưu cài đặt API!", Toast.LENGTH_SHORT).show()
        }

        tvPermissionHint.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                openOverlayPermissionSettings()
            }
        }

        btnToggleService.setOnClickListener {
            if (OverlayTranslateService.isRunning) {
                stopService(Intent(this, OverlayTranslateService::class.java))
                updateUiState(forceRunning = false)
                Toast.makeText(this, "Đã tắt Dịch Truyện Raw", Toast.LENGTH_SHORT).show()
            } else {
                startTranslationFlow()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateUiState(forceRunning = null)
    }

    private fun startTranslationFlow() {
        val apiKey = getEffectiveApiKey()
        if (apiKey.isBlank()) {
            layoutApiSection.visibility = View.VISIBLE
            Toast.makeText(
                this,
                "Chưa có Gemini API Key. Hãy thêm vào GitHub Secrets hoặc dán ở mục Nâng cao.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(
                this,
                "Hãy bật quyền 'Hiển thị trên ứng dụng khác' cho Dịch Truyện Raw rồi quay lại bấm Bật!",
                Toast.LENGTH_LONG
            ).show()
            openOverlayPermissionSettings()
            return
        }

        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    private fun openOverlayPermissionSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    private fun getSelectedLangCode(): String = when (chipGroupLang.checkedChipId) {
        R.id.chipZh -> "zh"
        R.id.chipKo -> "ko"
        R.id.chipEn -> "en"
        else -> "ja"
    }

    private fun getEffectiveApiKey(): String {
        val custom = prefs.getString("custom_api_key", "")?.trim().orEmpty()
        return if (custom.isNotEmpty()) custom else BuildConfig.GEMINI_API_KEY
    }

    private fun updateApiStatusLabel() {
        val hasBuiltIn = BuildConfig.GEMINI_API_KEY.isNotBlank()
        val hasCustom = prefs.getString("custom_api_key", "")?.trim().orEmpty().isNotEmpty()
        tvToggleApi.text = when {
            hasCustom -> "⚙ Cài đặt nâng cao (Đang dùng Key riêng) ▾"
            hasBuiltIn -> "⚙ Cài đặt nâng cao (Đã tích hợp Key sẵn ✓) ▾"
            else -> "⚙ Cài đặt nâng cao (Chưa có API Key!) ▾"
        }
        tvApiStatus.text = if (hasBuiltIn) {
            "App đã tích hợp sẵn API Key. Bạn không cần nhập gì (trừ khi muốn đổi sang Key riêng):"
        } else {
            "Chưa thấy Key tích hợp. Hãy thêm GEMINI_API_KEY vào GitHub Secrets hoặc dán tạm vào đây:"
        }
    }

    private fun updateUiState(forceRunning: Boolean?) {
        val running = forceRunning ?: OverlayTranslateService.isRunning
        if (running) {
            btnToggleService.text = "TẮT DỊCH MÀN HÌNH"
            btnToggleService.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#EF4444"))
            tvServiceStatus.text = "Trạng thái: Đang hoạt động (Nút nổi ở mép màn hình)"
            tvServiceStatus.setTextColor(Color.parseColor("#4ADE80"))
        } else {
            btnToggleService.text = "BẬT DỊCH MÀN HÌNH"
            btnToggleService.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#6366F1"))
            tvServiceStatus.text = "Trạng thái: Đang tắt"
            tvServiceStatus.setTextColor(Color.parseColor("#94A3B8"))
        }

        if (Settings.canDrawOverlays(this)) {
            tvPermissionHint.text = "Quyền hiển thị trên ứng dụng khác: Đã sẵn sàng ✓"
            tvPermissionHint.setTextColor(Color.parseColor("#4ADE80"))
        } else {
            tvPermissionHint.text = "Quyền hiển thị trên ứng dụng khác: Chưa cấp (Chạm để bật)"
            tvPermissionHint.setTextColor(Color.parseColor("#FBBF24"))
        }
    }
}