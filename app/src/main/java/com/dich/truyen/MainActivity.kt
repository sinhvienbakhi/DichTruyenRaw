package com.dich.truyen

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var tvPermissionStatus: TextView
    private val languages = arrayOf(
        "Tiếng Nhật (JA) -> Tiếng Việt",
        "Tiếng Trung (ZH) -> Tiếng Việt",
        "Tiếng Hàn (KO) -> Tiếng Việt",
        "Tiếng Anh (EN) -> Tiếng Việt"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val prefs = getSharedPreferences("DichTruyenPrefs", Context.MODE_PRIVATE)
        val spinner = findViewById<Spinner>(R.id.spinnerLanguage)
        val edtApiKey = findViewById<EditText>(R.id.edtApiKey)
        val btnSave = findViewById<Button>(R.id.btnSave)
        val btnOverlay = findViewById<Button>(R.id.btnOverlayPermission)
        tvPermissionStatus = findViewById(R.id.tvPermissionStatus)

        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, languages)
        spinner.adapter = adapter

        edtApiKey.setText(prefs.getString("api_key", ""))
        spinner.setSelection(prefs.getInt("lang_index", 0))

        btnSave.setOnClickListener {
            val key = edtApiKey.text.toString().trim()
            prefs.edit()
                .putString("api_key", key)
                .putInt("lang_index", spinner.selectedItemPosition)
                .apply()
            Toast.makeText(this, "Đã lưu cài đặt!", Toast.LENGTH_SHORT).show()
        }

        btnOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                Toast.makeText(this, "Đã có quyền vẽ đè màn hình!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val granted = Settings.canDrawOverlays(this)
        tvPermissionStatus.text = if (granted) {
            "Trạng thái quyền vẽ đè màn hình: Đã cấp ✓"
        } else {
            "Trạng thái quyền vẽ đè màn hình: Chưa cấp"
        }
    }
}