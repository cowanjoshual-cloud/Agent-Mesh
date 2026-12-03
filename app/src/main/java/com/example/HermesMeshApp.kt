package com.example

import android.app.Application
import com.example.data.HermesMeshRepository
import com.example.data.local.HermesDatabase
import com.example.data.prefs.TailnetPreferences
import com.example.network.TailscaleMonitor

class HermesMeshApp : Application() {

    lateinit var database: HermesDatabase
        private set
    lateinit var preferences: TailnetPreferences
        private set
    lateinit var tailscaleMonitor: TailscaleMonitor
        private set
    lateinit var repository: HermesMeshRepository
        private set

    override fun onCreate() {
        super.onCreate()
        database = HermesDatabase.build(this)
        preferences = TailnetPreferences(this)
        tailscaleMonitor = TailscaleMonitor(this)
        repository = HermesMeshRepository(database, preferences, tailscaleMonitor)
    }

    companion object {
        @Volatile
        var isAppInForeground: Boolean = false
    }
}
