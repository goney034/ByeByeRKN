package com.dostup.app.share

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import java.security.SecureRandom

/** Autonomous group owner: ordinary Wi-Fi clients join with the network name and password. */
@RequiresApi(29)
@SuppressLint("MissingPermission")
internal class DirectHotspot(
    context: Context,
    private val ready: (Hotspot.State.Active) -> Unit,
    private val failed: () -> Unit,
    private val stopped: () -> Unit,
) {
    private val manager = context.getSystemService(WifiP2pManager::class.java)
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var channel: WifiP2pManager.Channel? = null
    private var owned = false
    private val timeout = Runnable { unavailable() }
    private val refresh = Runnable { inspect() }
    private val random = SecureRandom()
    private val name = "DIRECT-${random.nextInt(90) + 10}-ByeByeRKN"
    private val password = buildString { repeat(10) { append(random.nextInt(10)) } }

    fun start() {
        runCatching {
            val link = requireNotNull(manager.initialize(app, Looper.getMainLooper()) {
                if (channel != null) unavailable()
            })
            channel = link
            handler.postDelayed(timeout, 10_000)
            val config = WifiP2pConfig.Builder().setNetworkName(name).setPassphrase(password).build()
            manager.createGroup(link, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    if (channel === link) inspect()
                }

                override fun onFailure(reason: Int) {
                    if (channel === link) unavailable()
                }
            })
        }.onFailure { unavailable() }
    }

    private fun inspect() {
        val link = channel ?: return
        runCatching {
            manager.requestGroupInfo(link) { group ->
                if (channel !== link) return@requestGroupInfo
                if (group?.isGroupOwner == true && group.networkName == name) {
                    if (!owned) {
                        owned = true
                        handler.removeCallbacks(timeout)
                        ready(Hotspot.State.Active(name, password))
                    }
                    handler.postDelayed(refresh, 15_000)
                } else if (owned) {
                    owned = false
                    close()
                    stopped()
                } else {
                    // Acceptance of createGroup precedes assignment of the Wi-Fi interface.
                    handler.postDelayed(refresh, 350)
                }
            }
        }.onFailure { unavailable() }
    }

    private fun unavailable() {
        val wasActive = owned
        close()
        if (wasActive) stopped() else failed()
    }

    fun close() {
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(refresh)
        val link = channel ?: return
        channel = null
        if (owned) runCatching { manager.removeGroup(link, null) }
        owned = false
        runCatching { link.close() }
    }
}
