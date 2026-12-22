package org.pocketlibre.android.ble

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.pocketlibre.android.protocol.DeviceRecording
import org.pocketlibre.android.protocol.ProtocolConstants
import java.io.BufferedInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

/**
 * Fast transfer over the Pocket hotspot. Requires user system approval via
 * WifiNetworkSpecifier. Routes only the transfer socket through the acquired Network.
 */
class WifiFastTransfer(private val context: Context) {
    data class Result(val data: ByteArray, val verified: Boolean)

    @SuppressLint("MissingPermission")
    suspend fun download(
        ble: PocketBleClient,
        recording: DeviceRecording,
        ssid: String,
        password: String,
        onProgress: ((Int, Int) -> Unit)? = null,
    ): Result = withContext(Dispatchers.IO) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        var boundNetwork: Network? = null
        val networkReady = CompletableDeferred<Network>()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                networkReady.complete(network)
            }

            override fun onUnavailable() {
                networkReady.completeExceptionally(IllegalStateException("Wi-Fi join declined or failed"))
            }
        }
        try {
            // Start BLE path so APP&U&WIFI can switch an active transfer (PROTOCOL.md).
            ble.sendCommand("U&${recording.date}&${recording.timestamp}")
            // Subscribe audio sink is handled inside download when using BLE;
            // for Wi-Fi switch we just need the command sequence the vendor uses.
            ble.sendCommand("U&WIFI")
            ble.sendCommand("WIFIO")

            if (Build.VERSION.SDK_INT < 29) {
                error("Fast transfer requires Android 10+")
            }
            val specifier = WifiNetworkSpecifier.Builder()
                .setSsid(ssid)
                .setWpa2Passphrase(password)
                .build()
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specifier)
                .build()
            cm.requestNetwork(request, callback)
            boundNetwork = withTimeout(60_000) { networkReady.await() }

            // Announce size via BLE if available
            val expected = AtomicInteger(0)
            // Socket through the Pocket AP only
            val socket = boundNetwork!!.socketFactory.createSocket()
            socket.soTimeout = 30_000
            socket.connect(
                InetSocketAddress(ProtocolConstants.TRANSFER_HOST, ProtocolConstants.TRANSFER_PORT),
                15_000,
            )
            val input = BufferedInputStream(socket.getInputStream())
            val buffer = ArrayList<Byte>()
            val chunk = ByteArray(16 * 1024)
            val marker = ProtocolConstants.END_MARKER
            var markerMatch = 0
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                for (i in 0 until n) {
                    val b = chunk[i]
                    buffer.add(b)
                    if (b == marker[markerMatch]) {
                        markerMatch++
                        if (markerMatch == marker.size) {
                            // Strip marker
                            repeat(marker.size) { buffer.removeAt(buffer.lastIndex) }
                            socket.close()
                            val data = ByteArray(buffer.size) { buffer[it] }
                            val verified = expected.get() <= 0 || data.size == expected.get()
                            onProgress?.invoke(data.size, expected.get())
                            return@withContext Result(data, verified)
                        }
                    } else {
                        markerMatch = if (b == marker[0]) 1 else 0
                    }
                }
                onProgress?.invoke(buffer.size, expected.get())
            }
            socket.close()
            val data = ByteArray(buffer.size) { buffer[it] }
            Result(data, false)
        } finally {
            try {
                cm.unregisterNetworkCallback(callback)
            } catch (_: Exception) {
            }
            try {
                ble.sendCommand("WIFIC")
            } catch (t: Exception) {
                Log.w(TAG, "Wi-Fi cleanup failed", t)
            }
        }
    }

    fun filesPerApSession(firmware: String): Int {
        val key = firmware.trim().let { v ->
            when {
                v.startsWith("1.8") -> "1.8"
                v.startsWith("1.7") -> "1.7"
                else -> null
            }
        }
        return ProtocolConstants.FILES_PER_AP_SESSION[key]
            ?: ProtocolConstants.DEFAULT_FILES_PER_AP_SESSION
    }

    companion object {
        private const val TAG = "WifiFastTransfer"
    }
}
