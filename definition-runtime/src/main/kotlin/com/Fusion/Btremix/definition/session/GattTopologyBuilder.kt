package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristicProperty
import com.Fusion.Btremix.core.bluetooth.api.BleService
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.TransportType
import com.Fusion.Btremix.scripting.api.ScriptStep
import java.util.UUID

/** Builds the virtual GATT topology a definition needs from transport, notify, and script steps. */
fun buildGattTopology(definition: LoadedDeviceDefinition): List<BleService> {
    val characteristics = linkedMapOf<UUID, LinkedHashMap<UUID, MutableSet<BleCharacteristicProperty>>>()
    fun declare(service: String, characteristic: String, vararg properties: BleCharacteristicProperty) {
        if (service.isBlank() || characteristic.isBlank()) return
        val serviceUuid = runCatching { UUID.fromString(service) }.getOrNull() ?: return
        val characteristicUuid = runCatching { UUID.fromString(characteristic) }.getOrNull() ?: return
        val byUuid = characteristics.getOrPut(serviceUuid) { linkedMapOf() }
        val props = byUuid.getOrPut(characteristicUuid) { mutableSetOf() }
        props += properties
    }

    definition.protocol.transport?.let { transport ->
        if (transport.type == TransportType.GATT) {
            transport.characteristic?.let { characteristic ->
                declare(
                    transport.service,
                    characteristic,
                    BleCharacteristicProperty.WRITE,
                    BleCharacteristicProperty.WRITE_WITHOUT_RESPONSE,
                    BleCharacteristicProperty.NOTIFY,
                )
            }
            transport.writeCharacteristic?.let { writeCharacteristic ->
                declare(
                    transport.service,
                    writeCharacteristic,
                    BleCharacteristicProperty.WRITE,
                    BleCharacteristicProperty.WRITE_WITHOUT_RESPONSE,
                )
            }
            transport.notifyCharacteristic?.let { notifyCharacteristic ->
                declare(transport.service, notifyCharacteristic, BleCharacteristicProperty.NOTIFY)
            }
        }
        transport.channels.values.forEach { channel ->
            if ((channel.type ?: transport.type) != TransportType.GATT) return@forEach
            val service = channel.service ?: transport.service
            channel.characteristic?.let { characteristic ->
                declare(
                    service,
                    characteristic,
                    BleCharacteristicProperty.WRITE,
                    BleCharacteristicProperty.WRITE_WITHOUT_RESPONSE,
                    BleCharacteristicProperty.NOTIFY,
                )
            }
            channel.writeCharacteristic?.let { writeCharacteristic ->
                declare(
                    service,
                    writeCharacteristic,
                    BleCharacteristicProperty.WRITE,
                    BleCharacteristicProperty.WRITE_WITHOUT_RESPONSE,
                )
            }
            channel.notifyCharacteristic?.let { notifyCharacteristic ->
                declare(service, notifyCharacteristic, BleCharacteristicProperty.NOTIFY)
            }
        }
    }
    definition.states.values.forEach { state ->
        state.notify?.let { notify ->
            val service = notify.service
            val characteristic = notify.characteristic
            if (service != null && characteristic != null) {
                declare(service, characteristic, BleCharacteristicProperty.NOTIFY, BleCharacteristicProperty.READ)
            }
        }
    }
    definition.actions.values.forEach { action ->
        action.script?.let { program ->
            fun visit(steps: List<ScriptStep>) {
                steps.forEach { step ->
                    when (step) {
                        is ScriptStep.Read -> declare(step.service, step.characteristic, BleCharacteristicProperty.READ)
                        is ScriptStep.Write -> declare(
                            step.service,
                            step.characteristic,
                            BleCharacteristicProperty.WRITE,
                            BleCharacteristicProperty.NOTIFY,
                        )
                        is ScriptStep.Subscribe -> declare(step.service, step.characteristic, BleCharacteristicProperty.NOTIFY)
                        is ScriptStep.If -> {
                            visit(step.thenSteps)
                            visit(step.elseSteps)
                        }
                        is ScriptStep.Repeat -> visit(step.steps)
                        else -> Unit
                    }
                }
            }
            visit(program.steps)
        }
    }
    return characteristics.map { (serviceUuid, byUuid) ->
        BleService(
            uuid = serviceUuid,
            characteristics = byUuid.map { (characteristicUuid, props) ->
                BleCharacteristic(serviceUuid, characteristicUuid, props.toSet())
            },
        )
    }
}
