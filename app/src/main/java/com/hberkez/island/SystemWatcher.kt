package com.hberkez.island

import android.app.NotificationManager
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import kotlin.math.abs

/** Şarj (Watt bilgisi), pil, sıcaklık, internet, bluetooth, ses/parlaklık, el feneri, hotspot, konum, pil tasarrufu, DND, uçak modu, kulaklık olaylarını izler. */
class SystemWatcher(
    private val ctx: Context,
    private val onTorchStateChanged: ((Boolean) -> Unit)? = null,
    private val onEvent: (HudEvent) -> Unit
) {

    private val handler = Handler(Looper.getMainLooper())
    private val sp = Prefs.sp(ctx)
    private val receivers = mutableListOf<BroadcastReceiver>()

    private var lastBatPct = -1
    private var lastBatTempTenths = Int.MIN_VALUE
    private var lastPlugged = false
    private var fullSent = false
    private var lowSent = false
    private var overheatSent = false
    private var lastRinger = -1
    private var lastDnd = false
    private var lastAir = false
    private var lastHeadset = false
    private var lastPowerSave = false
    private var lastLocationOn = false
    private var lastHotspotOn = false
    private var online = true
    private var wasOffline = false
    private var lastBtKey = ""
    private var lastBtTime = 0L
    private var lastVolPct = -1
    private var lastBriPct = -1
    private var cm: ConnectivityManager? = null
    private var netCb: ConnectivityManager.NetworkCallback? = null
    private var briObserver: ContentObserver? = null

    private var camManager: CameraManager? = null
    var torchCamId: String? = null
        private set
    var isTorchOn: Boolean = false
        private set
    private var torchInitialized = false

    private val torchCb = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId != torchCamId) return
            if (!torchInitialized) {
                torchInitialized = true
                isTorchOn = enabled
                onTorchStateChanged?.invoke(enabled)
                return
            }
            if (enabled != isTorchOn) {
                isTorchOn = enabled
                onTorchStateChanged?.invoke(enabled)
                if (on(Prefs.EV_TORCH)) {
                    fire(
                        if (enabled) HudEvent(HudType.TORCH_ON, ctx.getString(R.string.hud_torch), ctx.getString(R.string.hud_on))
                        else HudEvent(HudType.TORCH_OFF, ctx.getString(R.string.hud_torch), ctx.getString(R.string.hud_off))
                    )
                }
            }
        }
    }

    fun toggleTorch(): Boolean {
        val id = torchCamId ?: return false
        return try {
            camManager?.setTorchMode(id, !isTorchOn)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun on(key: String) = sp.getBoolean(key, true)

    private fun fire(e: HudEvent) {
        handler.post { onEvent(e) }
    }

    private fun reg(filter: IntentFilter, r: (Intent) -> Unit): Intent? {
        val rc = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { r(i) }
        }
        receivers.add(rc)
        return if (Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(rc, filter, Context.RECEIVER_EXPORTED)
        } else {
            ctx.registerReceiver(rc, filter)
        }
    }

    fun start() {
        // ---- pil / şarj / hızlı şarj watt / sıcaklık
        val b = reg(IntentFilter(Intent.ACTION_BATTERY_CHANGED)) { onBattery(it, true) }
        if (b != null) onBattery(b, false)

        // ---- pil tasarrufu
        val pm = ctx.getSystemService(PowerManager::class.java)
        lastPowerSave = pm?.isPowerSaveMode == true
        reg(IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)) {
            val ps = pm?.isPowerSaveMode == true
            if (ps != lastPowerSave) {
                lastPowerSave = ps
                if (on(Prefs.EV_SAVER)) {
                    fire(
                        if (ps) HudEvent(HudType.SAVER_ON, ctx.getString(R.string.hud_power_saver), ctx.getString(R.string.hud_on))
                        else HudEvent(HudType.SAVER_OFF, ctx.getString(R.string.hud_power_saver), ctx.getString(R.string.hud_off))
                    )
                }
            }
        }

        // ---- konum (GPS)
        val lm = ctx.getSystemService(LocationManager::class.java)
        lastLocationOn = isLocationEnabled(lm)
        reg(IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION)) {
            val loc = isLocationEnabled(lm)
            if (loc != lastLocationOn) {
                lastLocationOn = loc
                if (on(Prefs.EV_LOCATION)) {
                    fire(
                        if (loc) HudEvent(HudType.LOCATION_ON, ctx.getString(R.string.hud_location_on), ctx.getString(R.string.hud_gps_active))
                        else HudEvent(HudType.LOCATION_OFF, ctx.getString(R.string.hud_location_off), ctx.getString(R.string.hud_gps_off))
                    )
                }
            }
        }

        // ---- hotspot (Wi-Fi AP)
        lastHotspotOn = isHotspotEnabled()
        reg(IntentFilter("android.net.wifi.WIFI_AP_STATE_CHANGED")) { i ->
            val state = i.getIntExtra("wifi_state", -1)
            val apOn = when (state) {
                13 -> true   // WIFI_AP_STATE_ENABLED
                11 -> false  // WIFI_AP_STATE_DISABLED
                else -> return@reg
            }
            if (apOn != lastHotspotOn) {
                lastHotspotOn = apOn
                if (on(Prefs.EV_HOTSPOT)) {
                    fire(
                        if (apOn) HudEvent(HudType.HOTSPOT_ON, ctx.getString(R.string.hud_hotspot_on), ctx.getString(R.string.hud_ap_active))
                        else HudEvent(HudType.HOTSPOT_OFF, ctx.getString(R.string.hud_hotspot_off), ctx.getString(R.string.hud_ap_off))
                    )
                }
            }
        }

        // ---- el feneri (tek kayıt - IslandService ile paylaşılır)
        try {
            camManager = ctx.getSystemService(CameraManager::class.java)
            torchCamId = camManager?.cameraIdList?.firstOrNull { id ->
                camManager?.getCameraCharacteristics(id)?.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            if (torchCamId != null) camManager?.registerTorchCallback(torchCb, handler)
        } catch (_: Exception) {}

        // ---- ekran parlaklığı
        lastBriPct = readBrightnessPct()
        briObserver = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                if (!on(Prefs.EV_BRIGHTNESS)) return
                val pct = readBrightnessPct()
                if (pct >= 0 && abs(pct - lastBriPct) >= 2) {
                    lastBriPct = pct
                    fire(HudEvent(HudType.BRIGHTNESS, ctx.getString(R.string.hud_brightness), ctx.getString(R.string.fmt_percent, pct), pct))
                }
            }
        }
        try {
            ctx.contentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS),
                false,
                briObserver!!
            )
        } catch (_: Exception) {}

        // ---- internet
        cm = ctx.getSystemService(ConnectivityManager::class.java)
        try {
            val active = cm?.activeNetwork
            online = if (active == null) true
            else cm?.getNetworkCapabilities(active)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ?: true
        } catch (_: Exception) {}
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val valid = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                val label = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> ctx.getString(R.string.hud_wifi)
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> ctx.getString(R.string.hud_mobile_data)
                    else -> null
                }
                handler.post { setOnline(valid, label) }
            }
            override fun onLost(network: Network) { handler.post { setOnline(false, null) } }
        }
        try { cm?.registerDefaultNetworkCallback(cb); netCb = cb } catch (_: Exception) {}

        // ---- bluetooth
        reg(IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED)) { onBt(it, true) }
        reg(IntentFilter(BluetoothDevice.ACTION_ACL_DISCONNECTED)) { onBt(it, false) }

        // ---- zil modu & ses seviyesi
        val audio = ctx.getSystemService(AudioManager::class.java)
        lastRinger = audio.ringerMode
        lastVolPct = (audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100) /
                audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)

        reg(IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION)) { i ->
            val m = i.getIntExtra(AudioManager.EXTRA_RINGER_MODE, -1)
            if (m != -1 && m != lastRinger) {
                lastRinger = m
                if (on(Prefs.EV_RINGER)) {
                    fire(
                        when (m) {
                            AudioManager.RINGER_MODE_SILENT -> HudEvent(HudType.SILENT, ctx.getString(R.string.hud_silent_mode), ctx.getString(R.string.hud_ringer_off))
                            AudioManager.RINGER_MODE_VIBRATE -> HudEvent(HudType.VIBRATE, ctx.getString(R.string.hud_vibrate_mode), ctx.getString(R.string.hud_ringer_silent))
                            else -> HudEvent(HudType.RING, ctx.getString(R.string.hud_ring_mode), ctx.getString(R.string.hud_sound_on))
                        }
                    )
                }
            }
        }

        reg(IntentFilter("android.media.VOLUME_CHANGED_ACTION")) { i ->
            if (!on(Prefs.EV_VOLUME)) return@reg
            val stream = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1)
            if (stream != AudioManager.STREAM_MUSIC && stream != AudioManager.STREAM_RING && stream != AudioManager.STREAM_VOICE_CALL) return@reg
            val cur = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1)
            val prev = i.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1)
            if (cur < 0 || cur == prev) return@reg
            val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
            val pct = (cur * 100 / max).coerceIn(0, 100)
            if (pct != lastVolPct) {
                lastVolPct = pct
                val label = when (stream) {
                    AudioManager.STREAM_VOICE_CALL -> ctx.getString(R.string.hud_vol_call)
                    AudioManager.STREAM_RING -> ctx.getString(R.string.hud_vol_ring)
                    else -> ctx.getString(R.string.hud_vol_media)
                }
                fire(HudEvent(HudType.VOLUME, label, ctx.getString(R.string.fmt_percent, pct), pct))
            }
        }

        // ---- rahatsız etme (bildirimleri kapat/aç)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        lastDnd = isDnd(nm.currentInterruptionFilter)
        reg(IntentFilter(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)) {
            val dnd = isDnd(nm.currentInterruptionFilter)
            if (dnd != lastDnd) {
                lastDnd = dnd
                if (on(Prefs.EV_DND)) {
                    fire(
                        if (dnd) HudEvent(HudType.DND_ON, ctx.getString(R.string.hud_dnd), ctx.getString(R.string.hud_notifs_off))
                        else HudEvent(HudType.DND_OFF, ctx.getString(R.string.hud_notifs_on), ctx.getString(R.string.hud_dnd_off))
                    )
                }
            }
        }

        // ---- uçak modu
        lastAir = Settings.Global.getInt(ctx.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        reg(IntentFilter(Intent.ACTION_AIRPLANE_MODE_CHANGED)) { i ->
            val s = i.getBooleanExtra("state", false)
            if (s != lastAir) {
                lastAir = s
                if (on(Prefs.EV_AIR)) {
                    fire(
                        if (s) HudEvent(HudType.AIRPLANE_ON, ctx.getString(R.string.hud_airplane), ctx.getString(R.string.hud_on))
                        else HudEvent(HudType.AIRPLANE_OFF, ctx.getString(R.string.hud_airplane), ctx.getString(R.string.hud_off))
                    )
                }
            }
        }

        // ---- kablolu kulaklık
        val h = reg(IntentFilter(Intent.ACTION_HEADSET_PLUG)) { i ->
            val s = i.getIntExtra("state", 0) == 1
            if (s != lastHeadset) {
                lastHeadset = s
                if (on(Prefs.EV_HEADSET)) {
                    fire(
                        if (s) HudEvent(HudType.HEADSET_ON, i.getStringExtra("name") ?: ctx.getString(R.string.hud_headset), ctx.getString(R.string.hud_plugged_in))
                        else HudEvent(HudType.HEADSET_OFF, ctx.getString(R.string.hud_headset), ctx.getString(R.string.hud_unplugged))
                    )
                }
            }
        }
        lastHeadset = h?.getIntExtra("state", 0) == 1
    }

    fun stop() {
        receivers.forEach { try { ctx.unregisterReceiver(it) } catch (_: Exception) {} }
        receivers.clear()
        netCb?.let { try { cm?.unregisterNetworkCallback(it) } catch (_: Exception) {} }
        netCb = null
        briObserver?.let { try { ctx.contentResolver.unregisterContentObserver(it) } catch (_: Exception) {} }
        briObserver = null
        try { camManager?.unregisterTorchCallback(torchCb) } catch (_: Exception) {}
        handler.removeCallbacksAndMessages(null)
    }

    private fun isDnd(f: Int) =
        f != NotificationManager.INTERRUPTION_FILTER_ALL && f != NotificationManager.INTERRUPTION_FILTER_UNKNOWN

    private fun isLocationEnabled(lm: LocationManager?): Boolean {
        if (lm == null) return false
        return if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled
        else lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    private fun isHotspotEnabled(): Boolean {
        return try {
            val wm = ctx.applicationContext.getSystemService(WifiManager::class.java)
            val m = wm?.javaClass?.getDeclaredMethod("isWifiApEnabled")
            m?.isAccessible = true
            (m?.invoke(wm) as? Boolean) == true
        } catch (_: Exception) {
            false
        }
    }

    private fun readBrightnessPct(): Int {
        return try {
            val raw = Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1)
            if (raw < 0) -1 else (raw * 100 / 255).coerceIn(0, 100)
        } catch (_: Exception) {
            -1
        }
    }

    // ------------------------------------------------------------------ pil, watt & sıcaklık
    private fun onBattery(i: Intent, notify: Boolean) {
        val lvl = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (lvl < 0 || scale <= 0) return
        val pct = lvl * 100 / scale
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val tempTenths = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)

        // Değişiklik olmayan tekrarlı pil yayınlarını (voltaj dalgalanması vb.) hemen atla
        if (notify && pct == lastBatPct && plugged == lastPlugged && abs(tempTenths - lastBatTempTenths) < 5) {
            return
        }
        lastBatPct = pct
        lastBatTempTenths = tempTenths

        val th = sp.getInt(Prefs.LOW_PCT, 20)
        val tempC = tempTenths / 10f
        val tempTh = sp.getInt(Prefs.TEMP_TH, 42)
        if (tempC >= tempTh) {
            if (!overheatSent) {
                overheatSent = true
                if (notify && on(Prefs.EV_TEMP)) {
                    fire(HudEvent(HudType.OVERHEAT, ctx.getString(R.string.hud_overheat), String.format("%.1f°C", tempC)))
                }
            }
        } else if (tempC <= tempTh - 2f) {
            overheatSent = false
        }

        if (plugged != lastPlugged) {
            lastPlugged = plugged
            if (notify && plugged && on(Prefs.EV_CHARGE)) {
                val watts = estimateChargeWatts(i)
                val pctStr = ctx.getString(R.string.fmt_percent, pct)
                if (watts >= 15) {
                    fire(HudEvent(HudType.FAST_CHARGE, ctx.getString(R.string.hud_fast_charge_w, watts), pctStr, pct))
                } else if (watts > 0) {
                    fire(HudEvent(HudType.CHARGING, ctx.getString(R.string.hud_charging_w, watts), pctStr, pct))
                } else {
                    fire(HudEvent(HudType.CHARGING, ctx.getString(R.string.hud_charging), pctStr, pct))
                }
            }
        }
        if (plugged && pct >= 100) {
            if (!fullSent) {
                fullSent = true
                if (notify && on(Prefs.EV_FULL)) fire(HudEvent(HudType.FULL, ctx.getString(R.string.hud_battery_full), ctx.getString(R.string.fmt_percent, 100), 100))
            }
        } else {
            fullSent = false
        }
        if (!plugged && pct <= th) {
            if (!lowSent) {
                lowSent = true
                if (notify && on(Prefs.EV_LOW)) fire(HudEvent(HudType.LOW, ctx.getString(R.string.hud_battery_low), ctx.getString(R.string.fmt_percent, pct), pct))
            }
        } else {
            lowSent = false
        }
    }

    private fun estimateChargeWatts(i: Intent): Int {
        return try {
            val bm = ctx.getSystemService(BatteryManager::class.java)
            val voltageMv = i.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
            var currentUa = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
            if (currentUa == Int.MIN_VALUE) currentUa = 0
            val absUa = abs(currentUa)
            val amps = if (absUa > 10_000) absUa / 1_000_000f else absUa / 1000f
            val volts = if (voltageMv > 100) voltageMv / 1000f else 5f
            val watts = (volts * amps).toInt()
            if (watts in 1..150) watts else 0
        } catch (_: Exception) {
            0
        }
    }

    // ------------------------------------------------------------------ internet
    private val offlineRun = Runnable {
        val air = Settings.Global.getInt(ctx.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        if (!online && !air && on(Prefs.EV_NET)) {
            wasOffline = true
            fire(HudEvent(HudType.OFFLINE, ctx.getString(R.string.hud_offline), ctx.getString(R.string.hud_internet_lost)))
        }
    }

    private fun setOnline(v: Boolean, label: String?) {
        if (v == online) return
        online = v
        handler.removeCallbacks(offlineRun)
        if (!v) {
            handler.postDelayed(offlineRun, 2500)
        } else if (wasOffline) {
            wasOffline = false
            if (on(Prefs.EV_NET)) fire(HudEvent(HudType.ONLINE, ctx.getString(R.string.hud_connected), label ?: ctx.getString(R.string.hud_internet)))
        }
    }

    // ------------------------------------------------------------------ bluetooth
    @Suppress("DEPRECATION")
    private fun btDevice(i: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        else i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)

    private fun onBt(i: Intent, connected: Boolean) {
        if (!on(Prefs.EV_BT)) return
        if (!connected && !on(Prefs.EV_BT_OFF)) return
        val dev = btDevice(i) ?: return
        val raw: String? = try { dev.name } catch (_: SecurityException) { null }
        val name = raw ?: ctx.getString(R.string.hud_bt_device)
        val audio = try {
            dev.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO
        } catch (_: SecurityException) { false }
        val key = dev.address + connected
        val now = System.currentTimeMillis()
        if (key == lastBtKey && now - lastBtTime < 3000) return
        lastBtKey = key; lastBtTime = now
        val type = when {
            !connected -> HudType.BT_OFF
            audio -> HudType.BT_AUDIO
            else -> HudType.BLUETOOTH
        }
        fire(HudEvent(type, name, if (connected) ctx.getString(R.string.hud_connected) else ctx.getString(R.string.hud_disconnected)))
    }
}
