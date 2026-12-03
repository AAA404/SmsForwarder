package cn.ppps.forwarder.utils

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.PowerManager


object ProximitySensorScreenHelper {
    private const val MAX_WAKELOCK_TIMEOUT_MS = 10 * 60 * 1000L

    private var mProximityWakeLock: PowerManager.WakeLock? = null
    private var sensorEventListener: SensorEventListener? = null

    fun refresh(context: Context) {
        val appContext = context.applicationContext ?: context
        if (SettingUtils.enableCloseToEarpieceTurnOffScreen) {
            if (mProximityWakeLock == null) {
                start(appContext)
            }
        } else {
            if (mProximityWakeLock != null || sensorEventListener != null) {
                stop(appContext)
            }
        }
    }

    fun isEnable() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP

    private fun start(context: Context) {
        if (!isEnable()) {
            return
        }
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        if (sensor == null) {
            mProximityWakeLock = null
            return
        }
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        if (!powerManager.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
            mProximityWakeLock = null
            return
        }
        val wakeLock = powerManager.newWakeLock(
            PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK,
            "smsForwarder:ProximitySensorScreenHelper"
        ).apply {
            setReferenceCounted(false)
        }
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                val its = event?.values ?: return
                if (its.isEmpty()) return
                if (event.sensor.type == Sensor.TYPE_PROXIMITY) {
                    //经过测试，当手贴近距离感应器的时候its[0]返回值为0.0，当手离开时返回1.0
                    if (its[0] == 0.0f) { // 贴近手机
                        if (!wakeLock.isHeld) {
                            wakeLock.acquire(MAX_WAKELOCK_TIMEOUT_MS) // 有界超时，防止回调丢失导致常驻 WakeLock
                        }
                    } else { // 远离手机
                        if (wakeLock.isHeld) {
                            try {
                                wakeLock.release()
                            } catch (_: Throwable) {
                                // Ignore already-released WakeLock.
                            }
                        }
                    }
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
            }
        }
        val registered = sensorManager.registerListener(
            listener,
            sensor,
            SensorManager.SENSOR_DELAY_NORMAL
        )
        if (registered) {
            mProximityWakeLock = wakeLock
            sensorEventListener = listener
        } else {
            mProximityWakeLock = null
            sensorEventListener = null
        }
    }

    private fun stop(context: Context) {
        sensorEventListener?.also {
            val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            sensorManager?.unregisterListener(it)
        }
        sensorEventListener = null
        mProximityWakeLock?.also { wakeLock ->
            if (wakeLock.isHeld) {
                try {
                    wakeLock.release()
                } catch (_: Throwable) {
                    // Ignore release race on auto-expired WakeLock.
                }
            }
        }
        mProximityWakeLock = null
    }
}