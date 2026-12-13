package com.example.tabletledsimple

import androidx.core.content.ContextCompat
import android.content.Intent
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.SeekBar
import androidx.appcompat.app.AppCompatActivity
import com.example.elcapi.jnielc
import com.example.tabletledsimple.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    // Spinner entries: label -> flag value (vendor sample uses 0xA1/0xA2/0xA3)
    private val flagOptions: List<Pair<String, Int>> = listOf(
        "0xA1 (RED)" to 0xA1,
        "0xA2 (GREEN)" to 0xA2,
        "0xA3 (BLUE)" to 0xA3
    )

    private fun status(s: String) {
        binding.txtTitle.text = "Tablet LED Controller — $s"
        android.util.Log.d("MainActivity", s)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val pmGranted = checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!pmGranted) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1001)
            }
        }
        // Start
        ContextCompat.startForegroundService(
            this, Intent(this, MqttService::class.java)
        )
        askToIgnoreBatteryOptimization()


        // Stop
       // stopService(Intent(this, MqttService::class.java))


        // Setup flag spinner with vendor flags
        binding.spnFlag.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            flagOptions.map { it.first }
        )
        binding.spnFlag.setSelection(0)

        // ON: set RGB using vendor flags, scaling 0..255 -> 0..15 (with brightness)
        binding.btnOn.setOnClickListener {
            try {
                LedController.applyRgbBrightness(
                    binding.seekRed.progress,
                    binding.seekGreen.progress,
                    binding.seekBlue.progress,
                    binding.seekBrightness.progress
                )
                status("ON sent")
            } catch (t: Throwable) {
                status("ON error: ${t.message}")
            }
        }

        // OFF: turn all three channels off
        binding.btnOff.setOnClickListener {
            try {
                LedController.off()
                status("OFF sent")
            } catch (t: Throwable) {
                status("OFF error: ${t.message}")
            }
        }

        binding.btnMqttStart.setOnClickListener {
            startService(Intent(this, MqttService::class.java))
        }
        binding.btnMqttStop.setOnClickListener {
            stopService(Intent(this, MqttService::class.java))
        }

        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        // Live preview when releasing any slider
        val previewListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {}
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                try {
                    LedController.applyRgbBrightness(
                        binding.seekRed.progress,
                        binding.seekGreen.progress,
                        binding.seekBlue.progress,
                        binding.seekBrightness.progress
                    )
                    status("Preview updated")
                } catch (t: Throwable) {
                    status("Preview error: ${t.message}")
                }
            }
        }
        binding.seekRed.setOnSeekBarChangeListener(previewListener)
        binding.seekGreen.setOnSeekBarChangeListener(previewListener)
        binding.seekBlue.setOnSeekBarChangeListener(previewListener)
        binding.seekBrightness.setOnSeekBarChangeListener(previewListener)

        // Probe: Send (0–15) — uses 0..255 slider but scales to 0..15 internally
        binding.btnSendScaled.setOnClickListener {
            val flag = flagOptions[binding.spnFlag.selectedItemPosition].second
            val lv255 = binding.seekRaw.progress
            try {
                LedController.setFlagLevel255Scaled(flag, lv255)
                status("Scaled sent flag=0x${flag.toString(16)} level255=$lv255")
            } catch (t: Throwable) {
                status("Scaled error: ${t.message}")
            }
        }

        // Probe: Send (direct) — driver expects 0..15; we still map 0..255 -> 0..15 for safety
        binding.btnSendDirect.setOnClickListener {
            val flag = flagOptions[binding.spnFlag.selectedItemPosition].second
            val lv255 = binding.seekRaw.progress
            try {
                LedController.setFlagLevelDirect(flag, lv255)
                status("Direct sent flag=0x${flag.toString(16)} level255=$lv255")
            } catch (t: Throwable) {
                status("Direct error: ${t.message}")
            }
        }

        // Self-Test: cycle RED -> GREEN -> BLUE at full (0..15)
        binding.btnSelfTest.setOnClickListener {
            Thread {
                try {
                    runOnUiThread { status("Self-test: cycling R/G/B") }
                    repeat(2) { // two passes
                        // All off
                        LedController.off()
                        Thread.sleep(250)

                        // RED on
                        LedController.setFlagLevel0to15(0xA1, 15)
                        LedController.setFlagLevel0to15(0xA2, 0)
                        LedController.setFlagLevel0to15(0xA3, 0)
                        runOnUiThread { status("Self-test: RED") }
                        Thread.sleep(600)

                        // GREEN on
                        LedController.setFlagLevel0to15(0xA1, 0)
                        LedController.setFlagLevel0to15(0xA2, 15)
                        LedController.setFlagLevel0to15(0xA3, 0)
                        runOnUiThread { status("Self-test: GREEN") }
                        Thread.sleep(600)

                        // BLUE on
                        LedController.setFlagLevel0to15(0xA1, 0)
                        LedController.setFlagLevel0to15(0xA2, 0)
                        LedController.setFlagLevel0to15(0xA3, 15)
                        runOnUiThread { status("Self-test: BLUE") }
                        Thread.sleep(600)
                    }
                    LedController.off()
                    runOnUiThread { status("Self-test done") }
                } catch (t: Throwable) {
                    runOnUiThread { status("Self-test error: ${t.message}") }
                }
            }.start()
        }

        // Blast Test: set each flag to max (0..15), then off
        binding.btnBlast.setOnClickListener {
            Thread {
                try {
                    runOnUiThread { status("Blast: 0xA1/0xA2/0xA3 @ 15") }
                    LedController.off()
                    Thread.sleep(200)

                    for ((_, flag) in flagOptions) {
                        LedController.setFlagLevel0to15(0xA1, if (flag == 0xA1) 15 else 0)
                        LedController.setFlagLevel0to15(0xA2, if (flag == 0xA2) 15 else 0)
                        LedController.setFlagLevel0to15(0xA3, if (flag == 0xA3) 15 else 0)
                        runOnUiThread { status("Blast: flag 0x${flag.toString(16)} @ 15") }
                        Thread.sleep(500)
                    }

                    LedController.off()
                    runOnUiThread { status("Blast done") }
                } catch (t: Throwable) {
                    runOnUiThread { status("Blast error: ${t.message}") }
                }
            }.start()
        }

        // Close app
        binding.btnClose.setOnClickListener { finishAffinity() }

        // Optional JNI sanity check (logs will confirm native is callable)
        try {
            jnielc.seekstart()
            jnielc.seekstop()
            android.util.Log.d("MainActivity", "jnielc JNI ok")
        } catch (e: UnsatisfiedLinkError) {
            status("Native lib load failed: ${e.message}")
        } catch (t: Throwable) {
            status("JNI check error: ${t.message}")
        }

        status("Ready")
    }

    /** Android may stop background services to save battery; ask once to be exempt. */
    private fun askToIgnoreBatteryOptimization() {
        try {
            val pm = getSystemService(android.os.PowerManager::class.java)
            if (pm != null && !pm.isIgnoringBatteryOptimizations(packageName)) {
                startActivity(
                    Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(android.net.Uri.parse("package:$packageName"))
                )
            }
        } catch (t: Throwable) {
            android.util.Log.w("MainActivity", "Battery optimization request failed", t)
        }
    }
}
