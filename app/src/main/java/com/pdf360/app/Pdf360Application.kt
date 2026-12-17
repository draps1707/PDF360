package com.pdf360.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.pdf360.app.engine.StorageManager
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

class Pdf360Application : Application() {

    companion object {
        const val SPLIT_CHANNEL_ID = "pdf360_split_channel"
    }

    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
        // Sweep any leftover scratch cache from prior killed/interrupted jobs
        StorageManager.clearAllScratchCache(applicationContext)
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                SPLIT_CHANNEL_ID,
                "PDF Splitting Progress",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows progress while PDF360 splits books"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }
}
