package com.companion.zero02

import android.app.Application
import com.google.android.filament.utils.Utils

class Zero02Application : Application() {
    override fun onCreate() {
        super.onCreate()
        // Initialize Google Filament native libraries once per process
        Utils.init()
    }
}
