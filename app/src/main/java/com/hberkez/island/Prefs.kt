package com.hberkez.island

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

object Prefs {
    // boyut / konum
    const val W = "w"
    const val H = "h"
    const val IDLE_W = "idle_w"
    const val IDLE_H = "idle_h"
    const val TOP = "top"
    const val X = "x"
    const val BOUNCE = "bounce"
    const val TOPRIGHT_SIZE = "topright_size"   // 20..56 dp (varsayılan 50)

    // genel & görsel cila
    const val ALWAYS = "always"
    const val SHOW_LOCKSCREEN = "show_lockscreen"
    const val GLOW = "glow"
    const val BLUR = "blur"
    const val BOOT = "boot"
    const val BLOCKED = "blocked"
    const val SUPPRESS_SYS_NOTIF = "suppress_sys_notif"
    const val PRIVACY_MODE = "privacy_mode"
    const val HIDE_FULLSCREEN = "hide_fullscreen"
    const val NOTIF_SEC = "notif_sec"           // 3..15 sn
    const val THEME = "theme"                   // 0 Klasik, 1 Liquid Glass, 2 Neon Kenar, 3 Koyu Cam
    const val PALETTE = "palette"               // 0 Dinamik, 1 Aurora, 2 Gün Batımı, 3 Zümrüt, 4 Siyah-Beyaz
    const val OPEN_ANIM = "open_anim"           // 0 Yaylanma, 1 Kameradan Doğma

    // müzik görünümü & favoriler
    const val COMPACT_STYLE = "compact_style"   // 0 sade, 1 gradyan, 2 parıltı
    const val WAVE = "wave"
    const val FAV_TRACKS = "fav_tracks"

    // canlı etkinlikler & aramalar
    const val LIVE_ACTIVITIES = "live_activities"
    const val CALL_PILL = "call_pill"
    const val LIVE_CLOCK = "live_clock"
    const val LIVE_NAVI = "live_navi"
    const val LIVE_REC = "live_rec"
    const val LIVE_DL = "live_dl"

    // sistem olayları (HUD)
    const val HUD_W = "hud_w"
    const val HUD_H = "hud_h"
    const val HUD_SEC = "hud_sec"
    const val EV_VOLUME = "ev_volume"
    const val EV_BRIGHTNESS = "ev_brightness"
    const val EV_TORCH = "ev_torch"
    const val EV_HOTSPOT = "ev_hotspot"
    const val EV_LOCATION = "ev_location"
    const val EV_SAVER = "ev_saver"
    const val EV_TEMP = "ev_temp"
    const val TEMP_TH = "temp_th"
    const val EV_CHARGE = "ev_charge"
    const val EV_FULL = "ev_full"
    const val EV_LOW = "ev_low"
    const val LOW_PCT = "low_pct"
    const val EV_NET = "ev_net"
    const val EV_BT = "ev_bt"
    const val EV_BT_OFF = "ev_bt_off"
    const val EV_RINGER = "ev_ringer"
    const val EV_DND = "ev_dnd"
    const val EV_AIR = "ev_air"
    const val EV_HEADSET = "ev_headset"
    const val PRIVACY_DOTS = "privacy_dots"

    // boşta duran ada widget'ları
    const val IDLE_WIDGET = "idle_widget"
    const val CUTOUT_GAP = "cutout_gap"
    const val WEATHER_CITY = "weather_city"
    const val WEATHER_CACHE = "weather_cache"
    const val WEATHER_TIME = "weather_time"

    // özelleştirilebilir hızlı kısayollar
    const val QUICK_PANEL_ENABLED = "quick_panel_enabled"
    const val QUICK_SLOT_1 = "quick_slot_1"
    const val QUICK_SLOT_2 = "quick_slot_2"
    const val QUICK_SLOT_3 = "quick_slot_3"
    const val QUICK_SLOT_1_PKG = "quick_slot_1_pkg"
    const val QUICK_SLOT_2_PKG = "quick_slot_2_pkg"
    const val QUICK_SLOT_3_PKG = "quick_slot_3_pkg"
    const val QUICK_SLOT_1_LABEL = "quick_slot_1_label"
    const val QUICK_SLOT_2_LABEL = "quick_slot_2_label"
    const val QUICK_SLOT_3_LABEL = "quick_slot_3_label"

    // hareket atamaları
    const val ACT_TAP = "act_tap"
    const val ACT_DOUBLE_TAP = "act_double_tap"
    const val ACT_LONG_PRESS = "act_long_press"
    const val ACT_SWIPE_UP = "act_swipe_up"
    const val ACT_SWIPE_DOWN = "act_swipe_down"

    // servis canlı kalma durumu
    const val SERVICE_ENABLED = "service_enabled"

    @Volatile
    private var cachedBlocked: Set<String>? = null

    fun sp(c: Context): SharedPreferences = c.applicationContext.getSharedPreferences("island_prefs", Context.MODE_PRIVATE)

    fun isServiceEnabled(c: Context): Boolean = sp(c).getBoolean(SERVICE_ENABLED, false)

    fun setServiceEnabled(c: Context, enabled: Boolean) {
        sp(c).edit().putBoolean(SERVICE_ENABLED, enabled).apply()
    }

    fun blocked(c: Context): Set<String> {
        cachedBlocked?.let { return it }
        val set = HashSet(sp(c).getStringSet(BLOCKED, emptySet()) ?: emptySet())
        cachedBlocked = set
        return set
    }

    fun setBlocked(c: Context, s: Set<String>) {
        val copy = HashSet(s)
        cachedBlocked = copy
        sp(c).edit().putStringSet(BLOCKED, copy).apply()
    }

    fun isFav(c: Context, trackKey: String): Boolean {
        return (sp(c).getStringSet(FAV_TRACKS, emptySet()) ?: emptySet()).contains(trackKey)
    }

    fun toggleFav(c: Context, trackKey: String): Boolean {
        val set = HashSet(sp(c).getStringSet(FAV_TRACKS, emptySet()) ?: emptySet())
        val added = if (set.contains(trackKey)) { set.remove(trackKey); false } else { set.add(trackKey); true }
        sp(c).edit().putStringSet(FAV_TRACKS, set).apply()
        return added
    }

    fun exportJson(c: Context): String {
        val obj = JSONObject()
        for ((k, v) in sp(c).all) {
            if (k == BLOCKED || k == FAV_TRACKS) continue
            obj.put(k, v)
        }
        return obj.toString()
    }

    fun importJson(c: Context, jsonStr: String): Boolean {
        return try {
            val obj = JSONObject(jsonStr)
            val ed = sp(c).edit()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                when (val v = obj.get(k)) {
                    is Boolean -> ed.putBoolean(k, v)
                    is Int -> ed.putInt(k, v)
                    is Long -> ed.putLong(k, v)
                    is Double -> ed.putFloat(k, v.toFloat())
                    is String -> ed.putString(k, v)
                }
            }
            ed.apply()
            true
        } catch (_: Exception) {
            false
        }
    }
}
