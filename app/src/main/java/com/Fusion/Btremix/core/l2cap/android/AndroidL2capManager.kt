package com.Fusion.Btremix.core.l2cap.android

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import com.Fusion.Btremix.core.l2cap.api.L2capConnection
import com.Fusion.Btremix.core.l2cap.api.L2capException
import com.Fusion.Btremix.core.l2cap.api.L2capManager
import com.Fusion.Btremix.core.l2cap.api.L2capTarget
import com.Fusion.Btremix.core.l2cap.api.L2capTransportMode
import com.Fusion.Btremix.core.transport.api.TransportState
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Android L2CAP CoC backend using public `BluetoothDevice.createL2capChannel` /
 * `createInsecureL2capChannel` APIs (available since API 29; project minSdk is 35).
 */
class AndroidL2capManager(context: Context) : L2capManager {
    private val appContext: Context = context.applicationContext
    private val adapter: BluetoothAdapter? =
        (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    override suspend fun connect(address: String, target: L2capTarget): L2capConnection =
        withContext(Dispatchers.IO) {
            val adapter = adapter ?: throw L2capException("Bluetooth is not available on this device")
            if (!adapter.isEnabled) throw L2capException("Bluetooth is turned off")
            val device = try {
                adapter.getRemoteDevice(address)
            } catch (error: IllegalArgumentException) {
                throw L2capException("'$address' is not a valid Bluetooth address", error)
            }
            if (target.mode == L2capTransportMode.CLASSIC_L2CAP) {
                throw L2capException("Classic L2CAP (PSM=${target.psm}) is not supported by public Android Bluetooth APIs")
            }

            val socket = try {
                @Suppress("MissingPermission")
                if (target.secure) {
                    device.createL2capChannel(target.psm)
                } else {
                    device.createInsecureL2capChannel(target.psm)
                }
            } catch (error: SecurityException) {
                throw L2capException("Bluetooth permission is required to open an L2CAP connection", error)
            } catch (error: Exception) {
                throw L2capException("Failed to create L2CAP channel for PSM=${target.psm}: ${error.message}", error)
            }

            try {
                runCatching { adapter.cancelDiscovery() }
                @Suppress("MissingPermission")
                socket.connect()
                AndroidL2capConnection(device, target.psm, socket)
            } catch (error: SecurityException) {
                runCatching { socket.close() }
                throw L2capException("Bluetooth permission is required to connect L2CAP PSM=${target.psm}", error)
            } catch (error: Exception) {
                runCatching { socket.close() }
                throw L2capException("L2CAP connection to $address (PSM=${target.psm}) failed: ${error.message}", error)
            }
        }

    override suspend fun close() = Unit
}

private class AndroidL2capConnection(
    device: BluetoothDevice,
    override val psm: Int,
    private val socket: BluetoothSocket,
) : L2capConnection {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow<TransportState>(TransportState.Connecting)
    private val chunks = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    private val writeMutex = Mutex()
    private val output: OutputStream = socket.outputStream
    private val input: InputStream = socket.inputStream

    override val address: String = device.address
    override val state: StateFlow<TransportState> = mutableState.asStateFlow()

    init {
        mutableState.value = TransportState.Connected
        scope.launch {
            chunks.subscriptionCount.first { it > 0 }
            readLoop()
        }
    }

    override fun incoming(): Flow<ByteArray> = chunks.asSharedFlow()

    override suspend fun write(bytes: ByteArray) = writeMutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                output.write(bytes)
                output.flush()
            } catch (error: Exception) {
                mutableState.value = TransportState.Error(error.message ?: "L2CAP write failed", error)
                throw L2capException("L2CAP write failed: ${error.message}", error)
            }
        }
    }

    override suspend fun close() {
        scope.cancel()
        runCatching { socket.close() }
        mutableState.value = TransportState.Disconnected
    }

    private suspend fun readLoop() {
        val buffer = ByteArray(1024)
        while (true) {
            val read = try {
                input.read(buffer)
            } catch (error: Exception) {
                mutableState.value = TransportState.Disconnected
                return
            }
            if (read < 0) {
                mutableState.value = TransportState.Disconnected
                return
            }
            if (read > 0) chunks.emit(buffer.copyOf(read))
        }
    }
}
