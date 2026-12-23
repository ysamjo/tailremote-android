package de.tailremote.app

import android.graphics.PointF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration

/**
 * Touch-zu-Maus-Gesten für den nativen Modus (angelehnt an web/input-touch.js):
 * - Tippen = Linksklick
 * - Zwei-Finger-Tap = Rechtsklick
 * - Ziehen (1 Finger) = Cursor bewegen (Hover)
 * - Lang drücken + ziehen = Linksklick-Drag
 * - Zwei Finger ziehen = Scrollen (Wheel, Pixel-Modus)
 */
class TouchController(
    private val view: View,
    private val send: (bytes: ByteArray, unreliable: Boolean) -> Unit,
) : View.OnTouchListener {

    @Volatile var modifiers = 0

    @Volatile var videoAspect = 16f / 9f

    private val touchSlop = ViewConfiguration.get(view.context).scaledTouchSlop
    private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
    private val tapTimeout = 260L

    private var downAt = PointF(0f, 0f)
    private var downTime = 0L
    private var moved = false
    private var dragArmed = false
    private var dragging = false
    private var lastSent = PointF(-1f, -1f)
    private var lastMoveSent = 0L

    private var scrollLast = PointF(0f, 0f)
    private var scrollActive = false
    private var scrollMoved = false
    private var sawTwoFingers = false

    private val pendingLongPress = Runnable {
        val p = norm(downAt.x, downAt.y)
        if (p != null && !moved && !dragging && !scrollActive) {
            dragging = true
            send(InputProtocol.mouseButton(true, 0, p.x, p.y, modifiers), false)
        }
    }

    init {
        view.setOnTouchListener(this)
    }

    private fun norm(rawX: Float, rawY: Float): PointF? {
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        if (w <= 0 || h <= 0) return null
        // Letterbox-Frame bei SCALE_ASPECT_FIT bestimmen
        val viewAspect = w / h
        val (fw, fh, ox, oy) = if (viewAspect > videoAspect) {
            val fw = h * videoAspect
            P4(fw, h, (w - fw) / 2f, 0f)
        } else {
            val fh = w / videoAspect
            P4(w, fh, 0f, (h - fh) / 2f)
        }
        if (fw <= 0 || fh <= 0) return null
        val x = ((rawX - ox) / fw).coerceIn(0f, 1f)
        val y = ((rawY - oy) / fh).coerceIn(0f, 1f)
        return PointF(x, y)
    }

    private data class P4(val a: Float, val b: Float, val c: Float, val d: Float)

    private fun sendMove(p: PointF, force: Boolean = false) {
        val now = android.os.SystemClock.uptimeMillis()
        if (!force && now - lastMoveSent < 8) return
        if (!force && lastSent.x == p.x && lastSent.y == p.y) return
        send(InputProtocol.mouseMove(p.x, p.y, modifiers), true)
        lastSent = PointF(p.x, p.y)
        lastMoveSent = now
    }

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downAt = PointF(event.x, event.y)
                downTime = event.downTime
                moved = false
                dragging = false
                scrollActive = false
                scrollMoved = false
                sawTwoFingers = false
                view.postDelayed(pendingLongPress, longPressTimeout)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    sawTwoFingers = true
                    view.removeCallbacks(pendingLongPress)
                    // Drag abbrechen, falls aktiv
                    if (dragging) {
                        val p = norm(event.x, event.y) ?: return true
                        send(InputProtocol.mouseButton(false, 0, p.x, p.y, modifiers), false)
                        dragging = false
                    }
                    if (!scrollActive) {
                        scrollActive = true
                        scrollLast = PointF(midX(event), midY(event))
                    }
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (scrollActive && event.pointerCount >= 2) {
                    val x = midX(event)
                    val y = midY(event)
                    val dx = (x - scrollLast.x) * 2.5f
                    val dy = (y - scrollLast.y) * 2.5f
                    scrollLast = PointF(x, y)
                    if (dx != 0f || dy != 0f) {
                        scrollMoved = true
                        val p = norm(x, y)
                        send(InputProtocol.wheel(dx, dy, p?.x, p?.y ?: 0f, modifiers), false)
                    }
                    return true
                }
                if (event.pointerCount == 1) {
                    val p = norm(event.x, event.y) ?: return true
                    if (!moved && dist(downAt.x, downAt.y, event.x, event.y) > touchSlop) moved = true
                    if (moved) sendMove(p)
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                // bei Zwei-Finger-Scroll: bleibt bis letzter Finger hoch
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                view.removeCallbacks(pendingLongPress)
                val p = norm(event.x, event.y)
                if (scrollActive) {
                    scrollActive = false
                    // Zwei-Finger-Tap ohne Bewegung = Rechtsklick
                    if (!scrollMoved && sawTwoFingers && p != null &&
                        event.eventTime - downTime < tapTimeout
                    ) {
                        send(InputProtocol.mouseButton(true, 2, p.x, p.y, modifiers), false)
                        send(InputProtocol.mouseButton(false, 2, p.x, p.y, modifiers), false)
                    }
                    return true
                }
                if (dragging) {
                    if (p != null) send(InputProtocol.mouseButton(false, 0, p.x, p.y, modifiers), false)
                    dragging = false
                    return true
                }
                val elapsed = event.eventTime - downTime
                if (p != null && !moved && elapsed < tapTimeout) {
                    send(InputProtocol.mouseButton(true, 0, p.x, p.y, modifiers), false)
                    send(InputProtocol.mouseButton(false, 0, p.x, p.y, modifiers), false)
                } else if (moved && p != null) {
                    sendMove(p, force = true)
    }
            }
        }
        return true
    }

    private fun midX(e: MotionEvent): Float {
        var sum = 0f
        for (i in 0 until e.pointerCount) sum += e.getX(i)
        return sum / e.pointerCount
    }

    private fun midY(e: MotionEvent): Float {
        var sum = 0f
        for (i in 0 until e.pointerCount) sum += e.getY(i)
        return sum / e.pointerCount
    }

    private fun dist(x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x2 - x1
        val dy = y2 - y1
        return Math.sqrt((dx * dx + dy * dy).toDouble()).toFloat()
    }
}
