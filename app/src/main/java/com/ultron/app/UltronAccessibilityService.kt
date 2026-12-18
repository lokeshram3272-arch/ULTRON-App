package com.ultron.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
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
        val centerY: Int,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    )

    data class ActionResult(
        val ok: Boolean,
        val message: String,
        val elements: List<ScreenElement> = emptyList(),
        val snapshot: String = ""
    )

    companion object {
        @Volatile
        var instance: UltronAccessibilityService? = null

        fun isEnabled(): Boolean = instance != null

        // Safety blocklist: never automate banking/payment/password/OTP-sensitive apps.
        private val BLOCKED_PACKAGES = setOf(
            "com.google.android.apps.nbu.paisa.user", // GPay
            "com.phonepe.app",
            "net.one97.paytm",
            "in.org.npci.upiapp",
            "com.whatsapp.w4b", // optional business caution? keep allowed? no, it's not banking
            "com.android.vending.billing" // not a real package; placeholder ignored
        )
        private val BLOCKED_KEYWORDS = listOf(
            "bank", "upi", "paytm", "phonepe", "gpay", "bhim", "paypal",
            "wallet", "credit", "debit", "netbank", "password", "authenticator",
            "otp", "secure", "keychain", "1password", "bitwarden", "lastpass"
        )

        fun isBlockedPackage(pkg: String?): Boolean {
            val p = (pkg ?: "").lowercase(Locale.getDefault())
            if (p.isBlank()) return false
            if (p in BLOCKED_PACKAGES) return true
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

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // On-demand reads only.
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    private fun currentPackage(): String {
        return rootInActiveWindow?.packageName?.toString().orEmpty()
    }

    private fun blockedResult(action: String): ActionResult {
        val pkg = currentPackage()
        return ActionResult(false, "Safety block: '$action' blocked on sensitive app ($pkg).", snapshot = "BLOCKED:$pkg")
    }

    private fun guard(action: String): ActionResult? {
        if (isBlockedPackage(currentPackage())) return blockedResult(action)
        return null
    }

    fun doBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun doHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun doRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun doNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)

    fun doScreenshot(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
        } else false
    }

    fun screenWidth(): Int = resources.displayMetrics.widthPixels
    fun screenHeight(): Int = resources.displayMetrics.heightPixels

    fun doLockScreen(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        } else false
    }

    /** Conservative short tap gesture (50-100 ms) at real screen coordinates. */
    fun doTap(x: Int, y: Int, durationMs: Long = 80L): Boolean {
        guard("tap")?.let { return false }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val w = screenWidth().coerceAtLeast(1)
        val h = screenHeight().coerceAtLeast(1)
        val sx = min(max(x, 0), w - 1)
        val sy = min(max(y, 0), h - 1)
        val path = Path()
        path.moveTo(sx.toFloat(), sy.toFloat())
        path.lineTo((sx + 1).toFloat().coerceAtMost((w - 1).toFloat()), (sy + 1).toFloat().coerceAtMost((h - 1).toFloat()))
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    /** Swipe gesture with 300-500 ms duration by default. */
    fun doSwipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Long = 450L): Boolean {
        guard("swipe")?.let { return false }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val w = screenWidth().coerceAtLeast(1)
        val h = screenHeight().coerceAtLeast(1)
        val path = Path()
        path.moveTo(min(max(startX, 0), w - 1).toFloat(), min(max(startY, 0), h - 1).toFloat())
        path.lineTo(min(max(endX, 0), w - 1).toFloat(), min(max(endY, 0), h - 1).toFloat())
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    /** Scroll using real displayMetrics width/height, never hardcoded pixels. */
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
        val dir = direction.lowercase(Locale.getDefault())
        return when {
            dir.contains("down") || dir.contains("neeche") || dir.contains("niche") -> doSwipe(cx, bottom, cx, top, 450L)
            dir.contains("up") || dir.contains("upar") || dir.contains("oopar") -> doSwipe(cx, top, cx, bottom, 450L)
            dir.contains("left") || dir.contains("baaye") || dir.contains("baye") -> doSwipe(right, cy, left, cy, 400L)
            dir.contains("right") || dir.contains("daaye") || dir.contains("daye") -> doSwipe(left, cy, right, cy, 400L)
            else -> doSwipe(cx, bottom, cx, top, 450L)
        }
    }

    fun doTapOrClick(x: Int, y: Int, label: String): Boolean {
        guard("tap")?.let { return false }
        if (label.trim().isNotEmpty() && clickNodeByText(label, 0)) return true
        return doTap(x, y)
    }

    fun clickNodeByText(query: String, occurrence: Int = 0): Boolean {
        guard("tap_text")?.let { return false }
        val q = query.trim().lowercase(Locale.getDefault())
        if (q.isEmpty()) return false
        val root = rootInActiveWindow ?: return false
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 350)

        if (q.contains("first video") || q.contains("pehla video") || q.contains("first reel")) {
            return clickFirstVideo(nodes)
        }

        var seen = 0
        for (node in nodes) {
            if (!node.isClickable || !matches(node, q)) continue
            if (seen == occurrence) return performClickSafe(node)
            seen++
        }
        // Fallback: matching non-clickable node with clickable ancestor.
        for (node in nodes) {
            if (!matches(node, q)) continue
            var parent = node.parent
            var hops = 0
            while (parent != null && !parent.isClickable && hops < 6) {
                parent = parent.parent
                hops++
            }
            if (parent != null && parent.isClickable) {
                if (seen == occurrence) return performClickSafe(parent)
                seen++
            }
        }
        // Last fallback: tap center of best matching node bounds.
        val best = nodes.firstOrNull { matches(it, q) }
        if (best != null) {
            val b = Rect()
            best.getBoundsInScreen(b)
            if (b.width() > 0 && b.height() > 0) return doTap(b.centerX(), b.centerY())
        }
        return false
    }

    private fun clickFirstVideo(nodes: List<AccessibilityNodeInfo>): Boolean {
        val candidates = ArrayList<AccessibilityNodeInfo>()
        for (node in nodes) {
            if (!node.isClickable) continue
            val text = nodeText(node).lowercase(Locale.getDefault())
            if (text.contains("video") || text.contains("reel") || text.contains("watch")) candidates.add(node)
        }
        if (candidates.isEmpty()) {
            for (node in nodes) {
                if (!node.isClickable) continue
                val text = nodeText(node)
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                if (text.isNotEmpty() && bounds.width() > 120 && bounds.height() > 60 && bounds.top > screenHeight() * 0.15f) {
                    candidates.add(node)
                }
            }
        }
        return candidates.firstOrNull()?.let { performClickSafe(it) } ?: false
    }

    fun doTypeText(text: String): Boolean {
        guard("type")?.let { return false }
        if (text.isEmpty()) return false
        val root = rootInActiveWindow ?: return false
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 350)

        var target: AccessibilityNodeInfo? = nodes.firstOrNull { it.isEditable && it.isFocused && it.isEnabled }
        if (target == null) target = nodes.firstOrNull { it.isEditable && it.isEnabled }
        if (target == null) return false

        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!ok) {
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }
        return true
    }

    /** Compact numbered snapshot with normalized 0-1000 grid coordinates (VoxPilot-style). */
    fun snapshotElements(maxItems: Int = 35): String {
        val root = rootInActiveWindow ?: return "SCREEN: unavailable (Accessibility root is null)"
        val pkg = root.packageName?.toString().orEmpty()
        if (isBlockedPackage(pkg)) return "SCREEN: blocked($pkg) - safety mode"
        val w = screenWidth().coerceAtLeast(1)
        val h = screenHeight().coerceAtLeast(1)
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 400)
        val elements = ArrayList<ScreenElement>()
        val seen = HashSet<String>()
        for (node in nodes) {
            val label = nodeText(node).replace("\n", " ").trim()
            val clickable = node.isClickable
            val editable = node.isEditable
            val scrollable = node.isScrollable
            if (!clickable && !editable && !scrollable && label.isBlank()) continue
            val b = Rect()
            node.getBoundsInScreen(b)
            if (b.width() <= 0 || b.height() <= 0) continue
            if (b.bottom < 0 || b.right < 0 || b.top > h || b.left > w) continue
            val key = "${label.lowercase(Locale.getDefault())}|${b.centerX()}|${b.centerY()}|$clickable|$editable"
            if (!seen.add(key)) continue
            val role = when {
                editable -> "input"
                scrollable && !clickable -> "scroll"
                clickable -> "tap"
                else -> "text"
            }
            val cx = ((b.centerX().toFloat() / w) * 1000).toInt().coerceIn(0, 1000)
            val cy = ((b.centerY().toFloat() / h) * 1000).toInt().coerceIn(0, 1000)
            elements.add(
                ScreenElement(
                    index = elements.size + 1,
                    label = if (label.isBlank()) role else label.take(60),
                    role = role,
                    clickable = clickable,
                    editable = editable,
                    centerX = cx,
                    centerY = cy,
                    left = ((b.left.toFloat() / w) * 1000).toInt().coerceIn(0, 1000),
                    top = ((b.top.toFloat() / h) * 1000).toInt().coerceIn(0, 1000),
                    right = ((b.right.toFloat() / w) * 1000).toInt().coerceIn(0, 1000),
                    bottom = ((b.bottom.toFloat() / h) * 1000).toInt().coerceIn(0, 1000)
                )
            )
            if (elements.size >= maxItems) break
        }
        val sb = StringBuilder()
        sb.append("SCREEN pkg=").append(pkg).append(" size=").append(w).append('x').append(h)
            .append(" elements=").append(elements.size).append('\n')
        for (e in elements) {
            sb.append(e.index).append(". [").append(e.role).append("] ")
                .append('"').append(e.label.replace('"', '\'')).append('"')
                .append(" @(").append(e.centerX).append(',').append(e.centerY).append(")")
                .append(" box[").append(e.left).append(',').append(e.top).append('-')
                .append(e.right).append(',').append(e.bottom).append("]")
                .append('\n')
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
        collectNodes(root, nodes, 400)
        val elements = ArrayList<ScreenElement>()
        val seen = HashSet<String>()
        for (node in nodes) {
            val label = nodeText(node).replace("\n", " ").trim()
            val clickable = node.isClickable
            val editable = node.isEditable
            val scrollable = node.isScrollable
            if (!clickable && !editable && !scrollable && label.isBlank()) continue
            val b = Rect()
            node.getBoundsInScreen(b)
            if (b.width() <= 0 || b.height() <= 0) continue
            val key = "${label.lowercase(Locale.getDefault())}|${b.centerX()}|${b.centerY()}|$clickable|$editable"
            if (!seen.add(key)) continue
            val role = when { editable -> "input"; scrollable && !clickable -> "scroll"; clickable -> "tap"; else -> "text" }
            elements.add(ScreenElement(elements.size + 1, if (label.isBlank()) role else label.take(60), role, clickable, editable,
                ((b.centerX().toFloat()/w)*1000).toInt().coerceIn(0,1000), ((b.centerY().toFloat()/h)*1000).toInt().coerceIn(0,1000),
                ((b.left.toFloat()/w)*1000).toInt().coerceIn(0,1000), ((b.top.toFloat()/h)*1000).toInt().coerceIn(0,1000),
                ((b.right.toFloat()/w)*1000).toInt().coerceIn(0,1000), ((b.bottom.toFloat()/h)*1000).toInt().coerceIn(0,1000)))
            if (elements.size >= maxItems) break
        }
        return elements
    }

    fun tapNormalized(nx: Int, ny: Int): ActionResult {
        guard("tap")?.let { return it }
        val x = ((nx.coerceIn(0, 1000) / 1000f) * screenWidth()).toInt()
        val y = ((ny.coerceIn(0, 1000) / 1000f) * screenHeight()).toInt()
        val ok = doTap(x, y)
        return ActionResult(ok, if (ok) "Tapped normalized ($nx,$ny) -> px ($x,$y)." else "Tap failed.", snapshot = snapshotElements())
    }

    fun performAndSnapshot(name: String, block: () -> Boolean): ActionResult {
        guard(name)?.let { return it }
        val ok = try { block() } catch (e: Exception) { return ActionResult(false, "$name error: ${e.message}", snapshot = snapshotElements()) }
        val snap = snapshotElements()
        return ActionResult(ok, if (ok) "$name: ok" else "$name: failed", snapshot = snap)
    }

    /** Read the active full-screen node tree for screen understanding. */
    fun dumpActiveWindow(): String {
        val root = rootInActiveWindow ?: return "Accessibility root is null. Enable Ultron Android Automation."
        val pkg = root.packageName?.toString().orEmpty()
        if (isBlockedPackage(pkg)) return "Blocked sensitive app ($pkg). Automation disabled for safety."
        return snapshotElements(60)
    }

    private fun collectNodes(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>, max: Int) {
        if (node == null || out.size >= max) return
        out.add(node)
        val count = node.childCount
        for (i in 0 until count) {
            collectNodes(node.getChild(i), out, max)
        }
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
        val b = Rect()
        node.getBoundsInScreen(b)
        return if (b.width() > 0 && b.height() > 0) doTap(b.centerX(), b.centerY()) else false
    }
}
