package de.tailremote.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException

/**
 * Prueft und steuert Tailscale auf dem Geraet.
 *
 * Tailscale Android bietet einen exportierten Broadcast-Receiver
 * (com.tailscale.ipn.IPNReceiver) mit den Actions CONNECT_VPN / DISCONNECT_VPN.
 * Der Broadcast wirkt nur zuverlaessig, wenn der Tailscale-Prozess lebt;
 * deshalb oeffnen wir bei Bedarf zunaechst die Tailscale-App und senden dann.
 */
object TailnetGate {

    const val TAILSCALE_PKG = "com.tailscale.ipn"
    const val ACTION_CONNECT = "com.tailscale.ipn.CONNECT_VPN"
    const val ACTION_DISCONNECT = "com.tailscale.ipn.DISCONNECT_VPN"

    /** True, wenn die Tailscale-App installiert ist. */
    fun isInstalled(ctx: Context): Boolean = try {
        ctx.packageManager.getPackageInfo(TAILSCALE_PKG, 0)
        true
    } catch (_: Exception) {
        false
    }

    /**
     * Sendet den CONNECT_VPN-Broadcast an Tailscale.
     * Gibt true zurueck, wenn der Broadcast zugestellt wurde.
     */
    fun sendConnect(ctx: Context): Boolean = send(ctx, ACTION_CONNECT)

    /** True, wenn der Tailscale-Host per TCP erreichbar ist (DNS + Connect). */
    fun isHostReachable(host: String, port: Int, timeoutMs: Int = 1500): Boolean {
        return try {
            val addr = java.net.InetAddress.getByName(host)
            Socket().use { socket ->
                socket.connect(InetSocketAddress(addr, port), timeoutMs)
            }
            true
        } catch (_: UnknownHostException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    /** Bringt die Tailscale-App in den Vordergrund (weckt den Prozess). */
    fun openApp(ctx: Context) {
        val launch = ctx.packageManager.getLaunchIntentForPackage(TAILSCALE_PKG)
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(launch)
        }
    }

    private fun send(ctx: Context, action: String): Boolean = try {
        val intent = Intent(action).setClassName(TAILSCALE_PKG, "$TAILSCALE_PKG.IPNReceiver")
        ctx.sendBroadcast(intent)
        true
    } catch (_: Exception) {
        false
    }

    /** Deep-Link in die Tailscale-Settings (Fallback, falls kein Launch-Intent existiert). */
    fun openSettings(ctx: Context) {
        runCatching {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("tailscale://navigate/main/devices"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { openApp(ctx) }
    }
}
