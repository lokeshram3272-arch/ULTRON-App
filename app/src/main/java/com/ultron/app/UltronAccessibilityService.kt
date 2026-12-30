package com.ultron.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class UltronAccessibilityService : AccessibilityService() {

    data class ScreenElement(
        val index: Int,
        val label: String,
        val role: String,
        val clickable: Boolean,
        val editable: Boolean,
        val centerX: Int,
        val centerY: Int
    )

    data class ActionResult(val ok: Boolean, val message: String, val snapshot: String = "")

    companion object {
        @Volatile var instance: UltronAccessibilityService? = null
        fun isEnabled(): Boolean = instance != null

        /** True when Accessibility permission is ON, even if the service hasn't connected yet. */
        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            return try {
                val enabled = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ).orEmpty()
                enabled.split(':').any {
                    it.contains(context.packageName, ignoreCase = true) &&
                        it.contains(UltronAccessibilityService::class.java.simpleName, ignoreCase = true)
                }
            } catch (_: Exception) {
                false
            }
        }

        private val BLOCKED_KEYWORDS = listOf(
            "bank", "upi", "paytm", "phonepe", "gpay", "bhim", "paypal",
            "wallet", "credit", "debit", "netbank", "password", "authenticator",
            "otp", "secure", "keychain", "1password", "bitwarden", "lastpass"
        )

        fun isBlockedPackage(pkg: String?): Boolean {
            val p = (pkg ?: "").lowercase(Locale.getDefault())
            if (p.isBlank()) return false
            return BLOCKED_KEYWORDS.any { p.contains(it) }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        try {
            val info = serviceInfo ?: AccessibilityServiceInfo()
            info.flags = info.flags or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            serviceInfo = info
        } catch (_: Exception) {
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) { /* on-demand only */ }
    override fun onInterrupt() {}
    override fun onDestroy() { instance = null; super.onDestroy() }

    private fun currentPackage(): String = rootInActiveWindow?.packageName?.toString().orEmpty()

    private fun guard(action: String): ActionResult? {
        val pkg = currentPackage()
        return if (isBlockedPackage(pkg)) ActionResult(false, "Safety block: '$action' blocked on sensitive app ($pkg).", snapshotElements()) else null
    }

    fun doBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun doHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun doRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun doNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun doLockScreen(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) else false
    fun doScreenshot(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT) else false
    fun doPowerDialog(): Boolean = performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)

    fun screenWidth(): Int = resources.displayMetrics.widthPixels
    fun screenHeight(): Int = resources.displayMetrics.heightPixels

    fun doTap(x: Int, y: Int, durationMs: Long = 80L): Boolean {
        guard("tap")?.let { return false }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val w = screenWidth().coerceAtLeast(1)
        val h = screenHeight().coerceAtLeast(1)
        val sx = min(max(x, 0), w - 1).toFloat()
        val sy = min(max(y, 0), h - 1).toFloat()
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(min(sx + 1f, (w - 1).toFloat()), min(sy + 1f, (h - 1).toFloat()))
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun doSwipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Long = 450L): Boolean {
        guard("swipe")?.let { return false }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val w = screenWidth().coerceAtLeast(1)
        val h = screenHeight().coerceAtLeast(1)
        val path = Path().apply {
            moveTo(min(max(startX, 0), w - 1).toFloat(), min(max(startY, 0), h - 1).toFloat())
            lineTo(min(max(endX, 0), w - 1).toFloat(), min(max(endY, 0), h - 1).toFloat())
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun doScroll(direction: String): Boolean {
        guard("scroll")?.let { return false }
        val w = screenWidth()
        val h = screenHeight()
        val cx = (w * 0.5f).toInt()
        val cy = (h * 0.5f).toInt()
        val top = (h * 0.25f).toInt()
        val bottom = (h * 0.75f).toInt()
        val left = (w * 0.2f).toInt()
        val right = (w * 0.8f).toInt()
        return when (direction.lowercase(Locale.getDefault())) {
            "up", "upar", "oopar" -> doSwipe(cx, top, cx, bottom, 450L)
            "left", "baaye", "baye" -> doSwipe(right, cy, left, cy, 400L)
            "right", "daaye", "daye" -> doSwipe(left, cy, right, cy, 400L)
            else -> doSwipe(cx, bottom, cx, top, 450L) // down / neeche / niche
        }
    }

    fun doTapOrClick(x: Int, y: Int, label: String): Boolean {
        guard("tap")?.let { return false }
        val q = label.trim()
        if (q.isNotEmpty() && clickNodeByText(q, 0)) return true
        return doTap(x, y)
    }

    fun clickNodeByText(targetText: String, occurrence: Int = 0): Boolean {
        guard("tap_text")?.let { return false }
        val q = targetText.trim().lowercase(Locale.getDefault())
        if (q.isEmpty()) return false
        val root = rootInActiveWindow ?: return false
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 400)

        if (q.contains("first video") || q.contains("pehla video") || q.contains("first result")) {
            return clickFirstVideo(nodes)
        }

        var seen = 0
        for (node in nodes) {
            if (!node.isClickable || !matches(node, q)) continue
            if (seen == occurrence) return performClickSafe(node)
            seen++
        }
        for (node in nodes) {
            if (!matches(node, q)) continue
            var parent = node.parent
            var hops = 0
            while (parent != null && !parent.isClickable && hops < 6) { parent = parent.parent; hops++ }
            if (parent != null && parent.isClickable) {
                if (seen == occurrence) return performClickSafe(parent)
                seen++
            }
        }
        val best = nodes.firstOrNull { matches(it, q) } ?: return false
        val b = Rect(); best.getBoundsInScreen(b)
        return if (b.width() > 0 && b.height() > 0) doTap(b.centerX(), b.centerY()) else false
    }

    /** Safely taps WhatsApp's Send button by viewId or exact description without matching message text. */
    fun clickWhatsAppSendButton(): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString().orEmpty()
        if (!pkg.startsWith("com.whatsapp")) return false
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 400)
        val target = nodes.firstOrNull { n ->
            if (!n.isClickable || !n.isEnabled) return@firstOrNull false
            val id = n.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            id.endsWith(":id/send") ||
                desc.equals("Send", ignoreCase = true) ||
                desc.equals("भेजें", ignoreCase = true)
        } ?: return false
        return performClickSafe(target)
    }

    private fun clickFirstVideo(nodes: List<AccessibilityNodeInfo>): Boolean {
        val h = screenHeight()
        val candidates = nodes.filter { node ->
            if (!node.isClickable) return@filter false
            val b = Rect(); node.getBoundsInScreen(b)
            if (b.width() < 120 || b.height() < 60) return@filter false
            if (b.top < (h * 0.18f).toInt()) return@filter false
            val t = nodeText(node).lowercase(Locale.getDefault())
            t.contains("video") || t.contains("watch") || t.contains("views") || t.isNotBlank()
        }
        val best = candidates.minByOrNull { node -> val b = Rect(); node.getBoundsInScreen(b); b.top }
        if (best != null) return performClickSafe(best)
        // fallback: tap upper-middle content area (common YouTube results position)
        return doTap((screenWidth() * 0.5f).toInt(), (screenHeight() * 0.42f).toInt())
    }

    /** Visible non-empty screen text, capped around 600 chars, for voice screen reading. */
    fun readScreenText(maxChars: Int = 600): String {
        val root = rootInActiveWindow ?: return ""
        val pkg = root.packageName?.toString().orEmpty()
        if (isBlockedPackage(pkg)) return ""
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 400)
        val seen = HashSet<String>()
        val sb = StringBuilder()
        for (node in nodes) {
            val text = listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
                .map { it.replace('\n', ' ').replace(Regex("\\s+"), " ").trim() }
                .firstOrNull { it.isNotEmpty() } ?: continue
            val key = text.lowercase(Locale.getDefault())
            if (!seen.add(key)) continue
            if (sb.isNotEmpty()) sb.append(". ")
            sb.append(text.take(120))
            if (sb.length >= maxChars) break
        }
        val out = sb.toString().trim()
        return if (out.length > maxChars) out.take(maxChars).trimEnd() + "..." else out
    }

    fun doTypeText(text: String): Boolean {
        guard("type")?.let { return false }
        if (text.isEmpty()) return false
        val root = rootInActiveWindow ?: return false
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 400)
        var target: AccessibilityNodeInfo? = nodes.firstOrNull { it.isEditable && it.isFocused && it.isEnabled }
        if (target == null) target = nodes.firstOrNull { it.isEditable && it.isEnabled }
        if (target == null) return false
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!ok) {
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }
        return true
    }

    fun snapshotElements(maxItems: Int = 35): String {
        val root = rootInActiveWindow ?: return "SCREEN: unavailable (Accessibility root is null)"
        val pkg = root.packageName?.toString().orEmpty()
        if (isBlockedPackage(pkg)) return "SCREEN: blocked($pkg) - safety mode"
        val w = screenWidth().coerceAtLeast(1)
        val h = screenHeight().coerceAtLeast(1)
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 500)
        val elements = ArrayList<ScreenElement>()
        val seen = HashSet<String>()
        for (node in nodes) {
            val label = nodeText(node).replace("\n", " ").trim()
            val clickable = node.isClickable
            val editable = node.isEditable
            val scrollable = node.isScrollable
            if (!clickable && !editable && !scrollable && label.isBlank()) continue
            val b = Rect(); node.getBoundsInScreen(b)
            if (b.width() <= 0 || b.height() <= 0) continue
            if (b.bottom < 0 || b.right < 0 || b.top > h || b.left > w) continue
            val cx = ((b.centerX().toFloat() / w) * 1000).toInt().coerceIn(0, 1000)
            val cy = ((b.centerY().toFloat() / h) * 1000).toInt().coerceIn(0, 1000)
            val key = "${label.lowercase(Locale.getDefault())}|$cx|$cy|$clickable|$editable"
            if (!seen.add(key)) continue
            val role = when { editable -> "input"; scrollable && !clickable -> "scroll"; clickable -> "tap"; else -> "text" }
            elements.add(ScreenElement(elements.size + 1, if (label.isBlank()) role else label.take(60), role, clickable, editable, cx, cy))
            if (elements.size >= maxItems) break
        }
        val sb = StringBuilder()
        sb.append("SCREEN pkg=").append(pkg).append(" size=").append(w).append('x').append(h)
            .append(" elements=").append(elements.size).append('\n')
        for (e in elements) {
            sb.append(e.index).append(". [").append(e.role).append("] \"")
                .append(e.label.replace('"', '\'')).append("\" @(")
                .append(e.centerX).append(',').append(e.centerY).append(")\n")
        }
        if (elements.isEmpty()) sb.append("(no actionable elements found)\n")
        return sb.toString().trimEnd()
    }

    fun snapshotElementsList(maxItems: Int = 35): List<ScreenElement> {
        val root = rootInActiveWindow ?: return emptyList()
        val pkg = root.packageName?.toString().orEmpty()
        if (isBlockedPackage(pkg)) return emptyList()
        val w = screenWidth().coerceAtLeast(1)
        val h = screenHeight().coerceAtLeast(1)
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 500)
        val out = ArrayList<ScreenElement>()
        val seen = HashSet<String>()
        for (node in nodes) {
            val label = nodeText(node).replace("\n", " ").trim()
            val clickable = node.isClickable
            val editable = node.isEditable
            val scrollable = node.isScrollable
            if (!clickable && !editable && !scrollable && label.isBlank()) continue
            val b = Rect(); node.getBoundsInScreen(b)
            if (b.width() <= 0 || b.height() <= 0) continue
            val cx = ((b.centerX().toFloat() / w) * 1000).toInt().coerceIn(0, 1000)
            val cy = ((b.centerY().toFloat() / h) * 1000).toInt().coerceIn(0, 1000)
            val key = "${label.lowercase(Locale.getDefault())}|$cx|$cy|$clickable|$editable"
            if (!seen.add(key)) continue
            val role = when { editable -> "input"; scrollable && !clickable -> "scroll"; clickable -> "tap"; else -> "text" }
            out.add(ScreenElement(out.size + 1, if (label.isBlank()) role else label.take(60), role, clickable, editable, cx, cy))
            if (out.size >= maxItems) break
        }
        return out
    }

    fun tapNormalized(nx: Int, ny: Int): ActionResult {
        guard("tap")?.let { return it }
        val x = ((nx.coerceIn(0, 1000) / 1000f) * screenWidth()).toInt()
        val y = ((ny.coerceIn(0, 1000) / 1000f) * screenHeight()).toInt()
        val ok = doTap(x, y)
        return ActionResult(ok, if (ok) "Tapped normalized ($nx,$ny)." else "Tap failed.", snapshotElements())
    }

    fun performAndSnapshot(name: String, block: () -> Boolean): ActionResult {
        guard(name)?.let { return it }
        val ok = try { block() } catch (e: Exception) { return ActionResult(false, "$name error: ${e.message}", snapshotElements()) }
        val snap = snapshotElements()
        return ActionResult(ok, if (ok) "$name: ok" else "$name: failed", snap)
    }

    fun dumpActiveWindow(): String = snapshotElements(60)

    private fun collectNodes(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>, max: Int) {
        if (node == null || out.size >= max) return
        out.add(node)
        for (i in 0 until node.childCount) collectNodes(node.getChild(i), out, max)
    }

    private fun matches(node: AccessibilityNodeInfo, query: String): Boolean {
        val t = nodeText(node).lowercase(Locale.getDefault())
        if (t.isEmpty()) return false
        return t.contains(query) || query.contains(t)
    }

    private fun nodeText(node: AccessibilityNodeInfo): String {
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) node.hintText?.toString()?.trim().orEmpty() else ""
        val id = node.viewIdResourceName?.substringAfterLast('/')?.replace('_', ' ')?.trim().orEmpty()
        return when {
            text.isNotEmpty() -> text
            desc.isNotEmpty() -> desc
            hint.isNotEmpty() -> hint
            else -> id
        }
    }

    private fun performClickSafe(node: AccessibilityNodeInfo): Boolean {
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (ok) return true
        val b = Rect(); node.getBoundsInScreen(b)
        return if (b.width() > 0 && b.height() > 0) doTap(b.centerX(), b.centerY()) else false
    }
}
