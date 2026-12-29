package com.dostup.app.share

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The reservation belongs to the app, not the settings screen. Android supplies the credentials. */
class Hotspot(private val context: Context) {
    sealed interface State {
        data object Idle : State
        data object Starting : State
        class Active(val ssid: String, val password: String) : State
        data object Unavailable : State
    }

    private val pending = MutableStateFlow<State>(State.Idle)
    val state = pending.asStateFlow()
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var direct: DirectHotspot? = null
    private var generation = 0

    val permissions: Array<String>
        get() = if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        else arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)

    fun permitted() = permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Main thread. Called only after an explicit request, never just because the VPN restarted. */
    @SuppressLint("MissingPermission")
    fun start() {
        if (pending.value is State.Active || pending.value == State.Starting) return
        val wifi = context.getSystemService(WifiManager::class.java)
        if (wifi == null || !permitted()) {
            pending.value = State.Unavailable
            return
        }
        val token = ++generation
        pending.value = State.Starting
        if (Build.VERSION.SDK_INT >= 29 && context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)) {
            val group = DirectHotspot(
                context,
                ready = { if (token == generation) pending.value = it },
                failed = {
                    if (token == generation) {
                        direct = null
                        startSystem(wifi, token)
                    }
                },
                stopped = {
                    if (token == generation) {
                        direct = null
                        pending.value = State.Idle
                    }
                },
            )
            direct = group
            group.start()
        } else startSystem(wifi, token)
    }

    @SuppressLint("MissingPermission")
    private fun startSystem(wifi: WifiManager, token: Int) {
        val callback = object : WifiManager.LocalOnlyHotspotCallback() {
            @Suppress("DEPRECATION")
            override fun onStarted(result: WifiManager.LocalOnlyHotspotReservation) {
                if (token != generation) {
                    result.close()
                    return
                }
                val credentials = runCatching {
                    if (Build.VERSION.SDK_INT >= 30) {
                        val config = result.softApConfiguration
                        State.Active(config.ssid.orEmpty(), config.passphrase.orEmpty())
                    } else {
                        val config = requireNotNull(result.wifiConfiguration)
                        State.Active(config.SSID.orEmpty().removeSurrounding("\""), config.preSharedKey.orEmpty().removeSurrounding("\""))
                    }
                }.getOrNull()
                if (credentials == null || credentials.ssid.isEmpty() || credentials.password.isEmpty()) {
                    result.close()
                    pending.value = State.Unavailable
                    return
                }
                reservation = result
                pending.value = credentials
            }

            override fun onFailed(reason: Int) {
                if (token == generation) pending.value = State.Unavailable
            }

            override fun onStopped() {
                if (token == generation) {
                    reservation = null
                    pending.value = State.Idle
                }
            }
        }
        runCatching { wifi.startLocalOnlyHotspot(callback, Handler(Looper.getMainLooper())) }
            .onFailure { pending.value = State.Unavailable }
    }

    /** Never turn off a system hotspot that the user started outside ByeByeRKN. */
    fun stop() {
        generation++
        if (Build.VERSION.SDK_INT >= 29) direct?.close()
        direct = null
        runCatching { reservation?.close() }
        reservation = null
        pending.value = State.Idle
    }
}
