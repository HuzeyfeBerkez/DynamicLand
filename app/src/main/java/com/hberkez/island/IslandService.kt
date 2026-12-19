package com.hberkez.island

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.*
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.text.TextUtils
import android.view.*
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.*
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatPropertyCompat
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class IslandService : Service() {

    private enum class Ex { NONE, NOTIF, MEDIA, LIVE, CALL, QUICK }

    companion object {
        const val NOTIF_H = 118
        const val ACTIONS_H = 44
        const val MEDIA_H = 198
        const val LIVE_H = 144
        const val CALL_H = 148
        const val QUICK_H = 112
        // 120Hz yüksek tazeleme hızı için keskin ve akıcı yay sertliği
        const val STIFFNESS = 520f

        @Volatile
        private var lastStartAttemptMs = 0L

        fun ensureRunning(ctx: Context) {
            if (IslandBus.service != null) return
            val now = SystemClock.elapsedRealtime()
            if (now - lastStartAttemptMs < 5_000L) return
            if (!Settings.canDrawOverlays(ctx) && IslandBus.a11y == null) return
            lastStartAttemptMs = now
            try {
                ctx.applicationContext.startForegroundService(Intent(ctx.applicationContext, IslandService::class.java))
            } catch (_: Exception) {
                // Android 12+ arka plan FGS başlatma kısıtlamasında sessizce bekle
            }
        }
    }

    // ---- görünümler (Çift Pencere Mimarisi: sabit boyutlu çizim tuvali + görünmez dokunma penceresi)
    private lateinit var wm: WindowManager
    private lateinit var wlp: WindowManager.LayoutParams
    private lateinit var touchWlp: WindowManager.LayoutParams
    private lateinit var root: FrameLayout
    private lateinit var touchProxy: View
    private lateinit var pill: FrameLayout
    private val proxyLoc = IntArray(2)
    private val rootLoc = IntArray(2)
    private val sliderLoc = IntArray(2)

    // ---- dokunma / sürükleyerek kapatma durumu (buton/chip üzerinden başlatılan kaydırmaları da yakalar)
    private var downScreenX = 0f
    private var downScreenY = 0f
    private var lastScreenX = 0f
    private var lastScreenY = 0f
    private var startedOnSlider = false
    private var draggingPill = false
    private var swipeTriggered = false
    private var pillTransYAnim: ObjectAnimator? = null
    private val touchSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop }
    private lateinit var backdrop: LiquidBackdrop
    private lateinit var themeOverlay: ThemeOverlayView
    private lateinit var icon: ImageView
    private lateinit var liveRing: CircularProgressView
    private lateinit var eq: EqualizerView
    private lateinit var badge: TextView
    private lateinit var privacyDot: View
    private lateinit var idleWidgetRow: LinearLayout
    private lateinit var idleLeftTv: TextView
    private lateinit var idleCutoutSpace: Space
    private lateinit var idleRightTv: TextView

    private lateinit var body: LinearLayout
    private lateinit var appNameTv: TextView
    private lateinit var titleTv: TextView
    private lateinit var subTv: TextView
    private lateinit var mediaBox: LinearLayout
    private lateinit var wave: WaveProgress
    private lateinit var curTv: TextView
    private lateinit var durTv: TextView
    private lateinit var openAppBtn: TextView
    private lateinit var playBtn: ImageView
    private lateinit var favBtn: ImageView
    private lateinit var liveBox: LinearLayout
    private lateinit var liveBigValue: TextView
    private lateinit var liveBar: ProgressBar
    private lateinit var liveActionsRow: LinearLayout
    private lateinit var callRow: LinearLayout
    private lateinit var callDeclineBtn: TextView
    private lateinit var callAnswerBtn: TextView
    private lateinit var quickBox: LinearLayout
    private lateinit var quickSlotBtns: List<TextView>
    private lateinit var actionsRow: LinearLayout
    private lateinit var topEq: EqualizerView
    private lateinit var topLogo: ImageView
    private lateinit var hudBox: FrameLayout
    private lateinit var ringView: RingView
    private lateinit var hudImg: ImageView
    private lateinit var hudBat: BatteryView
    private lateinit var hudText: LinearLayout
    private lateinit var hudTitle: TextView
    private lateinit var hudSub: TextView
    private lateinit var hudVolBar: VolumeBarView

    // ---- yeniden kullanılabilir drawable / typeface / formatlayıcılar (GC ve tahsisat önleme)
    private val bg = GradientDrawable().apply { setColor(Color.BLACK) }
    private val glow = GradientDrawable().apply { setColor(Color.TRANSPARENT) }
    private val privacyDotBg = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val badgeBg = GradientDrawable()
    private val favBtnBg = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private lateinit var quickSlotBgs: List<GradientDrawable>
    private val mediumBoldTypeface by lazy { Typeface.create("sans-serif-medium", Typeface.BOLD) }
    private val timeFmt by lazy { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    private val dateFmt by lazy { SimpleDateFormat("d MMM", Locale.getDefault()) }
    private val reusableDate = Date()

    private val handler = Handler(Looper.getMainLooper())
    private val sp by lazy { Prefs.sp(this) }
    private var watcher: SystemWatcher? = null
    private val audioManager by lazy { getSystemService(AudioManager::class.java) }
    private val keyguardManager by lazy { getSystemService(KeyguardManager::class.java) }
    private val powerManager by lazy { getSystemService(PowerManager::class.java) }
    private val batteryManager by lazy { getSystemService(BatteryManager::class.java) }

    // ---- önbelleğe alınmış sıcak tercihler (her render / karede SharedPreferences okumamak için)
    private var prefW = 170
    private var prefH = 36
    private var prefIdleW = 0
    private var prefIdleH = 0
    private var prefTop = 8
    private var prefX = 0
    private var prefBounce = 62
    private var prefBlur = true
    private var prefGlow = true
    private var prefAlways = false
    private var prefTheme = 1
    private var prefPalette = 0
    private var prefOpenAnim = 0
    private var prefCompactStyle = 1
    private var prefIdleWidget = 0
    private var prefCutoutGap = 42
    private var prefShowLockscreen = true
    private var prefHideFullscreen = true
    private var prefPrivacyDots = true
    private var prefPrivacyMode = false
    private var prefQuickPanelEnabled = true
    private var prefLiveActivities = true
    private var prefNotifSec = 5
    private var prefHudSec = 3
    private var prefHudW = 110
    private var prefHudH = 0
    private var prefTopRightSize = 50
    private var prefWave = true

    // ---- ekran / kilit / tam ekran & durum çubuğu (HyperOS 1 / Android 13) algılama
    private var screenReceiver: BroadcastReceiver? = null
    private var isDeviceLocked = false
    private var isScreenInteractive = true
    private var rootShouldHide = false
    private var appWm: WindowManager? = null
    private var fullscreenProbe: View? = null
    private var normalProbeTop = -1
    private var isFullscreenApp = false
    private var isShadeOpen = false
    private val probeLoc = IntArray(2)
    private var lastRebindAttemptMs = 0L

    // ---- el feneri (SystemWatcher üzerinden tek geri çağırım)
    private var torchOn = false

    // ---- kamera & mikrofon gizlilik noktası (Android 12+)
    private var camActive = false
    private var micActive = false
    private var appOpsListener: Any? = null

    // ---- adım sayacı sensörü
    private var sensorManager: SensorManager? = null
    private var stepListener: SensorEventListener? = null
    private var stepBase = -1f
    private var sessionSteps = 0

    // ---- hava durumu önbelleği & otomatik yenileme
    private var weatherLeft = ""
    private var weatherRight = "--°"
    private val autoWeatherLoop = object : Runnable {
        override fun run() {
            if (isScreenInteractive && prefIdleWidget == 4) {
                refreshWeather(false)
                handler.postDelayed(this, 15 * 60 * 1000L)
            }
        }
    }

    // ---- durum
    private var expanded = Ex.NONE
    private val notifStack = mutableListOf<IslandEvent>()
    private var notifIndex = 0
    private var boundEvent: IslandEvent? = null
    private var boundEventStackSize = 0
    private var callInfo: CallInfo? = null
    private var callPulseAnim: ObjectAnimator? = null
    private var media: MediaInfo? = null
    private var demo: MediaInfo? = null
    private val liveActivities = LinkedHashMap<String, LiveActivity>()
    private var activeLiveKey: String? = null
    private var livePreferMedia = false
    private var hud: HudEvent? = null
    private var hudBound: HudEvent? = null
    private var preview = false
    private var isIdle = true
    private var dismissedKey = ""
    private var mediaColors = ColorUtil.DEFAULT
    private var mediaKey = ""
    private val hudAnims = mutableListOf<Animator>()
    private var lastIconLayoutKey = 0
    private var lastBodyLayoutKey = 0
    private var lastTopRightLayoutKey = 0
    private var lastBadgeMode = -1

    // ---- plak efekti
    private var vinyl = false
    private var spinning = false
    private var spin: ObjectAnimator? = null

    // ---- 120Hz uyumlu yeniden kullanılabilir yaylı animasyon
    private var springW: SpringAnimation? = null
    private var springH: SpringAnimation? = null
    private var touchScaleAnim: ObjectAnimator? = null
    private var tw = -1
    private var th = -1
    private var dW = 0f
    private var dH = 0f
    private var lastBlurBucket = 0
    private var lastBlurUpdateMs = 0L
    private var cachedBlurEffects: Array<RenderEffect?>? = null
    private var glowColor = Color.WHITE
    private var glowActive = false

    private val glowAnim by lazy {
        ValueAnimator.ofInt(70, 255).apply {
            duration = 900
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener {
                glow.setStroke(dp(2), ColorUtil.alpha(glowColor, it.animatedValue as Int))
            }
        }
    }

    private val springEndListener = DynamicAnimation.OnAnimationEndListener { _, canceled, _, _ ->
        if (!canceled) onSpringEnd()
    }

    private fun onSpringEnd() {
        val wRunning = springW?.isRunning == true
        val hRunning = springH?.isRunning == true
        if (!wRunning && !hRunning) {
            clearBlur()
        }
    }

    private val widthProp = object : FloatPropertyCompat<View>("pillW") {
        override fun getValue(v: View) = v.layoutParams.width.toFloat()
        override fun setValue(v: View, value: Float) {
            val maxW = (resources.displayMetrics.widthPixels - dp(8)).coerceAtLeast(1)
            val nw = value.toInt().coerceIn(1, maxW)
            val lp = v.layoutParams
            if (lp.width != nw) {
                dW = abs(nw - lp.width).toFloat()
                lp.width = nw
                v.requestLayout()
                maybeUpdateMotionBlur()
            }
        }
    }
    private val heightProp = object : FloatPropertyCompat<View>("pillH") {
        override fun getValue(v: View) = v.layoutParams.height.toFloat()
        override fun setValue(v: View, value: Float) {
            val nh = value.toInt().coerceAtLeast(1)
            val lp = v.layoutParams
            if (lp.height != nh) {
                dH = abs(nh - lp.height).toFloat()
                lp.height = nh
                val r = min(value / 2f, dp(34).toFloat())
                bg.cornerRadius = r
                glow.cornerRadius = r
                v.requestLayout()
                maybeUpdateMotionBlur()
            }
        }
    }

    // ---- zamanlayıcılar
    private val notifExpire = object : Runnable {
        override fun run() {
            if (notifStack.isNotEmpty()) {
                val idx = notifIndex.coerceIn(0, notifStack.size - 1)
                notifStack.removeAt(idx)
                if (notifIndex >= notifStack.size) notifIndex = max(0, notifStack.size - 1)
            }
            if (notifStack.isEmpty() && expanded == Ex.NOTIF) expanded = Ex.NONE
            if (notifStack.isNotEmpty()) handler.postDelayed(this, notifTimeoutMs())
            render()
        }
    }
    private val mediaExpire = Runnable {
        if (expanded == Ex.MEDIA && demo == null) { expanded = Ex.NONE; render() }
    }
    private val liveExpire = Runnable {
        if (expanded == Ex.LIVE) { expanded = Ex.NONE; render() }
    }
    private val quickExpire = Runnable {
        if (expanded == Ex.QUICK) { expanded = Ex.NONE; render() }
    }
    private val hudExpire = Runnable { hud = null; render() }
    private val previewExpire = Runnable { preview = false; render() }
    private val demoExpire = Runnable {
        demo = null
        if (expanded == Ex.MEDIA) expanded = Ex.NONE
        render()
    }
    private val demoLiveExpire = Runnable {
        liveActivities.remove("demo_timer")
        liveActivities.remove("demo_download")
        liveActivities.remove("demo_navi")
        if (activeLiveKey?.startsWith("demo_") == true) activeLiveKey = liveActivities.keys.lastOrNull()
        if (expanded == Ex.LIVE && liveActivities.isEmpty()) expanded = Ex.NONE
        render()
    }
    private val demoCallExpire = Runnable {
        if (callInfo?.key == "demo_call") {
            callInfo = null
            if (expanded == Ex.CALL) expanded = Ex.NONE
            render()
        }
    }
    private val pauseHide = Runnable {
        if (media?.playing == false) {
            media = null
            if (expanded == Ex.MEDIA) expanded = Ex.NONE
            render()
        }
    }

    private var tickerRunning = false
    private val ticker = object : Runnable {
        override fun run() {
            if (!tickerRunning || !isScreenInteractive) {
                tickerRunning = false
                return
            }
            if (expanded == Ex.MEDIA) updateProgress()
            updateLiveTick()
            updateCallTick()
            if (isIdle && prefAlways) updateIdleWidgetText()

            val delay = when {
                isIdle -> if (prefIdleWidget == 1) 1000L else 5000L
                else -> 500L
            }
            handler.postDelayed(this, delay)
        }
    }

    private fun ensureTicker(run: Boolean) {
        val shouldRun = run && isScreenInteractive && !rootShouldHide
        if (shouldRun && !tickerRunning) {
            tickerRunning = true
            handler.removeCallbacks(ticker)
            handler.post(ticker)
        } else if (!shouldRun && tickerRunning) {
            tickerRunning = false
            handler.removeCallbacks(ticker)
        }
    }

    private fun loadCachedPrefs() {
        prefW = sp.getInt(Prefs.W, 170)
        prefH = sp.getInt(Prefs.H, 36)
        prefIdleW = sp.getInt(Prefs.IDLE_W, 0)
        prefIdleH = sp.getInt(Prefs.IDLE_H, 0)
        prefTop = sp.getInt(Prefs.TOP, 8)
        prefX = sp.getInt(Prefs.X, 0)
        prefBounce = sp.getInt(Prefs.BOUNCE, 62)
        prefBlur = sp.getBoolean(Prefs.BLUR, true)
        prefGlow = sp.getBoolean(Prefs.GLOW, true)
        prefAlways = sp.getBoolean(Prefs.ALWAYS, false)
        prefTheme = sp.getInt(Prefs.THEME, 1)
        prefPalette = sp.getInt(Prefs.PALETTE, 0)
        prefOpenAnim = sp.getInt(Prefs.OPEN_ANIM, 0)
        prefCompactStyle = sp.getInt(Prefs.COMPACT_STYLE, 1)
        prefIdleWidget = sp.getInt(Prefs.IDLE_WIDGET, 0)
        prefCutoutGap = sp.getInt(Prefs.CUTOUT_GAP, 42)
        prefShowLockscreen = sp.getBoolean(Prefs.SHOW_LOCKSCREEN, true)
        prefHideFullscreen = sp.getBoolean(Prefs.HIDE_FULLSCREEN, true)
        prefPrivacyDots = sp.getBoolean(Prefs.PRIVACY_DOTS, true)
        prefPrivacyMode = sp.getBoolean(Prefs.PRIVACY_MODE, false)
        prefQuickPanelEnabled = sp.getBoolean(Prefs.QUICK_PANEL_ENABLED, true)
        prefLiveActivities = sp.getBoolean(Prefs.LIVE_ACTIVITIES, true)
        prefNotifSec = sp.getInt(Prefs.NOTIF_SEC, 5)
        prefHudSec = sp.getInt(Prefs.HUD_SEC, 3)
        prefHudW = sp.getInt(Prefs.HUD_W, 110)
        prefHudH = sp.getInt(Prefs.HUD_H, 0)
        prefTopRightSize = sp.getInt(Prefs.TOPRIGHT_SIZE, 50)
        prefWave = sp.getBoolean(Prefs.WAVE, true)
    }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        loadCachedPrefs()
        when (key) {
            Prefs.TOP, Prefs.X -> { applyWindowPos(); startPreview() }
            Prefs.W, Prefs.H, Prefs.BOUNCE -> startPreview()
            Prefs.IDLE_W, Prefs.IDLE_H -> {
                preview = false
                handler.removeCallbacks(previewExpire)
                render()
            }
            Prefs.CUTOUT_GAP -> { updateCutoutGap(); startPreview(); render() }
            Prefs.IDLE_WIDGET -> {
                scheduleWeatherLoop()
                if (prefIdleWidget == 4) refreshWeather(false)
                render()
            }
            Prefs.WEATHER_CITY -> refreshWeather(true)
            Prefs.SHOW_LOCKSCREEN, Prefs.HIDE_FULLSCREEN -> updateRootVisibility()
            Prefs.QUICK_PANEL_ENABLED -> {
                if (!prefQuickPanelEnabled && expanded == Ex.QUICK) expanded = Ex.NONE
                render()
            }
            Prefs.QUICK_SLOT_1, Prefs.QUICK_SLOT_2, Prefs.QUICK_SLOT_3,
            Prefs.QUICK_SLOT_1_PKG, Prefs.QUICK_SLOT_2_PKG, Prefs.QUICK_SLOT_3_PKG,
            Prefs.QUICK_SLOT_1_LABEL, Prefs.QUICK_SLOT_2_LABEL, Prefs.QUICK_SLOT_3_LABEL -> refreshQuickSlotsUi()
            else -> render()
        }
    }

    private val gestures by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                handleGestureAction(sp.getInt(Prefs.ACT_TAP, 0), isTap = true)
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                handleGestureAction(sp.getInt(Prefs.ACT_DOUBLE_TAP, 4), isTap = false)
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                handleGestureAction(sp.getInt(Prefs.ACT_LONG_PRESS, 0), isLong = true)
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (swipeTriggered) return true
                val handled = onSwipe(vx, vy)
                if (handled) swipeTriggered = true
                return handled
            }
        })
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun cwPx() = dp(prefW)
    private fun chPx() = dp(prefH)
    private fun idleWPx() = if (prefIdleW > 0) dp(prefIdleW) else if (prefIdleWidget > 0) cwPx() else (chPx() * 2.2f).toInt()
    private fun idleHPx() = if (prefIdleH > 0) dp(prefIdleH) else chPx()
    private fun expW() = min(dp(350), resources.displayMetrics.widthPixels - dp(20))
    private fun notifTimeoutMs() = prefNotifSec.coerceIn(3, 15) * 1000L

    override fun onBind(intent: Intent?): IBinder? = null

    // ================================================================= yaşam döngüsü
    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this) && IslandBus.a11y == null) { stopSelf(); return }
        loadCachedPrefs()
        weatherLeft = getString(R.string.idle_weather_lbl)
        isScreenInteractive = powerManager?.isInteractive != false
        startForegroundCompat()
        initPrivacyOps()
        initStepSensor()
        registerScreenStateReceiver()
        buildOverlay()
        sp.registerOnSharedPreferenceChangeListener(prefListener)
        watcher = SystemWatcher(
            ctx = this,
            onTorchStateChanged = { enabled ->
                torchOn = enabled
                handler.post { refreshQuickSlotsUi() }
            },
            onEvent = { e -> onHud(e) }
        ).also {
            it.start()
            torchOn = it.isTorchOn
        }
        IslandBus.service = this
        ensureListenerBound()
        IslandBus.refresh?.invoke()
        scheduleWeatherLoop()
        render()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureOverlayHealthy()
        ensureListenerBound()
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // HyperOS son uygulamalardan kaydırıldığında servisin ayakta kalmasını garanti et
        if (Prefs.isServiceEnabled(this)) {
            try {
                val restartIntent = Intent(applicationContext, IslandService::class.java)
                val pi = PendingIntent.getForegroundService(
                    applicationContext,
                    1001,
                    restartIntent,
                    PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
                )
                val am = getSystemService(AlarmManager::class.java)
                am?.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 1500L, pi)
            } catch (_: Exception) {}
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            AppMetaCache.clearMemory()
        }
    }

    override fun onDestroy() {
        IslandBus.service = null
        ensureTicker(false)
        setAnimationsInteractive(false)
        handler.removeCallbacksAndMessages(null)
        springW?.cancel(); springH?.cancel(); spin?.cancel(); callPulseAnim?.cancel(); touchScaleAnim?.cancel(); pillTransYAnim?.cancel(); glowAnim.cancel()
        watcher?.stop()
        stopPrivacyOps()
        stopStepSensor()
        try { screenReceiver?.let { unregisterReceiver(it) } } catch (_: Exception) {}
        try { sp.unregisterOnSharedPreferenceChangeListener(prefListener) } catch (_: Exception) {}
        removeFullscreenProbe()
        removeOverlayViews()
        super.onDestroy()
    }

    private fun removeOverlayViews() {
        if (::touchProxy.isInitialized) try { wm.removeView(touchProxy) } catch (_: Exception) {}
        if (::root.isInitialized) try { wm.removeView(root) } catch (_: Exception) {}
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Yön değişiminde tam ekran ve gölge bayraklarını sıfırla (yatay->dikey takılmasını önler)
        isFullscreenApp = false
        isShadeOpen = false
        if (newConfig.orientation == Configuration.ORIENTATION_PORTRAIT) {
            normalProbeTop = -1
        }
        if (::root.isInitialized && root.isAttachedToWindow) {
            val sw = resources.displayMetrics.widthPixels
            if (wlp.width != sw) {
                wlp.width = sw
                try { wm.updateViewLayout(root, wlp) } catch (_: Exception) {}
            }
        }
        updateRootVisibility()
        if (!rootShouldHide) render()
    }

    private fun scheduleWeatherLoop() {
        handler.removeCallbacks(autoWeatherLoop)
        if (isScreenInteractive && prefIdleWidget == 4) {
            handler.post(autoWeatherLoop)
        }
    }

    /** HyperOS uykudan uyandığında veya overlay penceresi düştüğünde otomatik iyileştirme */
    private fun ensureOverlayHealthy() {
        if (!::root.isInitialized) return
        val proxyOk = ::touchProxy.isInitialized && touchProxy.isAttachedToWindow
        if (!root.isAttachedToWindow || !proxyOk) {
            removeOverlayViews()
            tw = -1; th = -1; boundEvent = null; hudBound = null; lastBlurBucket = 0
            buildOverlay()
            render()
        } else if (fullscreenProbe != null && !fullscreenProbe!!.isAttachedToWindow) {
            addFullscreenProbe()
        }
    }

    /** Bildirim dinleyici servisi HyperOS tarafından koptuysa yeniden bağlanma iste */
    private fun ensureListenerBound() {
        if (IslandBus.listenerConnected || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastRebindAttemptMs < 30_000L) return
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
            ?.contains(packageName) == true
        if (!enabled) return
        lastRebindAttemptMs = now
        try {
            NotificationListenerService.requestRebind(ComponentName(this, IslandListener::class.java))
        } catch (_: Exception) {}
    }

    /** Ekran kapandığında veya ada gizliyken tüm 120Hz animasyonları durdur (pil & HyperOS dostu) */
    private fun setAnimationsInteractive(active: Boolean) {
        if (!::pill.isInitialized) return
        themeOverlay.setScreenInteractive(active)
        backdrop.setScreenInteractive(active)
        eq.setScreenInteractive(active)
        topEq.setScreenInteractive(active)
        liveRing.setScreenInteractive(active)
        wave.setScreenInteractive(active)
        if (!active) {
            if (glowAnim.isStarted) glowAnim.pause()
            if (spin?.isStarted == true) spin?.pause()
            if (callPulseAnim?.isStarted == true) callPulseAnim?.pause()
            ensureTicker(false)
        } else {
            if (glowActive && glowAnim.isPaused) glowAnim.resume()
            else if (glowActive && !glowAnim.isStarted) glowAnim.start()
            if (spinning && spin?.isPaused == true) spin?.resume()
            if (callPulseAnim?.isPaused == true) callPulseAnim?.resume()
        }
    }

    private fun registerScreenStateReceiver() {
        isDeviceLocked = keyguardManager?.isKeyguardLocked == true
        val rc = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                when (i.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        isScreenInteractive = false
                        isDeviceLocked = true
                        isShadeOpen = false
                        isFullscreenApp = false
                        handler.removeCallbacks(autoWeatherLoop)
                        setAnimationsInteractive(false)
                        updateRootVisibility()
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        isScreenInteractive = true
                        isDeviceLocked = keyguardManager?.isKeyguardLocked == true
                        isShadeOpen = false
                        ensureOverlayHealthy()
                        ensureListenerBound()
                        updateRootVisibility()
                        if (!rootShouldHide) setAnimationsInteractive(true)
                        scheduleWeatherLoop()
                        render()
                    }
                    Intent.ACTION_USER_PRESENT -> {
                        isScreenInteractive = true
                        isDeviceLocked = false
                        isShadeOpen = false
                        isFullscreenApp = false
                        ensureOverlayHealthy()
                        ensureListenerBound()
                        updateRootVisibility()
                        if (!rootShouldHide) setAnimationsInteractive(true)
                        scheduleWeatherLoop()
                        render()
                    }
                }
            }
        }
        screenReceiver = rc
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(rc, f, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(rc, f)
        }
    }

    fun onActiveWindowChanged(pkg: String, cls: String) {
        handler.post {
            if (pkg == "com.android.systemui") {
                val low = cls.lowercase()
                // Yalnızca gerçek HyperOS kontrol merkezi / bildirim gölgesi pencerelerini yakala
                val shade = low.contains("controlcenter") ||
                        low.contains("notificationshade") ||
                        low.contains("shade") ||
                        low.contains("status_bar_expanded") ||
                        low.contains("qspanel") ||
                        low.contains("miui.statusbar") ||
                        low.contains("panelview")
                if (shade != isShadeOpen) {
                    isShadeOpen = shade
                    updateRootVisibility(animate = true)
                }
            } else if (pkg.isNotEmpty()) {
                if (isShadeOpen) {
                    isShadeOpen = false
                    updateRootVisibility(animate = true)
                }
            }
        }
    }

    private fun addFullscreenProbe() {
        removeFullscreenProbe()
        if (!Settings.canDrawOverlays(this)) return
        try {
            // Yalnızca durum çubuğu (statusBars) inset'ini izleyen 1px prob.
            // Klavye (IME) ve gezinme çubuğu (navigationBars) değişimlerinden ETKİLENMEZ,
            // böylece tam ekran bayrağı asla takılı kalmaz!
            val overlayWm = getSystemService(WINDOW_SERVICE) as WindowManager
            appWm = overlayWm
            val statusBarH = resources.getIdentifier("status_bar_height", "dimen", "android")
                .takeIf { it > 0 }?.let { resources.getDimensionPixelSize(it) } ?: dp(28)

            val probe = View(this).apply {
                setBackgroundColor(Color.TRANSPARENT)
                if (Build.VERSION.SDK_INT >= 30) {
                    setOnApplyWindowInsetsListener { v, insets ->
                        if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT &&
                            isScreenInteractive && !isDeviceLocked
                        ) {
                            val sbVisible = insets.isVisible(WindowInsets.Type.statusBars())
                            val fsNow = !sbVisible
                            if (normalProbeTop > 0 && fsNow != isFullscreenApp) {
                                isFullscreenApp = fsNow
                                updateRootVisibility(animate = true)
                            }
                        }
                        v.onApplyWindowInsets(insets)
                    }
                }
                addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                    if (resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT || !isScreenInteractive) {
                        return@addOnLayoutChangeListener
                    }
                    v.getLocationOnScreen(probeLoc)
                    val screenY = probeLoc[1]
                    if (screenY >= statusBarH / 2) {
                        normalProbeTop = screenY
                    }
                    if (normalProbeTop > 0) {
                        val fs = screenY <= dp(4)
                        if (fs != isFullscreenApp) {
                            isFullscreenApp = fs
                            updateRootVisibility(animate = true)
                        }
                    }
                }
            }
            val plp = WindowManager.LayoutParams(
                1,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                if (Build.VERSION.SDK_INT >= 28) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
                }
                if (Build.VERSION.SDK_INT >= 30) {
                    // YALNIZCA statusBars — klavye veya navigasyon çubuğu bu probu asla bozmaz
                    fitInsetsTypes = WindowInsets.Type.statusBars()
                }
            }
            overlayWm.addView(probe, plp)
            fullscreenProbe = probe
        } catch (_: Exception) {}
    }

    private fun removeFullscreenProbe() {
        fullscreenProbe?.let { v ->
            try { (appWm ?: wm).removeView(v) } catch (_: Exception) {}
        }
        fullscreenProbe = null
        normalProbeTop = -1
        isFullscreenApp = false
        isShadeOpen = false
    }

    private fun updateRootVisibility(animate: Boolean = false) {
        if (!::root.isInitialized) return
        val isLand = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val locked = isDeviceLocked || (keyguardManager?.isKeyguardLocked == true)
        val hideFs = !locked && prefHideFullscreen && (isFullscreenApp || isShadeOpen)
        val hasCall = callInfo != null
        val shouldHide = isLand || (!hasCall && ((locked && !prefShowLockscreen) || hideFs))
        rootShouldHide = shouldHide

        if (::pill.isInitialized) pill.animate().cancel()

        if (animate && ::pill.isInitialized) {
            if (shouldHide) {
                setAnimationsInteractive(false)
                setWindowTouchable(false)
                if (root.visibility != View.GONE) {
                    pill.animate().alpha(0f).setDuration(120).withEndAction {
                        if (rootShouldHide && ::root.isInitialized) {
                            root.visibility = View.GONE
                            pill.alpha = 1f
                        }
                    }.start()
                }
            } else {
                if (root.visibility != View.VISIBLE) {
                    root.visibility = View.VISIBLE
                    pill.alpha = 0f
                    pill.animate().alpha(1f).setDuration(140).start()
                } else {
                    pill.alpha = 1f
                }
                setWindowTouchable(pill.visibility == View.VISIBLE)
                if (isScreenInteractive) setAnimationsInteractive(true)
            }
        } else {
            root.visibility = if (shouldHide) View.GONE else View.VISIBLE
            if (!shouldHide && ::pill.isInitialized) {
                pill.alpha = 1f
                setWindowTouchable(pill.visibility == View.VISIBLE)
                if (isScreenInteractive) setAnimationsInteractive(true)
            } else {
                setWindowTouchable(false)
                setAnimationsInteractive(false)
            }
        }
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel("island", "DynamicLand", NotificationManager.IMPORTANCE_MIN).apply {
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
        }
        nm.createNotificationChannel(ch)
        val openPi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(this, "island")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(getString(R.string.fgs_active))
            .setContentIntent(openPi)
            .setOngoing(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        val n = builder.build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, n)
        }
    }

    // ================================================================= donanım & sensörler
    private fun toggleTorch() {
        val ok = watcher?.toggleTorch() == true
        if (ok) {
            haptic()
        } else {
            Toast.makeText(this, getString(R.string.toast_torch_error), Toast.LENGTH_SHORT).show()
        }
    }

    private fun initPrivacyOps() {
        if (Build.VERSION.SDK_INT < 30) return
        try {
            val appOps = getSystemService(AppOpsManager::class.java) ?: return
            val listener = AppOpsManager.OnOpActiveChangedListener { op, _, pkg, active ->
                if (pkg == packageName) return@OnOpActiveChangedListener
                handler.post {
                    when (op) {
                        AppOpsManager.OPSTR_CAMERA -> camActive = active
                        AppOpsManager.OPSTR_RECORD_AUDIO -> micActive = active
                    }
                    updatePrivacyDot()
                }
            }
            appOps.startWatchingActive(
                arrayOf(AppOpsManager.OPSTR_CAMERA, AppOpsManager.OPSTR_RECORD_AUDIO),
                mainExecutor,
                listener
            )
            appOpsListener = listener
        } catch (_: Exception) {}
    }

    private fun stopPrivacyOps() {
        if (Build.VERSION.SDK_INT < 30) return
        try {
            val l = appOpsListener as? AppOpsManager.OnOpActiveChangedListener ?: return
            getSystemService(AppOpsManager::class.java)?.stopWatchingActive(l)
        } catch (_: Exception) {}
    }

    private fun updatePrivacyDot() {
        if (!::privacyDot.isInitialized) return
        if (!prefPrivacyDots || (!camActive && !micActive)) {
            privacyDot.visibility = View.GONE
            return
        }
        val dotColor = if (camActive) Color.parseColor("#22C55E") else Color.parseColor("#F97316")
        privacyDotBg.setColor(dotColor)
        if (privacyDot.background !== privacyDotBg) privacyDot.background = privacyDotBg
        privacyDot.visibility = View.VISIBLE
        if (isIdle && !prefAlways) {
            ensureVisible()
            animateTo((chPx() * 2.2f).toInt(), chPx())
        }
    }

    private fun initStepSensor() {
        try {
            if (Build.VERSION.SDK_INT >= 29 &&
                checkSelfPermission(android.Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED
            ) return
            sensorManager = getSystemService(SensorManager::class.java)
            val stepSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return
            val l = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    val total = event.values.firstOrNull() ?: return
                    if (stepBase < 0f) stepBase = total
                    sessionSteps = (total - stepBase).toInt().coerceAtLeast(0)
                }
                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            }
            sensorManager?.registerListener(l, stepSensor, SensorManager.SENSOR_DELAY_NORMAL)
            stepListener = l
        } catch (_: Exception) {}
    }

    private fun stopStepSensor() {
        try {
            stepListener?.let { sensorManager?.unregisterListener(it) }
        } catch (_: Exception) {}
    }

    fun refreshWeather(force: Boolean = true) {
        WeatherFetcher.fetchAsync(this, force) { label ->
            handler.post {
                val parts = label.split("•")
                if (parts.size >= 2) {
                    weatherLeft = parts[0].trim()
                    weatherRight = parts[1].trim()
                } else {
                    val spIdx = label.indexOf(' ')
                    if (spIdx > 0) {
                        weatherLeft = label.substring(0, spIdx).trim()
                        weatherRight = label.substring(spIdx + 1).trim()
                    } else {
                        weatherLeft = label
                        weatherRight = ""
                    }
                }
                if (isIdle) updateIdleWidgetText()
            }
        }
    }

    private fun activePalette(dynamic: IntArray? = null): IntArray {
        return ColorUtil.forPreset(prefPalette, dynamic)
    }

    private fun applyThemeStyle(colors: IntArray = activePalette()) {
        when (prefTheme) {
            1 -> bg.setColor(Color.argb(185, 18, 22, 32))      // Liquid Glass
            3 -> bg.setColor(Color.argb(215, 14, 14, 18))      // Koyu Cam
            else -> bg.setColor(Color.BLACK)                   // Klasik & Neon Kenar
        }
        themeOverlay.configure(prefTheme, colors)
    }

    // ================================================================= UI kurulumu
    private fun buildOverlay() {
        val a11y = IslandBus.a11y
        spinning = false; spin = null; vinyl = false
        springW?.cancel(); springH?.cancel()
        springW = null; springH = null
        lastIconLayoutKey = 0; lastBodyLayoutKey = 0; lastTopRightLayoutKey = 0; lastBadgeMode = -1

        pill = object : FrameLayout(this) {
            override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_MOVE -> {
                        val dx = lastScreenX - downScreenX
                        val dy = lastScreenY - downScreenY
                        val ax = abs(dx)
                        val ay = abs(dy)
                        // Slider (müzik/ses çubuğu) üzerinde yatay sürüklemeyi koru, dikey kaydırmayı yakala
                        if (startedOnSlider) {
                            if (ay > touchSlop * 1.25f && ay > ax * 1.35f) return true
                        } else if (ay > touchSlop || ax > touchSlop) {
                            // Aksiyon butonları (LinkedIn/Snapchat chip'leri vb.) üzerinden başlayan kaydırmaları yakala
                            return true
                        }
                    }
                }
                return super.onInterceptTouchEvent(ev)
            }
        }.apply {
            background = bg
            foreground = glow
            clipToOutline = true
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(dp(90), dp(30), Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            setOnTouchListener { view, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        pillTransYAnim?.cancel()
                        animatePillScale(view, 0.96f, 75L)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = lastScreenX - downScreenX
                        val dy = lastScreenY - downScreenY
                        if (dy < -touchSlop && abs(dy) >= abs(dx) * 0.7f) {
                            draggingPill = true
                            view.translationY = (dy * 0.32f).coerceIn(-dp(26).toFloat(), 0f)
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        animatePillScale(view, 1f, 160L)
                        animatePillTransY(view, 0f)
                        val handledByGesture = gestures.onTouchEvent(e)
                        if (!swipeTriggered) {
                            val dx = lastScreenX - downScreenX
                            val dy = lastScreenY - downScreenY
                            val ax = abs(dx)
                            val ay = abs(dy)
                            when {
                                dy <= -dp(24) && ay >= ax * 0.7f -> {
                                    swipeTriggered = true
                                    onSwipe(0f, -1200f)
                                }
                                dy >= dp(28) && ay >= ax * 0.85f -> {
                                    swipeTriggered = true
                                    onSwipe(0f, 1200f)
                                }
                                ax >= dp(36) && ax > ay * 1.2f -> {
                                    swipeTriggered = true
                                    onSwipe(if (dx < 0f) -1200f else 1200f, 0f)
                                }
                            }
                        }
                        draggingPill = false
                        return@setOnTouchListener handledByGesture || swipeTriggered
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        animatePillScale(view, 1f, 160L)
                        animatePillTransY(view, 0f)
                        val dy = lastScreenY - downScreenY
                        val dx = lastScreenX - downScreenX
                        if (!swipeTriggered && draggingPill && dy <= -dp(26) && abs(dy) >= abs(dx) * 0.7f) {
                            swipeTriggered = true
                            onSwipe(0f, -1200f)
                        }
                        draggingPill = false
                    }
                }
                gestures.onTouchEvent(e)
                true
            }
        }

        backdrop = LiquidBackdrop(this).apply { visibility = View.GONE; alpha = 0f }
        pill.addView(backdrop, FrameLayout.LayoutParams(-1, -1))

        themeOverlay = ThemeOverlayView(this)
        pill.addView(themeOverlay, FrameLayout.LayoutParams(-1, -1))

        icon = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) {
                    if (vinyl) o.setOval(0, 0, v.width, v.height)
                    else o.setRoundRect(0, 0, v.width, v.height, v.width * 0.25f)
                }
            }
            clipToOutline = true
            visibility = View.GONE
        }
        pill.addView(icon, FrameLayout.LayoutParams(dp(24), dp(24)))

        liveRing = CircularProgressView(this).apply { visibility = View.GONE }
        pill.addView(liveRing, FrameLayout.LayoutParams(dp(28), dp(28)))

        eq = EqualizerView(this).apply { visibility = View.GONE }
        pill.addView(eq, FrameLayout.LayoutParams(dp(24), dp(16), Gravity.END or Gravity.CENTER_VERTICAL).apply {
            marginEnd = dp(14)
        })

        badge = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        pill.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply {
            marginEnd = dp(14)
        })

        privacyDot = View(this).apply {
            background = privacyDotBg
            visibility = View.GONE
        }
        pill.addView(privacyDot, FrameLayout.LayoutParams(dp(8), dp(8), Gravity.END or Gravity.CENTER_VERTICAL).apply {
            marginEnd = dp(12)
        })

        // --- Ön kamera deliğinin sol ve sağ yanına yerleşen bölünmüş widget satırı ---
        idleLeftTv = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = mediumBoldTypeface
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        idleCutoutSpace = Space(this)
        idleRightTv = TextView(this).apply {
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 12f
            typeface = mediumBoldTypeface
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        idleWidgetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            addView(idleLeftTv, LinearLayout.LayoutParams(0, -1, 1f))
            addView(idleCutoutSpace, LinearLayout.LayoutParams(dp(40), 1))
            addView(idleRightTv, LinearLayout.LayoutParams(0, -1, 1f))
        }
        pill.addView(idleWidgetRow, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER).apply {
            marginStart = dp(12); marginEnd = dp(12)
        })
        updateCutoutGap()

        // --- HUD (sistem olayları & canlı ses/parlaklık çubuğu)
        ringView = RingView(this)
        hudImg = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        hudBat = BatteryView(this)
        hudBox = FrameLayout(this).apply {
            clipChildren = false
            visibility = View.GONE
            addView(ringView, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
            addView(hudImg, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            addView(hudBat, FrameLayout.LayoutParams(dp(30), dp(15), Gravity.CENTER))
        }
        pill.addView(hudBox, FrameLayout.LayoutParams(dp(30), dp(30), Gravity.START or Gravity.CENTER_VERTICAL))

        hudTitle = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.END
        }
        hudSub = TextView(this).apply {
            setTextColor(Color.parseColor("#B3FFFFFF")); textSize = 10f
            includeFontPadding = false
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.END
        }
        hudVolBar = VolumeBarView(this).apply {
            visibility = View.GONE
            onDrag = { frac ->
                val curHud = hud
                if (curHud?.type == HudType.BRIGHTNESS) {
                    if (Settings.System.canWrite(this@IslandService)) {
                        val bVal = (frac * 255).toInt().coerceIn(5, 255)
                        Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, bVal)
                        val pct = (bVal * 100 / 255).coerceIn(0, 100)
                        hudSub.setTextIfChanged(getString(R.string.fmt_percent, pct))
                    }
                } else {
                    val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    val targetVol = (frac * maxVol).toInt().coerceIn(0, maxVol)
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                    val pct = (targetVol * 100 / maxVol).coerceIn(0, 100)
                    hudSub.setTextIfChanged(getString(R.string.fmt_percent, pct))
                }
                handler.removeCallbacks(hudExpire)
                handler.postDelayed(hudExpire, prefHudSec * 1000L)
            }
        }
        hudText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            visibility = View.GONE
            addView(hudTitle)
            addView(hudSub)
            addView(hudVolBar, LinearLayout.LayoutParams(dp(96), dp(8)).apply { topMargin = dp(4) })
        }
        pill.addView(hudText, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply {
            marginEnd = dp(12)
        })

        // --- kart gövdesi
        appNameTv = TextView(this).apply {
            setTextColor(Color.parseColor("#B3FFFFFF")); textSize = 11f
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            isAllCaps = false
        }
        titleTv = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }
        subTv = TextView(this).apply {
            setTextColor(Color.parseColor("#CCFFFFFF")); textSize = 13f
            maxLines = 3; ellipsize = TextUtils.TruncateAt.END
        }
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(appNameTv); addView(titleTv); addView(subTv)
        }
        pill.addView(body, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
            marginStart = dp(78); topMargin = dp(14); marginEnd = dp(16)
        })

        // --- gelen arama / aktif görüşme butonları
        callDeclineBtn = TextView(this).apply {
            text = getString(R.string.call_decline)
            setTextColor(Color.WHITE); textSize = 13f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(9), dp(16), dp(9))
            background = GradientDrawable().apply { setColor(Color.parseColor("#EF4444")); cornerRadius = dp(20).toFloat() }
            setOnClickListener {
                val c = callInfo ?: return@setOnClickListener
                if (c.key != "demo_call") openPending(c.declineIntent)
                callInfo = null; expanded = Ex.NONE; render()
            }
        }
        callAnswerBtn = TextView(this).apply {
            text = getString(R.string.call_answer)
            setTextColor(Color.WHITE); textSize = 13f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(9), dp(18), dp(9))
            background = GradientDrawable().apply { setColor(Color.parseColor("#22C55E")); cornerRadius = dp(20).toFloat() }
            setOnClickListener {
                val c = callInfo ?: return@setOnClickListener
                if (c.key == "demo_call") {
                    callInfo = CallInfo(
                        "demo_call", c.pkg, c.appName, c.callerName, getString(R.string.call_ongoing),
                        c.avatar, c.appIcon, null, null, null, isOngoingCall = true,
                        connectTime = SystemClock.elapsedRealtime()
                    )
                    haptic()
                    render()
                } else {
                    openPending(c.answerIntent ?: c.contentIntent)
                    expanded = Ex.NONE; render()
                }
            }
        }
        callRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            visibility = View.GONE
            addView(callDeclineBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10) })
            addView(callAnswerBtn, LinearLayout.LayoutParams(0, -2, 1f))
        }
        pill.addView(callRow, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            marginStart = dp(18); marginEnd = dp(18); bottomMargin = dp(14)
        })

        // --- özelleştirilebilir hızlı kısayollar paneli (3 slot)
        quickSlotBgs = List(3) {
            GradientDrawable().apply {
                setColor(Color.parseColor("#24FFFFFF"))
                cornerRadius = dp(18).toFloat()
            }
        }
        val slot1 = quickChip("Slot 1", quickSlotBgs[0]) { runQuickSlot(0, sp.getInt(Prefs.QUICK_SLOT_1, 0)) }
        val slot2 = quickChip("Slot 2", quickSlotBgs[1]) { runQuickSlot(1, sp.getInt(Prefs.QUICK_SLOT_2, 1)) }
        val slot3 = quickChip("Slot 3", quickSlotBgs[2]) { runQuickSlot(2, sp.getInt(Prefs.QUICK_SLOT_3, 2)) }
        quickSlotBtns = listOf(slot1, slot2, slot3)

        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(slot1, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) })
            addView(slot2, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) })
            addView(slot3, LinearLayout.LayoutParams(0, dp(42), 1f))
        }
        val quickHeader = TextView(this).apply {
            text = getString(R.string.sec_quick_shortcuts)
            setTextColor(Color.parseColor("#99FFFFFF"))
            textSize = 11f
            letterSpacing = 0.1f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(2), 0, 0, dp(8))
        }
        quickBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(quickHeader)
            addView(quickRow, LinearLayout.LayoutParams(-1, -2))
        }
        pill.addView(quickBox, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply {
            marginStart = dp(16); marginEnd = dp(16)
        })
        refreshQuickSlotsUi()

        // --- canlı etkinlik kutusu
        liveBigValue = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 22f
            typeface = mediumBoldTypeface
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        pill.addView(liveBigValue, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            topMargin = dp(18); marginEnd = dp(18)
        })
        liveBigValue.visibility = View.GONE

        liveBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressDrawable = GradientDrawable().apply {
                setColor(Color.parseColor("#38BDF8"))
                cornerRadius = dp(4).toFloat()
            }
        }
        liveActionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        liveBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(liveBar, LinearLayout.LayoutParams(-1, dp(6)).apply { bottomMargin = dp(10) })
            addView(liveActionsRow, LinearLayout.LayoutParams(-1, -2))
        }
        pill.addView(liveBox, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            marginStart = dp(18); marginEnd = dp(18); bottomMargin = dp(12)
        })

        // --- müzik kontrol kutusu
        wave = WaveProgress(this).apply {
            onSeek = { f ->
                visibleMedia()?.let { m ->
                    if (m.duration > 0) m.controller?.transportControls?.seekTo((m.duration * f).toLong())
                }
                rescheduleMedia()
            }
        }
        curTv = TextView(this).apply { setTextColor(Color.parseColor("#B3FFFFFF")); textSize = 11f }
        durTv = TextView(this).apply { setTextColor(Color.parseColor("#B3FFFFFF")); textSize = 11f }
        val times = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(curTv, LinearLayout.LayoutParams(0, -2, 1f))
            addView(durTv, LinearLayout.LayoutParams(-2, -2))
        }
        openAppBtn = TextView(this).apply {
            text = getString(R.string.btn_open_app)
            setTextColor(Color.WHITE)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(11), dp(8), dp(11), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2BFFFFFF"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#44FFFFFF"))
            }
            setOnClickListener {
                val m = visibleMedia() ?: return@setOnClickListener
                packageManager.getLaunchIntentForPackage(m.pkg)?.let {
                    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try { startActivity(it) } catch (_: Exception) {}
                }
                expanded = Ex.NONE; render()
            }
        }
        val prev = ctrlBtn(R.drawable.ic_prev) {
            pulseControl(it)
            visibleMedia()?.controller?.transportControls?.skipToPrevious()
        }
        playBtn = ctrlBtn(R.drawable.ic_pause) {
            pulseControl(it)
            visibleMedia()?.let { m ->
                if (m.playing) m.controller?.transportControls?.pause() else m.controller?.transportControls?.play()
            }
        }
        playBtn.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#38FFFFFF")) }
        val next = ctrlBtn(R.drawable.ic_next) {
            pulseControl(it)
            visibleMedia()?.controller?.transportControls?.skipToNext()
        }
        favBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_heart_outline)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = favBtnBg
            setOnClickListener { v ->
                val m = visibleMedia() ?: return@setOnClickListener
                onFavoriteClicked(v, m)
                rescheduleMedia()
            }
        }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(openAppBtn, LinearLayout.LayoutParams(-2, -2))
            addView(Space(this@IslandService), LinearLayout.LayoutParams(0, 1, 1f))
            addView(prev, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(4) })
            addView(playBtn, LinearLayout.LayoutParams(dp(50), dp(50)).apply { marginStart = dp(4); marginEnd = dp(4) })
            addView(next, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(4) })
            addView(Space(this@IslandService), LinearLayout.LayoutParams(0, 1, 1f))
            addView(favBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
        }
        mediaBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(wave, LinearLayout.LayoutParams(-1, dp(24)))
            addView(times, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
            addView(controls, LinearLayout.LayoutParams(-1, -2))
        }
        pill.addView(mediaBox, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            marginStart = dp(16); marginEnd = dp(16); bottomMargin = dp(10)
        })

        actionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        pill.addView(actionsRow, FrameLayout.LayoutParams(-1, dp(36), Gravity.BOTTOM).apply {
            marginStart = dp(16); marginEnd = dp(16); bottomMargin = dp(12)
        })

        // --- sağ üst köşe
        topEq = EqualizerView(this).apply { visibility = View.GONE }
        pill.addView(topEq, FrameLayout.LayoutParams(dp(36), dp(24), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(18); marginEnd = dp(16)
        })
        topLogo = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) {
                    o.setRoundRect(0, 0, v.width, v.height, v.width * 0.28f)
                }
            }
            clipToOutline = true
            visibility = View.GONE
        }
        pill.addView(topLogo, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(16); marginEnd = dp(16)
        })

        root = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            addView(pill)
        }

        // 1. PENCERE (Görsel Tuval): Tam genişlik & sabit yükseklik + FLAG_NOT_TOUCHABLE.
        // Boyutu ASLA değişmediği için 120Hz yay animasyonunda 0 relayoutWindow IPC ve 0 sağa/sola kayma!
        wlp = WindowManager.LayoutParams(
            resources.displayMetrics.widthPixels,
            dp(260),
            if (a11y != null) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            if (Build.VERSION.SDK_INT >= 28)
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        // 2. PENCERE (Görünmez Dokunma Vekili): Hiçbir şey çizmez (setWillNotDraw=true),
        // yalnızca aktif ada boyutunu kaplar ve dokunmaları yerel koordinatlarla root'a iletir.
        touchProxy = View(this).apply {
            setWillNotDraw(true)
            setOnTouchListener { _, ev ->
                if (!::root.isInitialized || root.visibility != View.VISIBLE || pill.visibility != View.VISIBLE) {
                    return@setOnTouchListener false
                }
                touchProxy.getLocationOnScreen(proxyLoc)
                root.getLocationOnScreen(rootLoc)
                val sx = proxyLoc[0] + ev.x
                val sy = proxyLoc[1] + ev.y
                lastScreenX = sx
                lastScreenY = sy
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    downScreenX = sx
                    downScreenY = sy
                    draggingPill = false
                    swipeTriggered = false
                    startedOnSlider = isPointInsideView(wave, sx, sy) || isPointInsideView(hudVolBar, sx, sy)
                }
                val copy = MotionEvent.obtain(ev)
                copy.offsetLocation(
                    (proxyLoc[0] - rootLoc[0]).toFloat(),
                    (proxyLoc[1] - rootLoc[1]).toFloat()
                )
                val handled = root.dispatchTouchEvent(copy)
                copy.recycle()
                handled
            }
        }

        touchWlp = WindowManager.LayoutParams(
            cwPx(),
            chPx(),
            wlp.type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            if (Build.VERSION.SDK_INT >= 28)
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        applyWindowPos(false)

        // TYPE_ACCESSIBILITY_OVERLAY token'ı geçersizleşirse otomatik TYPE_APPLICATION_OVERLAY yedeğine düş
        var added = false
        if (a11y != null) {
            try {
                wm = a11y.getSystemService(WINDOW_SERVICE) as WindowManager
                wm.addView(root, wlp)
                wm.addView(touchProxy, touchWlp)
                added = true
            } catch (_: Exception) {
                try { wm.removeView(root) } catch (_: Exception) {}
                added = false
            }
        }
        if (!added && Settings.canDrawOverlays(this)) {
            try {
                wlp.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                touchWlp.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                wm = getSystemService(WINDOW_SERVICE) as WindowManager
                wm.addView(root, wlp)
                wm.addView(touchProxy, touchWlp)
            } catch (_: Exception) {}
        }

        addFullscreenProbe()
        updateRootVisibility()
    }

    private fun isPointInsideView(v: View, screenX: Float, screenY: Float): Boolean {
        if (!v.isShown || v.width <= 0 || v.height <= 0) return false
        v.getLocationOnScreen(sliderLoc)
        return screenX >= sliderLoc[0] && screenX <= sliderLoc[0] + v.width &&
                screenY >= sliderLoc[1] && screenY <= sliderLoc[1] + v.height
    }

    private fun animatePillTransY(v: View, target: Float) {
        pillTransYAnim?.cancel()
        if (abs(v.translationY - target) < 0.5f) {
            v.translationY = target
            return
        }
        pillTransYAnim = ObjectAnimator.ofFloat(v, View.TRANSLATION_Y, v.translationY, target).apply {
            duration = 160L
            interpolator = DecelerateInterpolator()
            start()
        }
    }

    private fun animatePillScale(v: View, target: Float, durMs: Long) {
        touchScaleAnim?.cancel()
        touchScaleAnim = ObjectAnimator.ofPropertyValuesHolder(
            v,
            PropertyValuesHolder.ofFloat(View.SCALE_X, v.scaleX, target),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, v.scaleY, target)
        ).apply {
            duration = durMs
            interpolator = DecelerateInterpolator()
            start()
        }
    }

    private fun updateTouchBounds(w: Int, h: Int) {
        if (!::touchProxy.isInitialized || !touchProxy.isAttachedToWindow) return
        if (touchWlp.width == w && touchWlp.height == h) return
        touchWlp.width = w
        touchWlp.height = h
        try { wm.updateViewLayout(touchProxy, touchWlp) } catch (_: Exception) {}
    }

    private fun setWindowTouchable(touchable: Boolean) {
        if (!::touchProxy.isInitialized || !touchProxy.isAttachedToWindow) return
        val allow = touchable && !rootShouldHide
        val targetVis = if (allow) View.VISIBLE else View.GONE
        if (touchProxy.visibility != targetVis) {
            touchProxy.visibility = targetVis
        }
        val hasNotTouchable = (touchWlp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0
        if (allow && hasNotTouchable) {
            touchWlp.flags = touchWlp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            try { wm.updateViewLayout(touchProxy, touchWlp) } catch (_: Exception) {}
        } else if (!allow && !hasNotTouchable) {
            touchWlp.flags = touchWlp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            try { wm.updateViewLayout(touchProxy, touchWlp) } catch (_: Exception) {}
        }
    }

    private fun updateCutoutGap() {
        if (!::idleCutoutSpace.isInitialized) return
        val lp = idleCutoutSpace.layoutParams as LinearLayout.LayoutParams
        val targetW = dp(prefCutoutGap.coerceIn(20, 80))
        if (lp.width != targetW) {
            lp.width = targetW
            idleCutoutSpace.layoutParams = lp
        }
    }

    private fun slotPkgKey(slotIdx: Int) = when (slotIdx) {
        0 -> Prefs.QUICK_SLOT_1_PKG
        1 -> Prefs.QUICK_SLOT_2_PKG
        else -> Prefs.QUICK_SLOT_3_PKG
    }

    private fun slotLabelKey(slotIdx: Int) = when (slotIdx) {
        0 -> Prefs.QUICK_SLOT_1_LABEL
        1 -> Prefs.QUICK_SLOT_2_LABEL
        else -> Prefs.QUICK_SLOT_3_LABEL
    }

    private fun quickSlotLabel(slotIdx: Int, type: Int): String = when (type) {
        0 -> getString(if (torchOn) R.string.slot_torch_on else R.string.slot_torch)
        1 -> getString(R.string.slot_screenshot_short)
        2 -> getString(R.string.slot_lock_short)
        3 -> getString(R.string.slot_notifs_short)
        4 -> getString(R.string.slot_qs_short)
        5 -> when (audioManager.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> getString(R.string.slot_silent)
            AudioManager.RINGER_MODE_VIBRATE -> getString(R.string.slot_vibrate)
            else -> getString(R.string.slot_ring)
        }
        6 -> getString(R.string.slot_camera)
        7 -> getString(R.string.slot_calc_short)
        8 -> (sp.getString(slotLabelKey(slotIdx), "") ?: "").ifEmpty { getString(R.string.btn_pick_app) }
        else -> getString(R.string.slot_default)
    }

    private fun refreshQuickSlotsUi() {
        if (!::quickSlotBtns.isInitialized) return
        val slot0 = sp.getInt(Prefs.QUICK_SLOT_1, 0)
        val slot1 = sp.getInt(Prefs.QUICK_SLOT_2, 1)
        val slot2 = sp.getInt(Prefs.QUICK_SLOT_3, 2)
        for (idx in 0..2) {
            val type = when (idx) { 0 -> slot0; 1 -> slot1; else -> slot2 }
            val tv = quickSlotBtns[idx]
            tv.setTextIfChanged(quickSlotLabel(idx, type))
            if (type == 8) {
                val pkg = sp.getString(slotPkgKey(idx), "") ?: ""
                val iconDr = if (pkg.isNotEmpty()) AppMetaCache.getIcon(this, pkg) else null
                if (iconDr != null) {
                    val sz = dp(16)
                    iconDr.setBounds(0, 0, sz, sz)
                    tv.setCompoundDrawablesRelative(iconDr, null, null, null)
                    tv.compoundDrawablePadding = dp(5)
                } else {
                    tv.setCompoundDrawablesRelative(null, null, null, null)
                }
            } else {
                tv.setCompoundDrawablesRelative(null, null, null, null)
            }
            val active = (type == 0 && torchOn)
            val bgDr = quickSlotBgs[idx]
            bgDr.setColor(if (active) Color.WHITE else Color.parseColor("#24FFFFFF"))
            bgDr.setStroke(if (active) dp(1) else 0, if (active) Color.WHITE else Color.TRANSPARENT)
            tv.setTextColor(if (active) Color.parseColor("#08080A") else Color.WHITE)
        }
    }

    private fun runQuickSlot(slotIdx: Int, type: Int) {
        val a11y = IslandBus.a11y
        when (type) {
            0 -> { toggleTorch(); rescheduleQuick() }
            1 -> {
                expanded = Ex.NONE; render()
                handler.postDelayed({
                    if (a11y != null && Build.VERSION.SDK_INT >= 28) {
                        a11y.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
                    } else Toast.makeText(this, getString(R.string.toast_a11y_required), Toast.LENGTH_SHORT).show()
                }, 240)
            }
            2 -> {
                expanded = Ex.NONE; render()
                if (a11y != null && Build.VERSION.SDK_INT >= 28) {
                    a11y.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
                } else Toast.makeText(this, getString(R.string.toast_a11y_required), Toast.LENGTH_SHORT).show()
            }
            3 -> {
                expanded = Ex.NONE; render()
                if (a11y != null) a11y.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                else Toast.makeText(this, getString(R.string.toast_a11y_required), Toast.LENGTH_SHORT).show()
            }
            4 -> {
                expanded = Ex.NONE; render()
                if (a11y != null) a11y.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
                else Toast.makeText(this, getString(R.string.toast_a11y_required), Toast.LENGTH_SHORT).show()
            }
            5 -> {
                try {
                    val nextMode = when (audioManager.ringerMode) {
                        AudioManager.RINGER_MODE_NORMAL -> AudioManager.RINGER_MODE_VIBRATE
                        AudioManager.RINGER_MODE_VIBRATE -> AudioManager.RINGER_MODE_SILENT
                        else -> AudioManager.RINGER_MODE_NORMAL
                    }
                    audioManager.ringerMode = nextMode
                    haptic()
                    refreshQuickSlotsUi()
                    rescheduleQuick()
                } catch (_: Exception) {
                    Toast.makeText(this, getString(R.string.toast_dnd_required), Toast.LENGTH_SHORT).show()
                }
            }
            6 -> {
                expanded = Ex.NONE; render()
                try {
                    val i = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(i)
                } catch (_: Exception) {}
            }
            7 -> {
                expanded = Ex.NONE; render()
                try {
                    val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALCULATOR).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(i)
                } catch (_: Exception) {
                    Toast.makeText(this, getString(R.string.toast_calc_not_found), Toast.LENGTH_SHORT).show()
                }
            }
            8 -> {
                val pkg = sp.getString(slotPkgKey(slotIdx), "") ?: ""
                expanded = Ex.NONE; render()
                if (pkg.isEmpty()) {
                    Toast.makeText(this, getString(R.string.toast_pick_app_hint), Toast.LENGTH_SHORT).show()
                    return
                }
                packageManager.getLaunchIntentForPackage(pkg)?.let {
                    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try { startActivity(it) } catch (_: Exception) {}
                } ?: Toast.makeText(this, getString(R.string.toast_app_open_fail), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun applyTopRightSize(): Int {
        val sz = dp(prefTopRightSize.coerceIn(20, 56))
        if (lastTopRightLayoutKey == sz) return sz
        lastTopRightLayoutKey = sz
        val logoLp = topLogo.layoutParams as FrameLayout.LayoutParams
        logoLp.width = sz; logoLp.height = sz
        topLogo.layoutParams = logoLp

        val eqLp = topEq.layoutParams as FrameLayout.LayoutParams
        eqLp.width = sz; eqLp.height = (sz * 0.68f).toInt().coerceAtLeast(dp(16))
        topEq.layoutParams = eqLp
        return sz
    }

    private fun onFavoriteClicked(v: View, m: MediaInfo) {
        val key = "${m.pkg}|${m.title}|${m.artist}"
        val customActions = m.controller?.playbackState?.customActions
        val likeAction = customActions?.firstOrNull { ca ->
            val n = ca.name?.toString()?.lowercase() ?: ""
            val a = ca.action.lowercase()
            n.contains("beğen") || n.contains("favori") || n.contains("kitaplık") ||
                    n.contains("like") || n.contains("heart") || n.contains("fav") ||
                    a.contains("like") || a.contains("heart") || a.contains("fav") || a.contains("add")
        }
        if (likeAction != null) {
            try {
                m.controller.transportControls.sendCustomAction(likeAction, null)
            } catch (_: Exception) {}
        }
        val liked = Prefs.toggleFav(this, key)
        updateFavIcon(m, liked)
        v.animate().cancel()
        v.scaleX = 0.65f; v.scaleY = 0.65f
        v.animate().scaleX(1.18f).scaleY(1.18f).setDuration(150).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setDuration(180).setInterpolator(OvershootInterpolator(2.2f)).start()
        }.start()
        haptic()
    }

    private fun updateFavIcon(m: MediaInfo, forceLiked: Boolean? = null) {
        val key = "${m.pkg}|${m.title}|${m.artist}"
        val liked = forceLiked ?: Prefs.isFav(this, key)
        favBtn.setImageResource(if (liked) R.drawable.ic_heart else R.drawable.ic_heart_outline)
        favBtnBg.setColor(if (liked) Color.parseColor("#44FF3D81") else Color.parseColor("#2EFFFFFF"))
        favBtnBg.setStroke(dp(1), if (liked) Color.parseColor("#FFFF3D81") else Color.parseColor("#44FFFFFF"))
    }

    private fun applyWindowPos(update: Boolean = true) {
        val topPx = dp(prefTop)
        val xPx = dp(prefX)
        wlp.y = topPx
        wlp.x = 0
        if (::pill.isInitialized) pill.translationX = xPx.toFloat()
        if (::touchWlp.isInitialized) {
            touchWlp.y = topPx
            touchWlp.x = xPx
        }
        if (update) {
            if (::root.isInitialized && root.isAttachedToWindow) {
                try { wm.updateViewLayout(root, wlp) } catch (_: Exception) {}
            }
            if (::touchProxy.isInitialized && touchProxy.isAttachedToWindow) {
                try { wm.updateViewLayout(touchProxy, touchWlp) } catch (_: Exception) {}
            }
        }
    }

    private fun ctrlBtn(res: Int, action: (View) -> Unit) = ImageView(this).apply {
        setImageResource(res)
        setPadding(dp(10), dp(10), dp(10), dp(10))
        setOnClickListener { v -> action(v); rescheduleMedia() }
    }

    private fun quickChip(label: String, bgDr: GradientDrawable, onClick: () -> Unit) = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 11.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(6), dp(8), dp(6), dp(8))
        background = bgDr
        setOnClickListener { onClick() }
    }

    private fun pulseControl(v: View) {
        v.animate().cancel()
        v.scaleX = 0.8f; v.scaleY = 0.8f
        v.animate().scaleX(1f).scaleY(1f).setDuration(240).setInterpolator(OvershootInterpolator(2.0f)).start()
        haptic()
    }

    fun onA11yChanged() {
        handler.post {
            if (!::root.isInitialized) return@post
            removeFullscreenProbe()
            springW?.cancel(); springH?.cancel()
            removeOverlayViews()
            tw = -1; th = -1; boundEvent = null; hudBound = null; lastBlurBucket = 0
            buildOverlay()
            render()
        }
    }

    // ================================================================= dışarıdan gelen olaylar
    fun onCallUpdated(c: CallInfo) {
        handler.post {
            ensureOverlayHealthy()
            val isNew = callInfo?.key != c.key
            callInfo = c
            if (isNew && !c.isOngoingCall) {
                expanded = Ex.CALL
                haptic()
            }
            updateRootVisibility()
            render()
        }
    }

    fun onCallEnded(key: String) {
        handler.post {
            if (callInfo?.key == key) {
                callInfo = null
                if (expanded == Ex.CALL) expanded = Ex.NONE
                updateRootVisibility()
                render()
            }
        }
    }

    fun onNotification(e: IslandEvent) {
        handler.post {
            ensureOverlayHealthy()
            val existingIdx = notifStack.indexOfFirst {
                (e.notifKey.isNotEmpty() && it.notifKey == e.notifKey) ||
                        (it.pkg == e.pkg && it.title == e.title)
            }
            if (existingIdx >= 0) {
                val old = notifStack.removeAt(existingIdx)
                e.count = old.count + 1
                e.colors = old.colors
            }
            notifStack.add(0, e)
            while (notifStack.size > 5) notifStack.removeAt(notifStack.size - 1)
            notifIndex = 0
            if (expanded != Ex.CALL) expanded = Ex.NONE
            handler.removeCallbacks(notifExpire)
            handler.postDelayed(notifExpire, notifTimeoutMs())
            haptic()
            render()
        }
    }

    fun onNotificationRemoved(key: String) {
        handler.post {
            val idx = notifStack.indexOfFirst { it.notifKey == key }
            if (idx >= 0) {
                notifStack.removeAt(idx)
                if (notifIndex >= notifStack.size) notifIndex = max(0, notifStack.size - 1)
                if (notifStack.isEmpty() && expanded == Ex.NOTIF) expanded = Ex.NONE
                render()
            }
        }
    }

    fun onMedia(info: MediaInfo?) {
        handler.post {
            ensureOverlayHealthy()
            handler.removeCallbacks(pauseHide)
            media = info
            if (info != null && !info.playing) handler.postDelayed(pauseHide, 10_000)
            if (expanded == Ex.MEDIA && visibleMedia() == null) expanded = Ex.NONE
            render()
        }
    }

    /** Pozisyon-only medya güncellemelerinde tam render yapmadan sadece zaman çubuğunu güncelle */
    fun onMediaPositionUpdated(pos: Long, posTime: Long, speed: Float) {
        handler.post {
            val m = media ?: return@post
            m.position = pos
            m.posTime = posTime
            m.speed = speed
            if (expanded == Ex.MEDIA && isScreenInteractive) {
                updateProgress()
            }
        }
    }

    fun onLiveActivityUpdated(la: LiveActivity) {
        handler.post {
            ensureOverlayHealthy()
            val isNew = !liveActivities.containsKey(la.key)
            val prev = liveActivities[la.key]
            if (prev?.colors != null) la.colors = prev.colors
            liveActivities[la.key] = la
            if (isNew || activeLiveKey == null || !liveActivities.containsKey(activeLiveKey)) {
                activeLiveKey = la.key
                livePreferMedia = false
                if (isNew) haptic()
            }
            render()
        }
    }

    fun onLiveActivityRemoved(key: String) {
        handler.post {
            liveActivities.remove(key)
            if (activeLiveKey == key) {
                activeLiveKey = liveActivities.keys.lastOrNull()
            }
            if (expanded == Ex.LIVE && liveActivities.isEmpty()) expanded = Ex.NONE
            render()
        }
    }

    fun onHud(e: HudEvent) {
        handler.post {
            ensureOverlayHealthy()
            hud = e
            if (expanded != Ex.CALL) expanded = Ex.NONE
            handler.removeCallbacks(hudExpire)
            handler.postDelayed(hudExpire, prefHudSec * 1000L)
            if (e.type != HudType.VOLUME && e.type != HudType.BRIGHTNESS) haptic()
            render()
        }
    }

    fun demoCall() {
        handler.post {
            ensureOverlayHealthy()
            val iconDr = getDrawable(android.R.drawable.sym_def_app_icon)
            callInfo = CallInfo(
                "demo_call", packageName, getString(R.string.demo_phone_app),
                getString(R.string.demo_caller), getString(R.string.demo_call_status),
                null, iconDr, null, null, null, isOngoingCall = false
            )
            expanded = Ex.CALL
            haptic()
            handler.removeCallbacks(demoCallExpire)
            handler.postDelayed(demoCallExpire, 20_000)
            updateRootVisibility()
            render()
        }
    }

    fun demoMedia() {
        handler.post {
            ensureOverlayHealthy()
            val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val p = Paint()
            p.shader = LinearGradient(
                0f, 0f, 128f, 128f,
                intArrayOf(Color.parseColor("#FF3D81"), Color.parseColor("#FF9E40"), Color.parseColor("#3D5AFE")),
                null, Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, 128f, 128f, p)
            demo = MediaInfo(
                packageName, getString(R.string.demo_track_title), getString(R.string.demo_track_artist), bmp, true,
                214000L, 62000L, SystemClock.elapsedRealtime(), 1f, null
            )
            dismissedKey = ""
            expanded = Ex.MEDIA
            handler.removeCallbacks(demoExpire)
            handler.postDelayed(demoExpire, 20_000)
            render()
        }
    }

    fun demoLiveActivity() {
        handler.post {
            ensureOverlayHealthy()
            val appIcon = getDrawable(android.R.drawable.sym_def_app_icon)
            val timerDemo = LiveActivity(
                "demo_timer", packageName, getString(R.string.demo_clock_app), LiveType.TIMER,
                getString(R.string.demo_timer_title), getString(R.string.demo_timer_sub), appIcon, null,
                baseTime = SystemClock.elapsedRealtime() + 95_000L, isCountDown = true
            )
            val naviDemo = LiveActivity(
                "demo_navi", packageName, getString(R.string.demo_maps_app), LiveType.NAVIGATION,
                getString(R.string.demo_navi_title), getString(R.string.demo_navi_sub), appIcon, null
            )
            liveActivities["demo_timer"] = timerDemo
            liveActivities["demo_navi"] = naviDemo
            activeLiveKey = "demo_timer"
            livePreferMedia = false
            expanded = Ex.LIVE
            haptic()
            handler.removeCallbacks(demoLiveExpire)
            handler.postDelayed(demoLiveExpire, 20_000)
            render()
        }
    }

    private fun currentNotif(): IslandEvent? {
        if (notifStack.isEmpty()) return null
        val idx = notifIndex.coerceIn(0, notifStack.size - 1)
        notifIndex = idx
        return notifStack[idx]
    }

    private fun visibleMedia(): MediaInfo? =
        (demo ?: media)?.takeIf { "${it.pkg}|${it.title}|${it.playing}" != dismissedKey }

    private fun visibleLive(): LiveActivity? {
        if (!prefLiveActivities) return null
        if (liveActivities.isEmpty()) return null
        val k = activeLiveKey
        return if (k != null && liveActivities.containsKey(k)) liveActivities[k] else liveActivities.values.lastOrNull()
    }

    private fun startPreview() {
        preview = true
        handler.removeCallbacks(previewExpire)
        handler.postDelayed(previewExpire, 2500)
        render()
    }

    private fun rescheduleMedia() {
        handler.removeCallbacks(mediaExpire)
        handler.postDelayed(mediaExpire, 7000)
    }

    private fun rescheduleLive() {
        handler.removeCallbacks(liveExpire)
        handler.postDelayed(liveExpire, 8000)
    }

    private fun rescheduleQuick() {
        handler.removeCallbacks(quickExpire)
        handler.postDelayed(quickExpire, 6000)
    }

    private fun haptic() {
        val target = if (::touchProxy.isInitialized && touchProxy.isAttachedToWindow) touchProxy else pill
        target.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    // ================================================================= hareket atamaları & dokunma
    private fun openPending(p: PendingIntent?) {
        try { p?.send() } catch (_: Exception) {}
    }

    private fun executeGlobalAction(actionId: Int) {
        val a11y = IslandBus.a11y
        when (actionId) {
            1 -> if (a11y != null && Build.VERSION.SDK_INT >= 28) a11y.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
            2 -> if (a11y != null && Build.VERSION.SDK_INT >= 28) handler.postDelayed({ a11y.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT) }, 220)
            3 -> if (a11y != null) a11y.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            4 -> toggleTorch()
            5 -> if (prefQuickPanelEnabled) { expanded = Ex.QUICK; haptic(); rescheduleQuick(); render() }
        }
    }

    private fun handleGestureAction(actionCode: Int, isTap: Boolean = false, isLong: Boolean = false) {
        if (actionCode == 6) return
        if (actionCode in 1..5) {
            executeGlobalAction(actionCode)
            return
        }
        if (isLong) onLongPressedDefault() else if (isTap) onTapDefault()
    }

    private fun dismissCurrentNotif(collapse: Boolean = false) {
        handler.removeCallbacks(notifExpire)
        if (notifStack.isNotEmpty()) {
            val idx = notifIndex.coerceIn(0, notifStack.size - 1)
            notifStack.removeAt(idx)
            if (notifIndex >= notifStack.size) notifIndex = max(0, notifStack.size - 1)
        }
        if (notifStack.isEmpty() || collapse) {
            if (expanded == Ex.NOTIF) expanded = Ex.NONE
        }
        if (notifStack.isNotEmpty()) {
            handler.postDelayed(notifExpire, notifTimeoutMs())
        }
        render()
    }

    private fun clearAllNotifs() {
        handler.removeCallbacks(notifExpire)
        notifStack.clear()
        notifIndex = 0
        if (expanded == Ex.NOTIF) expanded = Ex.NONE
        render()
    }

    private fun dismissHud() {
        handler.removeCallbacks(hudExpire)
        hud = null
        render()
    }

    private fun onTapDefault() {
        val c = callInfo
        val n = currentNotif()
        val m = visibleMedia()
        val la = visibleLive()
        when {
            hud != null -> {}
            expanded == Ex.CALL -> { expanded = Ex.NONE; render() }
            expanded == Ex.QUICK -> { expanded = Ex.NONE; render() }
            expanded == Ex.NOTIF -> { openPending(n?.pending); dismissCurrentNotif() }
            expanded == Ex.MEDIA -> { expanded = Ex.NONE; render() }
            expanded == Ex.LIVE -> { expanded = Ex.NONE; render() }
            c != null -> { expanded = Ex.CALL; haptic(); render() }
            n != null -> {
                expanded = Ex.NOTIF; haptic()
                handler.removeCallbacks(notifExpire); handler.postDelayed(notifExpire, notifTimeoutMs() + 3000L)
                render()
            }
            preview -> {}
            la != null && (!livePreferMedia || m == null) -> {
                expanded = Ex.LIVE; haptic(); rescheduleLive(); render()
            }
            m != null -> { expanded = Ex.MEDIA; haptic(); rescheduleMedia(); render() }
            isIdle && prefQuickPanelEnabled -> { expanded = Ex.QUICK; haptic(); rescheduleQuick(); render() }
        }
    }

    private fun onLongPressedDefault() {
        if (hud != null) return
        val c = callInfo
        val n = currentNotif()
        val m = visibleMedia()
        val la = visibleLive()
        if (c != null) { openPending(c.contentIntent); return }
        if (n != null) { openPending(n.pending); dismissCurrentNotif(); return }
        if (la != null && (!livePreferMedia || m == null)) {
            if (la.pending != null) { openPending(la.pending); return }
            packageManager.getLaunchIntentForPackage(la.pkg)?.let {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try { startActivity(it) } catch (_: Exception) {}
            }
            return
        }
        if (m != null) {
            packageManager.getLaunchIntentForPackage(m.pkg)?.let {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try { startActivity(it) } catch (_: Exception) {}
            }
            return
        }
        if (prefQuickPanelEnabled) {
            expanded = Ex.QUICK
            haptic()
            rescheduleQuick()
            render()
        }
    }

    private fun onSwipe(vx: Float, vy: Float): Boolean {
        val ax = abs(vx)
        val ay = abs(vy)
        if (hud != null) {
            if (ay >= ax * 0.7f && vy < -350f) { haptic(); dismissHud() }
            return true
        }
        if (ay >= ax * 0.7f && ay > 350f) {
            if (vy < 0) {
                val upAct = sp.getInt(Prefs.ACT_SWIPE_UP, 0)
                if (upAct in 1..5) { executeGlobalAction(upAct); return true }
                if (upAct == 6) return true
                when {
                    expanded == Ex.CALL -> { expanded = Ex.NONE; haptic(); render() }
                    expanded == Ex.QUICK -> { expanded = Ex.NONE; haptic(); render() }
                    expanded == Ex.NOTIF -> { haptic(); dismissCurrentNotif(collapse = true) }
                    expanded == Ex.MEDIA -> { expanded = Ex.NONE; haptic(); render() }
                    expanded == Ex.LIVE -> { expanded = Ex.NONE; haptic(); render() }
                    notifStack.isNotEmpty() -> { haptic(); dismissCurrentNotif(collapse = true) }
                    visibleLive() != null && (!livePreferMedia || visibleMedia() == null) -> {
                        val k = activeLiveKey
                        if (k != null) liveActivities.remove(k)
                        activeLiveKey = liveActivities.keys.lastOrNull()
                        haptic()
                        render()
                    }
                    visibleMedia() != null -> {
                        (demo ?: media)?.let { dismissedKey = "${it.pkg}|${it.title}|${it.playing}" }
                        haptic()
                        render()
                    }
                }
            } else {
                val downAct = sp.getInt(Prefs.ACT_SWIPE_DOWN, 0)
                if (downAct in 1..5) { executeGlobalAction(downAct); return true }
                if (downAct == 6) return true
                if (expanded == Ex.NONE) onTapDefault()
            }
            return true
        }
        if (ax > 400f) {
            if (notifStack.size > 1 && (expanded == Ex.NOTIF || (expanded == Ex.NONE && callInfo == null))) {
                notifIndex = if (vx < 0) (notifIndex + 1) % notifStack.size else (notifIndex - 1 + notifStack.size) % notifStack.size
                haptic()
                handler.removeCallbacks(notifExpire)
                handler.postDelayed(notifExpire, notifTimeoutMs())
                render()
                return true
            }

            if (notifStack.isEmpty() && callInfo == null) {
                val m = visibleMedia()
                val la = visibleLive()
                val keys = liveActivities.keys.toList()

                if (keys.size > 1 && (expanded == Ex.LIVE || (expanded == Ex.NONE && !livePreferMedia))) {
                    val idx = keys.indexOf(activeLiveKey).coerceAtLeast(0)
                    val nextIdx = if (vx < 0) (idx + 1) % keys.size else (idx - 1 + keys.size) % keys.size
                    activeLiveKey = keys[nextIdx]
                    haptic()
                    if (expanded == Ex.LIVE) rescheduleLive()
                    render()
                    return true
                }

                if (la != null && m != null) {
                    livePreferMedia = !livePreferMedia
                    if (expanded != Ex.NONE) {
                        expanded = if (livePreferMedia) Ex.MEDIA else Ex.LIVE
                        if (expanded == Ex.MEDIA) rescheduleMedia() else rescheduleLive()
                    }
                    haptic()
                    render()
                    return true
                }

                if (expanded == Ex.NONE && m != null) {
                    if (vx < 0) m.controller?.transportControls?.skipToNext() else m.controller?.transportControls?.skipToPrevious()
                    haptic()
                    return true
                }
            }
        }
        return false
    }

    // ================================================================= durum çizimi
    private fun render() {
        if (!::pill.isInitialized) return
        val h = hud
        val c = callInfo
        val m = visibleMedia()
        val n = currentNotif()
        val la = visibleLive()

        if (c != null) {
            if (expanded == Ex.CALL) showCallCard(c) else showCallCompact(c)
            return
        }
        if (h != null) { expanded = Ex.NONE; showHud(h); return }

        when {
            expanded == Ex.QUICK && prefQuickPanelEnabled -> showQuickCard()
            expanded == Ex.NOTIF && n != null -> showNotifCard(n)
            expanded == Ex.LIVE && la != null -> showLiveCard(la)
            expanded == Ex.MEDIA && m != null -> showMediaCard(m)
            else -> {
                expanded = Ex.NONE
                when {
                    n != null -> showNotifCompact(n)
                    preview -> showPreview()
                    la != null && (!livePreferMedia || m == null) -> showLiveCompact(la)
                    m != null -> showMediaCompact(m)
                    else -> idle()
                }
            }
        }
    }

    private fun idle() {
        isIdle = true
        hideHud(); hideCard(); hideBackdrop()
        liveRing.visibility = View.GONE
        setBadge(null, null)
        eq.setActive(false); eq.visibility = View.GONE
        icon.visibility = View.GONE
        stopSpin()
        setGlow(null)
        applyThemeStyle()

        val hasPrivacyDot = prefPrivacyDots && (camActive || micActive)
        updatePrivacyDot()

        if (prefAlways || hasPrivacyDot) {
            ensureVisible()
            if (prefAlways && prefIdleWidget > 0) {
                idleWidgetRow.visibility = View.VISIBLE
                updateIdleWidgetText()
                ensureTicker(prefIdleWidget in 1..3)
                animateTo(idleWPx(), idleHPx())
            } else {
                idleWidgetRow.visibility = View.GONE
                ensureTicker(false)
                val targetW = if (prefAlways) idleWPx() else (chPx() * 2.2f).toInt()
                val targetH = if (prefAlways) idleHPx() else chPx()
                animateTo(targetW, targetH)
            }
        } else {
            idleWidgetRow.visibility = View.GONE
            ensureTicker(false)
            if (pill.visibility == View.VISIBLE) {
                animateTo(dp(90), dp(30))
                pill.animate().cancel()
                pill.animate().alpha(0f).setDuration(200).withEndAction {
                    if (isIdle && !prefAlways && expanded == Ex.NONE && !camActive && !micActive) {
                        springW?.cancel(); springH?.cancel()
                        clearBlur()
                        pill.visibility = View.GONE
                        setWindowTouchable(false)
                    }
                }.start()
            } else {
                setWindowTouchable(false)
            }
        }
    }

    private fun updateIdleWidgetText() {
        when (prefIdleWidget) {
            1 -> {
                reusableDate.time = System.currentTimeMillis()
                idleLeftTv.setTextIfChanged(timeFmt.format(reusableDate))
                idleRightTv.setTextIfChanged(dateFmt.format(reusableDate))
            }
            2 -> {
                val pct = batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                idleLeftTv.setTextIfChanged(getString(R.string.idle_battery_lbl))
                idleRightTv.setTextIfChanged(if (pct in 0..100) getString(R.string.fmt_percent, pct) else "--%")
            }
            3 -> {
                idleLeftTv.setTextIfChanged(getString(R.string.idle_steps_lbl))
                idleRightTv.setTextIfChanged(sessionSteps.toString())
            }
            4 -> {
                idleLeftTv.setTextIfChanged(weatherLeft)
                idleRightTv.setTextIfChanged(weatherRight)
            }
            else -> {
                idleLeftTv.setTextIfChanged("")
                idleRightTv.setTextIfChanged("")
            }
        }
    }

    // ================================================================= Gelen Arama / Aktif Görüşme
    private fun showCallCompact(c: CallInfo) {
        isIdle = false
        idleWidgetRow.visibility = View.GONE
        ensureVisible()
        liveRing.visibility = View.GONE
        layoutIcon(0)
        stopSpin(); setVinyl(true)
        icon.setImageDrawable(c.avatar ?: c.appIcon)
        icon.visibility = View.VISIBLE
        eq.setActive(false); eq.visibility = View.GONE
        val green = Color.parseColor("#22C55E")
        val label = if (c.isOngoingCall) fmtLiveTime(SystemClock.elapsedRealtime() - c.connectTime) else getString(R.string.call_ringing)
        setBadge(label, null, green)
        hideCard(); hideBackdrop()
        applyThemeStyle(intArrayOf(green, Color.parseColor("#10B981"), Color.parseColor("#059669")))
        setGlow(green, true)
        ensureTicker(c.isOngoingCall)
        animateTo(cwPx() + dp(34), chPx())
    }

    private fun showCallCard(c: CallInfo) {
        isIdle = false
        idleWidgetRow.visibility = View.GONE
        ensureVisible()
        liveRing.visibility = View.GONE
        layoutIcon(dp(52))
        stopSpin(); setVinyl(true)
        icon.setImageDrawable(c.avatar ?: c.appIcon)
        icon.visibility = View.VISIBLE
        eq.setActive(false); eq.visibility = View.GONE
        setBadge(null, null)
        val green = Color.parseColor("#22C55E")
        setGlow(green, true)
        val trSz = applyTopRightSize()
        topEq.setActive(false); topEq.visibility = View.GONE
        if (c.appIcon != null) { topLogo.setImageDrawable(c.appIcon); topLogo.visibility = View.VISIBLE } else topLogo.visibility = View.GONE

        appNameTv.setTextIfChanged(c.appName)
        titleTv.setTextIfChanged(c.callerName)
        subTv.setTextIfChanged(if (c.isOngoingCall) getString(R.string.fmt_call_duration, fmtLiveTime(SystemClock.elapsedRealtime() - c.connectTime)) else c.statusText)
        subTv.maxLines = 1
        subTv.visibility = View.VISIBLE
        setBody(dp(82), dp(14), trSz + dp(24))

        mediaBox.visibility = View.GONE
        actionsRow.visibility = View.GONE
        liveBox.visibility = View.GONE
        liveBigValue.visibility = View.GONE
        quickBox.visibility = View.GONE

        callPulseAnim?.cancel()
        if (c.isOngoingCall) {
            callAnswerBtn.visibility = View.GONE
            callDeclineBtn.setTextIfChanged(getString(R.string.call_end))
        } else {
            callAnswerBtn.visibility = View.VISIBLE
            callAnswerBtn.setTextIfChanged(getString(R.string.call_answer))
            callDeclineBtn.setTextIfChanged(getString(R.string.call_decline))
            callPulseAnim = ObjectAnimator.ofPropertyValuesHolder(
                callAnswerBtn,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.05f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.05f)
            ).apply {
                duration = 550
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                start()
            }
        }

        val callColors = intArrayOf(Color.parseColor("#166534"), Color.parseColor("#0EA5E9"), Color.parseColor("#059669"))
        applyThemeStyle(callColors)
        fadeIn(body, callRow)
        ensureTicker(c.isOngoingCall)
        showBackdrop(callColors, false)
        animateTo(expW(), dp(CALL_H))
    }

    private fun updateCallTick() {
        val c = callInfo ?: return
        if (!c.isOngoingCall) return
        val durText = fmtLiveTime(SystemClock.elapsedRealtime() - c.connectTime)
        if (expanded == Ex.NONE) {
            badge.setTextIfChanged(durText)
        } else if (expanded == Ex.CALL) {
            subTv.setTextIfChanged(getString(R.string.fmt_call_duration, durText))
        }
    }

    // ================================================================= Hızlı Kısayollar
    private fun showQuickCard() {
        isIdle = false
        idleWidgetRow.visibility = View.GONE
        ensureVisible()
        hideHud(); hideCard(); hideBackdrop()
        liveRing.visibility = View.GONE
        icon.visibility = View.GONE
        eq.setActive(false); eq.visibility = View.GONE
        setBadge(null, null)
        ensureTicker(false)
        val pal = activePalette()
        applyThemeStyle(pal)
        setGlow(pal[0], true)
        refreshQuickSlotsUi()
        fadeIn(quickBox)
        animateTo(expW(), dp(QUICK_H))
    }

    // ================================================================= Canlı Etkinlikler
    private fun liveNeedsTicker(la: LiveActivity): Boolean =
        la.type == LiveType.TIMER || la.type == LiveType.STOPWATCH || la.type == LiveType.SCREEN_RECORD

    private fun showLiveCompact(la: LiveActivity) {
        isIdle = false
        idleWidgetRow.visibility = View.GONE
        ensureVisible()
        ensureLiveColors(la)
        val colors = activePalette(la.colors)
        val accent = when (la.type) {
            LiveType.TIMER -> Color.parseColor("#F59E0B")
            LiveType.STOPWATCH -> Color.parseColor("#38BDF8")
            LiveType.ALARM -> Color.parseColor("#EF4444")
            LiveType.NAVIGATION -> Color.parseColor("#34D399")
            LiveType.SCREEN_RECORD -> Color.parseColor("#F87171")
            LiveType.DOWNLOAD -> Color.parseColor("#4ADE80")
        }
        layoutIcon(0)
        stopSpin(); setVinyl(false)
        icon.setImageDrawable(la.icon)
        icon.visibility = View.VISIBLE
        eq.setActive(false); eq.visibility = View.GONE

        val iconLp = icon.layoutParams as FrameLayout.LayoutParams
        val ringLp = liveRing.layoutParams as FrameLayout.LayoutParams
        val ringSize = iconLp.width + dp(6)
        val ringStart = iconLp.marginStart - dp(3)
        if (ringLp.width != ringSize || ringLp.marginStart != ringStart) {
            ringLp.width = ringSize; ringLp.height = ringSize
            ringLp.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            ringLp.marginStart = ringStart
            liveRing.layoutParams = ringLp
        }
        liveRing.visibility = View.VISIBLE
        val frac = if (la.type == LiveType.DOWNLOAD) la.fraction() else 0.72f
        liveRing.setState(frac, la.type == LiveType.DOWNLOAD && la.indeterminate, accent)

        val label = when (la.type) {
            LiveType.TIMER, LiveType.STOPWATCH, LiveType.SCREEN_RECORD -> fmtLiveTime(la.currentMillis())
            LiveType.ALARM -> getString(R.string.live_alarm)
            LiveType.NAVIGATION -> la.title.take(12)
            LiveType.DOWNLOAD -> if (la.indeterminate) "..." else getString(R.string.fmt_percent, (la.fraction() * 100).toInt())
        }
        setBadge(label, null, accent)
        hideCard()
        applyThemeStyle(colors)
        if (prefCompactStyle == 1) showBackdrop(colors, true) else hideBackdrop()
        setGlow(accent)
        ensureTicker(liveNeedsTicker(la))
        animateTo(cwPx() + dp(30), chPx())
    }

    private fun showLiveCard(la: LiveActivity) {
        isIdle = false
        idleWidgetRow.visibility = View.GONE
        ensureVisible()
        ensureLiveColors(la)
        val colors = activePalette(la.colors)
        val accent = when (la.type) {
            LiveType.TIMER -> Color.parseColor("#F59E0B")
            LiveType.STOPWATCH -> Color.parseColor("#38BDF8")
            LiveType.ALARM -> Color.parseColor("#EF4444")
            LiveType.NAVIGATION -> Color.parseColor("#34D399")
            LiveType.SCREEN_RECORD -> Color.parseColor("#F87171")
            LiveType.DOWNLOAD -> Color.parseColor("#4ADE80")
        }
        liveRing.visibility = View.GONE
        layoutIcon(dp(50))
        stopSpin(); setVinyl(false)
        icon.setImageDrawable(la.icon); icon.visibility = View.VISIBLE
        eq.setActive(false); eq.visibility = View.GONE
        setBadge(null, null); setGlow(null)
        topEq.setActive(false); topEq.visibility = View.GONE
        topLogo.visibility = View.GONE

        appNameTv.setTextIfChanged(la.appName)
        titleTv.setTextIfChanged(la.title)
        subTv.setTextIfChanged(la.sub.ifEmpty {
            when (la.type) {
                LiveType.TIMER -> getString(R.string.live_timer_sub)
                LiveType.STOPWATCH -> getString(R.string.live_stopwatch_sub)
                LiveType.ALARM -> getString(R.string.live_alarm_ringing)
                LiveType.NAVIGATION -> getString(R.string.live_navi_sub)
                LiveType.SCREEN_RECORD -> getString(R.string.live_rec_sub)
                LiveType.DOWNLOAD -> getString(R.string.live_dl_sub)
            }
        })
        subTv.maxLines = 2
        subTv.visibility = View.VISIBLE
        val hasBigVal = la.type == LiveType.TIMER || la.type == LiveType.STOPWATCH ||
                la.type == LiveType.SCREEN_RECORD || la.type == LiveType.DOWNLOAD
        setBody(dp(80), dp(14), if (hasBigVal) dp(104) else dp(18))

        liveBigValue.setTextColor(accent)
        liveBigValue.visibility = if (hasBigVal) View.VISIBLE else View.GONE
        mediaBox.visibility = View.GONE
        actionsRow.visibility = View.GONE
        callRow.visibility = View.GONE
        quickBox.visibility = View.GONE

        if (la.type == LiveType.DOWNLOAD) {
            liveBar.visibility = View.VISIBLE
            liveBar.isIndeterminate = la.indeterminate
            liveBar.progress = (la.fraction() * 100).toInt()
            (liveBar.progressDrawable as? GradientDrawable)?.setColor(accent)
        } else {
            liveBar.visibility = View.GONE
        }

        liveActionsRow.removeAllViews()
        la.actions.forEach { a ->
            liveActionsRow.addView(chip(a.first) {
                openPending(a.second)
                expanded = Ex.NONE
                render()
            })
        }
        if (la.pending != null && la.actions.isEmpty()) {
            liveActionsRow.addView(chip(getString(R.string.btn_open_app)) {
                openPending(la.pending)
                expanded = Ex.NONE
                render()
            })
        }
        liveActionsRow.addView(chip(getString(R.string.btn_close)) {
            liveActivities.remove(la.key)
            activeLiveKey = liveActivities.keys.lastOrNull()
            expanded = Ex.NONE
            render()
        })

        updateLiveTick()
        applyThemeStyle(colors)
        fadeIn(body, liveBox)
        ensureTicker(liveNeedsTicker(la))
        showBackdrop(colors, false)
        animateTo(expW(), dp(LIVE_H))
    }

    private fun updateLiveTick() {
        val la = visibleLive() ?: return
        val valText = when (la.type) {
            LiveType.TIMER, LiveType.STOPWATCH, LiveType.SCREEN_RECORD -> fmtLiveTime(la.currentMillis())
            LiveType.ALARM -> getString(R.string.live_alarm)
            LiveType.NAVIGATION -> la.title.take(12)
            LiveType.DOWNLOAD -> if (la.indeterminate) getString(R.string.live_dl_short) else getString(R.string.fmt_percent, (la.fraction() * 100).toInt())
        }
        if (expanded == Ex.NONE && notifStack.isEmpty() && hud == null && callInfo == null) {
            badge.setTextIfChanged(valText)
            if (la.type == LiveType.DOWNLOAD) {
                liveRing.setState(la.fraction(), la.indeterminate, Color.parseColor("#4ADE80"))
            }
        } else if (expanded == Ex.LIVE) {
            liveBigValue.setTextIfChanged(valText)
            if (la.type == LiveType.DOWNLOAD && !la.indeterminate) {
                liveBar.progress = (la.fraction() * 100).toInt()
            }
        }
    }

    private fun fmtLiveTime(ms: Long): String {
        val totalSec = ms / 1000
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
    }

    // ================================================================= Medya & Bildirim
    private fun showMediaCompact(m: MediaInfo) {
        isIdle = false
        idleWidgetRow.visibility = View.GONE
        ensureVisible()
        ensureMediaColors(m)
        val colors = activePalette(mediaColors)
        liveRing.visibility = View.GONE
        layoutIcon(0)
        applyArtStyle(m)
        setArt(m); icon.visibility = View.VISIBLE
        setBadge(null, null)
        eq.setColor(colors[1])
        eq.visibility = View.VISIBLE; eq.setActive(m.playing)
        hideCard()
        ensureTicker(false)
        applyThemeStyle(colors)
        when (prefCompactStyle) {
            1 -> { showBackdrop(colors, true); setGlow(null) }
            2 -> { hideBackdrop(); setGlow(colors[0]) }
            else -> { hideBackdrop(); setGlow(null) }
        }
        animateTo(cwPx(), chPx())
    }

    private fun showNotifCompact(n: IslandEvent) {
        isIdle = false
        idleWidgetRow.visibility = View.GONE
        ensureVisible()
        ensureEventColors(n)
        liveRing.visibility = View.GONE
        val colors = activePalette(n.colors)
        layoutIcon(0)
        stopSpin(); setVinyl(false)
        icon.tag = null
        icon.setImageDrawable(n.icon ?: n.avatar); icon.visibility = View.VISIBLE
        eq.setActive(false); eq.visibility = View.GONE
        val badgeText = when {
            notifStack.size > 1 -> "${notifIndex + 1}/${notifStack.size}"
            n.count > 1 -> if (n.count > 9) "9+" else n.count.toString()
            else -> ""
        }
        setBadge(badgeText, colors[0])
        hideCard()
        ensureTicker(false)
        applyThemeStyle(colors)
        if (prefCompactStyle == 1) showBackdrop(colors, true) else hideBackdrop()
        setGlow(colors[0])
        animateTo(cwPx(), chPx())
    }

    private fun showPreview() {
        isIdle = false
        idleWidgetRow.visibility = View.GONE
        ensureVisible()
        liveRing.visibility = View.GONE
        layoutIcon(0)
        stopSpin(); setVinyl(false)
        icon.tag = null
        icon.setImageDrawable(getDrawable(android.R.drawable.sym_def_app_icon)); icon.visibility = View.VISIBLE
        setBadge(null, null)
        eq.visibility = View.VISIBLE; eq.setActive(true)
        hideCard(); hideBackdrop()
        ensureTicker(false)
        val pal = activePalette()
        applyThemeStyle(pal)
        setGlow(pal[0], true)
        animateTo(cwPx(), chPx())
    }

    private fun showNotifCard(n: IslandEvent) {
        isIdle = false
        idleWidgetRow.visibility = View.GONE
        ensureVisible()
        ensureEventColors(n)
        val colors = activePalette(n.colors)
        liveRing.visibility = View.GONE
        layoutIcon(dp(48))
        stopSpin(); setVinyl(false)
        icon.tag = null
        icon.setImageDrawable(n.avatar ?: n.icon); icon.visibility = View.VISIBLE
        eq.setActive(false); eq.visibility = View.GONE
        setBadge(null, null); setGlow(null)
        val trSz = applyTopRightSize()
        topEq.setActive(false); topEq.visibility = View.GONE
        val showLogo = n.avatar != null && n.icon != null
        if (showLogo) { topLogo.setImageDrawable(n.icon); topLogo.visibility = View.VISIBLE } else topLogo.visibility = View.GONE

        appNameTv.setTextIfChanged(if (notifStack.size > 1) "${n.appName}  (${notifIndex + 1}/${notifStack.size})" else n.appName)
        titleTv.setTextIfChanged(if (prefPrivacyMode) getString(R.string.notif_privacy_title) else n.title)
        val bodySub = if (prefPrivacyMode) getString(R.string.notif_privacy_sub) else n.text
        subTv.setTextIfChanged(bodySub)
        subTv.maxLines = 3
        subTv.visibility = if (bodySub.isEmpty()) View.GONE else View.VISIBLE
        setBody(dp(78), dp(14), if (showLogo) trSz + dp(24) else dp(16))
        mediaBox.visibility = View.GONE
        liveBox.visibility = View.GONE
        liveBigValue.visibility = View.GONE
        callRow.visibility = View.GONE
        quickBox.visibility = View.GONE
        ensureTicker(false)

        val hasActions = n.actions.isNotEmpty() || notifStack.size > 1
        if (boundEvent !== n || boundEventStackSize != notifStack.size) {
            boundEvent = n
            boundEventStackSize = notifStack.size
            actionsRow.removeAllViews()
            n.actions.forEach { a ->
                actionsRow.addView(chip(a.first) {
                    openPending(a.second)
                    dismissCurrentNotif()
                })
            }
            if (notifStack.size > 1) {
                actionsRow.addView(chip(getString(R.string.btn_clear_all)) { clearAllNotifs() })
            }
        }
        applyThemeStyle(colors)
        if (hasActions) fadeIn(body, actionsRow) else { actionsRow.visibility = View.GONE; fadeIn(body) }
        showBackdrop(colors, false)
        animateTo(expW(), dp(NOTIF_H) + (if (hasActions) dp(ACTIONS_H) else 0))
    }

    private fun showMediaCard(m: MediaInfo) {
        isIdle = false
        idleWidgetRow.visibility = View.GONE
        ensureVisible()
        ensureMediaColors(m)
        val colors = activePalette(mediaColors)
        liveRing.visibility = View.GONE
        layoutIcon(dp(64))
        applyArtStyle(m)
        setArt(m); icon.visibility = View.VISIBLE
        eq.setActive(false); eq.visibility = View.GONE
        setBadge(null, null); setGlow(null)
        val trSz = applyTopRightSize()
        topEq.setActive(false); topEq.visibility = View.GONE
        topLogo.setImageDrawable(AppMetaCache.getIcon(this, m.pkg))
        topLogo.visibility = View.VISIBLE
        appNameTv.setTextIfChanged(AppMetaCache.getLabel(this, m.pkg))
        titleTv.setTextIfChanged(m.title)
        subTv.setTextIfChanged(m.artist)
        subTv.maxLines = 1
        subTv.visibility = View.VISIBLE
        setBody(dp(94), dp(18), trSz + dp(24))
        actionsRow.visibility = View.GONE
        liveBox.visibility = View.GONE
        liveBigValue.visibility = View.GONE
        callRow.visibility = View.GONE
        quickBox.visibility = View.GONE
        playBtn.setImageResource(if (m.playing) R.drawable.ic_pause else R.drawable.ic_play)
        updateFavIcon(m)
        wave.configure(
            if (prefWave) 4f else 0f,
            ColorUtil.lighten(colors[1])
        )
        wave.playing = m.playing
        updateProgress()
        applyThemeStyle(colors)
        fadeIn(body, mediaBox)
        ensureTicker(m.playing)
        showBackdrop(colors, false)
        animateTo(expW(), dp(MEDIA_H))
    }

    // ================================================================= HUD
    private fun hudColor(t: HudType): Int = Color.parseColor(
        when (t) {
            HudType.CHARGING, HudType.FAST_CHARGE, HudType.FULL, HudType.ONLINE,
            HudType.RING, HudType.DND_OFF, HudType.LOCATION_ON, HudType.HOTSPOT_ON -> "#4ADE80"
            HudType.LOW, HudType.OFFLINE, HudType.OVERHEAT -> "#F87171"
            HudType.BLUETOOTH, HudType.BT_AUDIO, HudType.HEADSET_ON, HudType.VOLUME -> "#38BDF8"
            HudType.BRIGHTNESS, HudType.TORCH_ON, HudType.VIBRATE, HudType.SAVER_ON -> "#FBBF24"
            HudType.SILENT, HudType.AIRPLANE_ON -> "#FB923C"
            HudType.DND_ON -> "#A78BFA"
            else -> "#94A3B8"
        }
    )

    private fun hudIcon(t: HudType): Int = when (t) {
        HudType.BLUETOOTH, HudType.BT_OFF -> R.drawable.ic_bt
        HudType.BT_AUDIO, HudType.HEADSET_ON, HudType.HEADSET_OFF -> R.drawable.ic_headphones
        HudType.SILENT -> R.drawable.ic_bell_off
        HudType.VIBRATE -> R.drawable.ic_vibrate
        HudType.RING, HudType.DND_OFF -> R.drawable.ic_bell
        HudType.DND_ON -> R.drawable.ic_moon
        HudType.AIRPLANE_ON, HudType.AIRPLANE_OFF -> R.drawable.ic_airplane
        HudType.OFFLINE -> R.drawable.ic_wifi_off
        HudType.ONLINE -> R.drawable.ic_wifi
        HudType.VOLUME -> R.drawable.ic_volume
        HudType.BRIGHTNESS -> R.drawable.ic_brightness
        HudType.TORCH_ON, HudType.TORCH_OFF -> R.drawable.ic_torch
        HudType.HOTSPOT_ON, HudType.HOTSPOT_OFF -> R.drawable.ic_hotspot
        HudType.LOCATION_ON, HudType.LOCATION_OFF -> R.drawable.ic_location
        HudType.OVERHEAT -> R.drawable.ic_thermo
        else -> R.drawable.ic_bolt
    }

    private fun showHud(e: HudEvent) {
        isIdle = false
        idleWidgetRow.visibility = View.GONE
        ensureVisible(keepHud = true)
        val color = hudColor(e.type)
        icon.visibility = View.GONE
        liveRing.visibility = View.GONE
        stopSpin()
        eq.setActive(false); eq.visibility = View.GONE
        setBadge(null, null)
        hideCard(); hideBackdrop()
        ensureTicker(false)
        applyThemeStyle(intArrayOf(color, ColorUtil.lighten(color, 0.3f), color))
        setGlow(color)

        val extraW = dp(prefHudW)
        val extraH = dp(prefHudH)
        val isBar = e.type == HudType.VOLUME || e.type == HudType.BRIGHTNESS
        val hasSub = !e.sub.isNullOrEmpty()

        hudTitle.textSize = if (isBar) 12.5f else 11.5f
        hudSub.textSize = if (isBar) 10.5f else 9.5f

        val barW = min(cwPx() + max(extraW, dp(126)), expW())
        val w = if (isBar) {
            barW
        } else {
            val titleW = hudTitle.paint.measureText(e.title)
            val subW = if (hasSub) hudSub.paint.measureText(e.sub!!) else 0f
            val neededTextW = max(titleW, subW).toInt() + dp(4)
            // Kamera deliği yarım payı (16dp) + sağ kenar boşluğu (12dp) = 28dp
            val autoW = (neededTextW + dp(28)) * 2
            if (extraW == 0) {
                val maxCompactW = (barW - dp(10)).coerceAtLeast(dp(196))
                max(cwPx(), autoW.coerceIn(dp(178), maxCompactW))
            } else {
                min(max(cwPx() + extraW, autoW.coerceAtMost(dp(230))), expW())
            }
        }
        val baseH = when {
            isBar -> max(chPx(), dp(52))
            hasSub -> max(chPx(), dp(38))
            else -> max(chPx(), dp(34))
        }
        val h = baseH + extraH

        val boxLp = hudBox.layoutParams as FrameLayout.LayoutParams
        val targetStart = max((chPx() - dp(30)) / 2 + dp(10), dp(8))
        if (boxLp.marginStart != targetStart) {
            boxLp.marginStart = targetStart
            hudBox.layoutParams = boxLp
        }
        hudBox.visibility = View.VISIBLE
        hudText.visibility = View.VISIBLE
        hudTitle.setTextIfChanged(e.title)
        hudSub.setTextIfChanged(e.sub ?: "")
        hudSub.visibility = if (hasSub) View.VISIBLE else View.GONE
        val maxTextW = (w / 2 - dp(26)).coerceAtLeast(dp(58))
        hudTitle.maxWidth = maxTextW
        hudSub.maxWidth = maxTextW

        if (isBar) {
            hudVolBar.visibility = View.VISIBLE
            hudVolBar.setBarColor(color)
            hudVolBar.setLevel(e.level, hudBound?.type == e.type)
        } else {
            hudVolBar.visibility = View.GONE
        }

        if (hudBound !== e) {
            val sameType = hudBound?.type == e.type
            hudBound = e
            bindHudIcon(e, color)
            if (!sameType || !isBar) playHudAnim(e, color)
        }
        animateTo(w, h)
    }

    private fun hideHud() {
        if (hudBound == null && hudBox.visibility == View.GONE) return
        hudBox.visibility = View.GONE
        hudText.visibility = View.GONE
        hudVolBar.visibility = View.GONE
        hudBound = null
        hudAnims.forEach { it.cancel() }
        hudAnims.clear()
    }

    private fun bindHudIcon(e: HudEvent, color: Int) {
        hudAnims.forEach { it.cancel() }
        hudAnims.clear()
        val battery = e.type == HudType.CHARGING || e.type == HudType.FAST_CHARGE ||
                e.type == HudType.FULL || e.type == HudType.LOW ||
                e.type == HudType.SAVER_ON || e.type == HudType.SAVER_OFF
        hudBat.visibility = if (battery) View.VISIBLE else View.GONE
        hudImg.visibility = if (battery) View.GONE else View.VISIBLE
        hudBat.rotation = 0f; hudBat.scaleX = 1f; hudBat.scaleY = 1f; hudBat.translationX = 0f; hudBat.alpha = 1f
        hudImg.rotation = 0f; hudImg.scaleX = 1f; hudImg.scaleY = 1f; hudImg.translationX = 0f; hudImg.alpha = 1f
        if (battery) {
            hudBat.color = color
            hudBat.bolt = e.type == HudType.CHARGING || e.type == HudType.FAST_CHARGE
            hudBat.tick = e.type == HudType.FULL
            val lvl = if (e.level >= 0) e.level else 65
            val target = if (e.type == HudType.FULL) 1f else (lvl / 100f)
            hudBat.animateLevel(target, if (e.type == HudType.LOW) target else max(0f, target - 0.3f))
        } else {
            hudImg.setImageResource(hudIcon(e.type))
            hudImg.setColorFilter(color)
        }
    }

    private fun startAnim(a: Animator) { hudAnims.add(a); a.start() }

    private fun pulse(v: View) = startAnim(
        ObjectAnimator.ofPropertyValuesHolder(
            v,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.2f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.2f)
        ).apply { duration = 450; repeatCount = 5; repeatMode = ValueAnimator.REVERSE }
    )

    private fun pop(v: View) = startAnim(
        ObjectAnimator.ofPropertyValuesHolder(
            v,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 0.3f, 1f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.3f, 1f)
        ).apply { duration = 520; interpolator = OvershootInterpolator(2.2f) }
    )

    private fun shake(v: View, a: Float) = startAnim(
        ObjectAnimator.ofFloat(v, View.ROTATION, 0f, -a, a, -a * 0.7f, a * 0.7f, -a * 0.4f, a * 0.4f, 0f)
            .apply { duration = 800 }
    )

    private fun swing(v: View) = startAnim(
        ObjectAnimator.ofFloat(v, View.ROTATION, 0f, 25f, -22f, 16f, -10f, 5f, 0f).apply { duration = 1100 }
    )

    private fun vibrate(v: View) {
        val d = dp(3).toFloat()
        startAnim(
            ObjectAnimator.ofFloat(v, View.TRANSLATION_X, 0f, -d, d, -d, d, 0f)
                .apply { duration = 140; repeatCount = 5 }
        )
    }

    private fun blink(v: View) = startAnim(
        ObjectAnimator.ofFloat(v, View.ALPHA, 1f, 0.3f, 1f).apply { duration = 500; repeatCount = 3 }
    )

    private fun spinIn(v: View) = startAnim(
        ObjectAnimator.ofPropertyValuesHolder(
            v,
            PropertyValuesHolder.ofFloat(View.ROTATION, -120f, 0f),
            PropertyValuesHolder.ofFloat(View.SCALE_X, 0.3f, 1f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.3f, 1f)
        ).apply { duration = 650; interpolator = OvershootInterpolator(1.6f) }
    )

    private fun fly(v: View) {
        v.rotation = 90f
        startAnim(
            ObjectAnimator.ofPropertyValuesHolder(
                v,
                PropertyValuesHolder.ofFloat(View.TRANSLATION_X, -dp(22).toFloat(), 0f),
                PropertyValuesHolder.ofFloat(View.ALPHA, 0f, 1f)
            ).apply { duration = 700; interpolator = DecelerateInterpolator() }
        )
    }

    private fun playHudAnim(e: HudEvent, color: Int) {
        ringView.burst(color)
        val v: View = if (hudBat.visibility == View.VISIBLE) hudBat else hudImg
        v.pivotX = v.layoutParams.width / 2f
        v.pivotY = v.layoutParams.height / 2f
        when (e.type) {
            HudType.CHARGING, HudType.FAST_CHARGE -> pulse(v)
            HudType.LOW, HudType.OVERHEAT -> { shake(v, 10f); blink(v) }
            HudType.OFFLINE -> shake(v, 12f)
            HudType.SILENT -> shake(v, 20f)
            HudType.VIBRATE -> vibrate(v)
            HudType.RING -> { v.pivotY = dp(2).toFloat(); swing(v) }
            HudType.DND_ON -> spinIn(v)
            HudType.AIRPLANE_ON -> fly(v)
            else -> pop(v)
        }
    }

    // ================================================================= yardımcılar
    private fun TextView.setTextIfChanged(newText: CharSequence) {
        if (text?.toString() != newText.toString()) {
            text = newText
        }
    }

    private fun ensureVisible(keepHud: Boolean = false) {
        if (!keepHud) hideHud()
        setWindowTouchable(true)
        pill.animate().cancel()
        pill.alpha = 1f
        if (pill.visibility != View.VISIBLE) {
            val punchMode = prefOpenAnim == 1
            val startW = if (punchMode) dp(28) else dp(90)
            val startH = if (punchMode) dp(28) else dp(30)
            springW?.cancel()
            springH?.cancel()
            tw = -1
            th = -1
            pill.layoutParams.width = startW
            pill.layoutParams.height = startH
            bg.cornerRadius = (startH / 2f)
            glow.cornerRadius = (startH / 2f)
            pill.requestLayout()
            pill.visibility = View.VISIBLE
        }
    }

    private fun layoutIcon(expandedSize: Int) {
        val key = if (expandedSize > 0) expandedSize else -chPx()
        if (lastIconLayoutKey == key) return
        lastIconLayoutKey = key
        val lp = icon.layoutParams as FrameLayout.LayoutParams
        if (expandedSize > 0) {
            lp.width = expandedSize; lp.height = expandedSize
            lp.gravity = Gravity.START or Gravity.TOP
            lp.marginStart = dp(16); lp.topMargin = dp(16)
        } else {
            val s = (chPx() - dp(12)).coerceIn(dp(16), dp(30))
            lp.width = s; lp.height = s
            lp.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            lp.marginStart = max((chPx() - s) / 2 + dp(4), dp(6)); lp.topMargin = 0
        }
        icon.layoutParams = lp
        icon.pivotX = lp.width / 2f
        icon.pivotY = lp.height / 2f
    }

    private fun setBody(marginStart: Int, top: Int, end: Int) {
        val key = (marginStart * 31 + top) * 31 + end
        if (lastBodyLayoutKey == key) return
        lastBodyLayoutKey = key
        val lp = body.layoutParams as FrameLayout.LayoutParams
        lp.marginStart = marginStart; lp.topMargin = top; lp.marginEnd = end
        body.layoutParams = lp
    }

    private fun setBadge(text: String?, dotColor: Int?, textColor: Int = Color.WHITE) {
        if (text == null) { badge.visibility = View.GONE; return }
        badge.visibility = View.VISIBLE
        badge.setTextIfChanged(text)
        badge.setTextColor(textColor)
        if (dotColor != null) {
            if (lastBadgeMode != 1) {
                lastBadgeMode = 1
                badge.textSize = 10f
                badge.typeface = Typeface.DEFAULT_BOLD
                badge.minWidth = dp(16); badge.minHeight = dp(16)
                badge.setPadding(dp(5), 0, dp(5), 0)
                badgeBg.cornerRadius = dp(8).toFloat()
                badge.background = badgeBg
            }
            badgeBg.setColor(dotColor)
        } else if (lastBadgeMode != 2) {
            lastBadgeMode = 2
            badge.textSize = 12f
            badge.typeface = mediumBoldTypeface
            badge.minWidth = 0; badge.minHeight = 0
            badge.setPadding(0, 0, 0, 0)
            badge.background = null
        }
    }

    private fun setArt(m: MediaInfo) {
        val currentTag = "${m.pkg}|${m.title}|${System.identityHashCode(m.art)}"
        if (icon.tag == currentTag) return
        icon.tag = currentTag
        val applyBitmap = {
            if (m.art != null) icon.setImageBitmap(m.art) else icon.setImageDrawable(AppMetaCache.getIcon(this, m.pkg))
        }
        if (icon.visibility == View.VISIBLE) {
            icon.animate().cancel()
            icon.animate().scaleX(0.76f).scaleY(0.76f).alpha(0.35f).setDuration(110).withEndAction {
                applyBitmap()
                icon.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(220)
                    .setInterpolator(OvershootInterpolator(1.6f)).start()
            }.start()
        } else {
            applyBitmap()
        }
    }

    private fun setVinyl(on: Boolean) {
        if (vinyl != on) { vinyl = on; icon.invalidateOutline() }
    }

    private fun updateSpin(active: Boolean) {
        if (active == spinning) return
        spinning = active
        spin?.cancel(); spin = null
        if (active) {
            val r = icon.rotation
            spin = ObjectAnimator.ofFloat(icon, View.ROTATION, r, r + 360f).apply {
                duration = 7000
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                start()
                if (!isScreenInteractive || rootShouldHide) pause()
            }
        }
    }

    private fun stopSpin() {
        updateSpin(false)
        icon.rotation = 0f
    }

    private fun applyArtStyle(m: MediaInfo) {
        setVinyl(true)
        updateSpin(m.playing)
    }

    private fun hideCard() {
        body.animate().cancel(); mediaBox.animate().cancel(); actionsRow.animate().cancel()
        liveBox.animate().cancel(); callRow.animate().cancel(); quickBox.animate().cancel()
        callPulseAnim?.cancel()
        body.visibility = View.GONE; mediaBox.visibility = View.GONE; actionsRow.visibility = View.GONE
        liveBox.visibility = View.GONE; liveBigValue.visibility = View.GONE
        callRow.visibility = View.GONE; quickBox.visibility = View.GONE
        topEq.setActive(false); topEq.visibility = View.GONE; topLogo.visibility = View.GONE
    }

    private fun fadeIn(vararg views: View) {
        val dy = dp(8).toFloat()
        views.forEachIndexed { idx, v ->
            if (v.visibility == View.VISIBLE && v.alpha >= 0.99f && v.translationY == 0f) return@forEachIndexed
            v.animate().cancel()
            if (v.visibility != View.VISIBLE) {
                v.alpha = 0f
                v.translationY = dy
                v.visibility = View.VISIBLE
            }
            v.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(if (idx == 0) 45L else 95L)
                .setDuration(180)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()
        }
    }

    private fun showBackdrop(colors: IntArray, compact: Boolean) {
        val was = backdrop.visibility == View.VISIBLE
        backdrop.setColors(colors, was)
        backdrop.setCompact(compact, was)
        if (!was) { backdrop.alpha = 0f; backdrop.visibility = View.VISIBLE }
        if (backdrop.alpha < 0.99f) {
            backdrop.animate().cancel()
            backdrop.animate().alpha(1f).setDuration(260).start()
        }
    }

    private fun hideBackdrop() {
        if (backdrop.visibility != View.VISIBLE) return
        backdrop.animate().cancel()
        backdrop.animate().alpha(0f).setDuration(180).withEndAction { backdrop.visibility = View.GONE }.start()
    }

    private fun setGlow(color: Int?, force: Boolean = false) {
        if (color == null || !(force || prefGlow)) {
            glowActive = false
            glowAnim.cancel()
            glow.setStroke(dp(2), Color.TRANSPARENT)
            return
        }
        if (glowActive && glowColor == color && glowAnim.isStarted) return
        glowColor = color
        glowActive = true
        if (isScreenInteractive && !rootShouldHide) {
            if (!glowAnim.isStarted) glowAnim.start()
            else if (glowAnim.isPaused) glowAnim.resume()
        }
    }

    private fun chip(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        setTextColor(Color.WHITE); textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(16), dp(8), dp(16), dp(8))
        background = GradientDrawable().apply { setColor(Color.parseColor("#33FFFFFF")); cornerRadius = dp(18).toFloat() }
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) }
    }

    private fun ensureEventColors(n: IslandEvent) {
        if (n.colors != null || n.colorsRequested) return
        n.colorsRequested = true
        val cacheKey = if (n.avatar == null) "pkg:${n.pkg}" else null
        if (cacheKey != null) {
            AppMetaCache.getPalette(cacheKey)?.let { n.colors = it; return }
        }
        val bmp = (n.icon ?: n.avatar)?.toBmp(48)
        if (bmp == null) { n.colors = ColorUtil.DEFAULT; return }
        ColorUtil.fromBitmap(bmp, cacheKey = cacheKey, recycleSource = true) { c ->
            n.colors = c
            if (currentNotif() === n) render()
        }
    }

    private fun ensureLiveColors(la: LiveActivity) {
        if (la.colors != null || la.colorsRequested) return
        la.colorsRequested = true
        val cacheKey = "pkg:${la.pkg}"
        AppMetaCache.getPalette(cacheKey)?.let { la.colors = it; return }
        val bmp = la.icon?.toBmp(48)
        if (bmp == null) { la.colors = ColorUtil.DEFAULT; return }
        ColorUtil.fromBitmap(bmp, cacheKey = cacheKey, recycleSource = true) { c ->
            la.colors = c
            if (visibleLive()?.key == la.key) render()
        }
    }

    private fun ensureMediaColors(m: MediaInfo) {
        val key = "${m.pkg}|${m.title}|${System.identityHashCode(m.art)}"
        if (key == mediaKey) return
        mediaKey = key
        val art = m.art
        if (art != null) {
            ColorUtil.fromBitmap(art, cacheKey = "art:$key", recycleSource = false) { c ->
                if (mediaKey == key) { mediaColors = c; render() }
            }
        } else {
            val cacheKey = "pkg:${m.pkg}"
            AppMetaCache.getPalette(cacheKey)?.let { mediaColors = it; return }
            val bmp = AppMetaCache.getIcon(this, m.pkg)?.toBmp(48)
            if (bmp == null) { mediaColors = ColorUtil.DEFAULT; return }
            ColorUtil.fromBitmap(bmp, cacheKey = cacheKey, recycleSource = true) { c ->
                if (mediaKey == key) { mediaColors = c; render() }
            }
        }
    }

    private fun updateProgress() {
        val m = visibleMedia() ?: return
        if (m.duration <= 0) {
            if (!wave.dragging) wave.fraction = 0f
            curTv.setTextIfChanged("")
            durTv.setTextIfChanged("")
            return
        }
        val pos = if (m.playing) m.position + ((SystemClock.elapsedRealtime() - m.posTime) * m.speed).toLong() else m.position
        val p = pos.coerceIn(0L, m.duration)
        if (!wave.dragging) wave.fraction = p.toFloat() / m.duration
        curTv.setTextIfChanged(fmt(p))
        durTv.setTextIfChanged(fmt(m.duration))
    }

    private fun fmt(ms: Long): String {
        val s = ms / 1000
        return String.format("%d:%02d", s / 60, s % 60)
    }

    // ================================================================= 120Hz yaylı animasyon (sıfır relayoutWindow, sıfır kayma)
    private fun animateTo(w: Int, h: Int) {
        if (w == tw && h == th && pill.visibility == View.VISIBLE) return
        tw = w; th = h
        // Görünmez dokunma alanını hedef boyuta tek seferde güncelle (görsel pencereye hiç dokunulmaz!)
        updateTouchBounds(w, h)
        val damping = (prefBounce / 100f).coerceIn(0.45f, 0.95f)

        val sw = springW ?: SpringAnimation(pill, widthProp).apply {
            spring = SpringForce().setDampingRatio(damping).setStiffness(STIFFNESS)
            addEndListener(springEndListener)
            springW = this
        }
        val sh = springH ?: SpringAnimation(pill, heightProp).apply {
            spring = SpringForce().setDampingRatio(damping).setStiffness(STIFFNESS)
            addEndListener(springEndListener)
            springH = this
        }

        sw.spring.dampingRatio = damping
        sw.spring.stiffness = STIFFNESS
        sh.spring.dampingRatio = damping
        sh.spring.stiffness = STIFFNESS

        sw.animateToFinalPosition(w.toFloat())
        sh.animateToFinalPosition(h.toFloat())
    }

    private fun maybeUpdateMotionBlur() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !prefBlur) return
        val now = SystemClock.uptimeMillis()
        if (now - lastBlurUpdateMs < 32L) return
        lastBlurUpdateMs = now
        val speed = max(dW, dH)
        val bucket = when {
            speed >= 40f -> 3
            speed >= 26f -> 2
            speed >= 14f -> 1
            else -> 0
        }
        if (bucket == lastBlurBucket) return
        lastBlurBucket = bucket
        if (bucket == 0) {
            pill.setRenderEffect(null)
            return
        }
        val effects = cachedBlurEffects ?: arrayOf(
            null,
            RenderEffect.createBlurEffect(1.2f, 1.2f, Shader.TileMode.CLAMP),
            RenderEffect.createBlurEffect(2.0f, 2.0f, Shader.TileMode.CLAMP),
            RenderEffect.createBlurEffect(2.8f, 2.8f, Shader.TileMode.CLAMP)
        ).also { cachedBlurEffects = it }
        pill.setRenderEffect(effects[bucket])
    }

    private fun clearBlur() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && lastBlurBucket != 0) {
            pill.setRenderEffect(null)
            lastBlurBucket = 0
        }
        dW = 0f; dH = 0f
    }
}
