package com.abyal3.scrollshot

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

/** Shows the finished scrollshot, cut into tiles so very tall images still draw. */
class PreviewActivity : Activity() {

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data ?: run { finish(); return }

        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
        }
        val info = TextView(this).apply {
            setPadding(dp(16), dp(12), dp(16), dp(4))
            alpha = 0.7f
            text = "Loading…"
        }
        outer.addView(info)

        val images = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#22000000"))
        }
        val scroll = ScrollView(this).apply { addView(images) }
        outer.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        fun btn(t: String, f: () -> Unit) = Button(this).apply {
            text = t; isAllCaps = false
            setOnClickListener { f() }
        }.also { bar.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }

        btn("Share") {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, "Share scrollshot"))
        }
        btn("Open") {
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "image/png")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        }
        btn("Delete") {
            runCatching { contentResolver.delete(uri, null, null) }
            Toast.makeText(this, "Deleted", Toast.LENGTH_SHORT).show()
            finish()
        }
        btn("Done") { finish() }
        outer.addView(bar)
        setContentView(outer)

        val screenW = resources.displayMetrics.widthPixels
        thread {
            try {
                @Suppress("DEPRECATION")
                val decoder = contentResolver.openInputStream(uri)!!.use {
                    BitmapRegionDecoder.newInstance(it, false)!!
                }
                val w = decoder.width; val h = decoder.height
                var sample = 1
                while (w / sample > screenW * 1.2 || (w.toLong() / sample) * (h / sample) > 25_000_000L) sample *= 2
                val tile = 3000 * sample
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                val extra = intent.getStringExtra("info")?.let { "\n$it" } ?: ""
                runOnUiThread { info.text = "${w} × ${h} px · saved in Pictures/Scrollshots$extra" }
                var y = 0
                while (y < h) {
                    val bottom = minOf(h, y + tile)
                    val bmp = decoder.decodeRegion(Rect(0, y, w, bottom), opts)
                    runOnUiThread {
                        images.addView(ImageView(this).apply {
                            adjustViewBounds = true
                            scaleType = ImageView.ScaleType.FIT_XY
                            setImageBitmap(bmp)
                        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    }
                    y = bottom
                }
                decoder.recycle()
            } catch (e: Exception) {
                runOnUiThread { info.text = "Couldn't open preview: ${e.message}" }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent); recreate()
    }
}
