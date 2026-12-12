package com.Fusion.Btremix.core.bluetooth.android

import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import java.util.UUID
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class GattNotificationRouterTest {
    @Test
    fun identicalCharacteristicIds_areIsolatedByServiceAndSnapshotBytes(): Unit = runBlocking {
        val router = GattNotificationRouter()
        val id = UUID.randomUUID()
        fun characteristic(service: UUID) =
            BluetoothGattCharacteristic(id, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0).also {
                BluetoothGattService(service, BluetoothGattService.SERVICE_TYPE_PRIMARY).addCharacteristic(it)
            }
        val first = characteristic(UUID.randomUUID())
        val second = characteristic(UUID.randomUUID())
        fun receive(service: UUID) = async(start = CoroutineStart.UNDISPATCHED) {
            router.notifications(BleCharacteristic(service, id)).first()
        }
        val a = receive(first.service.uuid)
        val b = receive(second.service.uuid)
        val buffer = byteArrayOf(42)
        router.publish(second, buffer)
        buffer[0] = 21
        router.publish(first, buffer)
        withTimeout(5000) {
            assertArrayEquals(byteArrayOf(21), a.await())
            assertArrayEquals(byteArrayOf(42), b.await())
        }
    }
}
