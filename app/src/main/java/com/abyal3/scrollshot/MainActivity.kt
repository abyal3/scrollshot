package com.abyal3.scrollshot

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var root: LinearLayout
    private lateinit var a11yStatus: TextView
    private lateinit var a11yBtn: Button
    private lateinit var photoStatus: TextView
    private lateinit var photoBtn: Button
    private lateinit var batteryStatus: TextView
    private lateinit var batteryBtn: Button
    private lateinit var updateStatus: TextView
    private lateinit var updateBtn: Button
    private var pending: Updater.Release? = null

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(48), dp(20), dp(32))
        }
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(root)
        })

        root.addView(TextView(this).apply {
            text = "Scrollshot"
            textSize = 30f
            typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = "Version ${BuildConfig.VERSION_NAME}"
            alpha = 0.6f
            setPadding(0, 0, 0, dp(12))
        })
        root.addView(hint("Take a normal screenshot (power + volume down). A blue “Scrollshot” button appears at the top – tap it and the app scrolls down and stitches the page. Tap anywhere on the screen (or press a volume key) to stop early and keep what's captured so far. You can also add the Scrollshot tile to Quick Settings."))

        // --- Setup ---
        root.addView(header("Setup"))
        val (s1, b1) = statusRow("Accessibility service") { openA11y() }
        a11yStatus = s1; a11yBtn = b1
        root.addView(hint("If Android says the setting is restricted: App info → ⋮ menu → “Allow restricted settings”, then try again."))
        val (s2, b2) = statusRow("Photo access (to notice screenshots)") { askPhotos() }
        photoStatus = s2; photoBtn = b2
        val (s3, b3) = statusRow("Keep running in background") { askBattery() }
        batteryStatus = s3; batteryBtn = b3
        root.addView(hint("Honor phones close background apps aggressively. Also set Scrollshot to “Manage manually” in Settings → Battery → App launch."))

        // --- Options ---
        root.addView(header("Options"))
        root.addView(Switch(this).apply {
            text = "Offer Scrollshot after every screenshot"
            isChecked = prefs.offerAfterScreenshot
            textSize = 16f
            setPadding(0, dp(8), 0, dp(8))
            setOnCheckedChangeListener { _, c -> prefs.offerAfterScreenshot = c }
        })
        root.addView(seekRow("Max screens", 3, 60, prefs.maxScreens) { prefs.maxScreens = it })
        root.addView(Switch(this).apply {
            text = "Save debug frames (Pictures/Scrollshots/debug)"
            isChecked = prefs.saveDebugFrames
            textSize = 16f
            setPadding(0, dp(8), 0, dp(8))
            setOnCheckedChangeListener { _, c -> prefs.saveDebugFrames = c }
        })
        root.addView(seekRow("Button stays (seconds)", 2, 15, prefs.offerSeconds) { prefs.offerSeconds = it })

        // --- Updates ---
        root.addView(header("Updates"))
        root.addView(hint("GitHub token (optional for a public repo, needed if the repo is private). Stored only on this phone."))
        val tokenField = EditText(this).apply {
            hint = "ghp_… or github_pat_…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.githubToken)
            isSingleLine = true
        }
        root.addView(tokenField)
        root.addView(button("Save token") {
            prefs.githubToken = tokenField.text.toString()
            toast("Token saved")
        })
        updateStatus = hint("")
        root.addView(updateStatus)
        updateBtn = button("Check for updates") { onUpdateClick() }
        root.addView(updateBtn)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        val a11y = isA11yOn()
        a11yStatus.text = if (a11y) "On ✓" else "Off"
        a11yStatus.setTextColor(if (a11y) Color.parseColor("#2E7D32") else Color.parseColor("#C62828"))
        a11yBtn.visibility = if (a11y) View.GONE else View.VISIBLE

        val photos = checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED ||
            (android.os.Build.VERSION.SDK_INT < 33 &&
                checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED)
        photoStatus.text = if (photos) "Allowed ✓" else "Not allowed"
        photoStatus.setTextColor(if (photos) Color.parseColor("#2E7D32") else Color.parseColor("#C62828"))
        photoBtn.visibility = if (photos) View.GONE else View.VISIBLE

        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val bat = pm.isIgnoringBatteryOptimizations(packageName)
        batteryStatus.text = if (bat) "Allowed ✓" else "Restricted"
        batteryStatus.setTextColor(if (bat) Color.parseColor("#2E7D32") else Color.parseColor("#EF6C00"))
        batteryBtn.visibility = if (bat) View.GONE else View.VISIBLE
    }

    private fun isA11yOn(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(this, ScrollshotService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private fun openA11y() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        toast("Find Scrollshot under Downloaded / Installed apps and turn it on")
    }

    private fun askPhotos() {
        val perm = if (android.os.Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
        else Manifest.permission.READ_EXTERNAL_STORAGE
        requestPermissions(arrayOf(perm), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
            toast("Choose “Allow all” in the app's Photos permission")
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        refreshStatus()
    }

    private fun askBattery() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    // --- Updates ---

    private fun onUpdateClick() {
        val rel = pending
        if (rel != null) { installUpdate(rel); return }
        updateBtn.isEnabled = false
        updateStatus.text = "Checking…"
        val token = prefs.githubToken
        thread {
            try {
                val r = Updater.latest(token)
                runOnUiThread {
                    updateBtn.isEnabled = true
                    if (r.versionCode > BuildConfig.VERSION_CODE) {
                        pending = r
                        updateStatus.text = "New version ${r.tag} available" +
                            (if (r.notes.isNotBlank()) "\n${r.notes.take(300)}" else "")
                        updateBtn.text = "Download & install ${r.tag}"
                    } else {
                        updateStatus.text = "You're up to date (latest ${r.tag})"
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    updateBtn.isEnabled = true
                    updateStatus.text = e.message ?: "Check failed"
                }
            }
        }
    }

    private fun installUpdate(rel: Updater.Release) {
        if (!packageManager.canRequestPackageInstalls()) {
            toast("Allow Scrollshot to install apps, then tap again")
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        updateBtn.isEnabled = false
        val token = prefs.githubToken
        thread {
            try {
                val apk = Updater.download(this, token, rel) { p ->
                    runOnUiThread { updateStatus.text = "Downloading ${rel.tag}… $p%" }
                }
                runOnUiThread { updateStatus.text = "Installing…" }
                Updater.install(this, apk)
            } catch (e: Exception) {
                runOnUiThread {
                    updateBtn.isEnabled = true
                    updateStatus.text = "Update failed: ${e.message}"
                }
            }
        }
    }

    // --- tiny UI helpers ---

    private fun header(t: String) = TextView(this).apply {
        text = t
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        isAllCaps = true
        setTextColor(Color.parseColor("#2F6BFF"))
        setPadding(0, dp(24), 0, dp(6))
    }

    private fun hint(t: String) = TextView(this).apply {
        text = t
        alpha = 0.7f
        textSize = 14f
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun button(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun statusRow(label: String, onFix: () -> Unit): Pair<TextView, Button> {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply { text = label; textSize = 16f })
        val status = TextView(this).apply { textSize = 14f }
        col.addView(status)
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val btn = button("Fix") { onFix() }
        row.addView(btn)
        root.addView(row)
        return status to btn
    }

    private fun seekRow(label: String, min: Int, max: Int, value: Int, onChange: (Int) -> Unit): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val title = TextView(this).apply { textSize = 16f; text = "$label: $value" }
        col.addView(title)
        col.addView(SeekBar(this).apply {
            this.min = min
            this.max = max
            progress = value
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    title.text = "$label: $p"; onChange(p)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
        return col
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
