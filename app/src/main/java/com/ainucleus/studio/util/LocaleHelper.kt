package com.ainucleus.studio.util

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

object LocaleHelper {
    fun applyAppLocale(context: Context) {
        val locale = Locale("ar"); Locale.setDefault(locale)
        val config = Configuration(context.resources.configuration); config.setLocale(locale); config.setLayoutDirection(locale)
        @Suppress("DEPRECATION") context.resources.updateConfiguration(config, context.resources.displayMetrics)
    }
}
