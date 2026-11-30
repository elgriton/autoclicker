package com.example.autoclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.*
import android.app.AlertDialog
import android.widget.Toast

/** Uses Android's user-enabled accessibility gesture API to perform taps. */
class ClickerAccessibilityService : AccessibilityService() {
    private lateinit var wm: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private var toolbar: View? = null
    private var marker: View? = null
    private var running = false
    private var intervalMs = 500L
    private var stopAfter = "never"
    private var stopValue = 1
    private var elapsed = 0L
    private var clicks = 0
    private var cancelledGestures = 0

    private val showReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_SHOW -> {
                    try {
                        showOverlays()
                        sendBroadcast(Intent(ACTION_SHOWN).setPackage(packageName))
                    } catch (error: Exception) {
                        android.util.Log.e("AutoClicker", "Failed to create floating controls", error)
                        sendBroadcast(Intent(ACTION_SHOW_FAILED).setPackage(packageName)
                            .putExtra(EXTRA_ERROR, error.javaClass.simpleName))
                    }
                }
                ACTION_HIDE -> hideOverlays()
            }
        }
    }
    private val clickLoop: Runnable = object : Runnable {
        override fun run() {
            if (!running) return
            val target = marker ?: return
            val screenPosition = IntArray(2)
            target.getLocationOnScreen(screenPosition)
            val x = screenPosition[0] + target.width / 2
            val y = screenPosition[1] + target.height / 2
            val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
            val duration = 40L
            val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, duration)).build()
            val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (!running) return
                    cancelledGestures = 0
                    clicks++
                    elapsed += intervalMs
                    if ((stopAfter == "time" && elapsed >= stopValue * 1000L) || (stopAfter == "cycles" && clicks >= stopValue)) {
                        setRunning(false)
                    } else {
                        handler.postDelayed(clickLoop, (intervalMs - duration).coerceAtLeast(0L))
                    }
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (running) {
                        // A real touch on the toolbar cancels the in-flight injected gesture.
                        // Keep the run state unchanged so the toolbar's ACTION_UP can stop it;
                        // otherwise toggling the button here can immediately start it again.
                        cancelledGestures++
                        val retryDelay = maxOf(intervalMs, (cancelledGestures * 100L).coerceAtMost(800L))
                        handler.postDelayed(clickLoop, retryDelay)
                    }
                }
            }, handler)
            if (!accepted && running) {
                setRunning(false)
                Toast.makeText(this@ClickerAccessibilityService, "Android не принял касание. Перезапустите службу «Автокликер» в специальных возможностях.", Toast.LENGTH_LONG).show()
            }
        }
    }
    private var markerParams: WindowManager.LayoutParams? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        getSharedPreferences("clicker", MODE_PRIVATE).let {
            intervalMs = it.getLong("interval", 500L)
            stopAfter = it.getString("stop", "never") ?: "never"
            stopValue = it.getInt("value", 1)
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_SHOW)
            addAction(ACTION_HIDE)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(showReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(showReceiver, filter)
        }
        // Do not recreate the floating controls on boot or service reconnection.
        // They are shown only after an explicit ACTION_SHOW from the app.
    }

    private fun showOverlays() {
        if (!Settings.canDrawOverlays(this)) return
        if (toolbar?.isAttachedToWindow == false) toolbar = null
        if (marker?.isAttachedToWindow == false) marker = null
        if (toolbar == null) {
            val panel = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = rounded(0xE6292929.toInt(), dp(16).toFloat())
                addView(icon("▶", 0xFF2878F0.toInt()) { setRunning(!running) })
                addView(icon("⚙", 0xFF90A4AE.toInt()) { showSettings() })
                val drag = icon("↕", 0xFF90A4AE.toInt()) {}
                addView(drag)
                drag.setOnTouchListener(dragListener({ toolbarParams }, "toolbar"))
            }
            toolbar = panel
            val prefs = getSharedPreferences("clicker", MODE_PRIVATE)
            val params = overlayParams(
                prefs.getInt("toolbar_x", dp(0)), prefs.getInt("toolbar_y", dp(120)),
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT
            )
            toolbarParams = params
            wm.addView(panel, params)
            clampPosition(panel, params)
            wm.updateViewLayout(panel, params)
        }
        if (marker == null) {
            val dot = TextView(this).apply {
                text = "●"; textSize = 18f; gravity = Gravity.CENTER; setTextColor(0xFF087BC1.toInt())
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x4433B5E5); setStroke(dp(4), 0xFF087BC1.toInt()) }
            }
            dot.setOnTouchListener(dragListener({ markerParams }, "marker"))
            marker = dot
            val prefs = getSharedPreferences("clicker", MODE_PRIVATE)
            markerParams = overlayParams(
                prefs.getInt("marker_x", dp(180)), prefs.getInt("marker_y", dp(400)), dp(56), dp(56)
            )
            wm.addView(dot, markerParams)
            clampPosition(dot, markerParams!!)
            wm.updateViewLayout(dot, markerParams)
        }
    }

    private fun hideOverlays() {
        if (::wm.isInitialized) {
            setRunning(false)
            toolbar?.let { try { wm.removeView(it) } catch (_: Exception) {} }
            marker?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        }
        toolbar = null
        marker = null
        toolbarParams = null
        markerParams = null
    }

    private var toolbarParams: WindowManager.LayoutParams? = null
    private fun icon(label: String, color: Int, action: () -> Unit) = TextView(this).apply {
        text = label; textSize = 32f; gravity = Gravity.CENTER; setTextColor(color)
        layoutParams = LinearLayout.LayoutParams(dp(64), dp(64))
        setOnClickListener { action() }
    }

    private fun dragListener(paramsProvider: () -> WindowManager.LayoutParams?, positionKey: String): View.OnTouchListener {
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        return View.OnTouchListener { view, event ->
            val p = paramsProvider() ?: return@OnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { downX = event.rawX; downY = event.rawY; startX = p.x; startY = p.y; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (kotlin.math.abs(dx) + kotlin.math.abs(dy) > dp(5)) moved = true
                    p.x = startX + dx
                    p.y = startY + dy
                    val floatingWindow = if (positionKey == "toolbar") toolbar else marker
                    val windowView = floatingWindow?.takeIf { it.isAttachedToWindow }
                        ?: return@OnTouchListener false
                    clampPosition(windowView, p)
                    wm.updateViewLayout(windowView, p)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) getSharedPreferences("clicker", MODE_PRIVATE).edit()
                        .putInt("${positionKey}_x", p.x).putInt("${positionKey}_y", p.y).apply()
                    else view.performClick()
                    true
                }
                else -> true
            }
        }
    }

    private fun clampPosition(view: View, params: WindowManager.LayoutParams) {
        val metrics = resources.displayMetrics
        val width = view.width.takeIf { it > 0 } ?: view.measuredWidth.takeIf { it > 0 }
            ?: if (view is LinearLayout) dp(64) else dp(56)
        val height = view.height.takeIf { it > 0 } ?: view.measuredHeight.takeIf { it > 0 }
            ?: if (view is LinearLayout) dp(64 * view.childCount) else dp(56)
        params.x = params.x.coerceIn(0, (metrics.widthPixels - width).coerceAtLeast(0))
        params.y = params.y.coerceIn(0, (metrics.heightPixels - height).coerceAtLeast(0))
    }

    private fun showSettings() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), dp(4)) }
        val interval = EditText(this).apply { inputType = 2; setText(intervalMs.toString()); hint = "Интервал, мс" }
        box.addView(TextView(this).apply { text = "Интервал между кликами (мс)"; textSize = 16f })
        box.addView(interval)
        box.addView(TextView(this).apply { text = "Остановить после"; textSize = 16f; setPadding(0, dp(16), 0, dp(4)) })
        val options = arrayOf("Работать постоянно", "По времени (сек)", "По количеству кликов")
        val radio = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val selected = when (stopAfter) { "time" -> 1; "cycles" -> 2; else -> 0 }
        options.forEachIndexed { i, title -> radio.addView(RadioButton(this).apply { text = title; id = i + 1; isChecked = selected == i }) }
        box.addView(radio)
        val amount = EditText(this).apply { inputType = 2; setText(stopValue.toString()); hint = "Значение" }
        box.addView(amount)
        val dialog = AlertDialog.Builder(this).setTitle("Настройки клика").setView(box)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить", null).create()
        dialog.window?.setType(overlayWindowType())
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                intervalMs = (interval.text.toString().toLongOrNull() ?: 500L).coerceAtLeast(40L)
                stopAfter = when (radio.checkedRadioButtonId) { 2 -> "time"; 3 -> "cycles"; else -> "never" }
                stopValue = (amount.text.toString().toIntOrNull() ?: 1).coerceAtLeast(1)
                getSharedPreferences("clicker", MODE_PRIVATE).edit().putLong("interval", intervalMs).putString("stop", stopAfter).putInt("value", stopValue).apply()
                dialog.dismiss()
            }
        }
        dialog.show()
        dialog.window?.setType(overlayWindowType())
    }

    private fun setRunning(value: Boolean) {
        running = value
        handler.removeCallbacks(clickLoop)
        markerParams?.let { params ->
            if (marker?.isAttachedToWindow == true) {
                params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    (if (running) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0)
                // On Android 12+, a transparent, non-touchable overlay lets the injected
                // accessibility gesture reach the app underneath the target marker.
                params.alpha = if (running) 0.75f else 1f
                marker?.let { view -> if (view.isAttachedToWindow) wm.updateViewLayout(view, params) }
            }
        }
        if (running) { elapsed = 0; clicks = 0; handler.post(clickLoop) }
        (toolbar as? LinearLayout)?.getChildAt(0)?.let { (it as TextView).text = if (running) "■" else "▶" }
    }

    private fun overlayParams(x: Int, y: Int, width: Int, height: Int) = WindowManager.LayoutParams(
        width, height, overlayWindowType(),
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START; this.x = x; this.y = y }
    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius }
    private fun overlayWindowType() = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { setRunning(false) }
    override fun onDestroy() {
        handler.removeCallbacks(clickLoop)
        try { unregisterReceiver(showReceiver) } catch (_: Exception) {}
        if (::wm.isInitialized) hideOverlays()
        super.onDestroy()
    }

    companion object {
        const val ACTION_SHOW = "com.example.autoclicker.SHOW_OVERLAYS"
        const val ACTION_SHOWN = "com.example.autoclicker.OVERLAYS_SHOWN"
        const val ACTION_SHOW_FAILED = "com.example.autoclicker.OVERLAYS_SHOW_FAILED"
        const val EXTRA_ERROR = "error"
        const val ACTION_HIDE = "com.example.autoclicker.HIDE_OVERLAYS"
    }
}
