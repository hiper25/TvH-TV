package com.tvhtv.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Pure-Android (zero Compose) fallback screen shown only if an uncaught exception occurs,
 * allowing instant diagnosis on OEM ROMs without ADB.
 */
class CrashActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val threadName = intent.getStringExtra(EXTRA_THREAD).orEmpty()
        val trace = intent.getStringExtra(EXTRA_TRACE).orEmpty()
        val header = buildString {
            append("TvH-TV 异常报告\n")
            append("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}\n")
            if (threadName.isNotEmpty()) append("Thread: $threadName")
        }
        val fullReport = "$header\n\n$trace"

        val dp = resources.displayMetrics.density
        fun Int.dpPx(): Int = (this * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0F17"))
            setPadding(20.dpPx(), 28.dpPx(), 20.dpPx(), 20.dpPx())
        }

        val title = TextView(this).apply {
            text = header
            setTextColor(Color.parseColor("#F87171"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
        }
        root.addView(title)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START
            setPadding(0, 12.dpPx(), 0, 12.dpPx())
        }

        val copyBtn = Button(this).apply {
            text = "复制日志"
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("TvH-TV Crash", fullReport))
                Toast.makeText(this@CrashActivity, "已复制错误日志", Toast.LENGTH_SHORT).show()
            }
        }
        val retryBtn = Button(this).apply {
            text = "重新打开"
            setOnClickListener {
                packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    startActivity(launch)
                }
                finish()
            }
        }
        btnRow.addView(copyBtn)
        btnRow.addView(retryBtn)
        root.addView(btnRow)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
            setBackgroundColor(Color.parseColor("#121822"))
            setPadding(12.dpPx(), 12.dpPx(), 12.dpPx(), 12.dpPx())
        }
        val traceView = TextView(this).apply {
            text = trace
            setTextColor(Color.parseColor("#DCE6F5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        scroll.addView(traceView)
        root.addView(scroll)

        setContentView(root)
    }

    companion object {
        const val EXTRA_THREAD = "thread"
        const val EXTRA_TRACE = "trace"
    }
}
