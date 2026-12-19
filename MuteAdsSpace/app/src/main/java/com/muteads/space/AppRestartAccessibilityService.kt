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
            val launcherContext = instance ?: context
            instance?.resetStateLater()
            val settingsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            launcherContext.startActivity(settingsIntent)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var clickedForceStop = false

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

    private fun resetStateLater() {
        handler.removeCallbacks(resetRunnable)
        handler.postDelayed(resetRunnable, 8_000L)
    }

    private val resetRunnable = Runnable {
        pendingPackage = null
        clickedForceStop = false
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val targetPkg = pendingPackage ?: return
        val root = rootInActiveWindow ?: return

        if (!clickedForceStop) {
            val forceStopNode = findClickableNodeByText(root, listOf("Force stop", "FORCE STOP"))
            if (forceStopNode != null && forceStopNode.isEnabled) {
                clickedForceStop = true
                forceStopNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                return
            }
        } else {
            val confirmNode = findClickableNodeByText(root, listOf("OK", "Force stop", "FORCE STOP"))
            if (confirmNode != null && confirmNode.isEnabled) {
                confirmNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                handler.removeCallbacks(resetRunnable)
                pendingPackage = null
                clickedForceStop = false
                relaunchAndPlay(targetPkg)
            }
        }
    }

    override fun onInterrupt() {
        pendingPackage = null
        clickedForceStop = false
    }

    private fun findClickableNodeByText(
        root: AccessibilityNodeInfo,
        labels: List<String>
    ): AccessibilityNodeInfo? {
        for (label in labels) {
            val nodes = root.findAccessibilityNodeInfosByText(label)
            for (node in nodes) {
                if (node.isClickable) return node
                var parent = node.parent
                while (parent != null) {
                    if (parent.isClickable) return parent
                    parent = parent.parent
                }
            }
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
