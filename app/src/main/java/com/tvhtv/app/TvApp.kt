package com.tvhtv.app

import android.app.Application
import android.content.Intent
import android.os.Process
import android.util.Log
import java.io.PrintWriter
import java.io.StringWriter

class TvApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val trace = sw.toString()
                Log.e("TvH-TV", "Uncaught on ${thread.name}: $trace")
                val intent = Intent(this, CrashActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    putExtra(CrashActivity.EXTRA_THREAD, thread.name)
                    putExtra(CrashActivity.EXTRA_TRACE, trace)
                }
                startActivity(intent)
                Process.killProcess(Process.myPid())
            } catch (_: Throwable) {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }
}
