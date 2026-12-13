package com.example.tabletledsimple

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/*
 * Keeps one MQTT connection to Home Assistant and drives the LED from
 * "<base>/set" commands.
 *
 * Reliability (2026-12): the connection used to go deaf after any broker
 * restart or Wi-Fi drop: Paho reconnected on its own, but with a clean
 * session the broker forgot the subscription and nothing re-subscribed.
 * Now every (re)connect re-subscribes and re-publishes discovery + state
 * (connectComplete), a failed first connect keeps retrying, only one client
 * ever exists, and the LED is restored to its saved state on start.
 */
class MqttService : Service(), MqttCallbackExtended {

    companion object {
        private const val TAG = "MqttService"
        private const val CH_ID = "mqtt_led_channel"
        private const val NOTIF_ID = 201

        // Pref keys for saving last state
        private const val PREF_STATE = "tablet_led_last_state"
        private const val K_ON = "on"
        private const val K_R = "r"
        private const val K_G = "g"
        private const val K_B = "b"
        private const val K_BR = "br"
        private const val K_LASTNZ = "last_nonzero_br"
        private const val RETRY_MS = 30_000L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val retryConnect = Runnable { connectIfNeeded() }

    private lateinit var client: MqttClient
    private val connectStarted = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor()

    // Cache of state
    private val currentR = AtomicInteger(255)
    private val currentG = AtomicInteger(255)
    private val currentB = AtomicInteger(255)
    private val currentBr = AtomicInteger(255)
    private val lastNonZeroBr = AtomicInteger(255) // <- remember last >0 brightness
    @Volatile private var isOn: Boolean = false

    // Topics/settings (loaded each start)
    private lateinit var uniqueId: String
    private lateinit var mqttUri: String
    private var mqttUser: String? = null
    private var mqttPass: String? = null
    private lateinit var baseTopic: String
    private lateinit var cmdTopic: String
    private lateinit var stateTopic: String
    private var discoveryEnabled: Boolean = true

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        loadSettings()
        loadSavedState()
        Log.d(TAG, "onCreate: uid=$uniqueId uri=$mqttUri base=$baseTopic")
    }

    private fun loadSettings() {
        val ctx = applicationContext
        uniqueId = Settings.uniqueId(ctx)
        mqttUri = Settings.get(ctx, Settings.KEY_URI, "tcp://192.168.3.10:1883").trim()
        mqttUser = Settings.get(ctx, Settings.KEY_USERNAME, "").trim().ifBlank { null }
        mqttPass = Settings.get(ctx, Settings.KEY_PASSWORD, "").trim().ifBlank { null }
        baseTopic = Settings.get(ctx, Settings.KEY_BASE_TOPIC, "tablet/led").trim().trimEnd('/')
        cmdTopic = "$baseTopic/set"
        stateTopic = "$baseTopic/state"
        discoveryEnabled = Settings.isDiscoveryEnabled(ctx)
        Log.d(TAG, "loadSettings: uri=$mqttUri user=${mqttUser ?: "(none)"} passLen=${mqttPass?.length ?: 0} base=$baseTopic")
    }

    private fun loadSavedState() {
        val sp = getSharedPreferences(PREF_STATE, Context.MODE_PRIVATE)
        isOn = sp.getBoolean(K_ON, false)
        currentR.set(sp.getInt(K_R, 255))
        currentG.set(sp.getInt(K_G, 255))
        currentB.set(sp.getInt(K_B, 255))
        currentBr.set(sp.getInt(K_BR, 255))
        lastNonZeroBr.set(sp.getInt(K_LASTNZ, if (isOn) currentBr.get().coerceAtLeast(1) else 255))
    }

    private fun saveState() {
        getSharedPreferences(PREF_STATE, Context.MODE_PRIVATE).edit()
            .putBoolean(K_ON, isOn)
            .putInt(K_R, currentR.get())
            .putInt(K_G, currentG.get())
            .putInt(K_B, currentB.get())
            .putInt(K_BR, currentBr.get())
            .putInt(K_LASTNZ, lastNonZeroBr.get())
            .apply()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotif("Starting…"))
        loadSettings()
        restoreLed()
        connectIfNeeded()
        return START_STICKY
    }

    /** Put the LED back the way it was (e.g. after a reboot or an app update). */
    private fun restoreLed() {
        worker.execute {
            try {
                // Same rule as an ON command: brightness 0 means "use the last non-zero".
                val br = currentBr.get().takeIf { it > 0 } ?: lastNonZeroBr.get().coerceIn(1, 255)
                if (isOn) LedController.applyRgbBrightness(currentR.get(), currentG.get(), currentB.get(), br)
                else LedController.off()
            } catch (t: Throwable) {
                Log.e(TAG, "LED restore error", t)
            }
        }
    }

    /**
     * One client for the life of the service. Paho's automatic reconnect
     * handles drops after the first successful connect; until then, retry
     * every RETRY_MS (e.g. tablet boots before Wi-Fi or the broker is up).
     */
    private fun connectIfNeeded() {
        if (::client.isInitialized && client.isConnected) {
            updateNotif("Connected")
            return
        }
        if (!connectStarted.compareAndSet(false, true)) return
        Thread {
            try {
                if (!::client.isInitialized) {
                    client = MqttClient(mqttUri, uniqueId, null)
                    client.setCallback(this)
                }
                val opts = MqttConnectOptions().apply {
                    isAutomaticReconnect = true
                    isCleanSession = true
                    connectionTimeout = 10
                    keepAliveInterval = 30
                    mqttUser?.let { userName = it }
                    mqttPass?.let { password = it.toCharArray() }
                }
                Log.d(TAG, "Connecting to $mqttUri … (user=${mqttUser ?: "(none)"} passLen=${mqttPass?.length ?: 0})")
                client.connect(opts)
                // connectComplete() subscribes and publishes.
            } catch (t: Throwable) {
                Log.e(TAG, "MQTT connect error; retrying in ${RETRY_MS / 1000}s", t)
                updateNotif("Can't reach MQTT, retrying: ${t.message}")
                connectStarted.set(false)
                mainHandler.removeCallbacks(retryConnect)
                mainHandler.postDelayed(retryConnect, RETRY_MS)
            }
        }.start()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(retryConnect)
        try { if (::client.isInitialized && client.isConnected) client.disconnect() } catch (_: Throwable) {}
        try { if (::client.isInitialized) client.close() } catch (_: Throwable) {}
        worker.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ===== MQTT Callbacks =====
    /** Called after the first connect AND after every automatic reconnect. */
    override fun connectComplete(reconnect: Boolean, serverURI: String?) {
        Log.d(TAG, "connectComplete(reconnect=$reconnect) $serverURI")
        // Never call the blocking client from inside a Paho callback: the
        // callback thread is the one that would deliver the SUBACK, so
        // subscribe() would wait forever and no message would arrive again.
        worker.execute {
            try {
                client.subscribe(cmdTopic, 0)
                Log.d(TAG, "Subscribed to $cmdTopic")
                if (discoveryEnabled) publishDiscoveryRetained()
                publishState(off = !isOn)
                updateNotif(if (reconnect) "Connected (reconnected)" else "Connected")
            } catch (t: Throwable) {
                Log.e(TAG, "Subscribe after connect failed", t)
                updateNotif("Subscribe error: ${t.message}")
            }
        }
    }

    override fun connectionLost(cause: Throwable?) {
        // Paho keeps reconnecting on its own (automatic reconnect); don't
        // start a second client here, or the two would keep kicking each
        // other off the broker (same client id).
        Log.w(TAG, "Connection lost; reconnecting", cause)
        updateNotif("Reconnecting…")
    }

    override fun messageArrived(topic: String?, message: MqttMessage?) {
        val payload = message?.toString() ?: return
        Log.d(TAG, "RX $topic <- $payload")

        if (topic == stateTopic) {
            Log.d(TAG, "Ignoring message on state topic (device-owned).")
            return
        }

        try {
            // Parse into local vars
            var tmpTargetOn: Boolean? = null
            var r = currentR.get()
            var g = currentG.get()
            var b = currentB.get()
            var brFromMsg: Int? = null

            if (payload.equals("ON", ignoreCase = true)) {
                tmpTargetOn = true
            } else if (payload.equals("OFF", ignoreCase = true)) {
                tmpTargetOn = false
            } else {
                val json = JSONObject(payload)
                json.optString("state", null)?.let { s ->
                    tmpTargetOn = !s.equals("OFF", ignoreCase = true)
                }
                json.optInt("brightness", -1).takeIf { it >= 0 }?.let { brFromMsg = it }
                json.optJSONObject("color")?.let { c ->
                    r = c.optInt("r", r)
                    g = c.optInt("g", g)
                    b = c.optInt("b", b)
                }
            }

            val targetOn = tmpTargetOn ?: run {
                Log.w(TAG, "No state field provided; ignoring command.")
                return
            }
            val rr = r.coerceIn(0, 255)
            val gg = g.coerceIn(0, 255)
            val bb = b.coerceIn(0, 255)
            val brOpt = brFromMsg // final snapshot

            worker.execute {
                try {
                    if (!targetOn) {
                        // TURN OFF: do not zero currentBr; just publish 0
                        LedController.off()
                        isOn = false
                        saveState()
                        publishState(off = true, r = rr, g = gg, b = bb, brightnessOverride = 0)
                        return@execute
                    }

                    // TURN ON: use provided brightness if >0, else lastNonZero
                    var brChosen = brOpt ?: currentBr.get()
                    if (brOpt == null || brChosen == 0) {
                        brChosen = lastNonZeroBr.get().coerceIn(1, 255)
                    }
                    brChosen = brChosen.coerceIn(1, 255)

                    LedController.applyRgbBrightness(rr, gg, bb, brChosen)
                    isOn = true
                    currentR.set(rr); currentG.set(gg); currentB.set(bb); currentBr.set(brChosen)
                    if (brChosen > 0) lastNonZeroBr.set(brChosen)
                    saveState()
                    publishState(off = false, r = rr, g = gg, b = bb, brightnessOverride = brChosen)
                } catch (t: Throwable) {
                    Log.e(TAG, "LED apply error", t)
                    updateNotif("LED error: ${t.message}")
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "messageArrived parse error", t)
        }
    }


    override fun deliveryComplete(token: IMqttDeliveryToken?) {}

    // ===== Discovery & State =====
    private fun publishDiscoveryRetained() {
        if (!::client.isInitialized || !client.isConnected) return

        val deviceJson = JSONObject()
            .put("identifiers", uniqueId)
            .put("name", "Tablet LED")
            .put("manufacturer", "YourVendor")
            .put("model", "Android Tablet")

        val cfg = JSONObject()
            .put("name", "Tablet LED")
            .put("schema", "json")
            .put("command_topic", cmdTopic)
            .put("state_topic", stateTopic)
            .put("supported_color_modes", JSONArray(listOf("rgb")))
            .put("brightness", true)
            .put("unique_id", uniqueId)
            .put("optimistic", false)
            .put("device", deviceJson)

        val discTopic = "homeassistant/light/$uniqueId/config"
        publish(discTopic, cfg.toString(), retain = true)
        Log.d(TAG, "Discovery published: $discTopic")
    }

    private fun publishState(
        off: Boolean,
        r: Int = currentR.get(),
        g: Int = currentG.get(),
        b: Int = currentB.get(),
        brightnessOverride: Int? = null
    ) {
        if (!::client.isInitialized || !client.isConnected) return
        val brightness = brightnessOverride ?: if (off) 0 else currentBr.get()

        val st = JSONObject()
            .put("state", if (off) "OFF" else "ON")
            .put("brightness", brightness)
            .put("color_mode", "rgb")
            .put("color", JSONObject().put("r", r).put("g", g).put("b", b))

        publish(stateTopic, st.toString(), retain = true)
        Log.d(TAG, "TX $stateTopic -> $st")
    }

    private fun publish(topic: String, payload: String, retain: Boolean = false) {
        try {
            if (::client.isInitialized && client.isConnected) {
                val msg = MqttMessage(payload.toByteArray(Charsets.UTF_8)).apply {
                    isRetained = retain
                    qos = 0
                }
                client.publish(topic, msg)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "publish error", t)
        }
    }

    // ===== Notifications =====
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                CH_ID, "Tablet LED MQTT", NotificationManager.IMPORTANCE_LOW
            ).apply { description = "MQTT connection status" }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotif(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CH_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Tablet LED MQTT")
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotif(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotif(text))
    }
}
