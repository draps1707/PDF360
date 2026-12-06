package com.pdf360.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

class Pdf360Application : Application() {

    companion object {
        const val SPLIT_CHANNEL_ID = "pdf360_split_channel"
    }

    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                SPLIT_CHANNEL_ID,
                "Background PDF Splitting",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows progress while PDF360 splits large books into chapters"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }
}
