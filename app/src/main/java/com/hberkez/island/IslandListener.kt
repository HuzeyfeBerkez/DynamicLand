package com.hberkez.island

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class IslandListener : NotificationListenerService() {

    private val controllers = mutableListOf<MediaController>()
    private var msm: MediaSessionManager? = null
    private val seen = LinkedHashMap<String, Pair<Int, Long>>(64, 0.75f, true)
    private val activeLives = HashSet<String>()
    private var activeCallKey: String? = null
    private var lastRecStopTime = 0L

    // Medya pozisyon spam'ini filtrelemek için önbellek
    private var lastMediaSig = ""
    private var lastTrackKey = ""
    private var lastTrackArt: Bitmap? = null

    private val clockPkgs = setOf(
        "com.android.deskclock",
        "com.google.android.deskclock",
        "com.sec.android.app.clockpackage"
    )
    private val naviPkgs = setOf(
        "com.google.android.apps.maps",
        "ru.yandex.yandexmaps",
        "ru.yandex.yandexnavi",
        "com.waze"
    )
    private val recPkgs = setOf(
        "com.miui.screenrecorder"
    )

    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = pushMedia(forceFull = true)
        override fun onPlaybackStateChanged(state: PlaybackState?) = pushMedia(forceFull = false)
    }
    private val sessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { list -> bind(list) }

    override fun onListenerConnected() {
        IslandBus.listenerConnected = true
        IslandBus.refresh = {
            pushMedia(forceFull = true)
            replayOngoingStates()
        }
        if (IslandBus.service == null && Prefs.isServiceEnabled(this)) {
            IslandService.ensureRunning(this)
        }
        msm = getSystemService(MediaSessionManager::class.java)
        val cn = ComponentName(this, IslandListener::class.java)
        try {
            msm?.addOnActiveSessionsChangedListener(sessionsListener, cn)
            bind(msm?.getActiveSessions(cn))
        } catch (_: SecurityException) { }
    }

    override fun onListenerDisconnected() {
        IslandBus.listenerConnected = false
        IslandBus.refresh = null
        controllers.forEach {
            try { it.unregisterCallback(callback) } catch (_: Exception) {}
        }
        controllers.clear()
        lastMediaSig = ""
        lastTrackKey = ""
        lastTrackArt = null
        try { msm?.removeOnActiveSessionsChangedListener(sessionsListener) } catch (_: Exception) {}
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                requestRebind(ComponentName(this, IslandListener::class.java))
            } catch (_: Exception) {}
        }
    }

    private fun replayOngoingStates() {
        try {
            activeNotifications?.forEach { sbn ->
                if (sbn.isOngoing || sbn.notification.category == Notification.CATEGORY_CALL) {
                    handleNotification(sbn, isReplay = true)
                }
            }
        } catch (_: Exception) {}
    }

    private fun bind(list: List<MediaController>?) {
        controllers.forEach {
            try { it.unregisterCallback(callback) } catch (_: Exception) {}
        }
        controllers.clear()
        list?.let { controllers.addAll(it) }
        controllers.forEach {
            try { it.registerCallback(callback) } catch (_: Exception) {}
        }
        pushMedia(forceFull = true)
    }

    private fun pushMedia(forceFull: Boolean) {
        val svc = IslandBus.service
        if (svc == null) {
            if (Prefs.isServiceEnabled(this)) IslandService.ensureRunning(this)
            return
        }
        val c = controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: controllers.firstOrNull()
        val md = c?.metadata
        val ps = c?.playbackState
        val st = ps?.state
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
        if (c == null || md == null || ps == null || title == null ||
            (st != PlaybackState.STATE_PLAYING && st != PlaybackState.STATE_PAUSED)
        ) {
            if (lastMediaSig.isNotEmpty() || forceFull) {
                lastMediaSig = ""
                lastTrackKey = ""
                lastTrackArt = null
                svc.onMedia(null)
            }
            return
        }

        val playing = st == PlaybackState.STATE_PLAYING
        val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: ""
        val dur = md.getLong(MediaMetadata.METADATA_KEY_DURATION)
        val trackKey = "${c.packageName}|$title|$artist|$dur"
        val sig = "$trackKey|$playing"

        // Sadece oynatma pozisyonu güncellendiyse tam render + bitmap decode yapma
        if (!forceFull && sig == lastMediaSig) {
            svc.onMediaPositionUpdated(ps.position, ps.lastPositionUpdateTime, ps.playbackSpeed)
            return
        }

        val art = if (!forceFull && trackKey == lastTrackKey && lastTrackArt != null && !lastTrackArt!!.isRecycled) {
            lastTrackArt
        } else {
            (md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)).also {
                lastTrackKey = trackKey
                lastTrackArt = it
            }
        }

        lastMediaSig = sig
        svc.onMedia(
            MediaInfo(
                c.packageName, title, artist, art, playing,
                dur, ps.position, ps.lastPositionUpdateTime, ps.playbackSpeed, c
            )
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        seen.remove(sbn.key)
        if (activeCallKey == sbn.key) {
            activeCallKey = null
            IslandBus.service?.onCallEnded(sbn.key)
        }
        if (activeLives.remove(sbn.key)) {
            if (sbn.packageName in recPkgs || sbn.key.contains("screenrecord", ignoreCase = true)) {
                lastRecStopTime = SystemClock.elapsedRealtime()
            }
            IslandBus.service?.onLiveActivityRemoved(sbn.key)
        }
        IslandBus.service?.onNotificationRemoved(sbn.key)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        handleNotification(sbn, isReplay = false)
    }

    private fun handleNotification(sbn: StatusBarNotification, isReplay: Boolean) {
        val n = sbn.notification
        val pkg = sbn.packageName
        if (pkg == packageName) return
        if (pkg in Prefs.blocked(this)) return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.category == Notification.CATEGORY_TRANSPORT) return

        val svc = IslandBus.service
        if (svc == null) {
            if (!isReplay && Prefs.isServiceEnabled(this)) {
                IslandService.ensureRunning(this)
            }
            return
        }

        val sp = Prefs.sp(this)
        val ex = n.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString() ?: return
        var text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: ""
        if (text.isEmpty()) {
            text = ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.takeLast(3)?.joinToString("\n") ?: ""
        }

        val appIcon: Drawable? = AppMetaCache.getIcon(this, pkg) ?: try {
            n.smallIcon?.loadDrawable(this)
        } catch (_: Exception) { null }
        val avatar: Drawable? = try { n.getLargeIcon()?.loadDrawable(this) } catch (_: Exception) { null }
        val appName = AppMetaCache.getLabel(this, pkg)

        val actions = ArrayList<Pair<String, PendingIntent>>(2)
        n.actions?.forEach { a ->
            val pi = a.actionIntent
            if (pi != null && a.remoteInputs.isNullOrEmpty() && actions.size < 2) {
                actions.add(Pair(a.title.toString(), pi))
            }
        }

        val suppressSys = sp.getBoolean(Prefs.SUPPRESS_SYS_NOTIF, false)

        // --- 1. Gelen Arama / Aktif Görüşme Kontrolü ---
        val isCallStyle = Build.VERSION.SDK_INT >= 31 &&
                ex.getString(Notification.EXTRA_TEMPLATE) == "android.app.Notification\$CallStyle"
        if ((n.category == Notification.CATEGORY_CALL || isCallStyle) &&
            sp.getBoolean(Prefs.CALL_PILL, true)
        ) {
            var answerPi: PendingIntent? = null
            var declinePi: PendingIntent? = null
            if (Build.VERSION.SDK_INT >= 31) {
                answerPi = ex.getParcelable(Notification.EXTRA_ANSWER_INTENT, PendingIntent::class.java)
                declinePi = ex.getParcelable(Notification.EXTRA_DECLINE_INTENT, PendingIntent::class.java)
                    ?: ex.getParcelable(Notification.EXTRA_HANG_UP_INTENT, PendingIntent::class.java)
            }
            if (answerPi == null || declinePi == null) {
                n.actions?.forEach { a ->
                    val label = a.title?.toString()?.lowercase() ?: ""
                    val pi = a.actionIntent
                    if (pi != null) {
                        when {
                            answerPi == null && (label.contains("cevap") || label.contains("yanıt") || label.contains("kabul") || label.contains("answer") || label.contains("accept")) -> answerPi = pi
                            declinePi == null && (label.contains("red") || label.contains("kapat") || label.contains("bitir") || label.contains("sonlandır") || label.contains("decline") || label.contains("reject") || label.contains("hang")) -> declinePi = pi
                        }
                    }
                }
            }
            val useChrono = ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
            val isOngoingCall = useChrono && answerPi == null
            val connectElapsed = if (useChrono && n.`when` > 0L) {
                SystemClock.elapsedRealtime() - (System.currentTimeMillis() - n.`when`).coerceAtLeast(0L)
            } else {
                SystemClock.elapsedRealtime()
            }
            activeCallKey = sbn.key
            svc.onCallUpdated(
                CallInfo(
                    sbn.key, pkg, appName, title, text.ifEmpty {
                        getString(if (isOngoingCall) R.string.call_ongoing else R.string.call_incoming)
                    },
                    avatar, appIcon, n.contentIntent, answerPi, declinePi, isOngoingCall, connectElapsed
                )
            )
            if (!isReplay && suppressSys && Build.VERSION.SDK_INT >= 26) {
                try { snoozeNotification(sbn.key, 15_000L) } catch (_: Throwable) {}
            }
            return
        }

        // --- 2. Canlı Etkinlikler (Saat/Alarm, Navigasyon, Ekran Kaydı, İndirme) ---
        if (sp.getBoolean(Prefs.LIVE_ACTIVITIES, true)) {
            val useChrono = ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
            val isCountDown = ex.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false)
            val maxProg = ex.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
            val prog = ex.getInt(Notification.EXTRA_PROGRESS, -1)
            val indet = ex.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)
            val lowTitle = title.lowercase()
            val lowText = text.lowercase()

            // 2a. Ekran Kaydı (MIUI / HyperOS / SystemUI)
            val isRecPkg = pkg in recPkgs || (pkg == "com.android.systemui" && (lowTitle.contains("ekran kayd") || lowTitle.contains("screen record")))
            if (sp.getBoolean(Prefs.LIVE_REC, true) && isRecPkg) {
                val isCompletedMsg = !sbn.isOngoing ||
                        lowTitle.contains("kaydedildi") || lowTitle.contains("tamamland") ||
                        lowTitle.contains("duraklat") || lowTitle.contains("saved") ||
                        lowTitle.contains("finished") || lowTitle.contains("stopped") ||
                        lowText.contains("kaydedildi") || lowText.contains("görüntülemek") ||
                        lowText.contains("dokunun") || lowText.contains("saved")

                if (isCompletedMsg) {
                    if (activeLives.remove(sbn.key)) {
                        lastRecStopTime = SystemClock.elapsedRealtime()
                        svc.onLiveActivityRemoved(sbn.key)
                    }
                    if (SystemClock.elapsedRealtime() - lastRecStopTime < 2500L) {
                        return
                    }
                } else {
                    val baseElapsed = if (useChrono && n.`when` > 0L) {
                        SystemClock.elapsedRealtime() - (System.currentTimeMillis() - n.`when`).coerceAtLeast(0L)
                    } else SystemClock.elapsedRealtime()
                    activeLives.add(sbn.key)
                    svc.onLiveActivityUpdated(
                        LiveActivity(
                            sbn.key, pkg, getString(R.string.live_screen_record), LiveType.SCREEN_RECORD,
                            title, text.ifEmpty { getString(R.string.live_recording) }, appIcon, n.contentIntent,
                            baseTime = baseElapsed, isCountDown = false, actions = actions
                        )
                    )
                    return
                }
            }

            // 2b. Navigasyon (Google Maps, Yandex, Waze)
            if (sp.getBoolean(Prefs.LIVE_NAVI, true) &&
                (pkg in naviPkgs || n.category == Notification.CATEGORY_NAVIGATION)
            ) {
                activeLives.add(sbn.key)
                svc.onLiveActivityUpdated(
                    LiveActivity(
                        sbn.key, pkg, appName, LiveType.NAVIGATION,
                        title, text.ifEmpty { getString(R.string.live_route_active) }, appIcon, n.contentIntent,
                        actions = actions
                    )
                )
                return
            }

            // 2c. Saat, Kronometre, Sayaç ve Alarm
            if (sp.getBoolean(Prefs.LIVE_CLOCK, true)) {
                val isAlarm = n.category == Notification.CATEGORY_ALARM ||
                        (pkg in clockPkgs && (lowTitle.contains("alarm") || lowText.contains("ertele") || lowText.contains("snooze")))
                if (isAlarm) {
                    activeLives.add(sbn.key)
                    svc.onLiveActivityUpdated(
                        LiveActivity(
                            sbn.key, pkg, appName, LiveType.ALARM,
                            title, text.ifEmpty { getString(R.string.live_alarm_ringing) }, appIcon, n.contentIntent,
                            actions = actions
                        )
                    )
                    return
                }
                if (useChrono && n.`when` > 0L) {
                    val delta = n.`when` - System.currentTimeMillis()
                    val baseElapsed = SystemClock.elapsedRealtime() + delta
                    val liveType = if (isCountDown) LiveType.TIMER else LiveType.STOPWATCH
                    activeLives.add(sbn.key)
                    svc.onLiveActivityUpdated(
                        LiveActivity(
                            sbn.key, pkg, appName, liveType, title, text, appIcon, n.contentIntent,
                            baseTime = baseElapsed, isCountDown = isCountDown, actions = actions
                        )
                    )
                    return
                }
            }

            // 2d. İndirme ve İlerleme Halkası
            if (sp.getBoolean(Prefs.LIVE_DL, true) && sbn.isOngoing && (maxProg > 0 || indet)) {
                val done = !indet && maxProg > 0 && prog >= maxProg
                if (done) {
                    if (activeLives.remove(sbn.key)) {
                        svc.onLiveActivityRemoved(sbn.key)
                    }
                } else {
                    activeLives.add(sbn.key)
                    svc.onLiveActivityUpdated(
                        LiveActivity(
                            sbn.key, pkg, appName, LiveType.DOWNLOAD, title, text, appIcon, n.contentIntent,
                            progress = prog, maxProgress = maxProg, indeterminate = indet, actions = actions
                        )
                    )
                }
                return
            }
        }

        if (isReplay) return
        if (sbn.isOngoing && n.category != Notification.CATEGORY_CALL) return

        val now = SystemClock.elapsedRealtime()
        val h = (title + "|" + text).hashCode()
        val prev = seen[sbn.key]
        if (prev != null && prev.first == h && now - prev.second < 4_000L) return
        seen[sbn.key] = Pair(h, now)
        if (seen.size > 150) {
            val it = seen.entries.iterator()
            if (it.hasNext()) { it.next(); it.remove() }
        }

        svc.onNotification(
            IslandEvent(pkg, appName, title, text, appIcon, avatar, n.contentIntent, actions, sbn.key)
        )

        if (suppressSys && !sbn.isOngoing) {
            try { cancelNotification(sbn.key) } catch (_: Exception) {}
        }
    }
}
