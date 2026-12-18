package com.ultron.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Local IPC bridge for ultron.py (Termux).
 * Example:
 * am broadcast -a com.ultron.app.CMD -n com.ultron.app/.CommandReceiver --es action tap_text --es text Install
 */
class CommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = (intent?.getStringExtra("action") ?: "").trim().lowercase()
        val svc = UltronAccessibilityService.instance
        Log.i("UltronCmd", "action=$action")

        fun ok(msg: String) { resultData = "ok:$msg" }
        fun err(msg: String) { resultData = "error:$msg" }
        fun okWith(msg: String, snap: String) {
            val body = "$msg\n$snap"
            resultData = "ok:" + body.take(900)
        }

        if (action.isEmpty()) { err("missing action"); return }

        if (svc == null) {
            when (action) {
                "ping" -> { ok("pong-no-accessibility"); return }
                else -> { err("AccessibilityService OFF. Enable Ultron in Accessibility settings."); return }
            }
        }

        when (action) {
            "ping" -> ok("pong")
            "back" -> {
                val r = svc.performAndSnapshot("back") { svc.doBack() }
                if (r.ok) okWith(r.message, r.snapshot) else err(r.message + "\n" + r.snapshot)
            }
            "home" -> {
                val r = svc.performAndSnapshot("home") { svc.doHome() }
                if (r.ok) okWith(r.message, r.snapshot) else err(r.message + "\n" + r.snapshot)
            }
            "recents" -> {
                val r = svc.performAndSnapshot("recents") { svc.doRecents() }
                if (r.ok) okWith(r.message, r.snapshot) else err(r.message + "\n" + r.snapshot)
            }
            "notifications" -> {
                val r = svc.performAndSnapshot("notifications") { svc.doNotifications() }
                if (r.ok) okWith(r.message, r.snapshot) else err(r.message + "\n" + r.snapshot)
            }
            "screenshot" -> {
                val r = svc.performAndSnapshot("screenshot") { svc.doScreenshot() }
                if (r.ok) okWith(r.message, r.snapshot) else err(r.message)
            }
            "lock", "lock_screen" -> {
                val r = svc.performAndSnapshot("lock") { svc.doLockScreen() }
                if (r.ok) okWith(r.message, r.snapshot) else err(r.message)
            }
            "scroll" -> {
                val dir = intent.getStringExtra("direction") ?: intent.getStringExtra("text") ?: "down"
                val r = svc.performAndSnapshot("scroll:$dir") { svc.doScroll(dir) }
                if (r.ok) okWith(r.message, r.snapshot) else err(r.message + "\n" + r.snapshot)
            }
            "tap", "tap_xy", "click" -> {
                val xRaw = intent.getStringExtra("x")
                val yRaw = intent.getStringExtra("y")
                val normalized = intent.getStringExtra("normalized")?.lowercase() == "true" ||
                    ((xRaw?.toIntOrNull() ?: -1) in 0..1000 && (yRaw?.toIntOrNull() ?: -1) in 0..1000 &&
                        (intent.getStringExtra("space")?.lowercase() == "norm" || intent.getStringExtra("space")?.lowercase() == "1000"))
                if (normalized && xRaw != null && yRaw != null) {
                    val r = svc.tapNormalized(xRaw.toIntOrNull() ?: 0, yRaw.toIntOrNull() ?: 0)
                    if (r.ok) okWith(r.message, r.snapshot) else err(r.message + "\n" + r.snapshot)
                    return
                }
                val x = parseCoord(xRaw, svc.screenWidth())
                val y = parseCoord(yRaw, svc.screenHeight())
                if (x == null || y == null) { err("tap needs x,y (pixels or % or normalized 0-1000 with space=norm)"); return }
                val label = intent.getStringExtra("label") ?: intent.getStringExtra("text") ?: ""
                val r = svc.performAndSnapshot("tap:$x,$y") { svc.doTapOrClick(x, y, label) }
                if (r.ok) okWith(r.message, r.snapshot) else err(r.message + "\n" + r.snapshot)
            }
            "tap_text", "find_and_tap", "click_text" -> {
                val text = intent.getStringExtra("text")
                    ?: intent.getStringExtra("query")
                    ?: intent.getStringExtra("label")
                    ?: ""
                if (text.isBlank()) { err("tap_text needs text"); return }
                val okTap = svc.clickNodeByText(text, 0)
                val snap = svc.snapshotElements()
                if (okTap) okWith("tapped:$text", snap) else err("text not found:$text\n$snap")
            }
            "type", "type_text", "input_text" -> {
                val text = intent.getStringExtra("text") ?: ""
                if (text.isBlank()) { err("type_text needs text"); return }
                val okType = svc.doTypeText(text)
                val snap = svc.snapshotElements()
                if (okType) okWith("typed", snap) else err("no focused editable field\n$snap")
            }
            "read_screen", "snapshot", "elements" -> {
                val dump = svc.snapshotElements(40)
                resultData = "ok:" + dump.take(900)
            }
            "open_app" -> {
                val pkg = intent.getStringExtra("package") ?: ""
                if (pkg.isBlank()) { err("open_app needs package"); return }
                if (UltronAccessibilityService.isBlockedPackage(pkg)) { err("blocked sensitive package:$pkg"); return }
                val launch = context.packageManager.getLaunchIntentForPackage(pkg)
                if (launch == null) { err("no launch intent:$pkg"); return }
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                ok("opened:$pkg")
            }
            else -> err("unknown action:$action")
        }
    }

    private fun parseCoord(raw: String?, total: Int): Int? {
        val s = (raw ?: "").trim().lowercase()
        if (s.isEmpty()) return null
        return try {
            when {
                s.endsWith("%") -> ((s.removeSuffix("%").trim().toDouble() / 100.0) * total).toInt()
                s == "center" || s == "middle" -> (total * 0.5).toInt()
                s == "top" || s == "left" -> (total * 0.2).toInt()
                s == "bottom" || s == "right" -> (total * 0.8).toInt()
                else -> {
                    val v = s.toDouble()
                    if (v > 0 && v <= 1.0) (v * total).toInt() else v.toInt()
                }
            }
        } catch (_: Exception) { null }
    }
}
