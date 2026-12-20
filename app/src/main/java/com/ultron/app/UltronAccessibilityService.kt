package com.ultron.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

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

        private val BLOCKLIST = listOf(
            "bank", "paypal", "phonepe", "paytm", "gpay", "google pay", "upi",
            "wallet", "password", "passcode", "vault", "authenticator", "cred"
        )

        fun isBlockedPackage(packageName: String): Boolean {
            val value = packageName.lowercase(Locale.getDefault())
            return BLOCKLIST.any { token -> value.contains(token) }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        instance = this
        val info = serviceInfo ?: AccessibilityServiceInfo()
        info.eventTypes = AccessibilityEvent.TYPES_ALL_MASK
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
        info.flags = info.flags or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
            AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        serviceInfo = info
        super.onServiceConnected()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Snapshots are taken on demand; no background event processing needed.
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun screenWidth(): Int = resources.displayMetrics.widthPixels

    fun screenHeight(): Int = resources.displayMetrics.heightPixels

    fun performAndSnapshot(label: String, action: () -> Boolean): ActionResult {
        val ok = try {
            action()
        } catch (_: Exception) {
            false
        }
        val elements = snapshotElementsList(20)
        return ActionResult(
            ok = ok,
            message = if (ok) "$label done." else "$label failed.",
            elements = elements,
            snapshot = snapshotElements(20)
        )
    }

    fun doBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun doHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    fun doRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)

    fun doNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)

    fun doLockScreen(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        return performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
    }

    fun doScreenshot(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        return try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        try {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                screenshot.hardwareBuffer.close()
                            }
                        } catch (_: Exception) {
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                    }
                }
            )
            true
        } catch (_: Exception) {
            false
        }
    }

    fun doScroll(direction: String): Boolean {
        val w = screenWidth().toFloat()
        val h = screenHeight().toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val path = Path()
        when (direction.lowercase(Locale.getDefault())) {
            "up" -> {
                path.moveTo(cx, h * 0.78f)
                path.lineTo(cx, h * 0.22f)
            }
            "left" -> {
                path.moveTo(w * 0.80f, cy)
                path.lineTo(w * 0.20f, cy)
            }
            "right" -> {
                path.moveTo(w * 0.20f, cy)
                path.lineTo(w * 0.80f, cy)
            }
            else -> {
                path.moveTo(cx, h * 0.22f)
                path.lineTo(cx, h * 0.78f)
            }
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 350)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, mainHandler)
    }

    fun doTapOrClick(x: Int, y: Int, label: String = ""): Boolean {
        if (label.isNotBlank() && clickNodeByText(label, 0)) return true
        val path = Path()
        path.moveTo(x.toFloat(), y.toFloat())
        path.lineTo(x.toFloat(), y.toFloat())
        val stroke = GestureDescription.StrokeDescription(path, 0, 90)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, mainHandler)
    }

    fun tapNormalized(x: Int, y: Int): ActionResult {
        val px = (x.coerceIn(0, 1000) * screenWidth()) / 1000
        val py = (y.coerceIn(0, 1000) * screenHeight()) / 1000
        return performAndSnapshot("tap:$px,$py") { doTapOrClick(px, py, "") }
    }

    fun clickNodeByText(text: String, occurrence: Int = 0): Boolean {
        if (text.isBlank()) return false
        val root = rootInActiveWindow ?: return false
        val needle = text.lowercase(Locale.getDefault()).trim()
        val matches = ArrayList<AccessibilityNodeInfo>()
        collectMatching(root, needle, matches, 0)
        val target = (if (occurrence > 0) matches.getOrNull(occurrence) else matches.firstOrNull())
            ?: return false
        return clickChain(target)
    }

    fun doTypeText(text: String): Boolean {
        if (text.isEmpty()) return false
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val target = if (focused != null && focused.isEditable) {
            focused
        } else {
            findFirstEditable(root, 0)
        } ?: return false
        val args = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                text
            )
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun snapshotElements(limit: Int = 30): String {
        val elements = snapshotElementsList(limit)
        if (elements.isEmpty()) return "No accessible elements on screen."
        return elements.joinToString("\n") { item ->
            "${item.index}. ${item.role}: ${item.label} " +
                "[clickable=${item.clickable}, editable=${item.editable}, " +
                "center=${item.centerX},${item.centerY}]"
        }
    }

    fun snapshotElementsList(limit: Int = 30): List<ScreenElement> {
        val root = rootInActiveWindow ?: return emptyList()
        val out = ArrayList<ScreenElement>()
        collectSnapshot(root, out, limit.coerceAtLeast(1), 0)
        return out
    }

    private fun collectMatching(
        node: AccessibilityNodeInfo?,
        needle: String,
        out: MutableList<AccessibilityNodeInfo>,
        depth: Int
    ) {
        if (node == null || depth > 32 || out.size >= 40) return
        val label = nodeLabel(node)
        if (label.isNotEmpty() && label.lowercase(Locale.getDefault()).contains(needle)) {
            out.add(node)
        }
        val count = node.childCount
        for (i in 0 until count) {
            collectMatching(node.getChild(i), needle, out, depth + 1)
        }
    }

    private fun clickChain(node: AccessibilityNodeInfo?): Boolean {
        var current = node
        var hops = 0
        while (current != null && hops < 8) {
            if (current.isClickable && current.isEnabled) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
            hops++
        }
        return false
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (node == null || depth > 32) return null
        if (node.isEditable && node.isEnabled) return node
        val count = node.childCount
        for (i in 0 until count) {
            val found = findFirstEditable(node.getChild(i), depth + 1)
            if (found != null) return found
        }
        return null
    }

    private fun collectSnapshot(
        node: AccessibilityNodeInfo?,
        out: MutableList<ScreenElement>,
        limit: Int,
        depth: Int
    ) {
        if (node == null || depth > 32 || out.size >= limit) return
        val label = nodeLabel(node)
        if (label.isNotEmpty()) {
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            out.add(
                ScreenElement(
                    index = out.size + 1,
                    label = label.take(120),
                    role = node.className?.toString()?.substringAfterLast('.').orEmpty().ifEmpty { "View" },
                    clickable = node.isClickable,
                    editable = node.isEditable,
                    centerX = bounds.centerX(),
                    centerY = bounds.centerY(),
                    left = bounds.left,
                    top = bounds.top,
                    right = bounds.right,
                    bottom = bounds.bottom
                )
            )
        }
        val count = node.childCount
        for (i in 0 until count) {
            collectSnapshot(node.getChild(i), out, limit, depth + 1)
        }
    }

    private fun nodeLabel(node: AccessibilityNodeInfo): String {
        val text = node.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) return text
        val description = node.contentDescription?.toString()?.trim().orEmpty()
        if (description.isNotEmpty()) return description
        val id = node.viewIdResourceName?.substringAfterLast('/').orEmpty()
        return id.replace('_', ' ').trim()
    }
}
