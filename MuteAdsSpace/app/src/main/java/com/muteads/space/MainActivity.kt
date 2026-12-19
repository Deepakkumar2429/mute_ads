package com.muteads.space

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.android.material.switchmaterial.SwitchMaterial

class MainActivity : AppCompatActivity() {

    private lateinit var rootContainer: View
    private lateinit var tvStatus: TextView
    private lateinit var switchProtection: SwitchMaterial
    private lateinit var lvSpaceApps: ListView

    private val handler = Handler(Looper.getMainLooper())
    private val spacePackages = mutableListOf<String>()
    private lateinit var adapter: ArrayAdapter<String>
    private var isUnlocked = false
    private var isSyncingSwitch = false

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* no-op */ }

    private val prefs: SharedPreferences by lazy {
        runCatching {
            val masterKey = MasterKey.Builder(this)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                this,
                "secure_space_prefs",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }.getOrElse {
            getSharedPreferences("space_prefs_fallback", Context.MODE_PRIVATE)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        rootContainer = findViewById(R.id.rootContainer)
        tvStatus = findViewById(R.id.tvStatus)
        switchProtection = findViewById(R.id.switchProtection)
        lvSpaceApps = findViewById(R.id.lvSpaceApps)

        // Keep content hidden until biometric / device credential auth succeeds.
        rootContainer.visibility = View.INVISIBLE

        requestNotificationPermissionIfNeeded()
        loadSpaceApps()

        adapter = ArrayAdapter(
            this,
            android.R.layout.simple_list_item_1,
            spacePackages.map { getAppLabel(it) }
        )
        lvSpaceApps.adapter = adapter

        lvSpaceApps.setOnItemClickListener { _, _, position, _ ->
            if (!isUnlocked) return@setOnItemClickListener
            launchAppInSpace(spacePackages[position])
        }

        lvSpaceApps.setOnItemLongClickListener { _, _, position, _ ->
            if (!isUnlocked) return@setOnItemLongClickListener false
            val pkg = spacePackages[position]
            spacePackages.removeAt(position)
            saveSpaceApps()
            refreshList()
            Toast.makeText(this, "Removed ${getAppLabel(pkg)} from Space", Toast.LENGTH_SHORT).show()
            true
        }

        findViewById<Button>(R.id.btnEnableAccessibility).setOnClickListener {
            if (!isUnlocked) return@setOnClickListener
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnAddApp).setOnClickListener {
            if (!isUnlocked) return@setOnClickListener
            showAddAppDialog()
        }

        findViewById<Button>(R.id.btnRemoveApp).setOnClickListener {
            if (!isUnlocked) return@setOnClickListener
            showRemoveAppDialog()
        }

        findViewById<Button>(R.id.btnTestAd).setOnClickListener {
            if (!isUnlocked) return@setOnClickListener
            val wasRunning = AdMonitorService.isRunning
            if (!switchProtection.isChecked) {
                switchProtection.isChecked = true
            }
            val delayMs = if (wasRunning) 0L else 500L
            handler.postDelayed({
                val fakeAdIntent = Intent("com.spotify.music.metadatachanged").apply {
                    setPackage(packageName)
                    putExtra("id", "spotify:ad:test")
                    putExtra("track", "Advertisement")
                    putExtra("artist", "")
                    putExtra("album", "")
                    putExtra("length", 30000)
                }
                sendBroadcast(fakeAdIntent)
                Toast.makeText(this, "Simulated Spotify Ad sent!", Toast.LENGTH_SHORT).show()
            }, delayMs)
        }

        switchProtection.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingSwitch) return@setOnCheckedChangeListener
            if (isChecked) {
                startMonitorService()
            } else {
                stopService(Intent(this, AdMonitorService::class.java))
                updateStatusText(isOn = false)
            }
        }

        syncProtectionUi()
        authenticateUser()
    }

    override fun onResume() {
        super.onResume()
        if (isUnlocked) {
            syncProtectionUi()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun syncProtectionUi() {
        val running = AdMonitorService.isRunning
        isSyncingSwitch = true
        switchProtection.isChecked = running
        isSyncingSwitch = false
        updateStatusText(isOn = running)
    }

    private fun updateStatusText(isOn: Boolean) {
        tvStatus.text = when {
            !isOn -> "Ad-Restart Protection: OFF"
            !isAccessibilityServiceEnabled() ->
                "Ad-Restart Protection: ON (Enable Accessibility service)"
            else -> "Ad-Restart Protection: ON (Listening for Spotify ads)"
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val expectedComponent = ComponentName(this, AppRestartAccessibilityService::class.java)
            .flattenToString()
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabledServices.split(':').any { it.equals(expectedComponent, ignoreCase = true) }
    }

    private fun launchAppInSpace(packageName: String) {
        if (!switchProtection.isChecked) {
            switchProtection.isChecked = true
        }
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent != null) {
            startActivity(launchIntent)
        } else {
            Toast.makeText(this, "App not installed: $packageName", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startMonitorService() {
        val intent = Intent(this, AdMonitorService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        updateStatusText(isOn = true)
    }

    private fun loadSpaceApps() {
        val ordered = prefs.getString("apps_ordered", null)
        if (ordered != null) {
            spacePackages.addAll(ordered.split(',').filter { it.isNotBlank() })
            return
        }
        val saved = prefs.getStringSet("apps", null)
        if (saved == null) {
            spacePackages.add("com.spotify.music")
            saveSpaceApps()
        } else {
            spacePackages.addAll(saved)
            saveSpaceApps()
        }
    }

    private fun saveSpaceApps() {
        prefs.edit()
            .putString("apps_ordered", spacePackages.joinToString(","))
            .putStringSet("apps", spacePackages.toSet())
            .apply()
    }

    private fun refreshList() {
        adapter.clear()
        adapter.addAll(spacePackages.map { getAppLabel(it) })
        adapter.notifyDataSetChanged()
    }

    private fun getAppLabel(packageName: String): String {
        return try {
            val info = packageManager.getApplicationInfo(packageName, 0)
            "${packageManager.getApplicationLabel(info)} ($packageName)"
        } catch (e: PackageManager.NameNotFoundException) {
            packageName
        }
    }

    private fun showAddAppDialog() {
        val apps = packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
            .filter { packageManager.getLaunchIntentForPackage(it.packageName) != null }
            .sortedBy { packageManager.getApplicationLabel(it).toString() }

        val labels = apps.map { packageManager.getApplicationLabel(it).toString() }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Add App to Space")
            .setItems(labels) { _, which ->
                val pkg = apps[which].packageName
                if (!spacePackages.contains(pkg)) {
                    spacePackages.add(pkg)
                    saveSpaceApps()
                    refreshList()
                }
            }
            .show()
    }

    private fun showRemoveAppDialog() {
        if (spacePackages.isEmpty()) {
            Toast.makeText(this, "No apps in Space to remove", Toast.LENGTH_SHORT).show()
            return
        }

        val labels = spacePackages.map { getAppLabel(it) }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Remove App from Space")
            .setItems(labels) { _, which ->
                val pkg = spacePackages.removeAt(which)
                saveSpaceApps()
                refreshList()
                Toast.makeText(this, "Removed ${getAppLabel(pkg)} from Space", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun revealContent() {
        isUnlocked = true
        rootContainer.visibility = View.VISIBLE
        syncProtectionUi()
    }

    private fun authenticateUser() {
        val biometricManager = BiometricManager.from(this)
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (biometricManager.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            revealContent()
            return
        }

        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(this, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                revealContent()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                Toast.makeText(this@MainActivity, "Authentication required", Toast.LENGTH_SHORT).show()
                finish()
            }
        })

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock MuteAds Space")
            .setSubtitle("Verify your identity to access your Space")
            .setAllowedAuthenticators(authenticators)
            .build()

        prompt.authenticate(info)
    }
}
