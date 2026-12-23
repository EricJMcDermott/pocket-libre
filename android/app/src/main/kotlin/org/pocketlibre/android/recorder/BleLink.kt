package org.pocketlibre.android.recorder

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.pocketlibre.core.protocol.LinkEvent
import org.pocketlibre.core.protocol.LinkEvents
import org.pocketlibre.core.protocol.Pocket
import org.pocketlibre.core.protocol.PocketException
import org.pocketlibre.core.protocol.PocketLink

/**
 * The recorder over Android's GATT client.
 *
 * Android allows one GATT operation at a time and drops others silently, so
 * each one takes [lock] and waits for its callback.
 */
@SuppressLint("MissingPermission")
class BleLink private constructor() : PocketLink {
    private val queue = LinkEvents { hangUp() }
    override val events get() = queue.incoming
    override var maxPayload = 20
        private set

    @Volatile override var connected = false
        private set

    private lateinit var gatt: BluetoothGatt
    private val lock = Mutex()
    private val ready = CompletableDeferred<Unit>()
    private var command: BluetoothGattCharacteristic? = null
    private var audio: BluetoothGattCharacteristic? = null

    private enum class Kind { MTU, SERVICES, DESCRIPTOR, WRITE }
    private class Pending(val kind: Kind) { val result = CompletableDeferred<Int>() }

    @Volatile private var waiting: Pending? = null

    /** A callback for something else, or for something long given up on, answers nothing. */
    private fun answer(kind: Kind, status: Int) { waiting?.takeIf { it.kind == kind }?.result?.complete(status) }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
            if (state == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected = true
                ready.complete(Unit)
            } else if (state == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                connected = false
                val gone = PocketException("The recorder disconnected ($status).")
                ready.completeExceptionally(gone)
                waiting?.result?.completeExceptionally(gone)
                queue.offer(LinkEvent.Disconnected("status $status"))
                // The permission can be taken away while connected, and an exception here would end the app.
                runCatching { g.close() }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) maxPayload = mtu - 3
            answer(Kind.MTU, status)
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = answer(Kind.SERVICES, status)
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = answer(Kind.DESCRIPTOR, status)
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = answer(Kind.WRITE, status)

        @Deprecated("Still what Android 12 and older call")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION") c.value?.let { received(c, it.copyOf()) }
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = received(c, value)
    }

    private fun hangUp() {
        connected = false
        runCatching { gatt.disconnect() }
    }

    private fun received(c: BluetoothGattCharacteristic, value: ByteArray) {
        when (c.uuid) {
            Pocket.COMMAND -> queue.offer(LinkEvent.Reply(value))
            Pocket.AUDIO -> queue.offer(LinkEvent.Audio(value))
        }
    }

    /** Android's Bluetooth calls throw all kinds of things once Bluetooth, or the permission for it, goes away. */
    private inline fun <T> guarded(what: String, block: () -> T): T = try {
        block()
    } catch (e: RuntimeException) {
        if (e is CancellationException) throw e
        throw PocketException("Bluetooth failed ($what).", e)
    }

    private suspend fun operation(kind: Kind, timeoutMs: Long = 8_000, start: () -> Boolean): Int = lock.withLock {
        if (!connected) throw PocketException("The recorder disconnected.")
        val what = kind.name.lowercase()
        val pending = Pending(kind)
        waiting = pending
        try {
            // "Busy" passes within moments; Android has no callback for it.
            var tries = 0
            while (!guarded(what, start)) {
                if (++tries > 20 || !connected) throw PocketException("Bluetooth is busy ($what).")
                delay(25)
            }
            withTimeoutOrNull(timeoutMs) { pending.result.await() } ?: run {
                // Android goes on waiting for this one and refuses all others, so the connection is of no use any more.
                hangUp()
                queue.offer(LinkEvent.Disconnected("no answer to $what"))
                throw PocketException("Bluetooth didn't answer ($what).")
            }
        } finally {
            waiting = null
        }
    }

    private suspend fun setUp() {
        operation(Kind.MTU) { gatt.requestMtu(517) }
        runCatching { gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
        operation(Kind.SERVICES, 15_000) { gatt.discoverServices() }
        val service = guarded("services") { gatt.getService(Pocket.SERVICE) } ?: throw PocketException("This device isn't a Pocket recorder.")
        command = service.getCharacteristic(Pocket.COMMAND)
        audio = service.getCharacteristic(Pocket.AUDIO)
        notify(command ?: throw PocketException("This device isn't a Pocket recorder."), true)
    }

    private suspend fun notify(c: BluetoothGattCharacteristic, on: Boolean) {
        guarded("notify") { gatt.setCharacteristicNotification(c, on) }
        val descriptor = c.getDescriptor(Pocket.CCCD) ?: throw PocketException("The recorder doesn't offer notifications.")
        val value = if (on) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
        val status = operation(Kind.DESCRIPTOR) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = value
                @Suppress("DEPRECATION")
                gatt.writeDescriptor(descriptor)
            }
        }
        if (status != BluetoothGatt.GATT_SUCCESS) throw PocketException("The recorder refused notifications ($status).")
    }

    override suspend fun write(payload: ByteArray) {
        val c = command ?: throw PocketException("The recorder isn't ready.")
        val type = if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        operation(Kind.WRITE) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(c, payload, type) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                c.value = payload
                c.writeType = type
                @Suppress("DEPRECATION")
                gatt.writeCharacteristic(c)
            }
        }
    }

    override suspend fun subscribeAudio() = notify(audio ?: throw PocketException("The recorder has no audio channel."), true)
    override suspend fun unsubscribeAudio() {
        audio?.let { notify(it, false) }
    }

    override suspend fun close() {
        val was = connected
        connected = false
        runCatching { gatt.disconnect() }
        // Closing at once can leave the link up inside the Bluetooth stack.
        if (was) delay(150)
        runCatching { gatt.close() }
        queue.close()
    }

    companion object {
        /** With [whenever], Android waits quietly until the recorder is near, however long that takes. */
        suspend fun connect(context: Context, device: BluetoothDevice, whenever: Boolean = false, timeoutMs: Long = 20_000): BleLink {
            var last: Exception? = null
            repeat(if (whenever) 1 else 3) { attempt ->
                if (attempt > 0) delay(600L * attempt)
                val link = BleLink()
                try {
                    link.gatt = link.guarded("connect") { device.connectGatt(context, whenever, link.callback, BluetoothDevice.TRANSPORT_LE) }
                        ?: throw PocketException("Bluetooth is off.")
                    if (whenever) link.ready.await()
                    else withTimeoutOrNull(timeoutMs) { link.ready.await() } ?: throw PocketException("The recorder didn't answer.")
                    link.setUp()
                    return link
                } catch (e: PocketException) {
                    last = e
                    link.close()
                } catch (e: CancellationException) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { link.close() }
                    throw e
                }
            }
            throw last ?: PocketException("The recorder didn't answer.")
        }
    }
}
