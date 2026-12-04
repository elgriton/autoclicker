package com.example.autoclicker

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.autoclicker.ui.theme.AutoclickerTheme

class MainActivity : ComponentActivity() {
    private val resumeHandler = Handler(Looper.getMainLooper())
    private var showRequestSequence = 0
    private var waitingForOverlays = false
    private val overlayResultReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!waitingForOverlays) return
            waitingForOverlays = false
            when (intent?.action) {
                ClickerAccessibilityService.ACTION_SHOWN -> {
                    Toast.makeText(this@MainActivity, "Панель и маркер клика готовы", Toast.LENGTH_SHORT).show()
                    window.decorView.postDelayed({ if (!isFinishing) moveTaskToBack(true) }, 250L)
                }
                ClickerAccessibilityService.ACTION_SHOW_FAILED -> {
                    Toast.makeText(this@MainActivity, "Не удалось показать элементы: ${intent.getStringExtra(ClickerAccessibilityService.EXTRA_ERROR)}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val preferences = getSharedPreferences("app_usage", MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val firstLaunch = preferences.getLong("first_launch_at", 0L).let { saved ->
            if (saved == 0L) {
                preferences.edit().putLong("first_launch_at", now).apply()
                now
            } else saved
        }
        val showCoffeeButton = now - firstLaunch >= 3L * 24 * 60 * 60 * 1000
        val resultFilter = IntentFilter().apply {
            addAction(ClickerAccessibilityService.ACTION_SHOWN)
            addAction(ClickerAccessibilityService.ACTION_SHOW_FAILED)
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(overlayResultReceiver, resultFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(overlayResultReceiver, resultFilter)
        }
        setContent {
            AutoclickerTheme {
                Surface(Modifier.fillMaxSize(), color = Color(0xFFF5F7FB)) {
                    WelcomeScreen(
                        onStart = { startOverlay() },
                        showCoffeeButton = showCoffeeButton,
                        onDonate = {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://yoomoney.ru/fundraise/1LSEMPRC19P.261130")))
                        },
                        onAccessibility = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                        onOverlayPermission = {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                        }
                    )
                }
            }
        }
    }

    private fun startOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Разрешите показ поверх других приложений", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        if (!isClickerEnabled(this)) {
            Toast.makeText(this, "Включите службу «Автокликер» в специальных возможностях", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        requestOverlayShow(retry = true)
        waitingForOverlays = true
        Toast.makeText(this, "Запускаю плавающую панель управления…", Toast.LENGTH_SHORT).show()
        resumeHandler.postDelayed({
            if (waitingForOverlays) {
                waitingForOverlays = false
                Toast.makeText(this, "Служба не подтвердила показ. Откройте специальные возможности и перезапустите службу Автокликер.", Toast.LENGTH_LONG).show()
            }
        }, 4500L)
    }

    override fun onDestroy() {
        try { unregisterReceiver(overlayResultReceiver) } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun requestOverlayShow(retry: Boolean) {
        val sequence = ++showRequestSequence
        var keepAliveStarted = false
        fun sendIfReady() {
            if (Settings.canDrawOverlays(this) && isClickerEnabled(this)) {
                if (!keepAliveStarted) {
                    val keepAlive = Intent(this, OverlayKeepAliveService::class.java)
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) startForegroundService(keepAlive)
                    else startService(keepAlive)
                    keepAliveStarted = true
                }
                sendBroadcast(Intent(ClickerAccessibilityService.ACTION_SHOW).setPackage(packageName))
            }
        }
        // Give Android a moment to bring the foreground service and accessibility
        // receiver back before delivering the overlay command.
        resumeHandler.postDelayed({ if (sequence == showRequestSequence) sendIfReady() }, 150L)
        if (retry) {
            listOf(500L, 1000L, 2000L).forEach { delay ->
                resumeHandler.postDelayed({
                    if (sequence == showRequestSequence) sendIfReady()
                }, delay)
            }
        }
    }

    companion object {
        fun isClickerEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val target = ComponentName(context, ClickerAccessibilityService::class.java)
            return enabled.split(':').any { value ->
                val component = ComponentName.unflattenFromString(value)
                (component != null && component.packageName == target.packageName && component.className == target.className) ||
                    value.equals(target.flattenToString(), ignoreCase = true) ||
                    value.equals(target.flattenToShortString(), ignoreCase = true)
            }
        }
    }
}

@Composable
private fun WelcomeScreen(onStart: () -> Unit, showCoffeeButton: Boolean, onDonate: () -> Unit, onAccessibility: () -> Unit, onOverlayPermission: () -> Unit) {
    var showHelp by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(76.dp).background(Color(0xFF1769E0), RoundedCornerShape(24.dp)), contentAlignment = Alignment.Center) {
            Text("●", color = Color.White, fontSize = 34.sp)
        }
        Spacer(Modifier.height(22.dp))
        Text("Автокликер", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color(0xFF172033))
        Spacer(Modifier.height(8.dp))
        Text("Тапайте по выбранной точке с заданным интервалом", color = Color(0xFF687386), fontSize = 16.sp)
        Spacer(Modifier.height(32.dp))
        Button(onClick = onStart, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(16.dp)) { Text("Запустить", fontSize = 17.sp) }
        Spacer(Modifier.height(12.dp))
        if (showCoffeeButton) {
            Button(
                onClick = onDonate,
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFE8EF), contentColor = Color(0xFFC2185B))
            ) {
                Text("♥", fontSize = 21.sp)
                Spacer(Modifier.width(8.dp))
                Text("Угостить автора кофе")
            }
            Spacer(Modifier.height(4.dp))
        }
        TextButton(onClick = { showHelp = true }) { Text("Настроить разрешения") }
    }
    if (showHelp) AlertDialog(
        onDismissRequest = { showHelp = false },
        title = { Text("Разрешения") },
        text = { Text("Для работы поверх игры разрешите отображение поверх других окон. Для выполнения касаний включите службу «Автокликер» в специальных возможностях.") },
        confirmButton = { TextButton(onClick = { showHelp = false; onOverlayPermission() }) { Text("Поверх окон") } },
        dismissButton = { TextButton(onClick = { showHelp = false; onAccessibility() }) { Text("Спец. возможности") } }
    )
}
