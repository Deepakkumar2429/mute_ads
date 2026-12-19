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
import java.lang.ref.WeakReference

class AppRestartAccessibilityService : AccessibilityService() {

    companion object {
        private const val PENDING_TIMEOUT_MS = 10_000L

        @Volatile
        private var pendingPackage: String? = null

        @Volatile
        private var pendingExpiresAt = 0L

        @Volatile
        private var instance: WeakReference<AppRestartAccessibilityService>? = null

        fun requestForceStopAndRelaunch(packageName: String, context: Context) {
            pendingPackage = packageName
            pendingExpiresAt = System.currentTimeMillis() + PENDING_TIMEOUT_MS

            val settingsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }

            // Prefer launching from the AccessibilityService context to avoid Android 10+
            // background activity start restrictions on regular Services.
            val serviceContext = instance?.get() ?: context
            runCatching {
                serviceContext.startActivity(settingsIntent)
            }.onFailure {
                clearPending()
            }
        }

        private fun clearPending() {
            pendingPackage = null
            pendingExpiresAt = 0L
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var clickedForceStop = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = WeakReference(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val targetPkg = pendingPackage ?: return
        if (System.currentTimeMillis() > pendingExpiresAt) {
            resetState()
            return
        }

        val root = rootInActiveWindow ?: return

        if (!clickedForceStop) {
            val forceStopNode = findExactClickableNodeByText(root, listOf("Force stop", "FORCE STOP"))
            if (forceStopNode != null && forceStopNode.isEnabled) {
                clickedForceStop = true
                forceStopNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
        } else {
            val confirmNode = findConfirmButton(root)
            if (confirmNode != null && confirmNode.isEnabled) {
                confirmNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                resetState()
                relaunchAndPlay(targetPkg)
            }
        }
    }

    override fun onInterrupt() {
        resetState()
        handler.removeCallbacksAndMessages(null)
    }

    override fun onDestroy() {
        super.onDestroy()
        resetState()
        handler.removeCallbacksAndMessages(null)
        if (instance?.get() === this) {
            instance = null
        }
    }

    private fun resetState() {
        clearPending()
        clickedForceStop = false
    }

    private fun findConfirmButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        // Match the standard AlertDialog positive button first to avoid clicking
        // the App Info screen's "Force stop" button a second time.
        val positiveButtons = root.findAccessibilityNodeInfosByViewId("android:id/button1")
        for (button in positiveButtons) {
            if (button.isClickable && button.isEnabled) {
                return button
            }
        }
        return findExactClickableNodeByText(root, listOf("OK"))
    }

    private fun findExactClickableNodeByText(
        root: AccessibilityNodeInfo,
        labels: List<String>
    ): AccessibilityNodeInfo? {
        for (label in labels) {
            val nodes = root.findAccessibilityNodeInfosByText(label)
            for (node in nodes) {
                val textMatches = node.text?.toString()?.trim().equals(label, ignoreCase = true) ||
                    node.contentDescription?.toString()?.trim().equals(label, ignoreCase = true)
                if (!textMatches) continue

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
            val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            if (launchIntent != null) {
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
