package app.veil

import java.io.File
import java.net.URL
import kotlin.concurrent.thread

/** Blocks ad hosts using a built-in list plus the StevenBlack hosts list, refreshed weekly. */
object Blocker {
    private const val LIST = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"
    private val base = hashSetOf("doubleclick.net", "googlesyndication.com", "google-analytics.com",
        "googletagmanager.com", "googleadservices.com", "adservice.google.com", "imasdk.googleapis.com",
        "2mdn.net", "facebook.net", "scorecardresearch.com", "taboola.com", "outbrain.com", "criteo.com",
        "adnxs.com", "hotjar.com", "exoclick.com", "popads.net", "propellerads.com", "adsterra.com")
    @Volatile private var extra: Set<String> = emptySet()
    @Volatile var on = true

    fun load(dir: File) = thread {
        val file = File(dir, "hosts.txt")
        fun read() { if (file.exists()) extra = file.useLines { parse(it) } }
        runCatching { read() }
        if (System.currentTimeMillis() - file.lastModified() > 7 * 86_400_000L) runCatching {
            val temp = File(dir, "hosts.tmp")
            URL(LIST).openStream().use { i -> temp.outputStream().use { i.copyTo(it) } }
            temp.renameTo(file); read()
        }
    }

    fun parse(lines: Sequence<String>): Set<String> =
        lines.filter { it.startsWith("0.0.0.0 ") }.map { it.substring(8).substringBefore('#').trim() }
            .filter { it != "0.0.0.0" }.toHashSet()

    fun blocks(host: String): Boolean {
        if (!on) return false
        var h = host.lowercase()
        while ('.' in h) {
            if (h in base || h in extra) return true
            h = h.substringAfter('.')
        }
        return false
    }

    /** YouTube serves ads from its own domains, so they are skipped inside the page. */
    const val YOUTUBE = """(function(){var muted=false;
setInterval(function(){var r=document.documentElement;if(!r)return;
if(!document.getElementById('veil-css')){var s=document.createElement('style');s.id='veil-css';
s.textContent='ytd-ad-slot-renderer,ytm-promoted-sparkles-web-renderer,ytd-promoted-sparkles-web-renderer,#player-ads,#masthead-ad,.ytp-ad-overlay-container{display:none!important}';r.appendChild(s);}
var v=document.querySelector('.ad-showing video');
if(v){if(!v.muted){v.muted=true;muted=true;}if(isFinite(v.duration))v.currentTime=v.duration;
var b=document.querySelector('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button');if(b)b.click();}
else if(muted){var m=document.querySelector('video');if(m)m.muted=false;muted=false;}},300);})();"""
}
