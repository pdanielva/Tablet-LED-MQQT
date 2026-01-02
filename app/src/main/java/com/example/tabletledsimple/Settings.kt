package com.example.tabletledsimple

import android.content.Context
import java.util.UUID

object Settings {
    const val PREFS = "tablet_led_settings"

    const val KEY_URI = "mqtt_uri"
    const val KEY_USERNAME = "mqtt_user"
    const val KEY_PASSWORD = "mqtt_pass"
    const val KEY_BASE_TOPIC = "base_topic"
    const val KEY_DISCOVERY = "enable_discovery"
    const val KEY_UNIQUE_ID = "unique_id"
    const val KEY_DIRTY = "discovery_dirty"

    fun get(ctx: Context, key: String, def: String): String {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(key, def) ?: def
    }

    fun set(ctx: Context, key: String, value: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(key, value).apply()
    }

    fun isDiscoveryEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_DISCOVERY, true)

    fun setDiscovery(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DISCOVERY, enabled).apply()
    }

    /** Stable unique_id for HA discovery (created once). */
    fun uniqueId(ctx: Context): String {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var id = sp.getString(KEY_UNIQUE_ID, null)
        if (id == null) {
            id = "tablet_led_" + UUID.randomUUID().toString().substring(0, 8)
            sp.edit().putString(KEY_UNIQUE_ID, id).apply()
        }
        return id
    }

    /** Mark that discovery should be republished on next (re)connect. */
    fun setDirty(ctx: Context, dirty: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DIRTY, dirty).apply()
    }

    fun consumeDirty(ctx: Context): Boolean {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val dirty = sp.getBoolean(KEY_DIRTY, false)
        if (dirty) sp.edit().putBoolean(KEY_DIRTY, false).apply()
        return dirty
    }
}
