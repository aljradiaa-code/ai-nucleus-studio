package com.ainucleus.studio

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import androidx.work.Configuration
import androidx.work.WorkManager
import com.ainucleus.studio.core.di.AppContainer
import com.ainucleus.studio.data.db.AppDatabase
import com.ainucleus.studio.data.settings.SettingsRepository
import com.ainucleus.studio.engine.LlmEngineFactory
import com.ainucleus.studio.util.LocaleHelper

class AIApplication : Application(), Configuration.Provider {
    val database: AppDatabase by lazy { AppDatabase.getInstance(this) }
    val settings: SettingsRepository by lazy { SettingsRepository(this) }
    val llmFactory: LlmEngineFactory by lazy { LlmEngineFactory(this) }
    val container: AppContainer by lazy { AppContainer(this) }
    override fun onCreate() {
        super.onCreate()
        LocaleHelper.applyAppLocale(this)
        instance = this
        WorkManager.initialize(this, workManagerConfiguration)
        createNotificationChannels()
        installCrashCollector()
    }

    /**
     * مُجمع الأعطال: أي استثناء غير معالَج يُكتب في crash_java.log داخل ملفات
     * التطبيق — يُعرض ويُشارك من شاشة الإعدادات لتشخيص أي مشكلة مستقبلاً
     * بدل الانهيار الصامت، ثم يُسلَّم للمعالج الافتراضي.
     */
    private fun installCrashCollector() {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val f = java.io.File(filesDir, "crash_java.log")
                f.appendText(buildString {
                    append("\n===== JAVA CRASH =====\n")
                    append("thread=").append(thread.name).append("\n")
                    append("time=").append(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())).append("\n")
                    append("build=v${BuildConfig.VERSION_NAME}\n")
                    append(java.io.StringWriter().also { throwable.printStackTrace(java.io.PrintWriter(it)) }.toString())
                    append("===== END =====\n")
                })
            } catch (_: Throwable) {}
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }
    override val workManagerConfiguration: Configuration get() = Configuration.Builder().setMinimumLoggingLevel(android.util.Log.INFO).build()
    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_DOWNLOAD, "تنزيل النموذج", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CHANNEL_TRADING, "التداول", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }
    companion object {
        const val CHANNEL_DOWNLOAD = "download_channel"
        const val CHANNEL_TRADING = "trading_channel"
        @Volatile lateinit var instance: AIApplication; private set
    }
}
