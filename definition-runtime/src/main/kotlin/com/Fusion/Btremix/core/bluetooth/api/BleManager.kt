package com.Fusion.Btremix.core.bluetooth.api

import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

interface BleManager {
    fun scan(): Flow<BleScanResult>
    suspend fun stopScan()
    suspend fun connect(device: BleDevice): BleConnection
}

interface BleConnection {
    val state: StateFlow<ConnectionState>
    val mtu: StateFlow<Int>
        get() = MutableStateFlow(DEFAULT_ATT_MTU)

    suspend fun discoverServices(): List<BleService>
    suspend fun read(characteristic: BleCharacteristic): ByteArray
    suspend fun write(characteristic: BleCharacteristic, data: ByteArray, withResponse: Boolean = true)
    fun notifications(characteristic: BleCharacteristic): Flow<ByteArray>
    suspend fun requestMtu(mtu: Int): Int = DEFAULT_ATT_MTU
    suspend fun readRssi(): Int? = null
    suspend fun readDescriptor(characteristic: BleCharacteristic, descriptorUuid: UUID): ByteArray? = null
    fun requestConnectionPriority(priority: BleConnectionPriority): Boolean = false
    suspend fun disconnect()

    companion object {
        const val DEFAULT_ATT_MTU: Int = 23
        const val MAX_ATT_MTU: Int = 517
    }
}
