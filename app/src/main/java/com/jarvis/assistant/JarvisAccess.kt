package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Lets Jarvis read the screen and tap / type / scroll inside other apps.
 * The user must enable it manually in Settings > Accessibility.
 */
class JarvisAccess : AccessibilityService() {

    class UiNode(
        val index: Int,
        val label: String,
        val clickable: Boolean,
        val editable: Boolean,
        val scrollable: Boolean,
        val password: Boolean,
        val bounds: Rect,
        val node: AccessibilityNodeInfo,
        val full: String = ""
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun currentPackage(): String = rootInActiveWindow?.packageName?.toString() ?: ""

    /** Numbered list of visible things on screen (max 70). */
    fun snapshot(): List<UiNode> {
        val root = rootInActiveWindow ?: return emptyList()
        val out = ArrayList<UiNode>()
        walk(root, out, 0)
        return out
    }

    private fun walk(n: AccessibilityNodeInfo?, out: MutableList<UiNode>, depth: Int) {
        if (n == null || out.size >= 70 || depth > 40) return
        if (n.isVisibleToUser) {
            val text = n.text?.toString()?.trim().orEmpty()
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            val fullLabel = (if (text.isNotEmpty()) text else desc).replace("\n", " ")
            val label = fullLabel.take(80)
            val interesting = label.isNotEmpty() || n.isEditable || (n.isClickable && label.isNotEmpty())
            if (interesting) {
                val r = Rect()
                n.getBoundsInScreen(r)
                out.add(UiNode(out.size, label, n.isClickable || hasClickableParent(n), n.isEditable, n.isScrollable, n.isPassword, r, n, fullLabel))
            }
        }
        for (i in 0 until n.childCount) walk(n.getChild(i), out, depth + 1)
    }

    private fun hasClickableParent(n: AccessibilityNodeInfo): Boolean {
        var p = n.parent
        var d = 0
        while (p != null && d < 6) {
            if (p.isClickable) return true
            p = p.parent
            d++
        }
        return false
    }

    fun click(u: UiNode): Boolean {
        var n: AccessibilityNodeInfo? = u.node
        var d = 0
        while (n != null && d < 7) {
            if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            n = n.parent
            d++
        }
        return tap(u.bounds.exactCenterX(), u.bounds.exactCenterY())
    }

    fun tap(x: Float, y: Float): Boolean {
        val p = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 80)).build()
        return dispatchGesture(g, null, null)
    }

    fun typeText(u: UiNode, text: String, submit: Boolean): Boolean {
        if (u.password) return false
        val n = u.node
        n.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (ok && submit && Build.VERSION.SDK_INT >= 30) {
            Thread.sleep(400)
            n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return ok
    }

    fun swipe(down: Boolean): Boolean {
        val dm = resources.displayMetrics
        val x = dm.widthPixels / 2f
        val a = dm.heightPixels * 0.72f
        val b = dm.heightPixels * 0.28f
        val p = Path()
        if (down) { p.moveTo(x, a); p.lineTo(x, b) } else { p.moveTo(x, b); p.lineTo(x, a) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 350)).build()
        return dispatchGesture(g, null, null)
    }

    fun longPress(x: Float, y: Float): Boolean {
        val p = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 900)).build()
        return dispatchGesture(g, null, null)
    }

    /** Tap using screen fractions (0..1), used when the screen has no readable text (vision mode). */
    fun tapFraction(fx: Float, fy: Float): Boolean {
        val dm = resources.displayMetrics
        return tap(fx.coerceIn(0f, 1f) * dm.widthPixels, fy.coerceIn(0f, 1f) * dm.heightPixels)
    }

    fun recents() = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun notifications() = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun quickSettings() = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
    fun lockScreen(): Boolean = Build.VERSION.SDK_INT >= 28 && performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)

    /** Screenshot as base64 JPEG (Android 11+). Returns null if not possible. */
    fun screenshotBase64(): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        val latch = CountDownLatch(1)
        var result: String? = null
        try {
            takeScreenshot(android.view.Display.DEFAULT_DISPLAY, Executors.newSingleThreadExecutor(),
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(shot: AccessibilityService.ScreenshotResult) {
                        try {
                            val hw = Bitmap.wrapHardwareBuffer(shot.hardwareBuffer, shot.colorSpace)
                            if (hw != null) {
                                val soft = hw.copy(Bitmap.Config.ARGB_8888, false)
                                hw.recycle()
                                val w = 720
                                val h = (soft.height * (w.toFloat() / soft.width)).toInt().coerceAtLeast(1)
                                val scaled = Bitmap.createScaledBitmap(soft, w, h, true)
                                val bos = ByteArrayOutputStream()
                                scaled.compress(Bitmap.CompressFormat.JPEG, 70, bos)
                                result = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
                            }
                        } catch (e: Exception) {
                            result = null
                        } finally {
                            shot.hardwareBuffer.close()
                            latch.countDown()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        latch.countDown()
                    }
                })
            latch.await(5, TimeUnit.SECONDS)
        } catch (e: Exception) {
            return null
        }
        return result
    }

    fun back() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun home() = performGlobalAction(GLOBAL_ACTION_HOME)

    fun launch(i: Intent) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(i)
    }

    companion object {
        @Volatile
        var instance: JarvisAccess? = null
    }
}
