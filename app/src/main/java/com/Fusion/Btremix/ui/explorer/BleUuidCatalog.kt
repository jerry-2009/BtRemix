package com.Fusion.Btremix.ui.explorer

import java.util.UUID

/**
 * Standard Bluetooth SIG 16-bit UUID resolver for Services, Characteristics, and Descriptors.
 *
 * Custom 128-bit vendor UUIDs fall back cleanly to short/full hex formatting without ever hardcoding
 * proprietary vendor profiles.
 */
object BleUuidCatalog {
    private const val SIG_BASE_SUFFIX = "-0000-1000-8000-00805f9b34fb"

    private val sigServices: Map<Int, String> = mapOf(
        0x1800 to "Generic Access",
        0x1801 to "Generic Attribute",
        0x1802 to "Immediate Alert",
        0x1803 to "Link Loss",
        0x1804 to "Tx Power",
        0x1805 to "Current Time",
        0x180A to "Device Information",
        0x180D to "Heart Rate",
        0x180F to "Battery Service",
        0x1812 to "Human Interface Device",
        0x181A to "Environmental Sensing",
        0x181C to "User Data",
        0x1826 to "Fitness Machine",
        0x1843 to "Audio Input Control",
        0x1844 to "Volume Control",
        0x1845 to "Volume Offset Control",
        0x1846 to "Coordinated Set Identification",
        0x184D to "Microphone Control",
        0x184E to "Audio Stream Control",
        0x184F to "Broadcast Audio Scan",
        0x1850 to "Published Audio Capabilities",
        0x1853 to "Common Audio",
        0x1854 to "Hearing Access",
        0x1855 to "Telephony and Media Audio",
        0xFE2C to "Fast Pair",
        0xFD6F to "Exposure Notification",
    )

    private val sigCharacteristics: Map<Int, String> = mapOf(
        0x2A00 to "Device Name",
        0x2A01 to "Appearance",
        0x2A04 to "Peripheral Preferred Connection Parameters",
        0x2A05 to "Service Changed",
        0x2A07 to "Tx Power Level",
        0x2A19 to "Battery Level",
        0x2A23 to "System ID",
        0x2A24 to "Model Number String",
        0x2A25 to "Serial Number String",
        0x2A26 to "Firmware Revision String",
        0x2A27 to "Hardware Revision String",
        0x2A28 to "Software Revision String",
        0x2A29 to "Manufacturer Name String",
        0x2A2A to "IEEE Regulatory Certification",
        0x2A37 to "Heart Rate Measurement",
        0x2A50 to "PnP ID",
        0x2A6E to "Temperature",
        0x2A6F to "Humidity",
        0x2AA6 to "Central Address Resolution",
        0x2B29 to "Client Supported Features",
        0x2B2A to "Database Hash",
        0x2B3A to "Server Supported Features",
        0x2B7D to "Volume State",
        0x2B7E to "Volume Control Point",
        0x2B7F to "Volume Flags",
    )

    private val sigDescriptors: Map<Int, String> = mapOf(
        0x2900 to "Characteristic Extended Properties",
        0x2901 to "Characteristic User Description",
        0x2902 to "Client Characteristic Configuration (CCCD)",
        0x2903 to "Server Characteristic Configuration",
        0x2904 to "Characteristic Presentation Format",
        0x2905 to "Characteristic Aggregate Format",
        0x2906 to "Valid Range",
        0x2907 to "External Report Reference",
        0x2908 to "Report Reference",
    )

    /** Extracts the 16-bit SIG UUID when [uuid] uses the Bluetooth Base UUID, or `null` otherwise. */
    fun sig16BitCode(uuid: UUID): Int? {
        val text = uuid.toString().lowercase()
        if (!text.endsWith(SIG_BASE_SUFFIX) || !text.startsWith("0000")) return null
        return text.substring(4, 8).toIntOrNull(16)
    }

    fun isStandardSigUuid(uuid: UUID): Boolean = sig16BitCode(uuid) != null

    /** Concise identifier: `0x180F` for 16-bit SIG UUIDs, or first 8 hex chars for custom 128-bit UUIDs. */
    fun shortUuid(uuid: UUID): String {
        val sig = sig16BitCode(uuid)
        return if (sig != null) {
            "0x%04X".format(sig)
        } else {
            uuid.toString().substring(0, 8).uppercase()
        }
    }

    fun serviceName(uuid: UUID): String? = sig16BitCode(uuid)?.let(sigServices::get)

    fun characteristicName(uuid: UUID): String? = sig16BitCode(uuid)?.let(sigCharacteristics::get)

    fun descriptorName(uuid: UUID): String? = sig16BitCode(uuid)?.let(sigDescriptors::get)

    fun displayName(uuid: UUID): String? =
        serviceName(uuid) ?: characteristicName(uuid) ?: descriptorName(uuid)

    fun labelWithShortUuid(uuid: UUID): String {
        val short = shortUuid(uuid)
        val name = displayName(uuid)
        return if (name != null) "$name ($short)" else short
    }
}
