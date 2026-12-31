package com.lapp.unlockai.ui

import android.app.Application

class UnlockAiApp : Application() {

    override fun onCreate() {
        super.onCreate()
        UnlockAiPrefs.applyThemeMode(this)
        UnlockAiPrefs.syncGoodNudgePublicPrefs(this)
    }
}
