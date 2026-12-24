package org.pocketlibre.android.recorder

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.ParcelUuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withTimeoutOrNull
import org.pocketlibre.core.protocol.HostWifi
import org.pocketlibre.core.protocol.Pocket
import org.pocketlibre.core.protocol.PocketException
import org.pocketlibre.core.protocol.PocketLink
import javax.net.SocketFactory

data class Found(val address: String, val name: String, val rssi: Int)

enum class Obstacle { PERMISSION, BLUETOOTH_OFF, LOCATION_OFF, NO_BLUETOOTH }

/** What the phone's radios can do right now; tests put a pretend recorder behind it. */
interface Radio {
    val permissions: List<String>
    fun obstacle(): Obstacle?
    fun scan(): Flow<List<Found>>
    suspend fun connect(address: String, whenever: Boolean = false): PocketLink
    fun wifi(): HostWifi
}

@SuppressLint("MissingPermission")
class AndroidRadio(private val context: Context) : Radio {
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    /** Android 12 asks for Bluetooth itself; before that, looking for devices counted as location. */
    override val permissions: List<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    override fun obstacle(): Obstacle? = when {
        !context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) || adapter == null -> Obstacle.NO_BLUETOOTH
        permissions.any { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED } -> Obstacle.PERMISSION
        adapter?.isEnabled != true -> Obstacle.BLUETOOTH_OFF
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S && context.getSystemService(LocationManager::class.java)?.isLocationEnabled == false -> Obstacle.LOCATION_OFF
        else -> null
    }

    override fun scan(): Flow<List<Found>> = callbackFlow {
        val scanner = adapter?.bluetoothLeScanner ?: run { close(PocketException("Bluetooth is off.")); return@callbackFlow }
        val found = LinkedHashMap<String, Found>()
        val callback = object : ScanCallback() {
            override fun onScanResult(type: Int, result: ScanResult) { runCatching { seen(result) } }

            private fun seen(result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: result.device.name
                val services = result.scanRecord?.serviceUuids.orEmpty().map { it.uuid }
                if (name?.startsWith(Pocket.NAME_PREFIX, ignoreCase = true) != true && Pocket.ADVERTISED_SERVICES.none { it in services }) return
                found[result.device.address] = Found(result.device.address, name ?: "Pocket", result.rssi)
                trySend(found.values.sortedByDescending { it.rssi })
            }

            override fun onScanFailed(code: Int) { close(PocketException("Looking for recorders failed ($code).")) }
        }
        // Names can't be matched by prefix in a filter, so the services are filtered and the name is checked above.
        val filters = Pocket.ADVERTISED_SERVICES.map { ScanFilter.Builder().setServiceUuid(ParcelUuid(it)).build() } + ScanFilter.Builder().build()
        try {
            scanner.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        } catch (e: RuntimeException) {
            // The permission or Bluetooth itself went away a moment ago.
            close(PocketException("Looking for recorders failed.", e))
            return@callbackFlow
        }
        awaitClose { runCatching { scanner.stopScan(callback) } }
    }

    override suspend fun connect(address: String, whenever: Boolean): PocketLink {
        val device = runCatching { adapter?.getRemoteDevice(address) }.getOrNull() ?: throw PocketException("Bluetooth is off.")
        return BleLink.connect(context, device, whenever)
    }

    override fun wifi(): HostWifi = PocketHotspot(context)
}

/** Joins the recorder's hotspot for the transfer alone; everything else stays on the usual network. */
class PocketHotspot(context: Context) : HostWifi {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null

    override suspend fun join(ssid: String, password: String, timeoutMs: Long): SocketFactory? {
        leave()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(WifiNetworkSpecifier.Builder().setSsid(ssid).setIsHiddenSsid(true).setWpa2Passphrase(password).build())
            .build()
        val joined = CompletableDeferred<Network?>()
        val listener = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { joined.complete(network) }
            override fun onUnavailable() { joined.complete(null) }
        }
        callback = listener
        try {
            connectivity.requestNetwork(request, listener, timeoutMs.toInt())
        } catch (_: RuntimeException) {
            // Not allowed on this phone, or too many requests: the same as not getting in.
            callback = null
            return null
        }
        return withTimeoutOrNull(timeoutMs + 1_000) { joined.await() }?.socketFactory
    }

    override suspend fun leave() {
        callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        callback = null
    }
}
