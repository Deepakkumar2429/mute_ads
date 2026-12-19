package com.muteads.space

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class AppRestartAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        private var instance: AppRestartAccessibilityService? = null

        @Volatile
        private var pendingPackage: String? = null

        fun requestForceStopAndRelaunch(packageName: String, context: Context) {
            pendingPackage = packageName
            val svc = instance
            val launcherContext = svc ?: context
            val settingsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            launcherContext.startActivity(settingsIntent)
            svc?.startPolling()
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
        handler.postDelayed(pollRunnable, 400L)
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
                    textMatches = listOf("force stop", "stop"),
                    viewIds = listOf("com.android.settings:id/button2", "com.android.settings:id/force_stop_button")
                )
                if (forceStopNode != null && forceStopNode.isEnabled) {
                    val clicked = performClick(forceStopNode)
                    if (clicked) {
                        clickedForceStop = true
                        return
                    }
                }
            }
        } else {
            for (root in roots) {
                val confirmNode = findNode(
                    root,
                    textMatches = listOf("ok", "force stop", "confirm", "yes"),
                    viewIds = listOf("android:id/button1")
                )
                if (confirmNode != null && confirmNode.isEnabled) {
                    val clicked = performClick(confirmNode)
                    if (clicked) {
                        handler.removeCallbacks(pollRunnable)
                        pendingPackage = null
                        clickedForceStop = false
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
        textMatches: List<String>,
        viewIds: List<String>
    ): AccessibilityNodeInfo? {
        for (id in viewIds) {
            val byId = runCatching { root.findAccessibilityNodeInfosByViewId(id) }.getOrNull()
            byId?.firstOrNull { it.isEnabled && (it.isClickable || findClickableAncestor(it) != null) }?.let {
                val label = normalizedLabel(it)
                if (label.isEmpty() || textMatches.any { m -> label == m || label.contains(m) }) {
                    return it
                }
            }
        }
        return findNodeRecursive(root, textMatches)
    }

    private fun findNodeRecursive(
        node: AccessibilityNodeInfo,
        textMatches: List<String>
    ): AccessibilityNodeInfo? {
        val label = normalizedLabel(node)
        if (label.isNotEmpty() && textMatches.any { label == it || (it.length >= 4 && label.contains(it)) }) {
            if (node.isEnabled && (node.isClickable || findClickableAncestor(node) != null)) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findNodeRecursive(child, textMatches)
            if (found != null) return found
        }
        return null
    }

    private fun normalizedLabel(node: AccessibilityNodeInfo): String {
        val raw = node.text?.toString().orEmpty().ifBlank { node.contentDescription?.toString().orEmpty() }
        return raw.replace(Regex("\\s+"), " ").trim().lowercase()
    }

    private fun performClick(node: AccessibilityNodeInfo): Boolean {
        val target = if (node.isClickable) node else findClickableAncestor(node)
        return target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var parent = node.parent
        var depth = 0
        while (parent != null && depth < 6) {
            if (parent.isClickable && parent.isEnabled) return parent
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
