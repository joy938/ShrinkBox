package com.joy.shrinkbox

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView

class MainActivity : Activity() {

    companion object {
        private const val REQ_IMAGE = 101
        private const val REQ_PDF = 102
        private const val REQ_VIDEO = 103
    }

    private lateinit var tvStatus: TextView
    private lateinit var rgLevel: RadioGroup
    private lateinit var rbLow: RadioButton
    private lateinit var rbMed: RadioButton
    private lateinit var btnImg: Button
    private lateinit var btnPdf: Button
    private lateinit var btnVid: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(dp(20), dp(36), dp(20), dp(20))
        }

        root.addView(makeText("ShrinkBox", 24f, "#F8FAFC", bold = true))
        root.addView(makeText("ছবি, PDF ও ভিডিও সাইজ কমানোর হালকা টুল", 13f, "#94A3B8"))

        tvStatus = makeText("ফাইল নির্বাচন করুন — সব কাজ অফলাইনে হবে", 14f, "#38BDF8").apply {
            background = roundBg("#1E293B", 14, "#334155")
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        root.addView(tvStatus, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })

        root.addView(
            makeText("কম্প্রেশন লেভেল", 13f, "#94A3B8", bold = true),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) }
        )

        rgLevel = RadioGroup(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundBg("#1E293B", 14)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        rbLow = RadioButton(this).apply {
            text = "সবচেয়ে ছোট"
            setTextColor(Color.parseColor("#F8FAFC"))
            isChecked = true
        }
        rbMed = RadioButton(this).apply {
            text = "মাঝারি (ভালো মান)"
            setTextColor(Color.parseColor("#F8FAFC"))
        }
        rgLevel.addView(rbLow, LinearLayout.LayoutParams(0, -2, 1f))
        rgLevel.addView(rbMed, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(rgLevel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        btnImg = makeActionBtn("🖼  ছবি ছোট করুন (JPG)", "#0284C7") {
            pickFile("image/*", REQ_IMAGE)
        }
        btnPdf = makeActionBtn("📄  PDF ছোট করুন", "#059669") {
            pickFile("application/pdf", REQ_PDF)
        }
        btnVid = makeActionBtn("🎬  ভিডিও ছোট করুন (MP4)", "#D97706") {
            pickFile("video/*", REQ_VIDEO)
        }

        root.addView(btnImg, btnLp(22))
        root.addView(btnPdf, btnLp(12))
        root.addView(btnVid, btnLp(12))

        setContentView(root)
    }

    private fun pickFile(mime: String, reqCode: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime
        }
        startActivityForResult(intent, reqCode)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        val isSmall = rbLow.isChecked

        setBusy(true, "কাজ চলছে... অনুগ্রহ করে অপেক্ষা করুন")

        Thread {
            try {
                val res = when (requestCode) {
                    REQ_IMAGE -> Compressors.compressImage(
                        this, uri,
                        quality = if (isSmall) 55 else 75,
                        maxDim = if (isSmall) 1080 else 1600
                    )
                    REQ_PDF -> Compressors.compressPdf(
                        this, uri,
                        jpegQuality = if (isSmall) 45 else 68
                    )
                    REQ_VIDEO -> Compressors.compressVideo(
                        this, uri,
                        targetBitrate = if (isSmall) 900_000 else 1_800_000
                    )
                    else -> throw IllegalStateException("অজানা ফাইল")
                }
                runOnUiThread {
                    setBusy(
                        false,
                        "সম্পন্ন!
আগের সাইজ: ${res.oldSizeKb} KB → নতুন সাইজ: ${res.newSizeKb} KB
সেভ হয়েছে: ${res.outputPath}"
                    )
                }
            } catch (e: Exception) {
                runOnUiThread {
                    setBusy(false, "ত্রুটি: ${e.message ?: "ফাইলটি প্রসেস করা যায়নি"}")
                }
            }
        }.start()
    }

    private fun setBusy(busy: Boolean, msg: String) {
        btnImg.isEnabled = !busy
        btnPdf.isEnabled = !busy
        btnVid.isEnabled = !busy
        tvStatus.text = msg
    }

    private fun btnLp(topDp: Int) = LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(topDp) }

    private fun makeActionBtn(label: String, colorHex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 15f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = roundBg(colorHex, 14)
            gravity = Gravity.CENTER
            setOnClickListener { onClick() }
        }
    }

    private fun makeText(txt: String, size: Float, colorHex: String, bold: Boolean = false): TextView {
        return TextView(this).apply {
            text = txt
            textSize = size
            setTextColor(Color.parseColor(colorHex))
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }
    }

    private fun roundBg(colorHex: String, radiusDp: Int, strokeHex: String? = null): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeHex != null) setStroke(dp(1), Color.parseColor(strokeHex))
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
}
