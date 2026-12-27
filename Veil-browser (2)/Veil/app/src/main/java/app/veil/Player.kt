package app.veil

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.view.*
import android.widget.*
import kotlin.math.abs

/** Gesture controls laid over the page's fullscreen video. Commands go to the page as messages. */
class Player(private val host: Activity, video: View, private val send: (String) -> Unit) : FrameLayout(host) {
    private val audio = host.getSystemService(Activity.AUDIO_SERVICE) as AudioManager
    private val info = text("")
    private val bar = LinearLayout(host)
    private val touch = View(host)
    private val unlock = text("Unlock")
    private val site = text("Player controls")
    private val speeds = listOf(1.0, 1.25, 1.5, 2.0, 0.5)
    private var speed = 0
    private val hideInfo = Runnable { info.visibility = GONE }
    private val hideBar = Runnable { bar.visibility = GONE }

    private fun text(t: String, act: (() -> Unit)? = null) = TextView(host).apply {
        text = t; textSize = 16f; setTextColor(-1); setBackgroundColor(0x99000000.toInt())
        gravity = Gravity.CENTER; setPadding(24, 24, 24, 24)
        if (act != null) setOnClickListener { act() }
    }

    init {
        setBackgroundColor(0xFF000000.toInt()); keepScreenOn = true
        addView(video); addView(touch)
        fun button(t: String, act: (TextView) -> Unit) {
            val b = text(t)
            b.setOnClickListener { act(b); showBar() }
            bar.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
        }
        button("−10s") { send("seek:-10") }
        button("⏯") { send("toggle") }
        button("+10s") { send("seek:10") }
        button("1x") { speed = (speed + 1) % speeds.size; it.text = "${speeds[speed]}x"; send("speed:${speeds[speed]}") }
        button("Fit") { send("fit") }
        button("Rotate") {
            host.requestedOrientation = if (width > height) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        button("PiP") { runCatching { host.enterPictureInPictureMode(PictureInPictureParams.Builder().build()) } }
        button("Lock") { lock(true) }
        button("Site") { touch.visibility = GONE; bar.visibility = GONE; site.visibility = VISIBLE }
        addView(bar, LayoutParams(-1, -2, Gravity.BOTTOM))
        addView(info, LayoutParams(-2, -2, Gravity.CENTER)); info.visibility = GONE
        addView(unlock, LayoutParams(-2, -2, Gravity.TOP or Gravity.END)); unlock.visibility = GONE
        addView(site, LayoutParams(-2, -2, Gravity.TOP or Gravity.END)); site.visibility = GONE
        unlock.setOnClickListener { lock(false) }
        site.setOnClickListener { touch.visibility = VISIBLE; site.visibility = GONE; showBar() }
        gestures(); showBar()
    }

    private fun lock(on: Boolean) {
        bar.visibility = if (on) GONE else VISIBLE
        unlock.visibility = if (on) VISIBLE else GONE
        touch.tag = on
    }

    private fun showBar() {
        removeCallbacks(hideBar)
        if (touch.tag != true && touch.visibility == VISIBLE) { bar.visibility = VISIBLE; postDelayed(hideBar, 3500) }
    }

    private fun show(t: String) {
        info.text = t; info.visibility = VISIBLE
        removeCallbacks(hideInfo); postDelayed(hideInfo, 800)
    }

    fun pip(on: Boolean) { if (on) { bar.visibility = GONE; info.visibility = GONE; touch.visibility = GONE } else { touch.visibility = VISIBLE; showBar() } }

    private fun gestures() {
        var mode = 0 // 1 seek, 2 brightness, 3 volume
        var volume = 0
        var light = 0.5f
        var seek = 0
        val detector = GestureDetector(host, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                mode = 0; seek = 0
                volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                light = host.window.attributes.screenBrightness.takeIf { it >= 0 } ?: 0.5f
                return true
            }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (bar.visibility == VISIBLE) bar.visibility = GONE else showBar()
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (touch.tag == true) return true
                val s = if (e.x > width / 2) 10 else -10
                send("seek:$s"); show("${if (s > 0) "+" else "−"}10s")
                return true
            }
            override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean {
                if (a == null || touch.tag == true) return true
                val x = b.x - a.x
                val y = a.y - b.y
                if (mode == 0) mode = if (abs(x) > abs(y)) 1 else if (a.x < width / 2) 2 else 3
                when (mode) {
                    1 -> { seek = (x / width * 120).toInt(); show("${seek}s") }
                    2 -> {
                        val v = (light + y / height).coerceIn(0.01f, 1f)
                        host.window.attributes = host.window.attributes.apply { screenBrightness = v }
                        show("Brightness ${(v * 100).toInt()}%")
                    }
                    3 -> {
                        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        val v = (volume + y / height * max).toInt().coerceIn(0, max)
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
                        show("Volume ${v * 100 / max}%")
                    }
                }
                return true
            }
        })
        touch.setOnTouchListener { _, e ->
            detector.onTouchEvent(e)
            if (e.action == MotionEvent.ACTION_UP && mode == 1 && seek != 0) send("seek:$seek")
            true
        }
    }

    companion object {
        const val SCRIPT = """(function(){if(!window.veilPlayer)return;
veilPlayer.onmessage=function(e){var f=document.fullscreenElement;if(!f)return;
var v=f.tagName==='VIDEO'?f:f.querySelector('video');if(!v)return;var p=e.data.split(':'),n=Number(p[1]);
if(p[0]==='seek')v.currentTime+=n;
if(p[0]==='toggle'){if(v.paused)v.play();else v.pause();}
if(p[0]==='speed')v.playbackRate=n;
if(p[0]==='fit')v.style.objectFit=v.style.objectFit==='cover'?'contain':'cover';};
veilPlayer.postMessage('ready');})();"""
    }
}
