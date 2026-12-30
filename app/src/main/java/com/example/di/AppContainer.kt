package com.example.di

import android.content.Context
import com.example.core.storage.FileAnalyzer
import com.example.data.database.CompressXDatabase
import com.example.data.database.CompressXRepository
import com.example.data.preferences.UserPreferencesRepository
import com.example.transfer.browser.BrowserPortalServer
import com.example.transfer.lan.LanDirectEngine
import com.example.transfer.webrtc.MqttSignalingClient
import com.example.transfer.wifidirect.WifiDirectManager
import java.io.File

/**
 * Lightweight manual dependency container keeping full Clean Architecture + MVVM
 * separation and testability without extra annotation-processor overhead.
 */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val database: CompressXDatabase = CompressXDatabase.getInstance(appContext)
    val repository: CompressXRepository = CompressXRepository(
        archiveDao = database.archiveDao(),
        sessionDao = database.transferSessionDao(),
        chunkDao = database.transferChunkDao()
    )
    val preferences: UserPreferencesRepository = UserPreferencesRepository(appContext)
    val fileAnalyzer: FileAnalyzer = FileAnalyzer(appContext)
    val lanEngine: LanDirectEngine = LanDirectEngine(appContext, repository)
    val wifiDirectManager: WifiDirectManager = WifiDirectManager(appContext)
    val browserPortal: BrowserPortalServer = BrowserPortalServer()
    val mqttSignaling: MqttSignalingClient = MqttSignalingClient()

    val archivesDir: File = File(appContext.filesDir, "archives").apply { mkdirs() }
    val optimizedDir: File = File(appContext.filesDir, "optimized").apply { mkdirs() }
    val receivedDir: File = File(appContext.filesDir, "received").apply { mkdirs() }
    val stagingDir: File = File(appContext.cacheDir, "staging").apply { mkdirs() }
}
