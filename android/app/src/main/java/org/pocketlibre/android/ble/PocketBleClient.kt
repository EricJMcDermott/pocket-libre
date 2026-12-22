package org.pocketlibre.android.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.pocketlibre.android.protocol.BleAudioAssembler
import org.pocketlibre.android.protocol.DeviceRecording
import org.pocketlibre.android.protocol.MessageParser
import org.pocketlibre.android.protocol.ProtocolConstants
import org.pocketlibre.android.protocol.splitMessages
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

data class ScannedPocket(
    val address: String,
    val name: String,
    val rssi: Int,
)

data class DeviceInfo(
    val battery: Int = -1,
    val firmware: String = "unknown",
    val wifiFirmware: String = "unknown",
    val usedMb: Int = 0,
    val totalMb: Int = 0,
    val state: Int = -1,
)

@SuppressLint("MissingPermission")
class PocketBleClient(private val context: Context) {
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private val adapter: BluetoothAdapter? =
        context.getSystemService(BluetoothManager::class.java)?.adapter

    private val writeMutex = Mutex()
    private val messages = CopyOnWriteArrayList<Pair<Long, String>>()
    private val messageWaiters = CopyOnWriteArrayList<CompletableDeferred<Unit>>()
    private val audioAssembler = BleAudioAssembler()
    private val audioSignal = CompletableDeferred<Unit>().let { AtomicBoolean(false) to java.util.concurrent.atomic.AtomicReference<CompletableDeferred<Unit>?>(null) }

    private var gatt: BluetoothGatt? = null
    private var cmdChar: BluetoothGattCharacteristic? = null
    private var audioChar: BluetoothGattCharacteristic? = null
    private var cmdReady = CompletableDeferred<Boolean>()
    private val disconnected = AtomicBoolean(false)

    private val _connection = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connection: StateFlow<ConnectionState> = _connection

    private val _scanResults = MutableStateFlow<List<ScannedPocket>>(emptyList())
    val scanResults: StateFlow<List<ScannedPocket>> = _scanResults

    private var scanCallback: ScanCallback? = null

    sealed class ConnectionState {
        data object Disconnected : ConnectionState()
        data object Connecting : ConnectionState()
        data class Connected(val address: String, val name: String?) : ConnectionState()
        data class Error(val message: String) : ConnectionState()
    }

    fun startScan(timeoutMs: Long = 12_000) {
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null) {
            _connection.value = ConnectionState.Error("Bluetooth is unavailable")
            return
        }
        stopScan()
        _scanResults.value = emptyList()
        // Filter in callback: short advertised UUIDs and name prefixes are unreliable across stacks.
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val seen = LinkedHashMap<String, ScannedPocket>()
        scanCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.device.name ?: result.scanRecord?.deviceName ?: return
                if (!name.startsWith(ProtocolConstants.DEVICE_NAME_PREFIX)) return
                seen[result.device.address] = ScannedPocket(result.device.address, name, result.rssi)
                _scanResults.value = seen.values.sortedByDescending { it.rssi }
            }

            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "Scan failed: $errorCode")
            }
        }
        try {
            scanner.startScan(null, settings, scanCallback)
        } catch (t: SecurityException) {
            _connection.value = ConnectionState.Error("Bluetooth permission denied")
            return
        }
        scope.launch {
            delay(timeoutMs)
            stopScan()
        }
    }

    fun stopScan() {
        scanCallback?.let {
            try {
                adapter?.bluetoothLeScanner?.stopScan(it)
            } catch (_: Exception) {
            }
        }
        scanCallback = null
    }

    suspend fun connect(address: String, name: String? = null): Boolean = withContext(Dispatchers.Main) {
        stopScan()
        disconnect()
        disconnected.set(false)
        cmdReady = CompletableDeferred()
        messages.clear()
        _connection.value = ConnectionState.Connecting
        val device = adapter?.getRemoteDevice(address)
            ?: run {
                _connection.value = ConnectionState.Error("Unknown device")
                return@withContext false
            }
        gatt = if (Build.VERSION.SDK_INT >= 23) {
            device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(context, false, gattCallback)
        }
        val ok = try {
            withTimeout(20_000) { cmdReady.await() }
        } catch (_: TimeoutCancellationException) {
            false
        }
        if (ok) {
            _connection.value = ConnectionState.Connected(address, name)
        } else {
            disconnect()
            _connection.value = ConnectionState.Error("Could not connect")
        }
        ok
    }

    fun disconnect() {
        disconnected.set(true)
        try {
            gatt?.close()
        } catch (_: Exception) {
        }
        gatt = null
        cmdChar = null
        audioChar = null
        _connection.value = ConnectionState.Disconnected
        wakeMessages()
    }

    suspend fun authenticate(sessionKey: String): Boolean? {
        val responses = sendAndCollect("SK&$sessionKey", waitMs = 2_000)
        return MessageParser.authResult(responses)
    }

    suspend fun readDeviceInfo(): DeviceInfo {
        val battery = MessageParser.parseBattery(sendAndCollect("BAT"))
        val fw = MessageParser.parseFirmware(sendAndCollect("FW"))
        val wf = MessageParser.parseWifiFirmware(sendAndCollect("WF"))
        val (used, total) = MessageParser.parseStorage(sendAndCollect("SPACE"))
        return DeviceInfo(battery, fw, wf, used, total)
    }

    suspend fun listDirs(): List<String> =
        MessageParser.parseDirs(sendAndCollect("LIST_DIRS", waitMs = 3_000))

    suspend fun listFilesComplete(date: String, tries: Int = 2): List<DeviceRecording>? {
        repeat(tries) { attempt ->
            if (attempt > 0) delay(1_000)
            val (recs, complete) = MessageParser.parseListing(sendAndCollect("LIST&$date", waitMs = 4_000))
            if (complete) return recs
        }
        return null
    }

    suspend fun listAllRecordings(): List<DeviceRecording> {
        val dirs = listDirs()
        val all = ArrayList<DeviceRecording>()
        for (d in dirs) {
            listFilesComplete(d)?.let { all.addAll(it) }
            delay(200)
        }
        return all.sortedWith(compareBy({ it.sortKey.first }, { it.sortKey.second }))
    }

    /**
     * Download over BLE. Returns (keptMp3Bytes, verifiedAgainstAnnouncement).
     */
    suspend fun downloadBle(
        recording: DeviceRecording,
        onProgress: ((received: Int, expected: Int) -> Unit)? = null,
    ): Pair<ByteArray, Boolean> = withContext(Dispatchers.Default) {
        audioAssembler.reset()
        enableAudioNotifications(true)
        val responses = sendAndCollect("U&${recording.date}&${recording.timestamp}", waitMs = 3_000)
        val expected = MessageParser.parseSizeAnnouncement(responses)
        var stall = 0
        while (true) {
            if (disconnected.get()) break
            val progressed = waitAudio(5_000)
            if (!progressed) {
                stall++
                if (stall >= 5) break
                continue
            }
            stall = 0
            onProgress?.invoke(audioAssembler.receivedSize, expected)
            if (expected > 0 && audioAssembler.receivedSize >= expected) break
        }
        enableAudioNotifications(false)
        val verified = expected > 0 && audioAssembler.receivedSize == expected && !disconnected.get()
        val data = audioAssembler.trimToSyncWord()
        data to verified
    }

    suspend fun wifiCredentials(): Pair<String, String>? =
        MessageParser.parseWifiCredentials(sendAndCollect("WIFI"))

    suspend fun sendCommand(command: String) {
        writeCommand(command)
    }

    suspend fun requestWifiStatus(): Int {
        val responses = sendAndCollect("WIFIS")
        return responses.firstNotNullOfOrNull {
            if (it.startsWith("${ProtocolConstants.RSP_PREFIX}WIFIS&")) {
                it.substringAfterLast("&").toIntOrNull()
            } else null
        } ?: -1
    }

    private suspend fun sendAndCollect(command: String, waitMs: Long = 1_500): List<String> {
        val since = messages.size
        writeCommand(command)
        delay(300)
        val deadline = System.currentTimeMillis() + waitMs
        while (System.currentTimeMillis() < deadline) {
            val gotNew = waitMessages(500)
            if (!gotNew && messages.size > since) {
                // quiet period after traffic
                delay(400)
                if (!waitMessages(200)) break
            }
        }
        return messages.drop(since).map { it.second }
    }

    private suspend fun writeCommand(command: String) = writeMutex.withLock {
        val g = gatt ?: error("Not connected")
        val c = cmdChar ?: error("Command characteristic missing")
        val payload = (ProtocolConstants.CMD_PREFIX + command).toByteArray(Charsets.US_ASCII)
        val ok = if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, payload, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            @Suppress("DEPRECATION")
            c.value = payload
            @Suppress("DEPRECATION")
            g.writeCharacteristic(c)
        }
        if (!ok) Log.w(TAG, "Write failed for $command")
    }

    private fun enableNotifications(characteristic: BluetoothGattCharacteristic) {
        val g = gatt ?: return
        g.setCharacteristicNotification(characteristic, true)
        val cccd = characteristic.getDescriptor(CCCD)
        if (cccd != null) {
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                @Suppress("DEPRECATION")
                cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                g.writeDescriptor(cccd)
            }
        }
    }

    private suspend fun enableAudioNotifications(enable: Boolean) {
        val g = gatt ?: return
        val c = audioChar ?: return
        g.setCharacteristicNotification(c, enable)
        val cccd = c.getDescriptor(CCCD) ?: return
        val value = if (enable) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
        }
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(cccd, value)
        } else {
            @Suppress("DEPRECATION")
            cccd.value = value
            @Suppress("DEPRECATION")
            g.writeDescriptor(cccd)
        }
        delay(200)
    }

    private suspend fun waitMessages(timeoutMs: Long): Boolean {
        val waiter = CompletableDeferred<Unit>()
        messageWaiters += waiter
        return try {
            withTimeout(timeoutMs) { waiter.await(); true }
        } catch (_: TimeoutCancellationException) {
            false
        } finally {
            messageWaiters.remove(waiter)
        }
    }

    private suspend fun waitAudio(timeoutMs: Long): Boolean {
        val before = audioAssembler.receivedSize
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (audioAssembler.receivedSize > before) return true
            delay(50)
        }
        return audioAssembler.receivedSize > before
    }

    private fun wakeMessages() {
        messageWaiters.forEach { it.complete(Unit) }
        messageWaiters.clear()
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                gatt.requestMtu(247)
                gatt.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                disconnected.set(true)
                if (!cmdReady.isCompleted) cmdReady.complete(false)
                _connection.value = ConnectionState.Disconnected
                wakeMessages()
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            Log.i(TAG, "MTU $mtu status=$status")
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                cmdReady.complete(false)
                return
            }
            val service = gatt.getService(UUID.fromString(ProtocolConstants.AUDIO_SERVICE))
            cmdChar = service?.getCharacteristic(UUID.fromString(ProtocolConstants.CMD_NOTIFY_CHAR))
            audioChar = service?.getCharacteristic(UUID.fromString(ProtocolConstants.AUDIO_NOTIFY_CHAR))
            if (cmdChar == null) {
                cmdReady.complete(false)
                return
            }
            // Enable command notifications BEFORE any commands.
            enableNotifications(cmdChar!!)
            scope.launch {
                delay(400)
                cmdReady.complete(true)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            @Suppress("DEPRECATION")
            val value = characteristic.value ?: return
            handleNotify(characteristic.uuid, value)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            handleNotify(characteristic.uuid, value)
        }
    }

    private fun handleNotify(uuid: UUID, value: ByteArray) {
        when (uuid.toString().lowercase()) {
            ProtocolConstants.CMD_NOTIFY_CHAR -> {
                val text = value.toString(Charsets.US_ASCII)
                val now = System.nanoTime()
                for (part in splitMessages(text).ifEmpty { listOf(text) }) {
                    messages += now to part
                }
                wakeMessages()
            }
            ProtocolConstants.AUDIO_NOTIFY_CHAR -> {
                audioAssembler.accept(value)
            }
        }
    }

    companion object {
        private const val TAG = "PocketBleClient"
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
