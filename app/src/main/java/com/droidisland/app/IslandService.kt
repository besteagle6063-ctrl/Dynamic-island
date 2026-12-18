package com.droidisland.app

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Drawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class IslandService : NotificationListenerService() {

    private val overlay by lazy { IslandOverlay.get(this) }
    private var msm: MediaSessionManager? = null
    private var sessionListener: MediaSessionManager.OnActiveSessionsChangedListener? = null
    private var controllers: List<MediaController> = emptyList()
    private val registered = ArrayList<Pair<MediaController, MediaController.Callback>>()
    private val seen = HashMap<String, String>()

    // ---------- Notifications ----------

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        if (sbn.packageName == packageName) return
        val skip = Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE
        if ((n.flags and skip) != 0) return
        val extras = n.extras ?: return
        if (n.category == Notification.CATEGORY_TRANSPORT || extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return

        try {
            val r = NotificationListenerService.Ranking()
            if (currentRanking.getRanking(sbn.key, r) && r.importance < NotificationManager.IMPORTANCE_LOW) return
        } catch (e: Exception) {
        }

        val app = appLabel(sbn.packageName)
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val body = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        if (title.isEmpty() && body.isEmpty()) return

        val sig = "$title|$body"
        if (seen[sbn.key] == sig) return
        if (seen.size > 300) seen.clear()
        seen[sbn.key] = sig

        overlay.showNotification(
            IslandNotif(
                key = sbn.key,
                app = app,
                title = if (title.isEmpty()) app else title,
                text = body,
                icon = loadIcon(n, sbn.packageName),
                onOpen = { openNotification(sbn) }
            )
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        seen.remove(sbn.key)
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    private fun loadIcon(n: Notification, pkg: String): Drawable? {
        try {
            n.getLargeIcon()?.loadDrawable(this)?.let { return it }
        } catch (e: Exception) {
        }
        return try {
            packageManager.getApplicationIcon(pkg)
        } catch (e: Exception) {
            null
        }
    }

    private fun openNotification(sbn: StatusBarNotification) {
        try {
            sbn.notification.contentIntent?.send()
        } catch (e: Exception) {
        }
        if ((sbn.notification.flags and Notification.FLAG_AUTO_CANCEL) != 0) {
            try {
                cancelNotification(sbn.key)
            } catch (e: Exception) {
            }
        }
    }

    // ---------- Music ----------

    override fun onListenerConnected() {
        val m = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        msm = m
        val cn = ComponentName(this, IslandService::class.java)
        val l = MediaSessionManager.OnActiveSessionsChangedListener { list ->
            trackSessions(list ?: emptyList(), true)
        }
        sessionListener = l
        try {
            m.addOnActiveSessionsChangedListener(l, cn)
            trackSessions(m.getActiveSessions(cn), false)
        } catch (e: SecurityException) {
        }
    }

    override fun onListenerDisconnected() {
        registered.forEach { (c, cb) -> c.unregisterCallback(cb) }
        registered.clear()
        sessionListener?.let { msm?.removeOnActiveSessionsChangedListener(it) }
        overlay.onMediaChanged(null, false)
    }

    private fun trackSessions(list: List<MediaController>, announce: Boolean) {
        registered.forEach { (c, cb) -> c.unregisterCallback(cb) }
        registered.clear()
        controllers = list
        for (c in list) {
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) = push(true)
                override fun onMetadataChanged(metadata: MediaMetadata?) = push(true)
            }
            c.registerCallback(cb)
            registered.add(Pair(c, cb))
        }
        push(announce)
    }

    private fun push(announce: Boolean) {
        val c = controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: controllers.firstOrNull()
        overlay.onMediaChanged(c, announce)
    }
}
