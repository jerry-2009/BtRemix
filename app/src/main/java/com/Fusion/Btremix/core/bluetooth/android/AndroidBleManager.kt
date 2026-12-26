package com.Fusion.Btremix.core.bluetooth.android

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristicProperty
import com.Fusion.Btremix.core.bluetooth.api.BleConnection
import com.Fusion.Btremix.core.bluetooth.api.BleConnectionPriority
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleDescriptor
import com.Fusion.Btremix.core.bluetooth.api.BleError
import com.Fusion.Btremix.core.bluetooth.api.BleException
import com.Fusion.Btremix.core.bluetooth.api.BleManager
import com.Fusion.Btremix.core.bluetooth.api.BleScanResult
import com.Fusion.Btremix.core.bluetooth.api.BleService
import com.Fusion.Btremix.core.bluetooth.api.ConnectionState
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class AndroidBleManager(context: Context) : BleManager {
    private val appContext = context.applicationContext
    private val adapter: BluetoothAdapter? =
        appContext.getSystemService(BluetoothManager::class.java)?.adapter
    private val activeScan = AtomicReference<ScanCallback?>(null)

    @SuppressLint("MissingPermission")
    override fun scan(): Flow<BleScanResult> = callbackFlow {
        val scanner = adapter?.bluetoothLeScanner
            ?: throw BleException(BleError.BluetoothUnavailable("Bluetooth LE is unavailable or disabled"))
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                trySend(result.toBleScanResult())
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { trySend(it.toBleScanResult()) }
            }

            override fun onScanFailed(errorCode: Int) {
                close(BleException(BleError.Gatt(errorCode, "BLE scan failed (code=$errorCode)")))
            }
        }
        if (!activeScan.compareAndSet(null, callback)) {
            throw BleException(BleError.InvalidState("A BLE scan is already active"))
        }
        try {
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            scanner.startScan(null, settings, callback)
        } catch (error: SecurityException) {
            activeScan.compareAndSet(callback, null)
            close(BleException(BleError.PermissionDenied(error.message ?: "Bluetooth scan permission denied")))
        } catch (error: RuntimeException) {
            activeScan.compareAndSet(callback, null)
            close(BleException(BleError.Unknown("Unable to start BLE scan", error)))
        }
        awaitClose {
            if (activeScan.compareAndSet(callback, null)) runCatching { scanner.stopScan(callback) }
        }
    }

    @SuppressLint("MissingPermission")
    override fun scanCompanion(manufacturerId: Int?): Flow<BleScanResult> = callbackFlow {
        val scanner = adapter?.bluetoothLeScanner
            ?: throw BleException(BleError.BluetoothUnavailable("Bluetooth LE is unavailable or disabled"))
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                trySend(result.toBleScanResult())
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { trySend(it.toBleScanResult()) }
            }

            override fun onScanFailed(errorCode: Int) {
                close(BleException(BleError.Gatt(errorCode, "BLE companion scan failed (code=$errorCode)")))
            }
        }
        val filters = manufacturerId?.let {
            listOf(ScanFilter.Builder().setManufacturerData(it, ByteArray(0)).build())
        }
        try {
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            scanner.startScan(filters, settings, callback)
        } catch (error: SecurityException) {
            close(BleException(BleError.PermissionDenied(error.message ?: "Bluetooth scan permission denied")))
        } catch (error: RuntimeException) {
            close(BleException(BleError.Unknown("Unable to start BLE companion scan", error)))
        }
        awaitClose {
            runCatching { scanner.stopScan(callback) }
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun stopScan() {
        val callback = activeScan.getAndSet(null) ?: return
        try {
            adapter?.bluetoothLeScanner?.stopScan(callback)
        } catch (error: SecurityException) {
            throw BleException(BleError.PermissionDenied(error.message ?: "Bluetooth scan permission denied"))
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun connect(device: BleDevice): BleConnection {
        val bluetoothAdapter = adapter
            ?: throw BleException(BleError.BluetoothUnavailable("Bluetooth adapter is unavailable"))
        if (!bluetoothAdapter.isEnabled) {
            throw BleException(BleError.BluetoothUnavailable("Bluetooth is disabled"))
        }
        val remoteDevice = try {
            bluetoothAdapter.getRemoteDevice(device.address)
        } catch (error: IllegalArgumentException) {
            throw BleException(BleError.DeviceUnavailable("Invalid Bluetooth address: ${device.address}"))
        } catch (error: SecurityException) {
            throw BleException(BleError.PermissionDenied(error.message ?: "Bluetooth connect permission denied"))
        }
        return try {
            withTimeout(OPERATION_TIMEOUT_MS) {
                suspendCancellableCoroutine { continuation ->
                    val connection = AndroidBleConnection(remoteDevice)
                    connection.beginConnect(continuation)
                    try {
                        connection.attachGatt(
                            remoteDevice.connectGatt(appContext, false, connection, BluetoothDevice.TRANSPORT_LE),
                        )
                    } catch (error: SecurityException) {
                        continuation.resumeWithException(
                            BleException(BleError.PermissionDenied(error.message ?: "Bluetooth connect permission denied")),
                        )
                    } catch (error: RuntimeException) {
                        continuation.resumeWithException(BleException(BleError.Unknown("Unable to connect to device", error)))
                    }
                    continuation.invokeOnCancellation { connection.disconnectQuietly() }
                }
            }
        } catch (_: TimeoutCancellationException) {
            throw BleException(BleError.Timeout("Timed out while connecting to ${device.address}"))
        }
    }

    private fun ScanResult.toBleScanResult(): BleScanResult {
        val record = scanRecord
        val manufacturer = buildMap {
            record?.manufacturerSpecificData?.let { sparse ->
                for (index in 0 until sparse.size()) put(sparse.keyAt(index), sparse.valueAt(index).clone())
            }
        }
        val serviceData = buildMap {
            record?.serviceData?.forEach { (parcelUuid, data) ->
                if (data != null) put(parcelUuid.uuid, data.clone())
            }
        }
        val txPowerValue = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            txPower.takeIf { it != ScanResult.TX_POWER_NOT_PRESENT }
        } else {
            record?.txPowerLevel?.takeIf { it != Int.MIN_VALUE }
        }
        val connectable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) isConnectable else null
        val resultDevice = device
        return BleScanResult(
            device = BleDevice(
                id = resultDevice.address,
                address = resultDevice.address,
                name = record?.deviceName ?: runCatching { resultDevice.name }.getOrNull(),
            ),
            rssi = rssi,
            manufacturerData = manufacturer,
            serviceUuids = record?.serviceUuids.orEmpty().map { it.uuid },
            serviceData = serviceData,
            txPowerLevel = txPowerValue,
            isConnectable = connectable,
            rawBytes = record?.bytes?.clone(),
        )
    }

    private companion object {
        const val OPERATION_TIMEOUT_MS = 15_000L
    }
}

/** One router per connection. A characteristic UUID alone is not unique across services. */
internal class GattNotificationRouter {
    private val events = MutableSharedFlow<Pair<Pair<UUID, UUID>, ByteArray>>(extraBufferCapacity = 32)

    fun publish(characteristic: BluetoothGattCharacteristic, value: ByteArray) {
        val service = characteristic.service?.uuid ?: return
        events.tryEmit((service to characteristic.uuid) to value.clone())
    }

    fun notifications(characteristic: BleCharacteristic): Flow<ByteArray> {
        val key = characteristic.serviceUuid to characteristic.uuid
        return events.filter { it.first == key }.map { it.second }
    }
}

private class AndroidBleConnection(private val device: BluetoothDevice) : BluetoothGattCallback(), BleConnection {
    private val mutableState = MutableStateFlow<ConnectionState>(ConnectionState.Connecting)
    override val state = mutableState
    private val mutableMtu = MutableStateFlow(BleConnection.DEFAULT_ATT_MTU)
    override val mtu: StateFlow<Int> = mutableMtu.asStateFlow()
    private val operationMutex = Mutex()
    private val notificationEvents = GattNotificationRouter()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = AtomicReference<CompletableDeferred<GattResult>?>(null)
    private val pendingMtu = AtomicReference<CompletableDeferred<GattResult>?>(null)
    private val pendingRssi = AtomicReference<CompletableDeferred<GattResult>?>(null)
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var services: Map<Pair<UUID, UUID>, BluetoothGattCharacteristic> = emptyMap()
    @Volatile private var connectContinuation: kotlinx.coroutines.CancellableContinuation<BleConnection>? = null

    fun beginConnect(continuation: kotlinx.coroutines.CancellableContinuation<BleConnection>) {
        connectContinuation = continuation
    }

    fun attachGatt(value: BluetoothGatt?) {
        if (value == null) {
            connectContinuation?.takeIf { it.isActive }?.resumeWithException(
                BleException(BleError.DeviceUnavailable("The device did not accept the connection")),
            )
        } else {
            gatt = value
        }
    }

    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
        if (status != BluetoothGatt.GATT_SUCCESS) {
            mutableState.value = ConnectionState.Error(BleError.Gatt(status))
            val error = BleException(BleError.Gatt(status))
            pending.getAndSet(null)?.completeExceptionally(error)
            pendingMtu.getAndSet(null)?.completeExceptionally(error)
            pendingRssi.getAndSet(null)?.completeExceptionally(error)
            mutableMtu.value = BleConnection.DEFAULT_ATT_MTU
            connectContinuation?.takeIf { it.isActive }?.resumeWithException(error)
            connectContinuation = null
            gatt.close()
            this.gatt = null
            cleanupScope.coroutineContext[Job]?.cancel()
            return
        }
        when (newState) {
            BluetoothProfile.STATE_CONNECTED -> {
                mutableState.value = ConnectionState.Connected
                connectContinuation?.takeIf { it.isActive }?.resume(this)
                connectContinuation = null
            }
            BluetoothProfile.STATE_DISCONNECTED -> {
                mutableState.value = ConnectionState.Disconnected
                val lost = BleException(BleError.DeviceUnavailable("The BLE connection was lost"))
                pending.getAndSet(null)?.completeExceptionally(lost)
                pendingMtu.getAndSet(null)?.completeExceptionally(lost)
                pendingRssi.getAndSet(null)?.completeExceptionally(lost)
                mutableMtu.value = BleConnection.DEFAULT_ATT_MTU
                gatt.close()
                this.gatt = null
                cleanupScope.coroutineContext[Job]?.cancel()
            }
        }
    }

    override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
        complete(GattResult(status = status))
    }

    @Suppress("DEPRECATION")
    override fun onCharacteristicRead(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        status: Int,
    ) {
        complete(GattResult(status = status, data = characteristic.value?.clone()))
    }

    override fun onCharacteristicRead(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
        status: Int,
    ) {
        complete(GattResult(status = status, data = value.clone()))
    }

    override fun onCharacteristicWrite(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        status: Int,
    ) {
        complete(GattResult(status = status))
    }

    @Suppress("DEPRECATION")
    override fun onDescriptorRead(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        status: Int,
    ) {
        complete(GattResult(status = status, data = descriptor.value?.clone()))
    }

    override fun onDescriptorRead(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        status: Int,
        value: ByteArray,
    ) {
        complete(GattResult(status = status, data = value.clone()))
    }

    override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
        complete(GattResult(status = status))
    }

    override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {
        pendingRssi.get()?.complete(GattResult(status = status, rssi = rssi))
    }

    @Suppress("DEPRECATION")
    override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
        characteristic.value?.let { notificationEvents.publish(characteristic, it) }
    }

    override fun onCharacteristicChanged(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
    ) {
        notificationEvents.publish(characteristic, value)
    }

    override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
        if (status == BluetoothGatt.GATT_SUCCESS) {
            mutableMtu.value = mtu
        }
        pendingMtu.get()?.complete(GattResult(status = status, mtu = mtu))
    }

    override suspend fun discoverServices(): List<BleService> {
        ensureConnected()
        mutableState.value = ConnectionState.DiscoveringServices
        perform("discover services") { current -> current.discoverServices() }
        services = emptyMap()
        val discovered = checkGatt()?.services.orEmpty().map { service ->
            BleService(
                uuid = service.uuid,
                isPrimary = service.type == BluetoothGattService.SERVICE_TYPE_PRIMARY,
                characteristics = service.characteristics.map { characteristic ->
                    BleCharacteristic(
                        serviceUuid = service.uuid,
                        uuid = characteristic.uuid,
                        properties = BleCharacteristicProperty.fromAndroidProperties(characteristic.properties),
                        descriptors = characteristic.descriptors.map {
                            BleDescriptor(characteristic.uuid, it.uuid)
                        },
                    ).also { services = services + ((service.uuid to characteristic.uuid) to characteristic) }
                },
            )
        }
        mutableState.value = ConnectionState.Ready
        return discovered
    }

    override suspend fun read(characteristic: BleCharacteristic): ByteArray {
        requireProperty(characteristic, BleCharacteristicProperty.READ)
        val native = findCharacteristic(characteristic)
        return perform("read characteristic") { current -> current.readCharacteristic(native) }
            .data ?: throw BleException(BleError.Gatt(BluetoothGatt.GATT_FAILURE, "Read returned no data"))
    }

    @SuppressLint("MissingPermission")
    override suspend fun write(characteristic: BleCharacteristic, data: ByteArray, withResponse: Boolean) {
        val required = if (withResponse) BleCharacteristicProperty.WRITE else BleCharacteristicProperty.WRITE_WITHOUT_RESPONSE
        requireProperty(characteristic, required)
        val native = findCharacteristic(characteristic)
        val writeType = if (withResponse) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        perform("write characteristic") { current ->
            current.writeCharacteristic(native, data.clone(), writeType) == BluetoothStatusCodes.SUCCESS
        }
    }

    override fun notifications(characteristic: BleCharacteristic): Flow<ByteArray> =
        notifications(characteristic) {}

    @SuppressLint("MissingPermission")
    override fun notifications(
        characteristic: BleCharacteristic,
        onSubscribed: () -> Unit,
    ): Flow<ByteArray> = callbackFlow {
        val native = findCharacteristic(characteristic)
        if (BleCharacteristicProperty.NOTIFY !in characteristic.properties &&
            BleCharacteristicProperty.INDICATE !in characteristic.properties
        ) throw BleException(BleError.InvalidState("Characteristic does not support notifications or indications"))
        val descriptor = native.getDescriptor(CCCD_UUID)
            ?: throw BleException(BleError.InvalidState("Client configuration descriptor is missing"))
        val notifyEnabled = BleCharacteristicProperty.NOTIFY in characteristic.properties
        val cccdValue = if (notifyEnabled) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            notificationEvents.notifications(characteristic).collect { trySend(it) }
        }
        val stateWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
            mutableState.filter { it == ConnectionState.Disconnected || it is ConnectionState.Error }.first()
            close(BleException(BleError.DeviceUnavailable("The BLE connection was closed")))
        }
        try {
            perform("enable notifications") { current ->
                if (!current.setCharacteristicNotification(native, true)) return@perform false
                current.writeDescriptor(descriptor, cccdValue) == BluetoothStatusCodes.SUCCESS
            }
        } catch (error: Throwable) {
            collector.cancel()
            stateWatcher.cancel()
            throw error
        }
        onSubscribed()
        awaitClose {
            collector.cancel()
            stateWatcher.cancel()
            cleanupScope.launch {
                runCatching {
                    perform("disable notifications") { current ->
                        if (!current.setCharacteristicNotification(native, false)) return@perform false
                        current.writeDescriptor(
                            descriptor,
                            BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE,
                        ) == BluetoothStatusCodes.SUCCESS
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun requestMtu(mtu: Int): Int {
        val targetMtu = mtu.coerceIn(BleConnection.DEFAULT_ATT_MTU, BleConnection.MAX_ATT_MTU)
        val result = performWith(pendingMtu, "request MTU") { current -> current.requestMtu(targetMtu) }
        return result.mtu ?: mutableMtu.value
    }

    @SuppressLint("MissingPermission")
    override suspend fun readRssi(): Int? {
        val result = performWith(pendingRssi, "read RSSI") { current -> current.readRemoteRssi() }
        return result.rssi
    }

    @SuppressLint("MissingPermission")
    override suspend fun readDescriptor(characteristic: BleCharacteristic, descriptorUuid: UUID): ByteArray? {
        val native = findCharacteristic(characteristic)
        val descriptor = native.getDescriptor(descriptorUuid)
            ?: throw BleException(BleError.InvalidState("Descriptor $descriptorUuid not found"))
        return perform("read descriptor") { current -> current.readDescriptor(descriptor) }.data
    }

    @SuppressLint("MissingPermission")
    override fun requestConnectionPriority(priority: BleConnectionPriority): Boolean {
        val androidPriority = when (priority) {
            BleConnectionPriority.BALANCED -> BluetoothGatt.CONNECTION_PRIORITY_BALANCED
            BleConnectionPriority.HIGH -> BluetoothGatt.CONNECTION_PRIORITY_HIGH
            BleConnectionPriority.LOW_POWER -> BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER
        }
        return runCatching { checkGatt().requestConnectionPriority(androidPriority) }.getOrDefault(false)
    }

    override suspend fun disconnect() {
        val current = gatt ?: return
        mutableState.value = ConnectionState.Disconnecting
        val closed = BleException(BleError.DeviceUnavailable("The BLE connection was closed"))
        pending.getAndSet(null)?.completeExceptionally(closed)
        pendingMtu.getAndSet(null)?.completeExceptionally(closed)
        pendingRssi.getAndSet(null)?.completeExceptionally(closed)
        mutableMtu.value = BleConnection.DEFAULT_ATT_MTU
        runCatching { current.disconnect() }
        current.close()
        gatt = null
        mutableState.value = ConnectionState.Disconnected
        cleanupScope.coroutineContext[Job]?.cancel()
    }

    fun disconnectQuietly() {
        val closed = BleException(BleError.DeviceUnavailable("The BLE connection was closed"))
        pending.getAndSet(null)?.completeExceptionally(closed)
        pendingMtu.getAndSet(null)?.completeExceptionally(closed)
        pendingRssi.getAndSet(null)?.completeExceptionally(closed)
        mutableMtu.value = BleConnection.DEFAULT_ATT_MTU
        gatt?.let { runCatching { it.disconnect(); it.close() } }
        gatt = null
        mutableState.value = ConnectionState.Disconnected
        cleanupScope.coroutineContext[Job]?.cancel()
    }

    private suspend fun perform(operation: String, start: (BluetoothGatt) -> Boolean): GattResult =
        performWith(pending, operation, start)

    private suspend fun performWith(
        ref: AtomicReference<CompletableDeferred<GattResult>?>,
        operation: String,
        start: (BluetoothGatt) -> Boolean,
    ): GattResult {
        ensureConnected()
        return operationMutex.withLock {
            val current = checkGatt()
            val deferred = CompletableDeferred<GattResult>()
            if (!ref.compareAndSet(null, deferred)) {
                throw BleException(BleError.InvalidState("Another GATT operation is active"))
            }
            try {
                if (!start(current)) throw BleException(BleError.Gatt(BluetoothGatt.GATT_FAILURE, "Unable to start $operation"))
                val result = withTimeout(OPERATION_TIMEOUT_MS) { deferred.await() }
                if (result.status != BluetoothGatt.GATT_SUCCESS) {
                    throw BleException(BleError.Gatt(result.status, "$operation failed (status=${result.status})"))
                }
                result
            } catch (error: SecurityException) {
                throw BleException(BleError.PermissionDenied(error.message ?: "Bluetooth permission denied"))
            } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
                val timeout = BleError.Timeout("Timed out while attempting to $operation")
                mutableState.value = ConnectionState.Error(timeout)
                pending.getAndSet(null)?.completeExceptionally(BleException(timeout))
                pendingMtu.getAndSet(null)?.completeExceptionally(BleException(timeout))
                pendingRssi.getAndSet(null)?.completeExceptionally(BleException(timeout))
                mutableMtu.value = BleConnection.DEFAULT_ATT_MTU
                runCatching { current.disconnect(); current.close() }
                gatt = null
                throw BleException(timeout)
            } finally {
                ref.compareAndSet(deferred, null)
            }
        }
    }

    private fun complete(result: GattResult) {
        pending.get()?.complete(result)
    }

    private fun findCharacteristic(model: BleCharacteristic): BluetoothGattCharacteristic {
        ensureConnected()
        return services[model.serviceUuid to model.uuid]
            ?: throw BleException(BleError.InvalidState("Discover services before using a characteristic"))
    }

    private fun requireProperty(characteristic: BleCharacteristic, property: BleCharacteristicProperty) {
        if (property !in characteristic.properties) {
            throw BleException(BleError.InvalidState("Characteristic does not support ${property.name.lowercase()}"))
        }
    }

    private fun ensureConnected() {
        if (mutableState.value !in setOf(
                ConnectionState.Connected,
                ConnectionState.DiscoveringServices,
                ConnectionState.Ready,
            )
        ) {
            throw BleException(BleError.InvalidState("BLE connection is not ready (${mutableState.value})"))
        }
    }

    private fun checkGatt(): BluetoothGatt = gatt
        ?: throw BleException(BleError.InvalidState("BLE connection is closed"))

    private data class GattResult(
        val status: Int,
        val data: ByteArray? = null,
        val mtu: Int? = null,
        val rssi: Int? = null,
    )

    private companion object {
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val OPERATION_TIMEOUT_MS = 15_000L
    }
}
