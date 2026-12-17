package io.github.nanomuse.chat

import android.content.Context

/**
 * makoMuse: how many megabytes of pictures go with one model request, set on Settings → Models
 * (1 to 50, 25 by default). Older pictures past it are left out first, as placeholders the agent
 * can open again; the app no longer says so in a popup each time.
 */
object MakoImageBudget {
    const val MIN_MB = 1
    const val MAX_MB = 50
    const val DEFAULT_MB = 25

    private const val PREFS = "mako_requests"
    private const val KEY = "image_budget_mb"

    fun mb(context: Context): Int =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY, DEFAULT_MB).coerceIn(MIN_MB, MAX_MB)

    fun set(context: Context, mb: Int) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY, mb.coerceIn(MIN_MB, MAX_MB)).apply()
    }

    fun bytes(context: Context): Long = mb(context) * 1024L * 1024L
}
