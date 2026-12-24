package com.companion.zero02

import android.app.Application
import android.util.Log

class Zero02Application : Application() {

    override fun onCreate() {
        super.onCreate()

        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val trace = "Thread: ${thread.name}\n\n${Log.getStackTraceString(throwable)}"
                getSharedPreferences(CRASH_PREFS, MODE_PRIVATE)
                    .edit()
                    .putString(KEY_LAST_CRASH, trace)
                    .commit()
            } catch (_: Throwable) {
            }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    companion object {
        const val CRASH_PREFS = "zero02_crash_prefs"
        const val KEY_LAST_CRASH = "last_crash"

        @Volatile
        var filamentInitError: String? = null
    }
}
