package com.Fusion.Btremix.device.session

import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.classic.api.ClassicConnectionMonitor
import com.Fusion.Btremix.core.classic.api.ClassicDevice
import com.Fusion.Btremix.core.classic.api.ClassicLinkEvent
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.packages.DevicePackage
import com.Fusion.Btremix.definition.packages.DevicePackageRegistry
import com.Fusion.Btremix.definition.packages.definitionJson
import com.Fusion.Btremix.device.registry.DeviceConnectionState
import com.Fusion.Btremix.device.registry.DeviceDiscoveryKind
import com.Fusion.Btremix.device.registry.DeviceEntry
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.FakeBleConnection
import com.Fusion.Btremix.device.runtime.ProtocolSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * HANDOFF_AUTO_SESSION.md §6 step 3 / §7: the connector turns link events into exactly one owned
 * session per device and releases it again, without ever stealing a session another front-end holds.
 */
class AutoSessionConnectorTest {
    private val clock = Clock.fixed(Instant.parse("2026-10-06T00:00:00Z"), ZoneOffset.UTC)
    private val mac = "AA:BB:CC:DD:EE:FF"

    private class FakeMonitor : ClassicConnectionMonitor {
        private val flow = MutableSharedFlow<ClassicLinkEvent>(extraBufferCapacity = 16)
        override val events: Flow<ClassicLinkEvent> = flow.asSharedFlow()
        private val offFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        override val adapterOff: Flow<Unit> = offFlow.asSharedFlow()
        var connected: List<ClassicDevice> = emptyList()

        override suspend fun connectedDevices(): List<ClassicDevice> = connected
        override fun start(scope: CoroutineScope) = Unit
        override fun stop() = Unit

        suspend fun emit(event: ClassicLinkEvent) = flow.emit(event)
        suspend fun emitAdapterOff() = offFlow.emit(Unit)
        suspend fun awaitSubscriber() = withTimeout(2_000) { flow.subscriptionCount.first { it > 0 } }
    }

    @Test
    fun connectOpensOnceAndDisconnectReleases() = runBlocking {
        val registry = SessionRegistry()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val manager = SessionManager(registry, scope, pollIntervalMs = 60_000)
        val monitor = FakeMonitor()
        var opened = 0
        var selected: String? = null
        val connector = connector(monitor, manager, open = { _, _, definition ->
            selected = definition?.id
            opened++
            openSession()
        }, scope = scope)
        connector.start()

        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = true))
        awaitRefCount(registry, mac, 1)
        assertEquals("demo.second", selected)
        assertEquals(1, opened)
        assertEquals(setOf(mac), manager.heldMacs(HoldReason.AUTO_CONNECT))

        // Our own SPP connection lifts the ACL again; a duplicate edge must not open a second session.
        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = true))
        delay(20)
        assertEquals(1, opened)
        assertEquals(1, registry.refCount(mac))

        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = false))
        awaitRefCount(registry, mac, 0)
        assertNull(registry.find(mac))
        assertTrue(manager.heldMacs(HoldReason.AUTO_CONNECT).isEmpty())

        // A new link cycle is a new rising edge and opens again.
        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = true))
        awaitRefCount(registry, mac, 1)
        assertEquals(2, opened)

        connector.stop()
        scope.cancel()
    }

    @Test
    fun autoHoldNeverClosesASessionAnotherFrontEndOwns() = runBlocking {
        val registry = SessionRegistry()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val manager = SessionManager(registry, scope, pollIntervalMs = 60_000)
        val monitor = FakeMonitor()
        // Simulate the Compose UI or the Melody bridge having opened the session first.
        registry.register(mac, openSession())
        var opened = 0
        val connector = connector(monitor, manager, open = { _, _, _ -> opened++; openSession() }, scope = scope)
        connector.start()

        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = true))
        // The auto hold adopts the existing session (no second open) and adds one reference.
        awaitRefCount(registry, mac, 2)
        assertEquals(0, opened)

        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = false))
        awaitRefCount(registry, mac, 1)
        assertNotNull(registry.find(mac))

        registry.closeAll()
        connector.stop()
        scope.cancel()
    }

    @Test
    fun disablingReleasesHoldsAndBlocksNewOpens() = runBlocking {
        val registry = SessionRegistry()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val manager = SessionManager(registry, scope, pollIntervalMs = 60_000)
        val monitor = FakeMonitor()
        val enabled = MutableStateFlow(true)
        var opened = 0
        val connector = connector(
            monitor,
            manager,
            open = { _, _, _ -> opened++; openSession() },
            scope = scope,
            enabled = enabled,
        )
        connector.start()

        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = true))
        awaitRefCount(registry, mac, 1)

        enabled.value = false
        awaitRefCount(registry, mac, 0)
        assertNull(registry.find(mac))

        // Still connected, but the switch is off: a fresh edge must not open anything.
        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = true))
        delay(20)
        assertEquals(1, opened)
        assertEquals(0, registry.refCount(mac))

        connector.stop()
        scope.cancel()
    }

    @Test
    fun failedOpenRetriesTwiceThenGivesUpOnTheSameEdge() = runBlocking {
        val registry = SessionRegistry()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val manager = SessionManager(registry, scope, pollIntervalMs = 60_000)
        val monitor = FakeMonitor()
        val delays = mutableListOf<Long>()
        var attempts = 0
        val connector = connector(
            monitor,
            manager,
            open = { _, _, _ -> attempts++; error("boom") },
            scope = scope,
            retryDelay = { delays += it },
        )
        connector.start()

        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = true))
        withTimeout(2_000) { while (attempts < 3) delay(5) }

        assertEquals(listOf(2_000L, 6_000L), delays)
        assertEquals(0, registry.refCount(mac))
        assertTrue(manager.heldMacs(HoldReason.AUTO_CONNECT).isEmpty())

        connector.stop()
        scope.cancel()
    }

    @Test
    fun seedOpensForAnAlreadyConnectedDevice() = runBlocking {
        val registry = SessionRegistry()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val manager = SessionManager(registry, scope, pollIntervalMs = 60_000)
        val monitor = FakeMonitor()
        var opened = 0
        val connector = connector(monitor, manager, open = { _, _, _ -> opened++; openSession() }, scope = scope)
        connector.start()

        connector.seed(listOf(ClassicDevice(address = mac, name = "Demo Buds")))

        awaitRefCount(registry, mac, 1)
        assertEquals(1, opened)

        connector.stop()
        scope.cancel()
    }

    @Test
    fun opensOnceTheDeviceRegistryPopulatesAfterTheLinkEdge() = runBlocking {
        val registry = SessionRegistry()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val manager = SessionManager(registry, scope, pollIntervalMs = 60_000)
        val monitor = FakeMonitor()
        // Discovery has not produced the bonded-device list yet, so the rising edge cannot match.
        val devices = MutableStateFlow(emptyList<DeviceEntry>())
        var opened = 0
        val connector = connector(
            monitor,
            manager,
            open = { _, _, _ -> opened++; openSession() },
            scope = scope,
            devices = devices,
        )
        connector.start()

        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = true))
        delay(20)
        assertEquals(0, opened)

        // The package match arrives late; the already-connected link must still open.
        devices.value = listOf(entry(mac))
        awaitRefCount(registry, mac, 1)
        assertEquals(1, opened)

        connector.stop()
        scope.cancel()
    }

    @Test
    fun staleHoldIsReleasedAndTheLinkReopens() = runBlocking {
        val registry = SessionRegistry()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val manager = SessionManager(registry, scope, pollIntervalMs = 60_000)
        val monitor = FakeMonitor()
        val events = mutableListOf<AutoSessionEvent>()
        var opened = 0
        val connector = connector(
            monitor,
            manager,
            open = { _, _, _ -> opened++; openSession() },
            scope = scope,
            onEvent = { events += it },
        )
        connector.start()

        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = true))
        awaitRefCount(registry, mac, 1)
        assertEquals(1, opened)

        // System Bluetooth switched off: the socket dies but no disconnect broadcast reached us,
        // so the AUTO_CONNECT hold is left behind pointing at a dead session.
        registry.find(mac)!!.close()
        assertFalse(manager.isLive(mac))
        assertTrue(manager.isHeld(mac, HoldReason.AUTO_CONNECT))

        // Adapter is back and the headset reconnects: the stale hold must not block the rebuild.
        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = true))
        awaitRefCount(registry, mac, 1)
        assertEquals(2, opened)
        assertTrue(manager.isLive(mac))
        assertTrue(events.any { it is AutoSessionEvent.Released && it.reason == "stale_session" })

        connector.stop()
        scope.cancel()
    }

    @Test
    fun seedDoesNotDuplicateAHealthyHold() = runBlocking {
        val registry = SessionRegistry()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val manager = SessionManager(registry, scope, pollIntervalMs = 60_000)
        val monitor = FakeMonitor()
        var opened = 0
        val connector = connector(monitor, manager, open = { _, _, _ -> opened++; openSession() }, scope = scope)
        connector.start()

        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = true))
        awaitRefCount(registry, mac, 1)

        // The periodic catch-up must leave a healthy hold alone.
        connector.seed(listOf(ClassicDevice(address = mac, name = "Demo Buds")))
        delay(20)
        assertEquals(1, opened)
        assertEquals(1, registry.refCount(mac))

        connector.stop()
        scope.cancel()
    }

    @Test
    fun adapterOffReleasesEveryAutoHold() = runBlocking {
        val registry = SessionRegistry()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val manager = SessionManager(registry, scope, pollIntervalMs = 60_000)
        val monitor = FakeMonitor()
        var opened = 0
        val connector = connector(monitor, manager, open = { _, _, _ -> opened++; openSession() }, scope = scope)
        connector.start()

        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = true))
        awaitRefCount(registry, mac, 1)

        // Whole-adapter power off: no per-device disconnect broadcast is guaranteed.
        monitor.emitAdapterOff()
        awaitRefCount(registry, mac, 0)
        assertNull(registry.find(mac))
        assertTrue(manager.heldMacs(HoldReason.AUTO_CONNECT).isEmpty())
        assertEquals(1, opened)

        connector.stop()
        scope.cancel()
    }

    @Test
    fun aMidOpenHoldIsNotTreatedAsStale() = runBlocking {
        val registry = SessionRegistry()
        val scope = CoroutineScope(Dispatchers.Default)
        val manager = SessionManager(registry, scope, pollIntervalMs = 60_000)
        val monitor = FakeMonitor()
        val gate = CompletableDeferred<Unit>()
        val connector = connector(
            monitor,
            manager,
            open = { _, _, _ -> gate.await(); openSession() },
            scope = scope,
        )
        connector.start()
        monitor.awaitSubscriber()

        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = true))
        withTimeout(2_000) { while (!manager.isHeld(mac, HoldReason.AUTO_CONNECT)) delay(5) }

        // The registry slot is not published until `open` returns, so a second edge saw an
        // "unheld" MAC; it must not be read as a stale hold and dropped mid-open.
        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = true))
        delay(50)
        assertTrue(manager.isHeld(mac, HoldReason.AUTO_CONNECT))
        assertEquals(0, registry.refCount(mac))

        gate.complete(Unit)
        awaitRefCount(registry, mac, 1)
        assertTrue(manager.isLive(mac))

        connector.stop()
        scope.cancel()
    }

    @Test
    fun exhaustedRetriesAreSuppressedAcrossSeedsUntilLinkDrops() = runBlocking {
        val registry = SessionRegistry()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val manager = SessionManager(registry, scope, pollIntervalMs = 60_000)
        val monitor = FakeMonitor()
        var attempts = 0
        val connector = connector(
            monitor,
            manager,
            open = { _, _, _ -> attempts++; error("timeout") },
            scope = scope,
            retryDelay = {},
        )
        connector.start()

        val classic = listOf(ClassicDevice(address = mac, name = "Demo Buds"))
        connector.seed(classic)
        withTimeout(2_000) { while (attempts < 3) delay(5) }
        assertEquals(3, attempts)

        // Repeated periodic reconcile seeds must not restart the retry loop while still connected.
        connector.seed(classic)
        delay(20)
        assertEquals(3, attempts)

        // Device disappears from connected list (or emits disconnect), then returns -> retries again.
        connector.seed(emptyList())
        connector.seed(classic)
        withTimeout(2_000) { while (attempts < 6) delay(5) }
        assertEquals(6, attempts)

        connector.stop()
        scope.cancel()
    }

    @Test
    fun manualReleaseSuppressesAutoReconnectUntilLinkDrops() = runBlocking {
        val registry = SessionRegistry()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val manager = SessionManager(registry, scope, pollIntervalMs = 60_000)
        val monitor = FakeMonitor()
        val devices = MutableStateFlow(listOf(entry(mac)))
        var opened = 0
        val connector = connector(
            monitor,
            manager,
            open = { _, _, _ -> opened++; openSession() },
            scope = scope,
            devices = devices,
        )
        connector.start()

        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = true))
        awaitRefCount(registry, mac, 1)
        assertEquals(1, opened)

        manager.forceRelease(mac)
        awaitRefCount(registry, mac, 0)
        assertNull(registry.find(mac))

        devices.value = listOf(entry(mac).copy(state = DeviceConnectionState.DISCONNECTED))
        connector.seed(listOf(ClassicDevice(address = mac, name = "Demo Buds")))
        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = true))
        delay(20)
        assertEquals(1, opened)
        assertNull(registry.find(mac))

        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = false))
        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = true))
        awaitRefCount(registry, mac, 1)
        assertEquals(2, opened)

        connector.stop()
        scope.cancel()
    }

    @Test
    fun manualReleaseSuppressionClearsWhenSeedDropsDisconnectedDevice() = runBlocking {
        val registry = SessionRegistry()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val manager = SessionManager(registry, scope, pollIntervalMs = 60_000)
        val monitor = FakeMonitor()
        var opened = 0
        val connector = connector(
            monitor,
            manager,
            open = { _, _, _ -> opened++; openSession() },
            scope = scope,
        )
        connector.start()

        monitor.emit(ClassicLinkEvent(mac, "Demo Buds", connected = true))
        awaitRefCount(registry, mac, 1)
        assertEquals(1, opened)

        manager.forceRelease(mac)
        awaitRefCount(registry, mac, 0)
        assertNull(registry.find(mac))

        connector.seed(emptyList())
        connector.seed(listOf(ClassicDevice(address = mac, name = "Demo Buds")))
        awaitRefCount(registry, mac, 1)
        assertEquals(2, opened)

        connector.stop()
        scope.cancel()
    }

    private fun connector(
        monitor: FakeMonitor,
        manager: SessionManager,
        open: suspend (String, String?, LoadedDeviceDefinition?) -> ProtocolSession,
        scope: CoroutineScope,
        enabled: MutableStateFlow<Boolean> = MutableStateFlow(true),
        retryDelay: suspend (Long) -> Unit = {},
        devices: MutableStateFlow<List<DeviceEntry>> = MutableStateFlow(listOf(entry(mac))),
        onEvent: (AutoSessionEvent) -> Unit = {},
    ) = AutoSessionConnector(
        monitor = monitor,
        devices = devices,
        sessions = manager,
        packageRegistry = DevicePackageRegistry().apply {
            val pkg = DevicePackage.builtIn(DefinitionJsonCodec.decode(definitionJson(id = "demo.fusion")))
            val devices = listOf("demo.first", "demo.second").map { id ->
                pkg.primaryDevice.copy(definitionId = id, definition = DefinitionJsonCodec.decode(definitionJson(id = id)))
            }
            register(pkg.copy(devices = devices, packageFormat = 3))
        },
        enabled = enabled,
        open = open,
        scope = scope,
        retryDelay = retryDelay,
        onEvent = onEvent,
    )

    private suspend fun awaitRefCount(registry: SessionRegistry, mac: String, expected: Int) {
        withTimeout(2_000) {
            while (registry.refCount(mac) != expected) delay(5)
        }
    }

    private suspend fun openSession(): ProtocolSession =
        DefaultDeviceRuntime(clock).open(BleDevice(mac, "Fusion"), FakeBleConnection())

    private fun entry(mac: String) = DeviceEntry(
        key = SessionRegistry.normalize(mac),
        mac = mac,
        name = "Demo Buds",
        packageId = "demo.fusion",
        definitionId = "demo.second",
        packageDisplayName = "Demo",
        version = "1.0.0",
        author = "Fusion",
        deviceType = "headset",
        capabilities = emptyList(),
        discovery = DeviceDiscoveryKind.BONDED_CLASSIC,
        rssi = null,
        state = DeviceConnectionState.DISCONNECTED,
        batteryPercent = null,
    )
}
