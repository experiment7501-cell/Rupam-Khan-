package com.jarvis.assistant.ui

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jarvis.assistant.R

/**
 * Single centralized branding authority for EVERY Android notification emitted by JARVIS.
 *
 * Guarantees:
 * - Status bar small icon is ALWAYS the pure-white canonical `J` glyph (`ic_stat_jarvis_j`).
 * - Accent color is ALWAYS canonical deep dark-teal (`#185A56`).
 * - Expanded notification panel large icon is ALWAYS the cached full circular `J` Crest Logo
 *   (`ic_jarvis_crest_logo`) drawn safely on an `ARGB_8888` `128x128` bitmap.
 * - Safe on low-memory OEMs and headless unit tests: `drawable.mutate()` + `try/catch (Throwable)`
 *   ensures `startForeground()` never crashes even if bitmap allocation fails.
 */
object JarvisNotificationBranding {

    const val BRAND_ACCENT_COLOR: Int = 0xFF185A56.toInt()
    private const val LARGE_ICON_PX: Int = 128

    @Volatile
    private var cachedCrestBitmap: Bitmap? = null

    @JvmStatic
    fun apply(context: Context, builder: NotificationCompat.Builder): NotificationCompat.Builder {
        builder.setSmallIcon(R.drawable.ic_stat_jarvis_j)
        builder.setColor(BRAND_ACCENT_COLOR)
        getCachedCrestBitmap(context)?.let { builder.setLargeIcon(it) }
        return builder
    }

    @JvmStatic
    fun apply(context: Context, builder: Notification.Builder): Notification.Builder {
        builder.setSmallIcon(R.drawable.ic_stat_jarvis_j)
        builder.setColor(BRAND_ACCENT_COLOR)
        getCachedCrestBitmap(context)?.let { builder.setLargeIcon(it) }
        return builder
    }

    @JvmStatic
    @Synchronized
    fun getCachedCrestBitmap(context: Context): Bitmap? {
        val existing = cachedCrestBitmap
        if (existing != null && !existing.isRecycled) {
            return existing
        }
        return try {
            val appCtx = context.applicationContext ?: context
            val rawDrawable = ContextCompat.getDrawable(appCtx, R.drawable.ic_jarvis_crest_logo)
                ?: return null
            val drawable = rawDrawable.mutate()
            val bmp = Bitmap.createBitmap(LARGE_ICON_PX, LARGE_ICON_PX, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, LARGE_ICON_PX, LARGE_ICON_PX)
            drawable.draw(canvas)
            cachedCrestBitmap = bmp
            bmp
        } catch (_: Throwable) {
            null
        }
    }
}
