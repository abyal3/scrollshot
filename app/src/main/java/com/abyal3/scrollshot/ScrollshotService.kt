package com.abyal3.scrollshot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.ContentValues
import android.content.Intent
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.MediaStore
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

class ScrollshotService : AccessibilityService() {

    companion object {
        @Volatile var instance: ScrollshotService? = null
            private set
    }

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var prefs: Prefs
    private lateinit var wm: WindowManager

    private var observer: ContentObserver? = null
    private var lastShotId = -1L
    private var offerView: View? = null
    private val hideOffer = Runnable { removeOffer() }

    @Volatile private var capturing = false
    @Volatile private var stopRequested = false
    private var job: Job? = null
    private var stopView: View? = null

    override fun onServiceConnected() {
        instance = this
        prefs = Prefs(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean, uri: Uri?) = checkNewScreenshot()
        }.also {
            contentResolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, it
            )
        }
    }

    override fun onDestroy() {
        instance = null
        observer?.let { contentResolver.unregisterContentObserver(it) }
        removeOffer()
        scope.cancel()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    // ---- Screenshot detection ----

    private fun checkNewScreenshot() {
        if (capturing || !prefs.offerAfterScreenshot) return
        val since = System.currentTimeMillis() / 1000 - 15
        val args = Bundle().apply {
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.Images.Media.DATE_ADDED} >= ?")
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(since.toString()))
            putStringArray(android.content.ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.Images.Media.DATE_ADDED))
            putInt(android.content.ContentResolver.QUERY_ARG_SORT_DIRECTION, android.content.ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, 3)
        }
        val proj = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.RELATIVE_PATH,
        )
        try {
            contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj, args, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val name = (c.getString(1) ?: "").lowercase()
                    val path = (c.getString(2) ?: "").lowercase()
                    val isShot = name.contains("screenshot") || path.contains("screenshot")
                    if (isShot && id != lastShotId && id > lastShotId) {
                        lastShotId = id
                        showOffer()
                        return
                    }
                }
            }
        } catch (_: Exception) {
            // No photo permission yet: nothing to detect.
        }
    }

    // ---- The "Scrollshot?" pill ----

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    private fun showOffer() {
        removeOffer()
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(28f).toFloat()
                setColor(Color.parseColor("#F02F6BFF"))
            }
            elevation = dp(8f).toFloat()
            setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
        }
        val go = TextView(this).apply {
            text = "⇣  Scrollshot"
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(dp(16f), dp(10f), dp(12f), dp(10f))
            setOnClickListener {
                removeOffer()
                startCapture(fromTile = false)
            }
        }
        val close = TextView(this).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(dp(12f), dp(10f), dp(14f), dp(10f))
            setOnClickListener { removeOffer() }
        }
        pill.addView(go); pill.addView(close)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(64f)
        }
        try {
            wm.addView(pill, lp)
            offerView = pill
            main.postDelayed(hideOffer, prefs.offerSeconds * 1000L)
        } catch (_: Exception) {}
    }

    private fun removeOffer() {
        main.removeCallbacks(hideOffer)
        offerView?.let { runCatching { wm.removeView(it) } }
        offerView = null
    }

    // ---- Capture ----

    fun startCapture(fromTile: Boolean) {
        if (capturing) return
        job = scope.launch {
            if (fromTile) {
                performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
                delay(900)
            } else {
                waitForSystemScreenshotUi()
                delay(250)
            }
            runCapture()
        }
    }

    fun requestStop() { stopRequested = true }

    /** The phone's own screenshot thumbnail would end up in our frames, so wait for it to go. */
    private suspend fun waitForSystemScreenshotUi() {
        val until = System.currentTimeMillis() + 6000
        while (System.currentTimeMillis() < until) {
            val busy = try {
                windows.any { w ->
                    val pkg = w.root?.packageName?.toString()?.lowercase() ?: ""
                    val title = w.title?.toString()?.lowercase() ?: ""
                    pkg.contains("screenshot") || title.contains("screenshot")
                }
            } catch (_: Exception) { false }
            if (!busy) return
            delay(300)
        }
    }

    private fun setKeyFilter(on: Boolean) {
        val info = serviceInfo ?: return
        info.flags = if (on) info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        else info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS.inv()
        serviceInfo = info
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (!capturing) return false
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (event.action == KeyEvent.ACTION_DOWN) stopRequested = true
            return true
        }
        return false
    }

    private suspend fun runCapture() {
        capturing = true
        stopRequested = false
        setKeyFilter(true)
        vibrate(25)
        showStopButton()
        var stitcher: Stitcher? = null
        try {
            // Wait until the screen is still (screenshot animation, thumbnail, page settling).
            var first = capture() ?: run { toast("Couldn't take a screenshot"); return }
            val w = first.width; val h = first.height
            val st = Stitcher(w, h, cacheDir)
            for (k in 0 until 8) {
                delay(400)
                val next = capture() ?: break
                val same = withContext(Dispatchers.Default) { st.similar(first, next) }
                first.recycle()
                first = next
                if (same) break
            }
            stitcher = st
            val firstCopy = if (prefs.saveDebugFrames) first.copy(Bitmap.Config.ARGB_8888, false) else null
            withContext(Dispatchers.Default) { st.addFirst(first) }

            val x = w / 2f
            val fromY = h * 0.74f
            val toY = h * 0.30f
            val slop = dp(8f)
            val expected = (fromY - toY).toInt() - slop
            var endReason = "end of page"

            val debug = prefs.saveDebugFrames
            val stamp = SimpleDateFormat("HHmmss", Locale.US).format(Date())
            if (debug) withContext(Dispatchers.IO) { saveDebug(firstCopy!!, stamp, 0) }

            for (i in 1 until prefs.maxScreens) {
                if (stopRequested) { endReason = "stopped"; break }
                swiping = true
                setStopLayerTouchable(false)
                delay(150) // let the window change reach the system before the swipe starts
                val swiped = swipe(x, fromY, toY)
                delay(150)
                setStopLayerTouchable(true)
                ignoreTouchUntil = android.os.SystemClock.uptimeMillis() + 250
                swiping = false
                if (!swiped) { endReason = "scroll gesture was blocked"; break }
                delay(450)
                if (stopRequested) { endReason = "stopped"; break }

                var r = Stitcher.Result.FAILED
                // Try twice: the page may still be settling or loading images.
                for (attempt in 0..1) {
                    if (attempt == 1) delay(600)
                    val frame = capture() ?: break
                    if (debug) withContext(Dispatchers.IO) { saveDebug(frame, stamp, i * 10 + attempt) }
                    val keep = if (!debug && attempt == 1) frame.copy(Bitmap.Config.ARGB_8888, false) else null
                    r = withContext(Dispatchers.Default) { st.add(frame, expected) }
                    if (r == Stitcher.Result.FAILED && keep != null) {
                        // Keep the frame that wouldn't line up, so it can be looked at.
                        withContext(Dispatchers.IO) {
                            st.previousFrame()?.let { saveDebug(it, stamp, 900); it.recycle() }
                            saveDebug(keep, stamp, 901)
                        }
                    }
                    keep?.recycle()
                    if (r == Stitcher.Result.ADDED || r == Stitcher.Result.FULL) break
                }
                var done = true
                when (r) {
                    Stitcher.Result.ADDED -> { done = false }
                    Stitcher.Result.END -> endReason = "end of page"
                    Stitcher.Result.FAILED -> endReason = "frames didn't line up (confidence ${(st.lastScore * 100).toInt()}%) – the 2 frames are in Pictures/Scrollshots/debug"
                    Stitcher.Result.FULL -> endReason = "max image size"
                }
                if (done) break
                if (i == prefs.maxScreens - 1) endReason = "max screens reached"
            }
            setKeyFilter(false)
            capturing = false
            vibrate(40)

            val frames = st.frames
            if (frames < 2) {
                // Nothing was stitched: don't save a plain screenshot pretending to be a scrollshot.
                st.abort(); stitcher = null
                toast("No scrollshot made: $endReason")
                return
            }
            val uri = withContext(Dispatchers.IO) {
                val bmp = st.finish()
                stitcher = null
                save(bmp).also { bmp.recycle() }
            }
            if (uri == null) { toast("Saving failed"); return }
            startActivity(Intent(this, PreviewActivity::class.java).apply {
                data = uri
                putExtra("info", "$frames screens · stopped because: $endReason")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            })
        } catch (e: OutOfMemoryError) {
            toast("Too long for memory – try fewer screens")
        } catch (e: Exception) {
            toast("Scrollshot failed: ${e.message}")
        } finally {
            removeStopButton()
            stitcher?.abort()
            setKeyFilter(false)
            capturing = false
        }
    }

    // ---- Tap-to-stop layer (its hint hides for a moment at every capture) ----

    private var stopLp: WindowManager.LayoutParams? = null
    @Volatile private var swiping = false
    @Volatile private var ignoreTouchUntil = 0L

    /** Full-screen, invisible layer: a tap anywhere stops the capture. */
    private fun showStopButton() {
        removeStopButton()
        val layer = android.widget.FrameLayout(this)
        val hint = TextView(this).apply {
            text = "Tap anywhere to stop"
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
            background = GradientDrawable().apply {
                cornerRadius = dp(20f).toFloat()
                setColor(Color.parseColor("#B0000000"))
            }
        }
        layer.addView(hint, android.widget.FrameLayout.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = dp(140f) })
        // Only a real, short tap counts – never the tail of our own swipe.
        var downAt = 0L; var downX = 0f; var downY = 0f; var downOk = false
        layer.setOnTouchListener { _, e ->
            val now = android.os.SystemClock.uptimeMillis()
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downOk = !swiping && now > ignoreTouchUntil
                    downAt = now; downX = e.rawX; downY = e.rawY
                }
                android.view.MotionEvent.ACTION_UP -> {
                    val moved = Math.hypot((e.rawX - downX).toDouble(), (e.rawY - downY).toDouble())
                    if (downOk && !swiping && now - downAt < 700 && moved < dp(24f) && !stopRequested) {
                        stopRequested = true
                        hint.text = "Stopping…"
                        vibrate(15)
                    }
                    downOk = false
                }
                android.view.MotionEvent.ACTION_CANCEL -> downOk = false
            }
            true
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        try {
            wm.addView(layer, lp)
            stopView = layer
            stopLp = lp
        } catch (_: Exception) {}
    }

    /** While our own swipe runs, let touches pass through to the app underneath. */
    private fun setStopLayerTouchable(on: Boolean) {
        val v = stopView ?: return
        val lp = stopLp ?: return
        lp.flags = if (on) lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        else lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        runCatching { wm.updateViewLayout(v, lp) }
    }

    private fun removeStopButton() {
        stopView?.let { runCatching { wm.removeView(it) } }
        stopView = null
        stopLp = null
    }

    private suspend fun capture(): Bitmap? {
        val v = stopView ?: return captureRetrying()
        v.alpha = 0f
        delay(90) // let a couple of frames draw without the button
        val shot = captureRetrying()
        v.alpha = 1f
        return shot
    }

    private suspend fun captureRetrying(): Bitmap? {
        repeat(4) {
            val r = captureOnce()
            if (r != null) return r
            delay(350) // the system limits how often we may take screenshots
        }
        return null
    }

    private suspend fun captureOnce(): Bitmap? = suspendCancellableCoroutine { cont ->
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                val buf = result.hardwareBuffer
                val hw = Bitmap.wrapHardwareBuffer(buf, result.colorSpace)
                val sw = hw?.copy(Bitmap.Config.ARGB_8888, false)
                hw?.recycle(); buf.close()
                if (cont.isActive) cont.resume(sw)
            }
            override fun onFailure(errorCode: Int) {
                if (cont.isActive) cont.resume(null)
            }
        })
    }

    /** A slow drag that holds still before lifting, so the page doesn't fling. */
    private suspend fun swipe(x: Float, fromY: Float, toY: Float): Boolean = suspendCancellableCoroutine { cont ->
        val drag = Path().apply { moveTo(x, fromY); lineTo(x, toY) }
        val s1 = GestureDescription.StrokeDescription(drag, 0, 500, true)
        val ok1 = dispatchGesture(GestureDescription.Builder().addStroke(s1).build(), object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) {
                val hold = Path().apply { moveTo(x, toY); lineTo(x, toY - 1f) }
                val s2 = s1.continueStroke(hold, 0, 220, false)
                val ok2 = dispatchGesture(GestureDescription.Builder().addStroke(s2).build(), object : GestureResultCallback() {
                    override fun onCompleted(g: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                    override fun onCancelled(g: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                }, null)
                if (!ok2 && cont.isActive) cont.resume(true)
            }
            override fun onCancelled(g: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }, null)
        if (!ok1 && cont.isActive) cont.resume(false)
    }

    private fun saveDebug(bmp: Bitmap, stamp: String, n: Int) {
        val copy = if (bmp.isRecycled) return else bmp
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "dbg_${stamp}_" + "%03d".format(n) + ".png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Scrollshots/debug")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
        runCatching { contentResolver.openOutputStream(uri)!!.use { copy.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private fun save(bmp: Bitmap): Uri? {
        val name = "Scrollshot_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Scrollshots")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            contentResolver.openOutputStream(uri)!!.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            uri
        } catch (e: Exception) {
            contentResolver.delete(uri, null, null)
            null
        }
    }

    private fun vibrate(ms: Long) {
        runCatching {
            (getSystemService(VIBRATOR_SERVICE) as Vibrator)
                .vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private fun toast(msg: String) = main.post { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
}
