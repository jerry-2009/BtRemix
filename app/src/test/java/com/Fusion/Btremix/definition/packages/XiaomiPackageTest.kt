package com.Fusion.Btremix.definition.packages

import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.definition.api.DefinitionRuntimeApi
import com.Fusion.Btremix.definition.api.DefinitionSchema
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.rfcommServiceCandidates
import com.Fusion.Btremix.definition.session.DefinitionSessionException
import com.Fusion.Btremix.definition.session.DefinitionSessionFactory
import com.Fusion.Btremix.definition.session.FakeRfcommConnection
import com.Fusion.Btremix.definition.session.ResolvedDriverBundle
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.RuntimeError
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.driver.DriverCryptoProvider
import com.Fusion.Btremix.driver.QuickJsVm
import com.Fusion.Btremix.driver.StandardDriverCrypto
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.codec.framed.SegmentedFrameCodec
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionRegistry
import com.Fusion.Btremix.tools.btxc.BtxcCompiler
import com.Fusion.Btremix.tools.btxc.BtxcException
import com.Fusion.Btremix.tools.btxc.DriverPackCompiler
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Xiaomi acceptance: v7 QuickJS MMA sandbox driver (36 vectors, framing, state sync) & v6 RCSP. */
class XiaomiPackageTest {
    private val emptyExtensions = ProtocolExtensionRegistry()

    @Test
    fun mmaPackage_isDecoupledFormat1ReferencingStandaloneDriverWithStrictDependencyGate() {
        val compiledDriver = compileMmaDriver()
        val driverPkg = DriverPackageValidator().validate(DriverPackageReader().read(compiledDriver.drpkgBytes))
        assertEquals("xiaomi.mma.driver", driverPkg.driverId)

        val compiled = compileMmaPackage()
        assertEquals(emptyList<String>(), compiled.warnings)
        assertThrows(BtxcException::class.java) {
            BtxcCompiler(emptyExtensions).compile(mmaSourcePath(), targetSchema = DefinitionSchema.VERSION_V6)
        }

        val pkg = DevicePackageValidator(emptyExtensions)
            .validate(DevicePackageReader().read(compiled.dcpkgBytes))
        val definition = pkg.definition

        assertEquals(1, pkg.packageFormat)
        assertEquals(null, pkg.driver)
        assertEquals("xiaomi.mma.driver", definition.driverRef?.id)
        assertEquals("xiaomi.mma", definition.id)
        assertEquals(DefinitionSchema.VERSION_V7, definition.manifest.schemaVersion)
        assertEquals(DefinitionRuntimeApi.V3, definition.manifest.runtimeApi)
        assertTrue(definition.manifest.requiresDriver)
        assertTrue(definition.manifest.extensions.isEmpty())
        assertEquals("rfcomm", definition.protocol.transport?.type?.name?.lowercase())
        assertEquals(
            listOf(
                UUID.fromString("0000FD2D-0000-1000-8000-00805F9B34FB"),
                UUID.fromString("00001101-0000-1000-8000-008584D01810"),
            ),
            definition.protocol.transport?.rfcommServiceCandidates(),
        )

        // Strict dependency gate: install device before driver -> MissingDriverDependency;
        // install driver then device -> succeeds; uninstall referenced driver -> DriverInUse.
        val tempDir = Files.createTempDirectory("mma-gate-test").toFile()
        try {
            val drvReg = DriverPackageRegistry()
            val devReg = DevicePackageRegistry()
            val drvMgr = DriverPackageManager(
                store = DriverPackageStore(tempDir.resolve("drivers")),
                registry = drvReg,
                referencingDevicePackages = { driverId ->
                    devReg.all().filter { it.definition.driverRef?.id == driverId }.map { it.packageId }.sorted()
                },
            )
            val devMgr = DevicePackageManager(
                store = DevicePackageStore(tempDir.resolve("devices")),
                validator = DevicePackageValidator(emptyExtensions),
                registry = devReg,
                driverLookup = { id -> drvReg.find(id) },
            )
            val missing = assertThrows(PackageException::class.java) {
                devMgr.install(compiled.dcpkgBytes, "xiaomi.mma.dcpkg")
            }
            assertTrue(missing.error is PackageError.MissingDriverDependency)
            assertTrue(drvMgr.install(compiledDriver.drpkgBytes, "xiaomi.mma.driver.drpkg") is DriverInstallResult.Installed)
            assertTrue(devMgr.install(compiled.dcpkgBytes, "xiaomi.mma.dcpkg") is PackageInstallResult.Installed)
            val inUse = assertThrows(PackageException::class.java) { drvMgr.uninstall("xiaomi.mma.driver") }
            assertEquals(listOf("xiaomi.mma"), (inUse.error as PackageError.DriverInUse).referencingPackageIds)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun mmaDriver_matchesAllThirtySixNativeLibraryVectors() = runBlocking {
        val pkg = validatedMmaPackage()
        VECTORS.forEachIndexed { index, (challengeHex, expectedHex) ->
            val connection = FakeRfcommConnection(name = "Redmi Buds 6 Play")
            connection.onWrite = { frame ->
                val req = decodeRcspRequest(frame)
                when (req.command) {
                    0x50 -> {
                        if (index == 0) {
                            assertArrayEquals(
                                hex("FE DC BA C4 50 00 12 90 01") + hex(challengeHex) + hex("EF"),
                                frame,
                            )
                        }
                        assertArrayEquals(byteArrayOf(0x01) + hex(challengeHex), req.payload)
                        connection.emit(rcspResponse(0x00, 0x50, 0, req.sequence, byteArrayOf(0x01) + hex(expectedHex)))
                    }
                    0x51 -> {
                        assertArrayEquals(hex("01 00"), req.payload)
                        connection.emit(rcspResponse(0x00, 0x51, 0, req.sequence, byteArrayOf(0x01)))
                    }
                    0x02 -> connection.emit(rcspResponse(0x00, 0x02, 0, req.sequence, hex("04 07 D5 53 45")))
                    0xF3 -> connection.emit(rcspResponse(0x00, 0xF3, 0, req.sequence, hex("04 00 0B 01 00")))
                    else -> error("Unexpected MMA command 0x${req.command.toString(16)}")
                }
            }
            val session = mmaSessionFactory(pkg, seqByte = 0x90, challengeHex = challengeHex).openStream(
                BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds 6 Play"),
                connection,
                pkg.definition,
            )
            try {
                assertEquals("vector $index ($challengeHex)", DeviceLifecycleState.Ready, session.lifecycle.value)
                assertEquals(StateValue.BooleanValue(true), session.state.value("authenticated"))
            } finally {
                session.close()
            }
            assertTrue(connection.closed)
        }

        // Flip 1 bit of the first vector's response to verify rejection.
        val (firstChallenge, firstExpected) = VECTORS.first()
        val badResponse = hex(firstExpected).also { it[0] = (it[0].toInt() xor 0x01).toByte() }
        val badConnection = FakeRfcommConnection(name = "Redmi Buds")
        badConnection.onWrite = { frame ->
            val req = decodeRcspRequest(frame)
            if (req.command == 0x50) {
                badConnection.emit(rcspResponse(0x00, 0x50, 0, req.sequence, byteArrayOf(0x01) + badResponse))
            }
        }
        val failure = runCatching {
            mmaSessionFactory(pkg, seqByte = 0x90, challengeHex = firstChallenge).openStream(
                BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds"),
                badConnection,
                pkg.definition,
            )
        }.exceptionOrNull() as DefinitionSessionException
        assertEquals("driver.fault", failure.error.code)
        assertTrue(failure.error.message.contains("auth.mismatch"))
        assertTrue(badConnection.closed)
    }

    @Test
    fun mmaDriver_authenticatesUpdatesBatteryHandlesSingleByteChunksAndSetsNoiseMode() = runBlocking {
        val pkg = validatedMmaPackage()
        val (challengeHex, expectedHex) = VECTORS[2]
        val connection = FakeRfcommConnection(name = "Redmi Buds 6 Play")
        var noiseCode = 0x01
        var batteryPayload = hex("04 07 D5 53 45")
        var lastSetPayload = byteArrayOf()

        connection.onWrite = { frame ->
            val req = decodeRcspRequest(frame)
            when (req.command) {
                0x50 -> {
                    val reply = rcspResponse(0x00, 0x50, 0, req.sequence, byteArrayOf(0x01) + hex(expectedHex))
                    // Feed single-byte chunks to verify streaming resync & reassembly in JS.
                    reply.forEach { byte -> connection.emit(byteArrayOf(byte)) }
                }
                0x51 -> {
                    connection.emit(rcspResponse(0x00, 0x51, 0, req.sequence, byteArrayOf(0x01)))
                }
                0x02 -> {
                    assertArrayEquals(hex("00 00 00 80"), req.payload)
                    connection.emit(rcspResponse(0x00, 0x02, 0, req.sequence, batteryPayload))
                }
                0xF3 -> {
                    assertArrayEquals(hex("00 0B"), req.payload)
                    // Coalesce an unrelated noise-free frame or deliver direct response.
                    connection.emit(rcspResponse(0x00, 0xF3, 0, req.sequence, byteArrayOf(0x04, 0x00, 0x0B, noiseCode.toByte(), 0x00)))
                }
                0xF2 -> {
                    lastSetPayload = req.payload.clone()
                    noiseCode = req.payload[3].toInt() and 0xff
                }
                else -> error("Unexpected MMA command 0x${req.command.toString(16)}")
            }
        }

        val session = mmaSessionFactory(pkg, seqByte = 0xFE, challengeHex = challengeHex).openStream(
            BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds 6 Play"),
            connection,
            pkg.definition,
        )

        assertEquals(DeviceLifecycleState.Ready, session.lifecycle.value)
        assertEquals(StateValue.BooleanValue(true), session.state.value("authenticated"))
        assertEquals(StateValue.IntValue(85), session.state.value("battery.left"))
        assertEquals(StateValue.IntValue(83), session.state.value("battery.right"))
        assertEquals(StateValue.IntValue(69), session.state.value("battery.case"))
        assertEquals(StateValue.BooleanValue(true), session.state.value("battery.leftCharging"))
        assertEquals(StateValue.BooleanValue(false), session.state.value("battery.rightCharging"))
        assertEquals(StateValue.StringValue("anc"), session.state.value("noiseMode"))

        val setResult = session.execute(
            DeviceAction("noise.setMode", mapOf("value" to StateValue.StringValue("transparency"))),
        )
        assertTrue(setResult is ActionResult.Success)
        assertArrayEquals(hex("04 00 0B 02 00"), lastSetPayload)
        assertEquals(StateValue.StringValue("transparency"), session.state.value("noiseMode"))

        // Verify 0xFF keeps existing slot untouched during refresh while updating present slots.
        batteryPayload = hex("04 07 40 FF 50")
        assertTrue(session.execute(DeviceAction("battery.refresh")) is ActionResult.Success)
        assertEquals(StateValue.IntValue(64), session.state.value("battery.left"))
        assertEquals(StateValue.IntValue(83), session.state.value("battery.right"))
        assertEquals(StateValue.IntValue(80), session.state.value("battery.case"))
        assertEquals(StateValue.BooleanValue(false), session.state.value("battery.leftCharging"))

        val sequences = connection.writes.map { decodeRcspRequest(it).sequence }
        assertTrue(sequences.size >= 6)
        assertTrue(sequences.zipWithNext().all { (previous, next) -> (previous + 1) and 0xff == next })
        assertFalse(connection.closed)

        session.close()
        assertTrue(connection.closed)
    }

    @Test
    fun mmaDriver_rejectsUnacknowledgedCompletionAndClosesTransport() = runBlocking {
        val pkg = validatedMmaPackage()
        val (challengeHex, expectedHex) = VECTORS[1]
        val connection = FakeRfcommConnection(name = "Redmi Buds")
        connection.onWrite = { frame ->
            val req = decodeRcspRequest(frame)
            when (req.command) {
                0x50 -> connection.emit(rcspResponse(0x00, 0x50, 0, req.sequence, byteArrayOf(0x01) + hex(expectedHex)))
                0x51 -> connection.emit(rcspResponse(0x00, 0x51, 0, req.sequence, byteArrayOf(0x00)))
            }
        }

        val failure = runCatching {
            mmaSessionFactory(pkg, seqByte = 0x10, challengeHex = challengeHex).openStream(
                BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds"),
                connection,
                pkg.definition,
            )
        }.exceptionOrNull() as DefinitionSessionException

        assertEquals("driver.fault", failure.error.code)
        assertTrue(failure.error.message.contains("auth.complete"))
        assertTrue(connection.closed)
    }

    @Test
    fun redmiBuds6Specialization_usesVerifiedRcspTargetInfoWithoutSppAuthentication() = runBlocking {
        val definition = redmiBuds6Definition()
        val codec = definition.protocolFactory().packetCodec as SegmentedFrameCodec
        val connection = FakeRfcommConnection(name = "Redmi Buds 6")
        val peer = FakeRcspPeer(codec, connection)
        connection.onWrite = peer::onWrite

        val session = DefinitionSessionFactory(
            DefaultDeviceRuntime(Clock.systemUTC()),
            Dispatchers.Unconfined,
            extensionRegistry = emptyExtensions,
        ).openStream(
            BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds 6"),
            connection,
            definition,
        )

        assertEquals("xiaomi.redmi_buds6", definition.id)
        assertEquals("Redmi Buds 6", definition.melody?.support?.name)
        assertTrue(definition.manifest.extensions.isEmpty())
        assertArrayEquals(
            hex("FE DC BA C4 02 00 05 07 00 00 00 80 EF"),
            codec.encodeRequest(Packet(0x02, 0x07, hex("00 00 00 80"))),
        )
        assertEquals(StateValue.IntValue(85), session.state.value("battery.left"))
        assertEquals(StateValue.IntValue(83), session.state.value("battery.right"))
        assertEquals(StateValue.IntValue(69), session.state.value("battery.case"))

        val result = session.execute(
            DeviceAction("anc.setMode", mapOf("value" to StateValue.StringValue("anc"))),
        )

        assertEquals(ActionResult.Success(StateValue.StringValue("anc")), result)
        assertArrayEquals(hex("02 04 01"), peer.lastSetPayload)
        assertEquals(StateValue.StringValue("anc"), session.state.value("ancMode"))
        session.close()
    }

    @Test
    fun redmiBuds6_batteryMaskParsesTheMeasuredHardwareResponse() = runBlocking {
        val definition = redmiBuds6Definition()
        val codec = definition.protocolFactory().packetCodec as SegmentedFrameCodec
        val connection = FakeRfcommConnection(name = "Redmi Buds 6")
        connection.onWrite = { bytes ->
            val request = codec.decodeRequest(bytes)
            if (request.command == 0x02) {
                require(request.payload.contentEquals(hex("00 00 00 80")))
                connection.emit(
                    rcspResponse(
                        control = RCSP_SPP_TARGET_APP,
                        opcode = 0x02,
                        status = 0,
                        sequence = requireNotNull(request.sequence),
                        payload = hex("04 07 50 FF FF"),
                    ),
                )
            }
        }
        val session = DefinitionSessionFactory(
            DefaultDeviceRuntime(Clock.systemUTC()),
            Dispatchers.Unconfined,
            extensionRegistry = emptyExtensions,
        ).openStream(
            BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds 6"),
            connection,
            definition,
        )

        assertEquals(StateValue.IntValue(80), session.state.value("battery.left"))
        assertEquals(StateValue.IntValue(0), session.state.value("battery.right"))
        assertEquals(StateValue.IntValue(0), session.state.value("battery.case"))
        assertEquals(StateValue.BooleanValue(false), session.state.value("battery.leftCharging"))
        assertEquals(StateValue.BooleanValue(false), session.state.value("battery.rightCharging"))
        assertEquals(StateValue.BooleanValue(false), session.state.value("battery.caseCharging"))
        session.close()
    }

    @Test
    fun redmiBuds6_targetInfoProbeTimeoutDoesNotFailTheReadySession() = runBlocking {
        val definition = redmiBuds6Definition()
        val codec = definition.protocolFactory().packetCodec as SegmentedFrameCodec
        val connection = FakeRfcommConnection(name = "Redmi Buds 6")
        connection.onWrite = { }

        val session = DefinitionSessionFactory(
            DefaultDeviceRuntime(Clock.systemUTC()),
            Dispatchers.Unconfined,
            extensionRegistry = emptyExtensions,
        ).openStream(
            BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds 6"),
            connection,
            definition,
        )

        assertEquals(DeviceLifecycleState.Ready, session.lifecycle.value)
        assertTrue(connection.writes.isNotEmpty())
        assertEquals(0, codec.decodeRequest(connection.writes.first()).sequence)
        assertFalse(connection.closed)
        session.close()
    }

    @Test
    fun redmiBuds6_statusNotificationsUseMelodyLinkTlvLayout() = runBlocking {
        val definition = redmiBuds6Definition()
        val codec = definition.protocolFactory().packetCodec as SegmentedFrameCodec
        val connection = FakeRfcommConnection(name = "Redmi Buds 6")
        connection.onWrite = { }
        val session = DefinitionSessionFactory(
            DefaultDeviceRuntime(Clock.systemUTC()),
            Dispatchers.Unconfined,
            extensionRegistry = emptyExtensions,
        ).openStream(
            BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds 6"),
            connection,
            definition,
        )

        connection.emit(codec.encodeRequest(Packet(0x0E, 0x30, hex("04 00 61 32 FF"))))
        connection.emit(codec.encodeRequest(Packet(0x0E, 0x31, hex("02 04 02"))))
        withTimeout(1_000) {
            session.state.entries.first { entries ->
                entries["ancMode"]?.value == StateValue.StringValue("transparency") &&
                    entries["battery.left"]?.value == StateValue.IntValue(97)
            }
        }

        assertEquals(StateValue.StringValue("transparency"), session.state.value("ancMode"))
        assertEquals(StateValue.IntValue(97), session.state.value("battery.left"))
        assertEquals(StateValue.IntValue(50), session.state.value("battery.right"))
        session.close()
    }

    @Test
    fun redmiBuds6_deviceInitiatedC7NotificationUpdatesAncState() = runBlocking {
        val definition = redmiBuds6Definition()
        val connection = FakeRfcommConnection(name = "Redmi Buds 6")
        connection.onWrite = { }
        val session = DefinitionSessionFactory(
            DefaultDeviceRuntime(Clock.systemUTC()),
            Dispatchers.Unconfined,
            extensionRegistry = emptyExtensions,
        ).openStream(
            BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds 6"),
            connection,
            definition,
        )

        connection.emit(hex("FE DC BA C7 0E 00 04 31 02 04 01 EF"))
        withTimeout(1_000) {
            session.state.entries.first { entries ->
                entries["ancMode"]?.value == StateValue.StringValue("anc")
            }
        }

        assertEquals(StateValue.StringValue("anc"), session.state.value("ancMode"))
        session.close()
    }

    @Test
    fun redmiBuds6_ancSetResponseIsNotDecodedAsBattery() = runBlocking {
        val definition = redmiBuds6Definition()
        val codec = definition.protocolFactory().packetCodec as SegmentedFrameCodec
        val connection = FakeRfcommConnection(name = "Redmi Buds 6")
        connection.onWrite = { bytes ->
            val request = codec.decodeRequest(bytes)
            val response = when (request.command) {
                0x02 -> hex("04 07 55 53 45")
                0x08 -> hex("04 02 04 01 00")
                else -> error("Unexpected RCSP command 0x${request.command.toString(16)}")
            }
            connection.emit(
                rcspResponse(
                    control = RCSP_SPP_TARGET_APP,
                    opcode = request.command,
                    status = 0,
                    sequence = requireNotNull(request.sequence),
                    payload = response,
                ),
            )
        }
        val session = DefinitionSessionFactory(
            DefaultDeviceRuntime(Clock.systemUTC()),
            Dispatchers.Unconfined,
            extensionRegistry = emptyExtensions,
        ).openStream(
            BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds 6"),
            connection,
            definition,
        )

        val result = session.execute(
            DeviceAction("anc.setMode", mapOf("value" to StateValue.StringValue("anc"))),
        )

        assertEquals(ActionResult.Success(StateValue.StringValue("anc")), result)
        assertEquals(StateValue.IntValue(85), session.state.value("battery.left"))
        assertEquals(StateValue.IntValue(83), session.state.value("battery.right"))
        assertEquals(StateValue.IntValue(69), session.state.value("battery.case"))
        session.close()
    }

    private fun mmaSourcePath(): Path = listOf(
        Path.of("packs/xiaomi.mma/device.btdsl.json5"),
        Path.of("../packs/xiaomi.mma/device.btdsl.json5"),
    ).first { Files.isRegularFile(it) }

    private fun mmaDriverSourcePath(): Path = listOf(
        Path.of("packs/drivers/xiaomi.mma.driver/driver.btdsl.json5"),
        Path.of("../packs/drivers/xiaomi.mma.driver/driver.btdsl.json5"),
    ).first { Files.isRegularFile(it) }

    private fun compileMmaPackage() = BtxcCompiler(emptyExtensions).compile(mmaSourcePath())

    private fun compileMmaDriver() = DriverPackCompiler().compile(mmaDriverSourcePath())

    private fun validatedMmaPackage(): DevicePackage =
        DevicePackageValidator(emptyExtensions).validate(DevicePackageReader().read(compileMmaPackage().dcpkgBytes))

    private fun validatedMmaDriver(): DriverPackage =
        DriverPackageValidator().validate(DriverPackageReader().read(compileMmaDriver().drpkgBytes))

    private fun mmaSessionFactory(
        pkg: DevicePackage,
        seqByte: Int,
        challengeHex: String,
    ): DefinitionSessionFactory {
        val mmaDriver = validatedMmaDriver()
        val fallback = StandardDriverCrypto()
        val crypto = DriverCryptoProvider { operation, data, key, options ->
            if (operation == "randomBytes") {
                when (data.toInt()) {
                    1 -> "%02x".format(seqByte and 0xff)
                    16 -> challengeHex
                    else -> fallback.compute(operation, data, key, options)
                }
            } else {
                fallback.compute(operation, data, key, options)
            }
        }
        return DefinitionSessionFactory(
            runtime = DefaultDeviceRuntime(Clock.systemUTC()),
            dispatcher = Dispatchers.Unconfined,
            extensionRegistry = emptyExtensions,
            driverFactory = { QuickJsVm(crypto) },
            resolveDriverBundle = { ResolvedDriverBundle(base = mmaDriver.driver, overlay = pkg.driver) },
            driverInitTimeoutMs = 3_000,
        )
    }

    private fun redmiBuds6Definition(): LoadedDeviceDefinition {
        val file = requireNotNull(redmiBuds6File()) { "Redmi Buds 6 sample package is unavailable" }
        assumeTrue("Redmi Buds 6 sample package is unavailable", file.isFile)
        return DevicePackageValidator(emptyExtensions)
            .validate(DevicePackageReader().read(file))
            .definition
    }

    private fun redmiBuds6File(): File? = CANDIDATES
        .asSequence()
        .flatMap { directory -> directory.listFiles()?.asSequence() ?: emptySequence() }
        .filter { file -> file.isFile && file.name.startsWith("xiaomi.redmi_buds6-") }
        .maxByOrNull { it.name }

    private data class DecodedRcspRequest(val command: Int, val sequence: Int, val payload: ByteArray)

    private fun decodeRcspRequest(frame: ByteArray): DecodedRcspRequest {
        require(frame.size >= 9)
        require(frame[0] == 0xFE.toByte() && frame[1] == 0xDC.toByte() && frame[2] == 0xBA.toByte())
        require(frame[3] == 0xC4.toByte() && frame.last() == 0xEF.toByte())
        val paramLen = ((frame[5].toInt() and 0xff) shl 8) or (frame[6].toInt() and 0xff)
        require(frame.size == 8 + paramLen)
        return DecodedRcspRequest(
            command = frame[4].toInt() and 0xff,
            sequence = frame[7].toInt() and 0xff,
            payload = frame.copyOfRange(8, frame.size - 1),
        )
    }

    private fun rcspResponse(
        control: Int,
        opcode: Int,
        status: Int,
        sequence: Int,
        payload: ByteArray,
    ): ByteArray {
        val parameter = byteArrayOf(status.toByte(), sequence.toByte()) + payload
        return byteArrayOf(
            0xFE.toByte(), 0xDC.toByte(), 0xBA.toByte(),
            control.toByte(), opcode.toByte(),
            (parameter.size ushr 8).toByte(), parameter.size.toByte(),
        ) + parameter + byteArrayOf(0xEF.toByte())
    }

    private inner class FakeRcspPeer(
        private val codec: SegmentedFrameCodec,
        private val connection: FakeRfcommConnection,
    ) {
        var lastSetPayload: ByteArray = byteArrayOf()
            private set

        suspend fun onWrite(bytes: ByteArray) {
            val request = codec.decodeRequest(bytes)
            when (request.command) {
                0x02 -> {
                    require(request.payload.contentEquals(hex("00 00 00 80")))
                    connection.emit(
                        rcspResponse(
                            control = RCSP_SPP_TARGET_APP,
                            opcode = 0x02,
                            status = 0,
                            sequence = requireNotNull(request.sequence),
                            payload = hex("04 07 D5 53 45"),
                        ),
                    )
                }
                0x08 -> {
                    lastSetPayload = request.payload.clone()
                    require(request.payload.contentEquals(hex("02 04 01")))
                    connection.emit(
                        rcspResponse(
                            control = RCSP_SPP_TARGET_APP,
                            opcode = 0x08,
                            status = 0,
                            sequence = requireNotNull(request.sequence),
                            payload = byteArrayOf(),
                        ),
                    )
                }
                else -> error("Unexpected RCSP command 0x${request.command.toString(16)}")
            }
        }
    }

    private fun hex(value: String): ByteArray =
        value.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private companion object {
        const val RCSP_SPP_TARGET_APP = 0x04

        val CANDIDATES = listOf(
            File("../../samples"),
            File("../samples"),
            File("samples"),
        )

        val VECTORS = listOf(
            "00000000000000000000000000000000" to "d7aa553b54d77bb0c9db70fcc959a405",
            "ffffffffffffffffffffffffffffffff" to "95b161c41ab63e5f5a8406154b09f94c",
            "000102030405060708090a0b0c0d0e0f" to "e0cd679c84d5b7204f17a5d923435a68",
            "101112131415161718191a1b1c1d1e1f" to "ea164bd709fe9b971e91acbc86b8822a",
            "202122232425262728292a2b2c2d2e2f" to "2fcca7cafca3a828b5a610f0617aa3f9",
            "303132333435363738393a3b3c3d3e3f" to "ab63a5079d60e8143010fbfdf431e2aa",
            "390c8c7d7247342cd8100f2f6f770d65" to "48bd0be736e8c858faeccf43160d7dc0",
            "d670e58e0351d8ae8e4f6eac342fc231" to "8902760d2eb5e93cd23be9fa60c1fc46",
            "b7b08716eb3fc12896b9622317749428" to "0b3dd06813c12ede49460a0510779478",
            "7733c28ee8ba53bdb56b8824577d53ec" to "a5afef7be4f16cec91f3acf8dd79246d",
            "c28a70a61c7510a1cd89216ca16cffca" to "b4d218f9ccb5251285fe811335783823",
            "ea4987477e86dbccb97046fc2e18384e" to "6f64cd9d17723633882b66fe6954aeed",
            "51d820c5c3ef80053a88ae3996de50e8" to "08a54e38bc3d4fe5c125b370108d7e63",
            "01865b3698654ebf5200a5fa0939b99d" to "f0d3c47b8f32b158ef2eec3ba91984d7",
            "7a1d7b282bf8234041f35487d86c669f" to "a2c4e9dde7b11f830632828411321b16",
            "ccbfe0e73d7e7320ad0a757003241e75" to "25904d4618692f685a9c683d68939a1b",
            "2210a924798ef86d43f27cf2d0613031" to "83e6a1bf9c95f7bc7febc9895325237b",
            "dcb5d8d2ef1b321fcead377f6261e547" to "847a47c16d489e39e5b738d436e72c20",
            "d85d8eec7f26e23219072f7955d0f8f6" to "3c9435e22e8aa3cda5f7543945f1c516",
            "6dcd1e54c201c787e892d8f94f61976f" to "dd72176edb6a0b6d9784ae279fb5c0cd",
            "1d1fa01d19f4501d295f232278ce3d7e" to "44cae4161c193f6eec68bc5f9c486774",
            "1429d6a18568a07a87ca4399eaa12504" to "60ac9c9241e6d54d466b017831bd0541",
            "ea33256d8743b2237dbd9150e09a0499" to "95ccdaa391c9d2f019e19a79b39cfbab",
            "3544873b364f8b906baf6887fa801a2f" to "4eb789d491d060eb07c5ab8f51187dde",
            "d88d1601aa428652e2da0439264c12bd" to "a7018ff908432b597451acae7e8c75d1",
            "4bdc41159dba14b76b7f34b5d04f7953" to "1afb32dd3e04b2febf709cd24437a6fd",
            "5ad30c5baad27f885137c313f07166eb" to "98ddc9f889c7005e8e7d0b4a1393bffe",
            "b39c74720c62cca88e238eb3cca90e3b" to "9b33a150d4c723676b0e826cf27437a6",
            "855b871337deb0a0df3bc5618216df00" to "deb57b24fed97f8e14fda04425c5767e",
            "64badc23a9a03f999ed1a7ce974162d7" to "c04713fe660c746d5f676ff470a5a1d3",
            "c2599acf009b926bdca4eee2e26df256" to "f79b30a64a69148880e6fa506874a491",
            "2b91ab2f789e73654b0c177df325e9d4" to "9dad2e0646376b3adc75d47994d63377",
            "63c4fdcc7c4b0236d9705aed197f3ee9" to "9abc8c7d8446dddb85b642eb5fc07ecf",
            "44eda2e2dae451f3e6847e8df87a8ce1" to "390b1e47232bb0b0924445673b61d1f7",
            "2792788baba329464d76c44e6d20d4d0" to "aca8bcc1a7cf459eab121687beab5ae6",
            "a9eed41f69d7c70ac2f403b498c7d670" to "5757e6b98a402ebe45675b5b73d41f43",
        )
    }
}
