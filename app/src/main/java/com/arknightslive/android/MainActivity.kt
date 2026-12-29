package com.arknightslive.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.arknightslive.android.capture.LocalVpnService
import com.arknightslive.android.databinding.ActivityMainBinding
import com.arknightslive.android.model.AppPrefs
import com.arknightslive.android.model.GamePackages
import com.arknightslive.android.overlay.BoardCalibrationStore
import com.arknightslive.android.overlay.OverlayForegroundService

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: AppPrefs
    private lateinit var calibrationStore: BoardCalibrationStore

    private val vpnPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                startAssistantServices()
            } else {
                Toast.makeText(this, "需要本地 VPN 权限才能被动读取游戏对局流量", Toast.LENGTH_SHORT).show()
            }
        }

    private val notifPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshUi()
        }

    private val vpnStatusListener: (String) -> Unit = { msg ->
        runOnUiThread {
            binding.tvLiveStatus.text = "状态：$msg"
            refreshUi()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = AppPrefs(this)
        calibrationStore = BoardCalibrationStore(this)

        binding.btnGrantOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        binding.btnGrantNotif.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        binding.btnGrantBattery.setOnClickListener {
            requestIgnoreBatteryOptimization()
        }

        binding.btnStartStop.setOnClickListener {
            if (LocalVpnService.isRunning) {
                stopAssistantServices()
            } else {
                requestStartAssistant()
            }
        }

        binding.btnLaunchGame.setOnClickListener {
            launchDetectedGame()
        }

        binding.btnPreviewOverlay.setOnClickListener {
            startPreviewDemo("NORMAL_PREP")
        }
        binding.btnDemoOpening.setOnClickListener {
            startPreviewDemo("OPENING")
        }
        binding.btnDemoNormal.setOnClickListener {
            startPreviewDemo("NORMAL_PREP")
        }
        binding.btnDemoBoss.setOnClickListener {
            startPreviewDemo("BOSS_PREP")
        }

        binding.btnCycleSimPreset.setOnClickListener {
            prefs.simSeeds = when (prefs.simSeeds) {
                6 -> 10
                10 -> 20
                else -> 6
            }
            if (OverlayForegroundService.isRunning) {
                startService(Intent(this, OverlayForegroundService::class.java).setAction(OverlayForegroundService.ACTION_UPDATE_PREFS))
            }
            refreshUi()
        }

        binding.btnResetCalib.setOnClickListener {
            calibrationStore.resetAll()
            Toast.makeText(this, "已重置所有屏幕比例的棋盘校准", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onResume() {
        super.onResume()
        LocalVpnService.statusListeners.add(vpnStatusListener)
        refreshUi()
    }

    override fun onPause() {
        LocalVpnService.statusListeners.remove(vpnStatusListener)
        super.onPause()
    }

    private fun requestStartAssistant() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先开启「悬浮窗权限」", Toast.LENGTH_SHORT).show()
            binding.btnGrantOverlay.performClick()
            return
        }
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            startAssistantServices()
        }
    }

    private fun startAssistantServices() {
        ContextCompat.startForegroundService(
            this,
            Intent(this, LocalVpnService::class.java).setAction(LocalVpnService.ACTION_START)
        )
        ContextCompat.startForegroundService(
            this,
            Intent(this, OverlayForegroundService::class.java).setAction(OverlayForegroundService.ACTION_START)
        )
        refreshUi()
    }

    private fun stopAssistantServices() {
        startService(Intent(this, LocalVpnService::class.java).setAction(LocalVpnService.ACTION_STOP))
        startService(Intent(this, OverlayForegroundService::class.java).setAction(OverlayForegroundService.ACTION_STOP))
        binding.tvLiveStatus.text = "状态：已停止"
        refreshUi()
    }

    private fun startPreviewDemo(phase: String) {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先开启「悬浮窗权限」以预览悬浮窗", Toast.LENGTH_SHORT).show()
            binding.btnGrantOverlay.performClick()
            return
        }
        ContextCompat.startForegroundService(
            this,
            Intent(this, OverlayForegroundService::class.java)
                .setAction(OverlayForegroundService.ACTION_PREVIEW_DEMO)
                .putExtra(OverlayForegroundService.EXTRA_DEMO_PHASE, phase)
        )
        refreshUi()
    }

    private fun launchDetectedGame() {
        val pkg = detectInstalledClients().firstOrNull()
        if (pkg == null) {
            Toast.makeText(this, "未在本机检测到明日方舟官服或 B 服", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent != null) {
            startActivity(intent)
        }
    }

    private fun requestIgnoreBatteryOptimization() {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        runCatching { startActivity(intent) }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    private fun detectInstalledClients(): List<String> {
        return GamePackages.ALL.filter { pkg ->
            try {
                packageManager.getPackageInfo(pkg, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }
    }

    private fun refreshUi() {
        val installed = detectInstalledClients()
        val labels = installed.map {
            when (it) {
                GamePackages.OFFICIAL -> "官服 (com.hypergryph.arknights)"
                GamePackages.BILIBILI -> "B 服 (com.hypergryph.arknights.bilibili)"
                else -> it
            }
        }
        binding.tvDetectedClients.text = if (labels.isEmpty()) {
            "未检测到客户端（安装官服或 B 服后自动识别）"
        } else {
            labels.joinToString("\n")
        }

        val overlayGranted = Settings.canDrawOverlays(this)
        binding.tvOverlayPerm.text = if (overlayGranted) "1. 悬浮窗权限：已开启 ✓" else "1. 悬浮窗权限：未开启"
        binding.btnGrantOverlay.isEnabled = !overlayGranted

        val notifGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        binding.tvNotifPerm.text = if (notifGranted) "2. 通知权限：已开启 ✓" else "2. 通知权限：未开启"
        binding.btnGrantNotif.isEnabled = !notifGranted

        val pm = getSystemService(PowerManager::class.java)
        val batteryIgnored = pm?.isIgnoringBatteryOptimizations(packageName) == true
        binding.tvBatteryPerm.text = if (batteryIgnored) {
            "3. 后台保活（电池无限制）：已开启 ✓"
        } else {
            "3. 后台保活（防杀后台断线）：未开启"
        }
        binding.btnGrantBattery.isEnabled = !batteryIgnored

        val vpnOn = LocalVpnService.isRunning
        val overlayOn = OverlayForegroundService.isRunning
        binding.btnStartStop.text = if (vpnOn) "停止实时助手（抓包运行中）" else "开启实时助手（本地抓包 + 悬浮窗）"
        binding.btnStartStop.setBackgroundColor(if (vpnOn) 0xFFE11D48.toInt() else 0xFF0284C7.toInt())
        binding.tvLiveStatus.text = when {
            vpnOn && overlayOn -> "状态：本地抓包 VPN ✓ · 悬浮窗 ✓（等待进入卫戍协议）"
            overlayOn && !vpnOn -> "状态：仅预览悬浮窗（未开启本地抓包 VPN！请点下方蓝色按钮开启）"
            else -> "状态：未启动"
        }

        val presetName = when (prefs.simSeeds) {
            6 -> "省电 (6 遍实算)"
            20 -> "精准 (20 遍实算)"
            else -> "均衡 (10 遍实算)"
        }
        binding.tvSimPreset.text = "推演精度：$presetName"
    }
}
