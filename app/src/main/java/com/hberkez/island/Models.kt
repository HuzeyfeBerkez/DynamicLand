package com.hberkez.island

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.PendingIntent
import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.media.session.MediaController
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import androidx.palette.graphics.Palette
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class IslandEvent(
    val pkg: String,
    val appName: String,
    val title: String,
    val text: String,
    val icon: Drawable?,
    val avatar: Drawable?,
    val pending: PendingIntent?,
    val actions: List<Pair<String, PendingIntent>> = emptyList(),
    val notifKey: String = ""
) {
    var count = 1
    var colors: IntArray? = null
    var colorsRequested = false
}

class CallInfo(
    val key: String,
    val pkg: String,
    val appName: String,
    val callerName: String,
    val statusText: String,
    val avatar: Drawable?,
    val appIcon: Drawable?,
    val contentIntent: PendingIntent?,
    val answerIntent: PendingIntent?,
    val declineIntent: PendingIntent?,
    val isOngoingCall: Boolean,
    val connectTime: Long = SystemClock.elapsedRealtime()
)

class MediaInfo(
    val pkg: String,
    val title: String,
    val artist: String,
    val art: Bitmap?,
    val playing: Boolean,
    val duration: Long,
    var position: Long,
    var posTime: Long,
    var speed: Float,
    val controller: MediaController?
)

enum class LiveType { TIMER, STOPWATCH, ALARM, NAVIGATION, SCREEN_RECORD, DOWNLOAD }

class LiveActivity(
    val key: String,
    val pkg: String,
    val appName: String,
    val type: LiveType,
    val title: String,
    val sub: String,
    val icon: Drawable?,
    val pending: PendingIntent?,
    val baseTime: Long = 0L,
    val isCountDown: Boolean = false,
    val progress: Int = -1,
    val maxProgress: Int = 100,
    val indeterminate: Boolean = false,
    val actions: List<Pair<String, PendingIntent>> = emptyList()
) {
    var colors: IntArray? = null
    var colorsRequested = false

    fun currentMillis(): Long {
        val now = SystemClock.elapsedRealtime()
        return if (isCountDown) max(0L, baseTime - now) else max(0L, now - baseTime)
    }

    fun fraction(): Float {
        if (type == LiveType.DOWNLOAD) {
            return if (maxProgress > 0 && progress >= 0) (progress.toFloat() / maxProgress).coerceIn(0f, 1f) else 0f
        }
        return 0f
    }
}

enum class HudType {
    CHARGING, FAST_CHARGE, FULL, LOW,
    OFFLINE, ONLINE,
    BLUETOOTH, BT_AUDIO, BT_OFF,
    SILENT, VIBRATE, RING,
    DND_ON, DND_OFF,
    AIRPLANE_ON, AIRPLANE_OFF,
    HEADSET_ON, HEADSET_OFF,
    VOLUME, BRIGHTNESS,
    TORCH_ON, TORCH_OFF,
    HOTSPOT_ON, HOTSPOT_OFF,
    LOCATION_ON, LOCATION_OFF,
    SAVER_ON, SAVER_OFF,
    OVERHEAT
}

class HudEvent(val type: HudType, val title: String, val sub: String? = null, val level: Int = -1)

object IslandBus {
    @Volatile var service: IslandService? = null
    @Volatile var refresh: (() -> Unit)? = null
    @Volatile var a11y: IslandAccessibility? = null
    @Volatile var listenerConnected: Boolean = false
}

/** Paket ikonu, etiket ve renk paleti için hafif LRU önbellek (main thread IPC bloklarını önler) */
object AppMetaCache {
    private val iconCache = LruCache<String, Drawable>(48)
    private val labelCache = LruCache<String, String>(64)
    private val paletteCache = LruCache<String, IntArray>(48)

    fun getIcon(ctx: Context, pkg: String): Drawable? {
        val cached = synchronized(iconCache) { iconCache.get(pkg) }
        val base = cached ?: try {
            ctx.packageManager.getApplicationIcon(pkg).also { dr ->
                synchronized(iconCache) { iconCache.put(pkg, dr) }
            }
        } catch (_: Exception) {
            null
        } ?: return null
        return base.constantState?.newDrawable(ctx.resources)?.mutate() ?: base
    }

    fun getLabel(ctx: Context, pkg: String): String {
        synchronized(labelCache) { labelCache.get(pkg) }?.let { return it }
        val label = try {
            val pm = ctx.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) {
            pkg
        }
        synchronized(labelCache) { labelCache.put(pkg, label) }
        return label
    }

    fun getPalette(key: String): IntArray? = synchronized(paletteCache) { paletteCache.get(key) }

    fun putPalette(key: String, colors: IntArray) {
        synchronized(paletteCache) { paletteCache.put(key, colors) }
    }

    fun clearMemory() {
        synchronized(iconCache) { iconCache.evictAll() }
        synchronized(paletteCache) { paletteCache.evictAll() }
    }
}

object ColorUtil {
    val DEFAULT = intArrayOf(Color.parseColor("#7C3AED"), Color.parseColor("#06B6D4"), Color.parseColor("#EC4899"))
    val PALETTE_AURORA = intArrayOf(Color.parseColor("#8B5CF6"), Color.parseColor("#06B6D4"), Color.parseColor("#EC4899"))
    val PALETTE_SUNSET = intArrayOf(Color.parseColor("#F97316"), Color.parseColor("#EF4444"), Color.parseColor("#EC4899"))
    val PALETTE_EMERALD = intArrayOf(Color.parseColor("#10B981"), Color.parseColor("#F59E0B"), Color.parseColor("#059669"))
    val PALETTE_MONOCHROME = intArrayOf(Color.parseColor("#FFFFFF"), Color.parseColor("#A1A1AA"), Color.parseColor("#3F3F46"))

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "DynamicLand-Palette").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY + 1
        }
    }

    fun forPreset(preset: Int, dynamic: IntArray?): IntArray {
        return when (preset) {
            1 -> PALETTE_AURORA
            2 -> PALETTE_SUNSET
            3 -> PALETTE_EMERALD
            4 -> PALETTE_MONOCHROME
            else -> dynamic ?: DEFAULT
        }
    }

    fun dark(c: Int, f: Float) = Color.rgb(
        (Color.red(c) * f).toInt().coerceIn(0, 255),
        (Color.green(c) * f).toInt().coerceIn(0, 255),
        (Color.blue(c) * f).toInt().coerceIn(0, 255)
    )

    fun alpha(c: Int, a: Int) = Color.argb(a.coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))

    fun lighten(c: Int, f: Float = 0.45f) = Color.rgb(
        (Color.red(c) + (255 - Color.red(c)) * f).toInt().coerceIn(0, 255),
        (Color.green(c) + (255 - Color.green(c)) * f).toInt().coerceIn(0, 255),
        (Color.blue(c) + (255 - Color.blue(c)) * f).toInt().coerceIn(0, 255)
    )

    fun vivid(c: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(c, hsv)
        if (hsv[1] < 0.12f) { hsv[0] = 220f; hsv[1] = 0.3f }
        hsv[1] = hsv[1].coerceIn(0.45f, 1f)
        hsv[2] = hsv[2].coerceIn(0.6f, 0.85f)
        return Color.HSVToColor(hsv)
    }

    fun fromBitmap(bmp: Bitmap, cacheKey: String? = null, recycleSource: Boolean = false, cb: (IntArray) -> Unit) {
        if (cacheKey != null) {
            AppMetaCache.getPalette(cacheKey)?.let {
                if (recycleSource && !bmp.isRecycled) bmp.recycle()
                cb(it)
                return
            }
        }
        worker.execute {
            var copied: Bitmap? = null
            var small: Bitmap? = null
            val result = try {
                if (bmp.isRecycled) {
                    DEFAULT
                } else {
                    val src = if (bmp.config == Bitmap.Config.HARDWARE) {
                        bmp.copy(Bitmap.Config.ARGB_8888, false).also { copied = it }
                    } else bmp
                    if (src == null) {
                        DEFAULT
                    } else {
                        val target = if (src.width > 64 || src.height > 64) {
                            Bitmap.createScaledBitmap(src, 64, 64, false).also { small = it }
                        } else src
                        val p = Palette.from(target).maximumColorCount(12).generate()
                        val a = p.getVibrantColor(p.getDominantColor(DEFAULT[0]))
                        val b = p.getLightVibrantColor(p.getMutedColor(DEFAULT[1]))
                        val c = p.getDarkVibrantColor(p.getDarkMutedColor(DEFAULT[2]))
                        intArrayOf(vivid(a), vivid(b), vivid(c))
                    }
                }
            } catch (_: Exception) {
                DEFAULT
            } finally {
                small?.let { if (it !== bmp && !it.isRecycled) it.recycle() }
                copied?.let { if (!it.isRecycled) it.recycle() }
                if (recycleSource && !bmp.isRecycled) bmp.recycle()
            }
            if (cacheKey != null) AppMetaCache.putPalette(cacheKey, result)
            mainHandler.post { cb(result) }
        }
    }
}

fun Drawable.toBmp(size: Int = 48): Bitmap {
    val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = Canvas(b)
    val old = copyBounds()
    setBounds(0, 0, size, size)
    draw(c)
    setBounds(old)
    return b
}

/** Liquid Glass ve Neon Kenar için önbellekli matrix-ölçekli shader katmanı (boyut değişiminde bile sıfır tahsisat) */
class ThemeOverlayView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private var themeMode = 0 // 0 Klasik, 1 Liquid Glass, 2 Neon Kenar, 3 Koyu Cam
    private var neonAngle = 0f
    private var palette = ColorUtil.DEFAULT
    private var screenInteractive = true
    private var neonDirty = true

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * d
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val shaderMatrix = Matrix()

    // Normalize 0..1 shader'lar: onDraw'da sadece Matrix.setScale ile yeniden boyutlandırılır
    private val highlightShader = LinearGradient(
        0f, 0f, 0f, 0.55f,
        intArrayOf(
            Color.argb(75, 255, 255, 255),
            Color.argb(12, 255, 255, 255),
            Color.TRANSPARENT
        ),
        floatArrayOf(0f, 0.45f, 1f),
        Shader.TileMode.CLAMP
    )
    private val glassStrokeShader = LinearGradient(
        0f, 0f, 0.4f, 1f,
        intArrayOf(
            Color.argb(170, 255, 255, 255),
            Color.argb(45, 255, 255, 255),
            Color.argb(110, 180, 230, 255)
        ),
        null,
        Shader.TileMode.CLAMP
    )
    private var neonSweepShader: SweepGradient? = null
    private val neonColors = IntArray(4)

    private val neonAnim by lazy {
        ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 3200
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                neonAngle = it.animatedValue as Float
                invalidate()
            }
        }
    }

    fun setScreenInteractive(interactive: Boolean) {
        if (screenInteractive == interactive) return
        screenInteractive = interactive
        syncNeonAnim()
    }

    fun configure(mode: Int, colors: IntArray) {
        val paletteChanged = !colors.contentEquals(palette)
        val changed = mode != themeMode || paletteChanged
        themeMode = mode
        if (paletteChanged) {
            palette = colors
            neonDirty = true
        }
        syncNeonAnim()
        if (changed) invalidate()
    }

    private fun syncNeonAnim() {
        val shouldRun = themeMode == 2 && screenInteractive && isAttachedToWindow && isShown
        if (shouldRun) {
            if (!neonAnim.isStarted) neonAnim.start()
        } else if (neonAnim.isStarted) {
            neonAnim.cancel()
        }
    }

    private fun ensureNeonShader(): SweepGradient {
        if (neonDirty || neonSweepShader == null) {
            neonDirty = false
            neonColors[0] = palette[0]
            neonColors[1] = palette[1]
            neonColors[2] = palette[2]
            neonColors[3] = palette[0]
            neonSweepShader = SweepGradient(0f, 0f, neonColors, null)
        }
        return neonSweepShader!!
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncNeonAnim()
    }

    override fun onDetachedFromWindow() {
        if (neonAnim.isStarted) neonAnim.cancel()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncNeonAnim()
    }

    override fun onDraw(c: Canvas) {
        if (themeMode == 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = min(h / 2f, 34f * d)

        when (themeMode) {
            1 -> {
                shaderMatrix.setScale(w, h)
                highlightShader.setLocalMatrix(shaderMatrix)
                highlightPaint.shader = highlightShader
                rect.set(1f * d, 1f * d, w - 1f * d, h * 0.55f)
                c.drawRoundRect(rect, r, r, highlightPaint)

                glassStrokeShader.setLocalMatrix(shaderMatrix)
                strokePaint.strokeWidth = 1.5f * d
                strokePaint.shader = glassStrokeShader
                val half = strokePaint.strokeWidth / 2f
                rect.set(half, half, w - half, h - half)
                c.drawRoundRect(rect, r, r, strokePaint)
            }
            2 -> {
                val sweep = ensureNeonShader()
                strokePaint.strokeWidth = 2.2f * d
                shaderMatrix.setRotate(neonAngle)
                shaderMatrix.postTranslate(w / 2f, h / 2f)
                sweep.setLocalMatrix(shaderMatrix)
                strokePaint.shader = sweep
                val half = strokePaint.strokeWidth / 2f
                rect.set(half, half, w - half, h - half)
                c.drawRoundRect(rect, r, r, strokePaint)
            }
            3 -> {
                strokePaint.strokeWidth = 1.1f * d
                strokePaint.shader = null
                strokePaint.color = Color.argb(65, 255, 255, 255)
                val half = strokePaint.strokeWidth / 2f
                rect.set(half, half, w - half, h - half)
                c.drawRoundRect(rect, r, r, strokePaint)
            }
        }
    }
}

/** Müzik çalarken görünen organik 5 çubuklu equalizer */
class EqualizerView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#00E5FF") }
    private var playing = false
    private var screenInteractive = true
    private val weights = floatArrayOf(0.55f, 0.95f, 1.0f, 0.85f, 0.50f)
    private val phases = floatArrayOf(0.0f, 1.3f, 2.7f, 0.8f, 2.1f)
    private val speeds = floatArrayOf(1.0f, 1.4f, 1.15f, 1.55f, 0.9f)
    private val curHeights = floatArrayOf(0.22f, 0.22f, 0.22f, 0.22f, 0.22f)

    private val anim by lazy {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1200
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                val t = it.animatedFraction * (2f * PI.toFloat())
                var settled = true
                for (i in 0 until 5) {
                    val target = if (playing) {
                        val wave = 0.5f + 0.32f * sin(t * speeds[i] + phases[i]) + 0.18f * cos(t * 2.1f - phases[i])
                        (0.24f + 0.76f * wave * weights[i]).coerceIn(0.22f, 1.0f)
                    } else 0.22f
                    curHeights[i] += (target - curHeights[i]) * 0.22f
                    if (abs(target - curHeights[i]) > 0.01f) settled = false
                }
                if (!playing && settled) cancel()
                invalidate()
            }
        }
    }

    fun setScreenInteractive(interactive: Boolean) {
        if (screenInteractive == interactive) return
        screenInteractive = interactive
        syncAnim()
    }

    fun setColor(c: Int) {
        if (paint.color != c) {
            paint.color = c
            invalidate()
        }
    }

    fun setActive(active: Boolean) {
        if (playing == active) {
            if (!active && !isShown && anim.isStarted) anim.cancel()
            return
        }
        playing = active
        syncAnim()
        invalidate()
    }

    private fun isSettled(): Boolean {
        for (i in 0 until 5) {
            if (curHeights[i] > 0.23f) return false
        }
        return true
    }

    private fun syncAnim() {
        val visible = isAttachedToWindow && isShown && screenInteractive
        if (visible && (playing || !isSettled())) {
            if (!anim.isStarted) anim.start()
        } else {
            if (anim.isStarted) anim.cancel()
            if (!playing) {
                for (i in 0 until 5) curHeights[i] = 0.22f
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncAnim()
    }

    override fun onDetachedFromWindow() {
        if (anim.isStarted) anim.cancel()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncAnim()
    }

    override fun onDraw(c: Canvas) {
        val n = 5
        val gap = width * 0.11f
        val bw = (width - gap * (n - 1)) / n
        for (i in 0 until n) {
            val h = max(bw, height * curHeights[i])
            val x = i * (bw + gap)
            c.drawRoundRect(x, (height - h) / 2f, x + bw, (height + h) / 2f, bw / 2f, bw / 2f, paint)
        }
    }
}

/** Canlı Etkinlikler için dairesel ilerleme / indirme halkası */
class CircularProgressView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val rect = RectF()
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * d
        color = Color.argb(55, 255, 255, 255)
    }
    private val progPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.8f * d
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#38BDF8")
    }
    private var fraction = 0f
    private var indeterminate = false
    private var screenInteractive = true
    private var spinAngle = 0f
    private val spinAnim by lazy {
        ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 1100
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { spinAngle = it.animatedValue as Float; invalidate() }
        }
    }

    fun setScreenInteractive(interactive: Boolean) {
        if (screenInteractive == interactive) return
        screenInteractive = interactive
        syncAnim()
    }

    fun setState(frac: Float, isIndeterminate: Boolean, color: Int) {
        fraction = frac.coerceIn(0f, 1f)
        indeterminate = isIndeterminate
        progPaint.color = color
        syncAnim()
        invalidate()
    }

    private fun syncAnim() {
        if (indeterminate && screenInteractive && isAttachedToWindow && isShown) {
            if (!spinAnim.isStarted) spinAnim.start()
        } else if (spinAnim.isStarted) {
            spinAnim.cancel()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncAnim()
    }

    override fun onDetachedFromWindow() {
        if (spinAnim.isStarted) spinAnim.cancel()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncAnim()
    }

    override fun onDraw(c: Canvas) {
        val pad = 2.5f * d
        rect.set(pad, pad, width - pad, height - pad)
        c.drawOval(rect, trackPaint)
        if (indeterminate) {
            c.drawArc(rect, spinAngle - 90f, 110f, false, progPaint)
        } else {
            c.drawArc(rect, -90f, 360f * fraction, false, progPaint)
        }
    }
}

/** Ses ve parlaklık seviyesi için etkileşimli kapsül çubuk */
class VolumeBarView(context: Context) : View(context) {
    var onDrag: ((Float) -> Unit)? = null
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(55, 255, 255, 255) }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#38BDF8") }
    private var level = 0.5f
    private var targetLevel = 0.5f
    private var anim: ValueAnimator? = null

    fun setBarColor(c: Int) {
        if (fillPaint.color != c) {
            fillPaint.color = c
            invalidate()
        }
    }

    fun setLevel(pct: Int, animate: Boolean = true) {
        targetLevel = (pct.coerceIn(0, 100) / 100f)
        anim?.cancel()
        if (!animate) {
            level = targetLevel
            invalidate()
            return
        }
        anim = ValueAnimator.ofFloat(level, targetLevel).apply {
            duration = 180
            interpolator = DecelerateInterpolator()
            addUpdateListener { level = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDetachedFromWindow() { anim?.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        val r = height / 2f
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, trackPaint)
        val fw = (width * level).coerceIn(0f, width.toFloat())
        if (fw > 0f) {
            c.drawRoundRect(0f, 0f, fw, height.toFloat(), r, r, fillPaint)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val f = (e.x / max(1, width)).coerceIn(0f, 1f)
                level = f
                invalidate()
                onDrag?.invoke(f)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return true
        }
        return super.onTouchEvent(e)
    }
}

/** Renklere göre akan gradyan. 30fps akış kısıtlaması + matrix-ölçekli shader (boyut değişiminde sıfır tahsisat). */
class LiquidBackdrop(context: Context) : View(context) {
    var scrimAlpha = 90
    private var cur = ColorUtil.DEFAULT.copyOf()
    private val paints = Array(3) { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val maskPaint = Paint()
    private val maskMatrix = Matrix()
    private val maskShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(Color.TRANSPARENT, Color.BLACK, Color.BLACK, Color.TRANSPARENT),
        floatArrayOf(0f, 0.3f, 0.7f, 1f),
        Shader.TileMode.CLAMP
    )
    private val eval = ArgbEvaluator()
    private var colorAnim: ValueAnimator? = null
    private var compactF = 0f
    private var compactTarget = 0f
    private var compactAnim: ValueAnimator? = null
    private var screenInteractive = true
    private var lastDriftDrawMs = 0L
    private var lastColorRebuildMs = 0L
    private val fx = floatArrayOf(1f, 1f, 2f)
    private val fy = floatArrayOf(1f, 2f, 1f)
    private val ph = floatArrayOf(0f, 2.1f, 4.2f)
    private val drift by lazy {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 16000
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                if (!isShown || !screenInteractive) return@addUpdateListener
                val now = SystemClock.uptimeMillis()
                if (now - lastDriftDrawMs >= 33L) {
                    lastDriftDrawMs = now
                    invalidate()
                }
            }
        }
    }

    init {
        maskPaint.shader = maskShader
        rebuild()
    }

    fun setScreenInteractive(interactive: Boolean) {
        if (screenInteractive == interactive) return
        screenInteractive = interactive
        syncDrift()
    }

    private fun syncDrift() {
        if (screenInteractive && isAttachedToWindow && isShown) {
            if (!drift.isStarted) drift.start()
        } else if (drift.isStarted) {
            drift.cancel()
        }
    }

    fun setCompact(on: Boolean, animate: Boolean = true) {
        val target = if (on) 1f else 0f
        if (target == compactTarget) return
        compactTarget = target
        compactAnim?.cancel()
        if (!animate) { compactF = target; invalidate(); return }
        compactAnim = ValueAnimator.ofFloat(compactF, target).apply {
            duration = 280
            addUpdateListener { compactF = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    fun setColors(target: IntArray, animate: Boolean = true) {
        if (target.contentEquals(cur)) return
        colorAnim?.cancel()
        if (!animate) { cur = target.copyOf(); rebuild(); invalidate(); return }
        val from = cur.copyOf()
        lastColorRebuildMs = 0L
        colorAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 650
            addUpdateListener {
                val f = it.animatedFraction
                val now = SystemClock.uptimeMillis()
                if (f >= 1f || now - lastColorRebuildMs >= 33L) {
                    lastColorRebuildMs = now
                    for (i in 0..2) cur[i] = eval.evaluate(f, from[i], target[i]) as Int
                    rebuild()
                    invalidate()
                }
            }
            start()
        }
    }

    private fun rebuild() {
        for (i in 0..2) {
            paints[i].shader = RadialGradient(
                0f, 0f, 1f, ColorUtil.alpha(cur[i], 215), ColorUtil.alpha(cur[i], 0), Shader.TileMode.CLAMP
            )
        }
    }

    private fun dark(c: Int, f: Float) = Color.rgb(
        (Color.red(c) * f).toInt(), (Color.green(c) * f).toInt(), (Color.blue(c) * f).toInt()
    )

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncDrift()
    }

    override fun onDetachedFromWindow() {
        if (drift.isStarted) drift.cancel()
        colorAnim?.cancel()
        compactAnim?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncDrift()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = max(w, h) * 0.8f
        c.drawColor(dark(cur[0], 0.22f * (1f - compactF)))
        val t = drift.animatedFraction * (2f * PI.toFloat())
        for (i in 0..2) {
            val cx = w * (0.5f + 0.5f * sin(t * fx[i] + ph[i]))
            val cy = h * (0.5f + 0.5f * cos(t * fy[i] + ph[i]))
            c.save()
            c.translate(cx, cy)
            c.scale(r, r)
            c.drawCircle(0f, 0f, 1f, paints[i])
            c.restore()
        }
        c.drawColor(Color.argb((scrimAlpha * (1f - compactF)).toInt(), 0, 0, 0))
        if (compactF > 0f) {
            maskMatrix.setScale(w, 1f)
            maskShader.setLocalMatrix(maskMatrix)
            maskPaint.alpha = (255 * compactF).toInt()
            c.drawRect(0f, 0f, w, h, maskPaint)
        }
    }
}

/** Dalgalı ilerleme çubuğu (genlik 0 ise düz çizgi). Dokunarak sarılır. */
class WaveProgress(context: Context) : View(context) {
    var onSeek: ((Float) -> Unit)? = null
    var dragging = false
    var fraction = 0f
        set(v) {
            val clamped = v.coerceIn(0f, 1f)
            if (abs(field - clamped) > 0.001f || clamped == 0f || clamped == 1f) {
                field = clamped
                invalidate()
            }
        }
    var playing = true
        set(v) { field = v; syncAnim() }
    private var screenInteractive = true
    private var ampDp = 4f
    private var accent = Color.WHITE
    private val d = resources.displayMetrics.density
    private val playedP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3.4f * d
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val restP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f * d
        strokeCap = Paint.Cap.ROUND; color = Color.argb(70, 255, 255, 255)
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val path = Path()
    private var phase = 0f
    private var ampCur = 0f
    private val anim by lazy {
        ValueAnimator.ofFloat(0f, (2 * PI).toFloat()).apply {
            duration = 1400
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                val target = if (playing) ampDp * d else 0f
                ampCur += (target - ampCur) * 0.08f
                if (!playing && ampCur < 0.3f) { ampCur = 0f; cancel() }
                invalidate()
            }
        }
    }

    fun setScreenInteractive(interactive: Boolean) {
        if (screenInteractive == interactive) return
        screenInteractive = interactive
        syncAnim()
    }

    fun configure(amp: Float, color: Int) {
        ampDp = amp
        accent = color
        if (amp <= 0f) ampCur = 0f
        syncAnim()
        invalidate()
    }

    private fun syncAnim() {
        if (screenInteractive && isAttachedToWindow && isShown && ampDp > 0f && playing) {
            if (!anim.isStarted) anim.start()
        } else if ((!screenInteractive || !isShown || ampDp <= 0f) && anim.isStarted) {
            anim.cancel()
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); syncAnim() }
    override fun onDetachedFromWindow() { if (anim.isStarted) anim.cancel(); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncAnim()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val midY = height / 2f
        val x = w * fraction
        c.drawLine(x, midY, w, midY, restP)
        playedP.color = accent
        path.reset()
        path.moveTo(0f, midY)
        val step = 4f * d
        val wl = 18f * d
        var px = 0f
        var lastY = midY
        while (px <= x) {
            val env = min(1f, px / (14f * d))
            lastY = midY + sin((px / wl) * 2f * PI.toFloat() - phase) * ampCur * env
            path.lineTo(px, lastY)
            px += step
        }
        c.drawPath(path, playedP)
        c.drawCircle(x, if (x > 0f) lastY else midY, (if (dragging) 7f else 5f) * d, dot)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                dragging = true
                fraction = e.x / max(1, width)
                return true
            }
            MotionEvent.ACTION_UP -> {
                dragging = false
                invalidate()
                onSeek?.invoke(fraction)
                return true
            }
            MotionEvent.ACTION_CANCEL -> { dragging = false; invalidate(); return true }
        }
        return super.onTouchEvent(e)
    }
}

/** HUD için pil: dolan seviye, şarj yıldırımı veya tik işareti (sıfır onDraw tahsisatı) */
class BatteryView(context: Context) : View(context) {
    var level = 0f
    var color = Color.parseColor("#4ADE80")
    var bolt = false
    var tick = false
    private val d = resources.displayMetrics.density
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.argb(200, 255, 255, 255); strokeWidth = 1.5f * d
    }
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tipP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 255, 255, 255) }
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val tickP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2f * d
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val bodyRect = RectF()
    private val tipRect = RectF()
    private val fillRect = RectF()
    private val iconPath = Path()
    private var anim: ValueAnimator? = null

    fun animateLevel(to: Float, from: Float) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(from, to).apply {
            duration = 900
            interpolator = DecelerateInterpolator()
            addUpdateListener { level = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDetachedFromWindow() { anim?.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        val tip = 3f * d
        val w = width - tip
        val h = height.toFloat()
        val sw = outline.strokeWidth / 2
        bodyRect.set(sw, sw, w - sw, h - sw)
        c.drawRoundRect(bodyRect, 4 * d, 4 * d, outline)
        tipRect.set(w, h * 0.32f, w + tip, h * 0.68f)
        c.drawRoundRect(tipRect, d, d, tipP)
        val pad = 2.5f * d
        val fw = (w - 2 * pad) * level.coerceIn(0f, 1f)
        fillP.color = color
        fillRect.set(pad, pad, pad + fw, h - pad)
        c.drawRoundRect(fillRect, 2 * d, 2 * d, fillP)
        if (bolt) {
            iconPath.reset()
            iconPath.moveTo(w * 0.56f, h * 0.10f)
            iconPath.lineTo(w * 0.36f, h * 0.56f)
            iconPath.lineTo(w * 0.50f, h * 0.56f)
            iconPath.lineTo(w * 0.44f, h * 0.90f)
            iconPath.lineTo(w * 0.64f, h * 0.44f)
            iconPath.lineTo(w * 0.50f, h * 0.44f)
            iconPath.close()
            c.drawPath(iconPath, white)
        }
        if (tick) {
            iconPath.reset()
            iconPath.moveTo(w * 0.32f, h * 0.52f)
            iconPath.lineTo(w * 0.45f, h * 0.68f)
            iconPath.lineTo(w * 0.70f, h * 0.32f)
            c.drawPath(iconPath, tickP)
        }
    }
}

/** Olay başlarken yayılan halka dalgaları */
class RingView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f * resources.displayMetrics.density
    }
    private var p = 0f
    private var col = Color.WHITE
    private var anim: ValueAnimator? = null

    fun burst(color: Int) {
        col = color
        anim?.cancel()
        anim = ValueAnimator.ofFloat(0f, 1.5f).apply {
            duration = 1100
            addUpdateListener { p = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDetachedFromWindow() { anim?.cancel(); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isShown) anim?.cancel()
    }

    override fun onDraw(c: Canvas) {
        val maxR = min(width, height) / 2f
        for (i in 0..1) {
            val q = p - i * 0.25f
            if (q <= 0f || q >= 1f) continue
            paint.color = ColorUtil.alpha(col, ((1f - q) * 170).toInt())
            c.drawCircle(width / 2f, height / 2f, maxR * q, paint)
        }
    }
}
