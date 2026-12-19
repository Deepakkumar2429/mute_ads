package com.muteads.space

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.app.NotificationCompat

class AppRestartAccessibilityService : AccessibilityService() {

    companion object {
        private const val CHANNEL_ID = "muteads_space_channel"
        private const val NOTIFICATION_ID = 101

        @Volatile
        private var instance: AppRestartAccessibilityService? = null

        @Volatile
        private var pendingPackage: String? = null

        fun requestForceStopAndRelaunch(packageName: String, context: Context) {
            pendingPackage = packageName
            val svc = instance
            if (svc == null) {
                notifyDebug(context, "Accessibility NOT connected — toggle it OFF then ON")
            } else {
                notifyDebug(context, "Opening App Info for $packageName...")
            }
            val launcherContext = svc ?: context
            val settingsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            launcherContext.startActivity(settingsIntent)
            svc?.startPolling()
        }

        private fun notifyDebug(context: Context, text: String) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val n = NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentTitle("MuteAds Space")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setOngoing(true)
                .build()
            nm.notify(NOTIFICATION_ID, n)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var clickedForceStop = false
    private var pollAttempts = 0

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (pendingPackage == null) return
            tryClickStep()
            pollAttempts++
            if (pendingPackage != null && pollAttempts < 24) {
                handler.postDelayed(this, 350L)
            } else if (pendingPackage != null) {
                val step = if (clickedForceStop) "confirm OK" else "Force stop"
                notifyDebug(this@AppRestartAccessibilityService, "Timed out finding '$step' button")
                pendingPackage = null
                clickedForceStop = false
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun startPolling() {
        clickedForceStop = false
        pollAttempts = 0
        handler.removeCallbacks(pollRunnable)
        handler.postDelayed(pollRunnable, 450L)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (pendingPackage == null) return
        tryClickStep()
    }

    private fun tryClickStep() {
        val targetPkg = pendingPackage ?: return
        val roots = mutableListOf<AccessibilityNodeInfo>()
        rootInActiveWindow?.let { roots.add(it) }
        windows?.forEach { w -> w.root?.let { roots.add(it) } }
        if (roots.isEmpty()) return

        if (!clickedForceStop) {
            for (root in roots) {
                val forceStopNode = findNode(
                    root,
                    exactLabels = listOf("force stop"),
                    containsLabels = listOf("force stop"),
                    viewIds = listOf(
                        "com.android.settings:id/button3",
                        "com.android.settings:id/button2",
                        "com.android.settings:id/force_stop_button"
                    )
                )
                if (forceStopNode != null) {
                    if (!forceStopNode.isEnabled) {
                        notifyDebug(this, "Found 'Force stop' but it is DISABLED (open Spotify first)")
                        handler.removeCallbacks(pollRunnable)
                        pendingPackage = null
                        return
                    }
                    val clicked = performClickOrTap(forceStopNode)
                    if (clicked) {
                        clickedForceStop = true
                        notifyDebug(this, "Tapped 'Force stop' — waiting for OK dialog")
                        return
                    }
                }
            }
        } else {
            for (root in roots) {
                val confirmNode = findNode(
                    root,
                    exactLabels = listOf("ok", "force stop", "yes", "confirm"),
                    containsLabels = emptyList(),
                    viewIds = listOf("android:id/button1")
                )
                if (confirmNode != null && confirmNode.isEnabled) {
                    val clicked = performClickOrTap(confirmNode)
                    if (clicked) {
                        handler.removeCallbacks(pollRunnable)
                        pendingPackage = null
                        clickedForceStop = false
                        notifyDebug(this, "Confirmed Force stop — relaunching Spotify")
                        relaunchAndPlay(targetPkg)
                        return
                    }
                }
            }
        }
    }

    override fun onInterrupt() {
        handler.removeCallbacks(pollRunnable)
        pendingPackage = null
        clickedForceStop = false
    }

    private fun findNode(
        root: AccessibilityNodeInfo,
        exactLabels: List<String>,
        containsLabels: List<String>,
        viewIds: List<String>
    ): AccessibilityNodeInfo? {
        for (id in viewIds) {
            val byId = runCatching { root.findAccessibilityNodeInfosByViewId(id) }.getOrNull()
            byId?.firstOrNull()?.let {
                val label = normalizedLabel(it)
                if (exactLabels.any { m -> label == m } || containsLabels.any { m -> label.contains(m) }) {
                    return it
                }
            }
        }
        return findNodeRecursive(root, exactLabels, containsLabels)
    }

    private fun findNodeRecursive(
        node: AccessibilityNodeInfo,
        exactLabels: List<String>,
        containsLabels: List<String>
    ): AccessibilityNodeInfo? {
        val label = normalizedLabel(node)
        if (label.isNotEmpty()) {
            val matched = exactLabels.any { label == it } || containsLabels.any { label.contains(it) }
            if (matched && (node.isClickable || findClickableAncestor(node) != null)) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findNodeRecursive(child, exactLabels, containsLabels)
            if (found != null) return found
        }
        return null
    }

    private fun normalizedLabel(node: AccessibilityNodeInfo): String {
        val raw = node.text?.toString().orEmpty().ifBlank { node.contentDescription?.toString().orEmpty() }
        return raw.replace(Regex("\\s+"), " ").trim().lowercase()
    }

    private fun performClickOrTap(node: AccessibilityNodeInfo): Boolean {
        val target = if (node.isClickable) node else findClickableAncestor(node)
        if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
            return true
        }
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (bounds.isEmpty) return false
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var parent = node.parent
        var depth = 0
        while (parent != null && depth < 6) {
            if (parent.isClickable) return parent
            parent = parent.parent
            depth++
        }
        return null
    }

    private fun relaunchAndPlay(packageName: String) {
        handler.postDelayed({
            val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launchIntent)
                handler.postDelayed({
                    dispatchMediaPlay()
                }, 1500L)
            }
        }, 600L)
    }

    private fun dispatchMediaPlay() {
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val eventTime = SystemClock.uptimeMillis()
        audioManager.dispatchMediaKeyEvent(
            KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 0)
        )
        audioManager.dispatchMediaKeyEvent(
            KeyEvent(eventTime, eventTime, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY, 0)
        )
    }
}
