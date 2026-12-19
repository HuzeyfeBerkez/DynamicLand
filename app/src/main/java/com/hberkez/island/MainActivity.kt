package com.hberkez.island

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import kotlin.math.min

class MainActivity : Activity() {

    private lateinit var tabContainers: List<LinearLayout>
    private lateinit var tabButtons: List<TextView>
    private lateinit var permBox: LinearLayout
    private lateinit var toggleBtn: Button
    private lateinit var previewView: PreviewView
    private val sp by lazy { Prefs.sp(this) }
    private var currentTab = 0
    private var hudIdx = 0

    // Siyah & Beyaz Sade Monokrom Tema
    private val cBg = Color.parseColor("#08080A")
    private val cCard = Color.parseColor("#131316")
    private val cCardElevated = Color.parseColor("#1C1C21")
    private val cBorder = Color.parseColor("#27272A")
    private val cWhite = Color.parseColor("#FFFFFF")
    private val cTextMuted = Color.parseColor("#A1A1AA")
    private val cTrackOff = Color.parseColor("#27272A")

    private val samples by lazy {
        listOf(
            HudEvent(HudType.VOLUME, getString(R.string.hud_vol_media), getString(R.string.fmt_percent, 70), 70),
            HudEvent(HudType.BRIGHTNESS, getString(R.string.hud_brightness), getString(R.string.fmt_percent, 80), 80),
            HudEvent(HudType.FAST_CHARGE, getString(R.string.hud_fast_charge_w, 33), getString(R.string.fmt_percent, 64), 64),
            HudEvent(HudType.CHARGING, getString(R.string.hud_charging), getString(R.string.fmt_percent, 45), 45),
            HudEvent(HudType.FULL, getString(R.string.hud_battery_full), getString(R.string.fmt_percent, 100), 100),
            HudEvent(HudType.LOW, getString(R.string.hud_battery_low), getString(R.string.fmt_percent, 20), 20),
            HudEvent(HudType.OVERHEAT, getString(R.string.hud_overheat), "43.2°C"),
            HudEvent(HudType.TORCH_ON, getString(R.string.hud_torch), getString(R.string.hud_on)),
            HudEvent(HudType.HOTSPOT_ON, getString(R.string.hud_hotspot_on), getString(R.string.hud_ap_active)),
            HudEvent(HudType.LOCATION_ON, getString(R.string.hud_location_on), getString(R.string.hud_gps_active)),
            HudEvent(HudType.SAVER_ON, getString(R.string.hud_power_saver), getString(R.string.hud_on)),
            HudEvent(HudType.OFFLINE, getString(R.string.hud_offline), getString(R.string.hud_internet_lost)),
            HudEvent(HudType.ONLINE, getString(R.string.hud_connected), getString(R.string.hud_wifi)),
            HudEvent(HudType.BT_AUDIO, "Redmi Buds 4", getString(R.string.hud_connected)),
            HudEvent(HudType.SILENT, getString(R.string.hud_silent_mode), getString(R.string.hud_ringer_off)),
            HudEvent(HudType.VIBRATE, getString(R.string.hud_vibrate_mode), getString(R.string.hud_ringer_silent)),
            HudEvent(HudType.DND_ON, getString(R.string.hud_dnd), getString(R.string.hud_notifs_off)),
            HudEvent(HudType.AIRPLANE_ON, getString(R.string.hud_airplane), getString(R.string.hud_on)),
            HudEvent(HudType.HEADSET_ON, getString(R.string.hud_headset), getString(R.string.hud_plugged_in))
        )
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val frame = FrameLayout(this).apply {
            setBackgroundColor(cBg)
        }

        val rootCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(28), dp(16), dp(12))
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(TextView(this).apply {
            text = "DynamicLand"
            textSize = 28f
            setTextColor(cWhite)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = -0.02f
        }, LinearLayout.LayoutParams(0, -2, 1f))
        headerRow.addView(TextView(this).apply {
            text = "v1.3"
            textSize = 11.5f
            setTextColor(cBg)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                setColor(cWhite)
                cornerRadius = dp(12).toFloat()
            }
        })
        rootCol.addView(headerRow)

        val tabNames = listOf(
            getString(R.string.tab_general),
            getString(R.string.tab_music),
            getString(R.string.tab_events),
            getString(R.string.tab_live),
            getString(R.string.tab_widget),
            getString(R.string.tab_gestures)
        )
        val tabScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, dp(14), 0, dp(8))
        }
        val tabRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnList = mutableListOf<TextView>()
        tabNames.forEachIndexed { idx, name ->
            val tv = TextView(this).apply {
                text = name
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(9), dp(16), dp(9))
                setOnClickListener { selectTab(idx) }
            }
            btnList.add(tv)
            tabRow.addView(tv, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
        tabButtons = btnList
        tabScroll.addView(tabRow)
        rootCol.addView(tabScroll)

        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val pagesHolder = FrameLayout(this)
        val pages = List(tabNames.size) {
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(4), 0, dp(36))
                visibility = if (it == 0) View.VISIBLE else View.GONE
            }
        }
        tabContainers = pages
        pages.forEach { pagesHolder.addView(it, FrameLayout.LayoutParams(-1, -2)) }
        scroll.addView(pagesHolder)
        rootCol.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        frame.addView(rootCol, FrameLayout.LayoutParams(-1, -1))
        setContentView(frame)

        buildTabGenel(pages[0])
        buildTabMuzik(pages[1])
        buildTabOlaylar(pages[2])
        buildTabCanli(pages[3])
        buildTabWidget(pages[4])
        buildTabHareketler(pages[5])

        selectTab(0)
    }

    private fun selectTab(idx: Int) {
        currentTab = idx
        tabContainers.forEachIndexed { i, v ->
            v.visibility = if (i == idx) View.VISIBLE else View.GONE
            if (i == idx) {
                v.alpha = 0f
                v.animate().alpha(1f).setDuration(140).start()
            }
        }
        tabButtons.forEachIndexed { i, tv ->
            val sel = i == idx
            tv.setTextColor(if (sel) cBg else cTextMuted)
            tv.background = GradientDrawable().apply {
                setColor(if (sel) cWhite else cCard)
                cornerRadius = dp(18).toFloat()
                if (!sel) setStroke(dp(1), cBorder)
            }
        }
    }

    // ================================================================= 1. GENEL
    private fun buildTabGenel(p: LinearLayout) {
        val pc = glassCard(p, getString(R.string.sec_preview))
        previewView = PreviewView(this)
        pc.addView(previewView, LinearLayout.LayoutParams(-1, -2))

        val st = glassCard(p, getString(R.string.sec_status_perms))
        permBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        st.addView(permBox)
        toggleBtn = btn(getString(R.string.btn_start), true) {
            if (IslandBus.service != null) {
                Prefs.setServiceEnabled(this, false)
                stopService(Intent(this, IslandService::class.java))
            } else if (Settings.canDrawOverlays(this) || IslandBus.a11y != null) {
                Prefs.setServiceEnabled(this, true)
                startForegroundService(Intent(this, IslandService::class.java))
            } else {
                Toast.makeText(this, getString(R.string.toast_grant_overlay), Toast.LENGTH_SHORT).show()
            }
            toggleBtn.postDelayed({ refresh() }, 500)
        }
        st.addView(toggleBtn, lp(-1, dp(50), 12))

        val hyper = glassCard(p, getString(R.string.sec_hyperos))
        hyper.addView(btn(getString(R.string.btn_app_info_restricted), false) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }, lp(-1, dp(44), 0))
        hyper.addView(btn(getString(R.string.btn_autostart), false) {
            try {
                val i = Intent().apply {
                    component = ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
                }
                startActivity(i)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }, lp(-1, dp(44), 8))
        hyper.addView(btn(getString(R.string.btn_battery_unrestricted), false) {
            try {
                val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                startActivity(i)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }, lp(-1, dp(44), 8))

        val tr = glassCard(p, getString(R.string.sec_test))
        tr.addView(btn(getString(R.string.btn_test_notif), false) { sendTest() }, lp(-1, dp(44), 0))
        tr.addView(btn(getString(R.string.btn_preview_call), false) {
            IslandBus.service?.demoCall() ?: toastStart()
        }, lp(-1, dp(44), 8))
        tr.addView(btn(getString(R.string.btn_preview_music), false) {
            IslandBus.service?.demoMedia() ?: toastStart()
        }, lp(-1, dp(44), 8))
        tr.addView(btn(getString(R.string.btn_preview_live), false) {
            IslandBus.service?.demoLiveActivity() ?: toastStart()
        }, lp(-1, dp(44), 8))
        tr.addView(btn(getString(R.string.btn_test_hud), false) {
            val s = IslandBus.service
            if (s == null) toastStart() else s.onHud(samples[hudIdx++ % samples.size])
        }, lp(-1, dp(44), 8))

        val size = glassCard(p, getString(R.string.sec_size_pos))
        slider(size, getString(R.string.lbl_width), Prefs.W, 120, 260, 170, "dp")
        slider(size, getString(R.string.lbl_height), Prefs.H, 24, 56, 36, "dp")
        slider(size, getString(R.string.lbl_top_margin), Prefs.TOP, 0, 40, 8, "dp")
        slider(size, getString(R.string.lbl_x_offset), Prefs.X, -60, 60, 0, "dp")

        val polish = glassCard(p, getString(R.string.sec_theme_palette))
        segment(polish, getString(R.string.lbl_theme), Prefs.THEME, listOf(
            getString(R.string.theme_classic),
            getString(R.string.theme_liquid),
            getString(R.string.theme_neon),
            getString(R.string.theme_smoked)
        ), 1)
        segment(polish, getString(R.string.lbl_palette), Prefs.PALETTE, listOf(
            getString(R.string.pal_dynamic),
            getString(R.string.pal_aurora),
            getString(R.string.pal_sunset),
            getString(R.string.pal_emerald),
            getString(R.string.pal_mono)
        ), 0)
        segment(polish, getString(R.string.lbl_open_anim), Prefs.OPEN_ANIM, listOf(
            getString(R.string.anim_spring),
            getString(R.string.anim_punch)
        ), 0)
        slider(polish, getString(R.string.lbl_bounce), Prefs.BOUNCE, 40, 90, 62, "")
        switchRow(polish, getString(R.string.lbl_motion_blur), Prefs.BLUR, true)
        switchRow(polish, getString(R.string.lbl_notif_glow), Prefs.GLOW, true)

        val notifCfg = glassCard(p, getString(R.string.sec_notif_screen))
        switchRow(notifCfg, getString(R.string.lbl_show_lockscreen), Prefs.SHOW_LOCKSCREEN, true)
        switchRow(notifCfg, getString(R.string.lbl_hide_fullscreen), Prefs.HIDE_FULLSCREEN, true)
        switchRow(notifCfg, getString(R.string.lbl_suppress_sys_notif), Prefs.SUPPRESS_SYS_NOTIF, false)
        notifCfg.addView(btn(getString(R.string.btn_phone_floating_notif), false) {
            try {
                val i = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, "com.android.incallui")
                }
                startActivity(i)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }, lp(-1, dp(44), 4))
        switchRow(notifCfg, getString(R.string.lbl_privacy_mode), Prefs.PRIVACY_MODE, false)
        slider(notifCfg, getString(R.string.lbl_notif_duration), Prefs.NOTIF_SEC, 3, 15, 5, getString(R.string.unit_sec))
        val alwaysSizeBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(2), 0, dp(4))
            visibility = if (sp.getBoolean(Prefs.ALWAYS, false)) View.VISIBLE else View.GONE
        }
        slider(alwaysSizeBox, getString(R.string.lbl_idle_width), Prefs.IDLE_W, 60, 260, 110, "dp")
        slider(alwaysSizeBox, getString(R.string.lbl_idle_height), Prefs.IDLE_H, 24, 56, sp.getInt(Prefs.H, 36), "dp")
        switchRow(notifCfg, getString(R.string.lbl_always_visible), Prefs.ALWAYS, false) { on ->
            alwaysSizeBox.visibility = if (on) View.VISIBLE else View.GONE
        }
        notifCfg.addView(alwaysSizeBox, lp(-1, -2))
        switchRow(notifCfg, getString(R.string.lbl_boot_autostart), Prefs.BOOT, false)
        notifCfg.addView(btn(getString(R.string.btn_app_filter), false) {
            startActivity(Intent(this, AppFilterActivity::class.java))
        }, lp(-1, dp(44), 8))

        val prof = glassCard(p, getString(R.string.sec_profiles_backup))
        val profRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        profRow.addView(btn(getString(R.string.prof_mono), false) {
            sp.edit().putInt(Prefs.THEME, 3).putInt(Prefs.PALETTE, 4).putInt(Prefs.COMPACT_STYLE, 0).putBoolean(Prefs.GLOW, true).apply()
            Toast.makeText(this, getString(R.string.toast_applied, getString(R.string.prof_mono)), Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(0, dp(42), 1.15f).apply { marginEnd = dp(6) })
        profRow.addView(btn(getString(R.string.prof_liquid), false) {
            sp.edit().putInt(Prefs.THEME, 1).putInt(Prefs.PALETTE, 0).putInt(Prefs.COMPACT_STYLE, 1).putBoolean(Prefs.GLOW, true).apply()
            Toast.makeText(this, getString(R.string.toast_applied, getString(R.string.prof_liquid)), Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(0, dp(42), 1.15f).apply { marginEnd = dp(6) })
        profRow.addView(btn(getString(R.string.prof_minimal), false) {
            sp.edit().putInt(Prefs.THEME, 0).putInt(Prefs.PALETTE, 0).putInt(Prefs.COMPACT_STYLE, 0).putBoolean(Prefs.GLOW, false).apply()
            Toast.makeText(this, getString(R.string.toast_applied, getString(R.string.prof_minimal)), Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(0, dp(42), 0.95f))
        prof.addView(profRow, lp(-1, -2, 0))

        prof.addView(btn(getString(R.string.btn_backup_clipboard), false) {
            val cm = getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("island_backup", Prefs.exportJson(this)))
            Toast.makeText(this, getString(R.string.toast_copied_clipboard), Toast.LENGTH_SHORT).show()
        }, lp(-1, dp(44), 10))
        prof.addView(btn(getString(R.string.btn_restore_clipboard), false) {
            val cm = getSystemService(ClipboardManager::class.java)
            val txt = cm?.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
            if (Prefs.importJson(this, txt)) {
                Toast.makeText(this, getString(R.string.toast_restored), Toast.LENGTH_SHORT).show()
                recreate()
            } else {
                Toast.makeText(this, getString(R.string.toast_invalid_backup), Toast.LENGTH_SHORT).show()
            }
        }, lp(-1, dp(44), 8))
        prof.addView(btn(getString(R.string.btn_reset), false) {
            sp.edit().clear().apply()
            Toast.makeText(this, getString(R.string.toast_reset), Toast.LENGTH_SHORT).show()
            recreate()
        }, lp(-1, dp(44), 8))
    }

    // ================================================================= 2. MÜZİK
    private fun buildTabMuzik(p: LinearLayout) {
        val mu = glassCard(p, getString(R.string.sec_music_card))
        segment(mu, getString(R.string.lbl_compact_style), Prefs.COMPACT_STYLE, listOf(
            getString(R.string.style_plain),
            getString(R.string.style_gradient),
            getString(R.string.style_glow)
        ), 1)
        slider(mu, getString(R.string.lbl_topright_logo_size), Prefs.TOPRIGHT_SIZE, 24, 56, 50, "dp")
        switchRow(mu, getString(R.string.lbl_wave_bar), Prefs.WAVE, true)
    }

    // ================================================================= 3. OLAYLAR
    private fun buildTabOlaylar(p: LinearLayout) {
        val dim = glassCard(p, getString(R.string.sec_event_size))
        slider(dim, getString(R.string.lbl_hud_extra_w), Prefs.HUD_W, 0, 180, 110, "dp")
        slider(dim, getString(R.string.lbl_hud_extra_h), Prefs.HUD_H, 0, 40, 0, "dp")
        slider(dim, getString(R.string.lbl_hud_duration), Prefs.HUD_SEC, 2, 8, 3, getString(R.string.unit_sec))

        val ev = glassCard(p, getString(R.string.sec_system_events))
        switchRow(ev, getString(R.string.lbl_ev_volume), Prefs.EV_VOLUME, true)
        switchRow(ev, getString(R.string.lbl_ev_brightness), Prefs.EV_BRIGHTNESS, true)
        switchRow(ev, getString(R.string.lbl_ev_torch), Prefs.EV_TORCH, true)
        switchRow(ev, getString(R.string.lbl_ev_hotspot), Prefs.EV_HOTSPOT, true)
        switchRow(ev, getString(R.string.lbl_ev_location), Prefs.EV_LOCATION, true)
        switchRow(ev, getString(R.string.lbl_ev_saver), Prefs.EV_SAVER, true)
        switchRow(ev, getString(R.string.lbl_ev_temp), Prefs.EV_TEMP, true)
        slider(ev, getString(R.string.lbl_temp_threshold), Prefs.TEMP_TH, 35, 50, 42, "°C")
        switchRow(ev, getString(R.string.lbl_ev_charge), Prefs.EV_CHARGE, true)
        switchRow(ev, getString(R.string.lbl_ev_full), Prefs.EV_FULL, true)
        switchRow(ev, getString(R.string.lbl_ev_low), Prefs.EV_LOW, true)
        slider(ev, getString(R.string.lbl_low_pct), Prefs.LOW_PCT, 10, 40, 20, "%")
        switchRow(ev, getString(R.string.lbl_ev_net), Prefs.EV_NET, true)
        switchRow(ev, getString(R.string.lbl_ev_bt), Prefs.EV_BT, true)
        switchRow(ev, getString(R.string.lbl_ev_bt_off), Prefs.EV_BT_OFF, true)
        switchRow(ev, getString(R.string.lbl_ev_ringer), Prefs.EV_RINGER, true)
        switchRow(ev, getString(R.string.lbl_ev_dnd), Prefs.EV_DND, true)
        switchRow(ev, getString(R.string.lbl_ev_air), Prefs.EV_AIR, true)
        switchRow(ev, getString(R.string.lbl_ev_headset), Prefs.EV_HEADSET, true)
        switchRow(ev, getString(R.string.lbl_privacy_dots), Prefs.PRIVACY_DOTS, true)
    }

    // ================================================================= 4. CANLI
    private fun buildTabCanli(p: LinearLayout) {
        val la = glassCard(p, getString(R.string.sec_live_activities))
        switchRow(la, getString(R.string.lbl_live_activities), Prefs.LIVE_ACTIVITIES, true)
        switchRow(la, getString(R.string.lbl_calls), Prefs.CALL_PILL, true)
        switchRow(la, getString(R.string.lbl_live_clock), Prefs.LIVE_CLOCK, true)
        switchRow(la, getString(R.string.lbl_live_navi), Prefs.LIVE_NAVI, true)
        switchRow(la, getString(R.string.lbl_live_rec), Prefs.LIVE_REC, true)
        switchRow(la, getString(R.string.lbl_live_dl), Prefs.LIVE_DL, true)
    }

    // ================================================================= 5. WİDGET
    private fun buildTabWidget(p: LinearLayout) {
        val wCard = glassCard(p, getString(R.string.sec_idle_widget))
        wCard.addView(TextView(this).apply {
            setTextColor(cTextMuted); textSize = 12f
            setPadding(0, 0, 0, dp(6))
            text = getString(R.string.lbl_idle_widget_desc)
        })
        segment(
            wCard, getString(R.string.lbl_widget_type), Prefs.IDLE_WIDGET,
            listOf(
                getString(R.string.widget_none),
                getString(R.string.widget_clock),
                getString(R.string.widget_battery),
                getString(R.string.widget_steps),
                getString(R.string.widget_weather)
            ), 0
        )
        slider(wCard, getString(R.string.lbl_cutout_gap), Prefs.CUTOUT_GAP, 20, 80, 42, "dp")

        val weatherCard = glassCard(p, getString(R.string.sec_weather))
        val cityEt = EditText(this).apply {
            hint = getString(R.string.hint_weather_city)
            setText(sp.getString(Prefs.WEATHER_CITY, ""))
            setTextColor(cWhite); setHintTextColor(cTextMuted)
            background = GradientDrawable().apply {
                setColor(cCardElevated)
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), cBorder)
            }
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        weatherCard.addView(cityEt, lp(-1, -2, 6))

        val statusTv = TextView(this).apply {
            setTextColor(cWhite); textSize = 12.5f
            setPadding(0, dp(8), 0, 0)
            text = sp.getString(Prefs.WEATHER_CACHE, getString(R.string.lbl_weather_waiting))
        }
        weatherCard.addView(statusTv)

        weatherCard.addView(btn(getString(R.string.btn_save_refresh), true) {
            sp.edit().putString(Prefs.WEATHER_CITY, cityEt.text.toString().trim()).apply()
            statusTv.text = getString(R.string.lbl_updating)
            WeatherFetcher.fetchAsync(this, true) { res ->
                runOnUiThread {
                    statusTv.text = res
                    IslandBus.service?.refreshWeather(false)
                }
            }
        }, lp(-1, dp(44), 10))
    }

    // ================================================================= 6. HAREKETLER
    private fun buildTabHareketler(p: LinearLayout) {
        val qCard = glassCard(p, getString(R.string.sec_quick_shortcuts))
        switchRow(qCard, getString(R.string.lbl_quick_panel_enable), Prefs.QUICK_PANEL_ENABLED, true)

        val slotOptions = listOf(
            getString(R.string.slot_torch),
            getString(R.string.slot_screenshot),
            getString(R.string.slot_lock),
            getString(R.string.slot_notifs),
            getString(R.string.slot_qs),
            getString(R.string.slot_sound),
            getString(R.string.slot_camera),
            getString(R.string.slot_calc),
            getString(R.string.slot_open_app)
        )

        buildQuickSlotConfigurator(qCard, getString(R.string.lbl_slot_1), Prefs.QUICK_SLOT_1, Prefs.QUICK_SLOT_1_PKG, Prefs.QUICK_SLOT_1_LABEL, slotOptions, 0)
        buildQuickSlotConfigurator(qCard, getString(R.string.lbl_slot_2), Prefs.QUICK_SLOT_2, Prefs.QUICK_SLOT_2_PKG, Prefs.QUICK_SLOT_2_LABEL, slotOptions, 1)
        buildQuickSlotConfigurator(qCard, getString(R.string.lbl_slot_3), Prefs.QUICK_SLOT_3, Prefs.QUICK_SLOT_3_PKG, Prefs.QUICK_SLOT_3_LABEL, slotOptions, 2)

        val gCard = glassCard(p, getString(R.string.sec_gestures))
        val actions = listOf(
            getString(R.string.act_default),
            getString(R.string.slot_lock),
            getString(R.string.slot_screenshot),
            getString(R.string.slot_notifs),
            getString(R.string.slot_torch),
            getString(R.string.act_quick_panel),
            getString(R.string.act_none)
        )
        spinnerRow(gCard, getString(R.string.lbl_act_tap), Prefs.ACT_TAP, actions, 0)
        spinnerRow(gCard, getString(R.string.lbl_act_double_tap), Prefs.ACT_DOUBLE_TAP, actions, 4)
        spinnerRow(gCard, getString(R.string.lbl_act_long_press), Prefs.ACT_LONG_PRESS, actions, 0)
        spinnerRow(gCard, getString(R.string.lbl_act_swipe_up), Prefs.ACT_SWIPE_UP, actions, 0)
        spinnerRow(gCard, getString(R.string.lbl_act_swipe_down), Prefs.ACT_SWIPE_DOWN, actions, 3)
    }

    private fun buildQuickSlotConfigurator(
        parent: LinearLayout,
        label: String,
        typeKey: String,
        pkgKey: String,
        appLabelKey: String,
        options: List<String>,
        defType: Int
    ) {
        val pickAppBtn = btn("", false) {}
        fun refreshAppBtnText() {
            val chosenName = sp.getString(appLabelKey, "") ?: ""
            pickAppBtn.text = if (chosenName.isNotEmpty()) getString(R.string.fmt_picked_app, chosenName) else getString(R.string.btn_pick_app)
        }
        refreshAppBtnText()
        pickAppBtn.setOnClickListener {
            showAppPickerDialog { pkg, appLabel ->
                sp.edit().putString(pkgKey, pkg).putString(appLabelKey, appLabel).apply()
                refreshAppBtnText()
            }
        }
        pickAppBtn.visibility = if (sp.getInt(typeKey, defType) == 8) View.VISIBLE else View.GONE

        spinnerRow(parent, label, typeKey, options, defType) { selectedIdx ->
            pickAppBtn.visibility = if (selectedIdx == 8) View.VISIBLE else View.GONE
            if (selectedIdx == 8 && (sp.getString(pkgKey, "") ?: "").isEmpty()) {
                showAppPickerDialog { pkg, appLabel ->
                    sp.edit().putString(pkgKey, pkg).putString(appLabelKey, appLabel).apply()
                    refreshAppBtnText()
                }
            }
        }
        parent.addView(pickAppBtn, lp(-1, dp(40), 2).apply { bottomMargin = dp(6) })
    }

    private class AppChoice(val pkg: String, val label: String, val icon: Drawable)

    private fun showAppPickerDialog(onPicked: (String, String) -> Unit) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cCard)
            setPadding(dp(16), dp(16), dp(16), dp(12))
        }
        val titleTv = TextView(this).apply {
            text = getString(R.string.btn_pick_app)
            setTextColor(cWhite)
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(10))
        }
        val searchEt = EditText(this).apply {
            hint = getString(R.string.hint_search)
            setTextColor(cWhite)
            setHintTextColor(cTextMuted)
            background = GradientDrawable().apply {
                setColor(cCardElevated)
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), cBorder)
            }
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val listView = ListView(this).apply {
            divider = null
            dividerHeight = dp(6)
        }
        container.addView(titleTv)
        container.addView(searchEt, lp(-1, -2, 0).apply { bottomMargin = dp(10) })
        container.addView(listView, LinearLayout.LayoutParams(-1, dp(360)))

        val dialog = AlertDialog.Builder(this)
            .setView(container)
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .create()
        dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
            setColor(cCard)
            cornerRadius = dp(20).toFloat()
            setStroke(dp(1), cBorder)
        })
        dialog.show()

        val allApps = mutableListOf<AppChoice>()
        val filteredApps = mutableListOf<AppChoice>()
        val adapter = object : BaseAdapter() {
            override fun getCount() = filteredApps.size
            override fun getItem(pos: Int) = filteredApps[pos]
            override fun getItemId(pos: Int) = pos.toLong()
            override fun getView(pos: Int, convertView: View?, parent: ViewGroup): View {
                val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    background = GradientDrawable().apply {
                        setColor(cCardElevated)
                        cornerRadius = dp(14).toFloat()
                    }
                    addView(ImageView(this@MainActivity), LinearLayout.LayoutParams(dp(34), dp(34)))
                    addView(TextView(this@MainActivity).apply {
                        setTextColor(cWhite)
                        textSize = 14f
                        setPadding(dp(12), 0, 0, 0)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                }
                val item = filteredApps[pos]
                (row.getChildAt(0) as ImageView).setImageDrawable(item.icon)
                (row.getChildAt(1) as TextView).text = item.label
                return row
            }
        }
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, pos, _ ->
            val picked = filteredApps[pos]
            onPicked(picked.pkg, picked.label)
            dialog.dismiss()
        }

        searchEt.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val q = (s?.toString() ?: "").trim().lowercase()
                filteredApps.clear()
                if (q.isEmpty()) filteredApps.addAll(allApps)
                else filteredApps.addAll(allApps.filter { it.label.lowercase().contains(q) })
                adapter.notifyDataSetChanged()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        Thread {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val loaded = pm.queryIntentActivities(intent, 0)
                .filter { it.activityInfo.packageName != packageName }
                .distinctBy { it.activityInfo.packageName }
                .map { AppChoice(it.activityInfo.packageName, it.loadLabel(pm).toString(), it.loadIcon(pm)) }
                .sortedBy { it.label.lowercase() }
            runOnUiThread {
                allApps.clear(); allApps.addAll(loaded)
                filteredApps.clear(); filteredApps.addAll(loaded)
                adapter.notifyDataSetChanged()
            }
        }.start()
    }

    private fun showAccessibilityDisclosure() {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.dlg_a11y_title))
            .setMessage(getString(R.string.dlg_a11y_msg))
            .setPositiveButton(getString(R.string.btn_go_settings)) { _, _ ->
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        if (Prefs.isServiceEnabled(this) && IslandBus.service == null &&
            (Settings.canDrawOverlays(this) || IslandBus.a11y != null)
        ) {
            IslandService.ensureRunning(this)
            toggleBtn.postDelayed({ refresh() }, 400)
        }
        refresh()
    }

    private fun toastStart() {
        Toast.makeText(this, getString(R.string.toast_press_start), Toast.LENGTH_SHORT).show()
    }

    private fun lp(w: Int, h: Int, topDp: Int = 0) =
        LinearLayout.LayoutParams(w, h).apply { topMargin = dp(topDp) }

    private fun glassCard(parent: LinearLayout, title: String?): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                setColor(cCard)
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), cBorder)
            }
        }
        if (title != null) {
            c.addView(TextView(this).apply {
                text = title; textSize = 11f; setTextColor(cTextMuted)
                letterSpacing = 0.12f; typeface = Typeface.DEFAULT_BOLD
                setPadding(0, 0, 0, dp(8))
            })
        }
        parent.addView(c, lp(-1, -2, 10))
        return c
    }

    private fun btn(label: String, primary: Boolean, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(if (primary) cBg else cWhite)
        textSize = 14f
        typeface = if (primary) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        stateListAnimator = null
        background = if (primary) GradientDrawable().apply {
            setColor(cWhite)
            cornerRadius = dp(20).toFloat()
        } else GradientDrawable().apply {
            setColor(cCardElevated)
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), cBorder)
        }
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(80).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
            }
            false
        }
        setOnClickListener { onClick() }
    }

    private fun slider(parent: LinearLayout, label: String, key: String, lo: Int, hi: Int, def: Int, unit: String) {
        val tv = TextView(this).apply { setTextColor(cWhite); textSize = 13.5f; setPadding(0, dp(6), 0, 0) }
        val sb = SeekBar(this)
        sb.min = lo
        sb.max = hi
        sb.progress = sp.getInt(key, def)
        sb.progressTintList = ColorStateList.valueOf(cWhite)
        sb.progressBackgroundTintList = ColorStateList.valueOf(cTrackOff)
        sb.thumbTintList = ColorStateList.valueOf(cWhite)
        tv.text = "$label   ${sb.progress}$unit"
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                tv.text = "$label   $p$unit"
                if (fromUser) {
                    sp.edit().putInt(key, p).apply()
                    if (::previewView.isInitialized) previewView.invalidate()
                }
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        parent.addView(tv)
        parent.addView(sb, lp(-1, -2))
    }

    private fun switchRow(
        parent: LinearLayout,
        label: String,
        key: String,
        def: Boolean,
        onChanged: ((Boolean) -> Unit)? = null
    ) {
        val sw = Switch(this).apply {
            text = label
            setTextColor(cWhite)
            textSize = 14f
            isChecked = sp.getBoolean(key, def)
            setPadding(0, dp(7), 0, dp(7))
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(cWhite, Color.parseColor("#71717A"))
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Color.parseColor("#52525B"), cTrackOff)
            )
            setOnCheckedChangeListener { _, c ->
                sp.edit().putBoolean(key, c).apply()
                onChanged?.invoke(c)
            }
        }
        parent.addView(sw, lp(-1, -2))
    }

    private fun segment(parent: LinearLayout, label: String, key: String, options: List<String>, def: Int) {
        parent.addView(TextView(this).apply {
            text = label; setTextColor(cWhite); textSize = 13.5f
            setPadding(0, dp(8), 0, dp(5))
        })
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = GradientDrawable().apply {
                setColor(cBg)
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), cBorder)
            }
        }
        val tvs = ArrayList<TextView>()
        fun restyle() {
            val cur = sp.getInt(key, def)
            tvs.forEachIndexed { i, t ->
                val active = i == cur
                t.background = if (active) GradientDrawable().apply {
                    setColor(cWhite); cornerRadius = dp(13).toFloat()
                } else null
                t.setTextColor(if (active) cBg else cTextMuted)
                t.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
        }
        options.forEachIndexed { i, o ->
            val t = TextView(this).apply {
                text = o; gravity = Gravity.CENTER; textSize = 11.5f
                setPadding(0, dp(8), 0, dp(8))
                setOnClickListener { sp.edit().putInt(key, i).apply(); restyle() }
            }
            tvs.add(t)
            row.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        }
        restyle()
        parent.addView(row, lp(-1, -2))
    }

    private fun spinnerRow(
        parent: LinearLayout,
        label: String,
        key: String,
        options: List<String>,
        def: Int,
        onSelected: ((Int) -> Unit)? = null
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        row.addView(TextView(this).apply {
            text = label; setTextColor(cWhite); textSize = 13.5f
        }, LinearLayout.LayoutParams(0, -2, 1f))

        val spinner = Spinner(this).apply {
            backgroundTintList = ColorStateList.valueOf(cWhite)
        }
        val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, options) {
            override fun getView(pos: Int, convertView: View?, p: ViewGroup): View {
                val v = super.getView(pos, convertView, p) as TextView
                v.setTextColor(cWhite); v.textSize = 12.5f
                return v
            }
        }
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = adapter
        spinner.setSelection(sp.getInt(key, def).coerceIn(0, options.size - 1))
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p0: AdapterView<*>?, p1: View?, pos: Int, id: Long) {
                sp.edit().putInt(key, pos).apply()
                onSelected?.invoke(pos)
            }
            override fun onNothingSelected(p0: AdapterView<*>?) {}
        }
        row.addView(spinner, LinearLayout.LayoutParams(-2, -2))
        parent.addView(row)
    }

    private fun permRow(label: String, ok: Boolean, onClick: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        row.addView(TextView(this).apply {
            text = if (ok) "●" else "○"
            textSize = 14f
            setTextColor(if (ok) cWhite else cTextMuted)
            setPadding(0, 0, dp(10), 0)
        })
        row.addView(TextView(this).apply {
            text = label
            setTextColor(if (ok) cWhite else cTextMuted)
            textSize = 14f
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (!ok) row.addView(btn(getString(R.string.btn_setup), false, onClick), LinearLayout.LayoutParams(-2, dp(36)))
        permBox.addView(row)
    }

    private fun refresh() {
        permBox.removeAllViews()
        val overlay = Settings.canDrawOverlays(this)
        val listener = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
            ?.contains(packageName) == true
        val notifOk = Build.VERSION.SDK_INT < 33 ||
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val btOk = Build.VERSION.SDK_INT < 31 ||
                checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        val a11yOn = Settings.Secure.getString(contentResolver, "enabled_accessibility_services")
            ?.contains(packageName) == true
        val writeSettingsOk = Settings.System.canWrite(this)
        val stepOk = Build.VERSION.SDK_INT < 29 ||
                checkSelfPermission(android.Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED
        val batteryOptOk = getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) == true

        permRow(getString(R.string.perm_overlay), overlay) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        permRow(getString(R.string.perm_notif_access), listener) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        permRow(getString(R.string.perm_a11y), a11yOn) {
            showAccessibilityDisclosure()
        }
        permRow(getString(R.string.perm_battery_opt), batteryOptOk) {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            permRow(getString(R.string.perm_post_notif), notifOk) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
            }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            permRow(getString(R.string.perm_bt_connect), btOk) {
                requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), 2)
            }
        }
        permRow(getString(R.string.perm_write_settings), writeSettingsOk) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS))
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            permRow(getString(R.string.perm_steps), stepOk) {
                requestPermissions(arrayOf(android.Manifest.permission.ACTIVITY_RECOGNITION), 3)
            }
        }
        toggleBtn.text = getString(if (IslandBus.service != null) R.string.btn_stop else R.string.btn_start)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        refresh()
    }

    private var testCount = 0
    private val testSenders by lazy {
        listOf(
            Triple("WhatsApp", getString(R.string.demo_notif_1_sender), getString(R.string.demo_notif_1_text)),
            Triple("Instagram", getString(R.string.demo_notif_2_sender), getString(R.string.demo_notif_2_text)),
            Triple("Telegram", getString(R.string.demo_notif_3_sender), getString(R.string.demo_notif_3_text))
        )
    }

    private fun sendTest() {
        val svc = IslandBus.service
        if (svc == null) {
            toastStart()
            return
        }
        val item = testSenders[testCount++ % testSenders.size]
        val pi = PendingIntent.getActivity(this, testCount, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        svc.onNotification(
            IslandEvent(
                packageName, item.first, item.second, item.third,
                getDrawable(android.R.drawable.sym_def_app_icon), null, pi,
                listOf(getString(R.string.demo_action_open) to pi), "demo_notif_$testCount"
            )
        )
    }
}

class PreviewView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val sp = Prefs.sp(context)
    private val pillRect = RectF()
    private val phone = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#18181C") }
    private val phoneBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.parseColor("#2E2E34"); strokeWidth = d
    }
    private val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#08080A") }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.parseColor("#55FFFFFF"); strokeWidth = d
    }
    private val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = 1.5f * d
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(wSpec), (96 * d).toInt())
    }

    override fun onDraw(c: Canvas) {
        val w = sp.getInt(Prefs.W, 170) * d
        val h = sp.getInt(Prefs.H, 36) * d
        val top = sp.getInt(Prefs.TOP, 8) * d
        val x = sp.getInt(Prefs.X, 0) * d
        val cx = width / 2f
        val phoneW = min(width - 24 * d, 340 * d)
        val py = 6 * d
        c.drawRoundRect(cx - phoneW / 2, py, cx + phoneW / 2, height + 60 * d, 32 * d, 32 * d, phone)
        c.drawRoundRect(cx - phoneW / 2, py, cx + phoneW / 2, height + 60 * d, 32 * d, 32 * d, phoneBorder)
        c.drawCircle(cx, py + 24 * d, 9 * d, ring)
        c.drawCircle(cx, py + 24 * d, 7 * d, hole)
        pillRect.set(cx + x - w / 2, py + top, cx + x + w / 2, py + top + h)
        c.drawRoundRect(pillRect, h / 2, h / 2, pill)
        c.drawRoundRect(pillRect, h / 2, h / 2, edge)
    }
}
