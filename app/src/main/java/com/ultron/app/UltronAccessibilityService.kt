package com.ultron.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo

class UltronAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: UltronAccessibilityService? = null

        fun isEnabled(): Boolean = instance != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) {
        // Screen changes are read on demand via dumpActiveWindow().
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    fun doBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun doHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun doRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)

    fun doLockScreen(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        } else {
            false
        }
    }

    /** Conservative short tap gesture (50-100 ms) at real screen coordinates. */
    fun doTap(x: Int, y: Int, durationMs: Long = 80L): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val path = Path()
        path.moveTo(x.toFloat(), y.toFloat())
        path.lineTo((x + 1).toFloat(), (y + 1).toFloat())
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    /** Swipe gesture with 300-500 ms duration by default. */
    fun doSwipe(
        startX: Int,
        startY: Int,
        endX: Int,
        endY: Int,
        durationMs: Long = 450L
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val path = Path()
        path.moveTo(startX.toFloat(), startY.toFloat())
        path.lineTo(endX.toFloat(), endY.toFloat())
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    /** Scroll using real displayMetrics width/height, never hardcoded pixels. */
    fun doScroll(direction: String): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        val cx = (w * 0.5f).toInt()
        val cy = (h * 0.5f).toInt()
        val top = (h * 0.25f).toInt()
        val bottom = (h * 0.75f).toInt()
        val left = (w * 0.2f).toInt()
        val right = (w * 0.8f).toInt()
        val dir = direction.lowercase()
        if (dir.contains("down") || dir.contains("neeche")) {
            return doSwipe(cx, bottom, cx, top, 450L)
        }
        if (dir.contains("up") || dir.contains("upar")) {
            return doSwipe(cx, top, cx, bottom, 450L)
        }
        if (dir.contains("left") || dir.contains("baaye") || dir.contains("baye")) {
            return doSwipe(right, cy, left, cy, 400L)
        }
        if (dir.contains("right") || dir.contains("daaye") || dir.contains("daye")) {
            return doSwipe(left, cy, right, cy, 400L)
        }
        return doSwipe(cx, bottom, cx, top, 450L)
    }

    /**
     * Prefer ACTION_CLICK on a node whose text/contentDescription matches the
     * requested label. Fall back to a coordinate tap gesture if no node matches.
     */
    fun doTapOrClick(x: Int, y: Int, label: String): Boolean {
        if (label.trim().isNotEmpty() && clickNodeByText(label, 0)) {
            return true
        }
        return doTap(x, y)
    }

    /** Click the first clickable node whose text/description matches the query. */
    fun clickNodeByText(query: String, occurrence: Int = 0): Boolean {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return false
        val root = rootInActiveWindow ?: return false
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 300)

        if (q.contains("first video") || q.contains("pehla video") || q.contains("first reel")) {
            return clickFirstVideo(nodes)
        }

        var seen = 0
        for (node in nodes) {
            if (!node.isClickable || !matches(node, q)) continue
            if (seen == occurrence) {
                return performClickSafe(node)
            }
            seen++
        }
        // Fallback: matching non-clickable node with a clickable ancestor.
        for (node in nodes) {
            if (!matches(node, q)) continue
            var parent = node.parent
            var hops = 0
            while (parent != null && !parent.isClickable && hops < 5) {
                parent = parent.parent
                hops++
            }
            if (parent != null && parent.isClickable) {
                if (seen == occurrence) {
                    return performClickSafe(parent)
                }
                seen++
            }
        }
        return false
    }

    /** Heuristic: first visible video/reel card in the active window. */
    private fun clickFirstVideo(nodes: List<AccessibilityNodeInfo>): Boolean {
        val candidates = ArrayList<AccessibilityNodeInfo>()
        for (node in nodes) {
            if (!node.isClickable) continue
            val text = nodeText(node)
            val lower = text.lowercase()
            if (lower.contains("video") || lower.contains("reel") || lower.contains("watch")) {
                candidates.add(node)
            }
        }
        if (candidates.isEmpty()) {
            for (node in nodes) {
                if (!node.isClickable) continue
                val text = nodeText(node)
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                if (text.isNotEmpty() && bounds.width() > 100 && bounds.height() > 40) {
                    candidates.add(node)
                }
            }
        }
        if (candidates.isEmpty()) return false
        return performClickSafe(candidates[0])
    }

    /** Type into the focused editable node; fallback to any editable field. */
    fun doTypeText(text: String): Boolean {
        if (text.isEmpty()) return false
        val root = rootInActiveWindow ?: return false
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 300)

        var target: AccessibilityNodeInfo? = null
        for (node in nodes) {
            if (node.isEditable && node.isFocused && node.isEnabled) {
                target = node
                break
            }
        }
        if (target == null) {
            for (node in nodes) {
                if (node.isEditable && node.isEnabled) {
                    target = node
                    break
                }
            }
        }
        if (target == null) return false

        val args = Bundle()
        args.putCharSequence(
            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
            text
        )
        val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!ok) {
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }
        return true
    }

    /** Read the active full-screen node tree for screen understanding. */
    fun dumpActiveWindow(): String {
        val root = rootInActiveWindow
            ?: return "Accessibility rootInActiveWindow null. Accessibility service enabled honi chahiye."
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 250)
        val sb = StringBuilder()
        sb.append("Active screen (").append(nodes.size).append(" nodes):\n")
        var shown = 0
        for (i in nodes.indices) {
            val node = nodes[i]
            val text = nodeText(node)
            if (text.isEmpty() && !node.isClickable && !node.isEditable) continue
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            val cls = simpleClassName(node.className?.toString() ?: "")
            sb.append(i).append(" | ").append(cls)
                .append(" | T:").append(text.take(90))
                .append(" | click=").append(node.isClickable)
                .append(" | edit=").append(node.isEditable)
                .append(" | [").append(bounds.left).append(',').append(bounds.top)
                .append(' ').append(bounds.width()).append('x').append(bounds.height()).append("]\n")
            shown++
            if (shown >= 120) break
        }
        return sb.toString()
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo?,
        out: MutableList<AccessibilityNodeInfo>,
        max: Int
    ) {
        if (node == null || out.size >= max) return
        out.add(node)
        val count = node.childCount
        for (i in 0 until count) {
            collectNodes(node.getChild(i), out, max)
        }
    }

    private fun matches(node: AccessibilityNodeInfo, query: String): Boolean {
        return nodeText(node).lowercase().contains(query)
    }

    private fun nodeText(node: AccessibilityNodeInfo): String {
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        return if (text.isNotEmpty()) text else desc
    }

    private fun simpleClassName(full: String): String {
        val idx = full.lastIndexOf('.')
        return if (idx >= 0 && idx < full.length - 1) full.substring(idx + 1) else full
    }

    private fun performClickSafe(node: AccessibilityNodeInfo): Boolean {
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }
}
