package com.Fusion.Btremix.definition.fixture

import com.Fusion.Btremix.definition.api.ActionDefinition
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.StateDefinitionType
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.session.DefinitionSessionFactory
import com.Fusion.Btremix.definition.session.ResolvedDriverBundle
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.ProtocolSession
import com.Fusion.Btremix.device.runtime.StateEntry
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.driver.DriverCommand
import com.Fusion.Btremix.driver.DriverFailure
import com.Fusion.Btremix.driver.DriverLoadBundle
import com.Fusion.Btremix.driver.DriverVm
import com.Fusion.Btremix.driver.DriverVmFactory
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionRegistry
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking

data class FixtureReplayResult(
    val report: FixtureReport,
    val lastState: Map<String, StateEntry> = emptyMap(),
)

/**
 * Deterministic offline replay engine for `.btfixture.json5` suites.
 * Exercises both declarative v1-v6 definitions and QuickJS v7 sandbox drivers.
 */
object FixtureRunner {
    fun run(
        definition: LoadedDeviceDefinition,
        driverBytes: ByteArray? = null,
        suite: FixtureSuite,
        extensionRegistry: ProtocolExtensionRegistry = ProtocolExtensionRegistry(),
        driverVmFactory: DriverVmFactory? = null,
        driverBundle: ResolvedDriverBundle? = null,
    ): FixtureReport = runWithState(
        definition = definition,
        driverBytes = driverBytes,
        suite = suite,
        extensionRegistry = extensionRegistry,
        driverVmFactory = driverVmFactory,
        driverBundle = driverBundle,
    ).report

    fun runWithState(
        definition: LoadedDeviceDefinition,
        driverBytes: ByteArray? = null,
        suite: FixtureSuite,
        extensionRegistry: ProtocolExtensionRegistry = ProtocolExtensionRegistry(),
        driverVmFactory: DriverVmFactory? = null,
        driverBundle: ResolvedDriverBundle? = null,
    ): FixtureReplayResult {
        var lastState: Map<String, StateEntry> = emptyMap()
        val caseResults = suite.cases.map { testCase ->
            val outcome = runCase(
                definition = definition,
                driverBytes = driverBytes,
                suite = suite,
                testCase = testCase,
                extensionRegistry = extensionRegistry,
                driverVmFactory = driverVmFactory,
                driverBundle = driverBundle,
            )
            if (outcome.second.isNotEmpty()) {
                lastState = outcome.second
            }
            outcome.first
        }
        return FixtureReplayResult(
            report = FixtureReport(suiteName = suite.name, cases = caseResults),
            lastState = lastState,
        )
    }

    private fun runCase(
        definition: LoadedDeviceDefinition,
        driverBytes: ByteArray?,
        suite: FixtureSuite,
        testCase: FixtureCase,
        extensionRegistry: ProtocolExtensionRegistry,
        driverVmFactory: DriverVmFactory?,
        driverBundle: ResolvedDriverBundle?,
    ): Pair<FixtureCaseResult, Map<String, StateEntry>> {
        val clock = FixtureVirtualClock()
        val dispatcher = VirtualTimeDispatcher(clock)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val runtime = DefaultDeviceRuntime(clock = clock, dispatcher = dispatcher)
        val deviceName = suite.deviceName ?: definition.manifest.displayName
        val harness = FixtureTransportHarness(
            definition = definition,
            runtime = runtime,
            deviceName = deviceName,
            transportOverride = suite.transport,
        )
        val resolvedBundle = driverBundle ?: driverBytes?.let { bytes ->
            ResolvedDriverBundle(base = com.Fusion.Btremix.definition.packages.PackageDriver.fromBytes(bytes))
        }
        val trackingVmFactory = driverVmFactory?.let { delegateFactory ->
            object : DriverVmFactory {
                override suspend fun open(): DriverVm = wrap(delegateFactory.open())
                override suspend fun open(trustDomain: com.Fusion.Btremix.driver.DriverTrustDomain): DriverVm =
                    wrap(delegateFactory.open(trustDomain))

                private fun wrap(delegate: DriverVm): DriverVm = object : DriverVm {
                    override val failures: Flow<DriverFailure> get() = delegate.failures
                    override suspend fun load(source: ByteArray): List<DriverCommand> {
                        dispatcher.beginExternalCall()
                        return try {
                            delegate.load(source)
                        } finally {
                            dispatcher.endExternalCall()
                        }
                    }

                    override suspend fun loadBundle(bundle: DriverLoadBundle): List<DriverCommand> {
                        dispatcher.beginExternalCall()
                        return try {
                            delegate.loadBundle(bundle)
                        } finally {
                            dispatcher.endExternalCall()
                        }
                    }

                    override suspend fun dispatch(event: ByteArray): List<DriverCommand> {
                        dispatcher.beginExternalCall()
                        return try {
                            delegate.dispatch(event)
                        } finally {
                            dispatcher.endExternalCall()
                        }
                    }

                    override fun close() = delegate.close()
                }
            }
        }
        val factory = DefinitionSessionFactory(
            runtime = runtime,
            dispatcher = dispatcher,
            clock = clock,
            extensionRegistry = extensionRegistry,
            driverFactory = trackingVmFactory,
            resolveDriverBundle = { resolvedBundle },
        )

        var openDeferred: Deferred<ProtocolSession>? = null
        var activeSession: ProtocolSession? = null
        var pendingAction: PendingAction? = null
        var stepsExecuted = 0
        var lastSnapshot: Map<String, StateEntry> = emptyMap()

        fun ensureSession(): ProtocolSession {
            activeSession?.let { return it }
            val deferred = openDeferred
                ?: throw StepAssertionException("No active session; run 'connect' first")
            dispatcher.runCurrent()
            if (!deferred.isCompleted) {
                throw StepAssertionException("Session is still initializing (did not reach Ready before step)")
            }
            val session = runBlocking { deferred.await() }
            activeSession = session
            return session
        }

        fun checkPendingAction(forceSettle: Boolean, clear: Boolean, overrideExpect: String? = null) {
            val current = pendingAction ?: return
            dispatcher.runCurrent()
            if (!current.deferred.isCompleted) {
                if (!forceSettle) return
                throw StepAssertionException(
                    "Action '${current.id}' did not complete before next action/disconnect/end of case",
                )
            }
            val expected = overrideExpect ?: current.expect
            if (!current.verified || overrideExpect != null) {
                val result = runBlocking { current.deferred.await() }
                verifyActionOutcome(current.id, expected, result)
                current.verified = true
            }
            if (clear) {
                pendingAction = null
            }
        }

        try {
            for ((index, step) in testCase.steps.withIndex()) {
                val stepNum = index + 1
                val opName = stepOpName(step)
                try {
                    when (step) {
                        is FixtureStep.Connect -> {
                            if (openDeferred != null) {
                                throw StepAssertionException("Duplicate 'connect' in the same case")
                            }
                            openDeferred = scope.async { harness.openSession(factory) }
                            dispatcher.runCurrent()
                            if (openDeferred.isCompleted) {
                                activeSession = runBlocking { openDeferred.await() }
                            }
                        }
                        is FixtureStep.AwaitReady -> {
                            val deferred = openDeferred
                                ?: throw StepAssertionException("'awaitReady' requires a prior 'connect'")
                            dispatcher.runCurrent()
                            if (!deferred.isCompleted) {
                                throw StepAssertionException("Session did not settle during awaitReady")
                            }
                            val failure = runCatching { runBlocking { deferred.await() } }
                            when (step.expect) {
                                "ready" -> {
                                    activeSession = failure.getOrThrow()
                                }
                                "failure" -> {
                                    if (failure.isSuccess) {
                                        throw StepAssertionException("Expected connection initialization to fail, but it succeeded")
                                    }
                                    openDeferred = null
                                }
                            }
                        }
                        is FixtureStep.AssertTx -> {
                            dispatcher.runCurrent()
                            val actual = harness.popTx(step.channel)
                                ?: throw StepAssertionException(
                                    "Expected TX on channel '${step.channel}' (${step.hex.formatExpected()}), but TX queue was empty",
                                )
                            if (!step.hex.matches(actual)) {
                                throw StepAssertionException(
                                    message = "TX mismatch on channel '${step.channel}'",
                                    detail = FixtureDiffFormatter.formatByteDiff(step.hex, actual),
                                )
                            }
                        }
                        is FixtureStep.AssertNoTx -> {
                            dispatcher.runCurrent()
                            val actual = harness.popTx(step.channel)
                            if (actual != null) {
                                throw StepAssertionException(
                                    "Expected no TX on channel '${step.channel}', but captured ${actual.toHex()}",
                                )
                            }
                        }
                        is FixtureStep.Rx -> {
                            for (chunk in step.chunks) {
                                runBlocking { harness.emitRx(step.channel, chunk) }
                                dispatcher.runCurrent()
                            }
                            if (openDeferred != null && openDeferred.isCompleted && activeSession == null) {
                                activeSession = runCatching { runBlocking { openDeferred.await() } }.getOrNull()
                            }
                        }
                        is FixtureStep.Action -> {
                            checkPendingAction(forceSettle = true, clear = true)
                            val session = ensureSession()
                            val actionDef = definition.actions[step.id]
                                ?: throw StepAssertionException("Unknown action '${step.id}' in definition '${definition.id}'")
                            val args = convertActionParams(actionDef, step.params)
                            val action = DeviceAction(step.id, args)
                            val deferred = scope.async { session.execute(action) }
                            pendingAction = PendingAction(step.id, step.expect, deferred)
                            dispatcher.runCurrent()
                        }
                        is FixtureStep.AwaitAction -> {
                            if (pendingAction == null) {
                                throw StepAssertionException("'awaitAction' called with no in-flight action")
                            }
                            checkPendingAction(forceSettle = true, clear = true, overrideExpect = step.expect)
                        }
                        is FixtureStep.AdvanceTimeMs -> {
                            dispatcher.advanceTimeBy(step.ms)
                            if (openDeferred != null && openDeferred.isCompleted && activeSession == null) {
                                activeSession = runCatching { runBlocking { openDeferred.await() } }.getOrNull()
                            }
                        }
                        is FixtureStep.AssertState -> {
                            dispatcher.runCurrent()
                            checkPendingAction(forceSettle = false, clear = false)
                            val session = ensureSession()
                            val actual = session.state.value(step.key)
                            verifyStateValue(step.key, step.equals, actual)
                        }
                        is FixtureStep.AssertLifecycle -> {
                            dispatcher.runCurrent()
                            val session = activeSession ?: openDeferred?.takeIf { it.isCompleted }?.let {
                                runCatching { runBlocking { it.await() } }.getOrNull()
                            } ?: throw StepAssertionException("No active session for assertLifecycle")
                            val actualName = when (val lc = session.lifecycle.value) {
                                is DeviceLifecycleState.Error -> "Error(${lc.error.code})"
                                else -> lc.javaClass.simpleName
                            }
                            val matches = actualName.equals(step.equals, ignoreCase = true) ||
                                session.lifecycle.value.javaClass.simpleName.equals(step.equals, ignoreCase = true)
                            if (!matches) {
                                throw StepAssertionException(
                                    "Lifecycle mismatch: expected '${step.equals}', actual '$actualName'",
                                )
                            }
                        }
                        is FixtureStep.Disconnect -> {
                            checkPendingAction(forceSettle = true, clear = true)
                            val session = activeSession ?: openDeferred?.takeIf { it.isCompleted }?.let {
                                runCatching { runBlocking { it.await() } }.getOrNull()
                            }
                            if (session != null) {
                                lastSnapshot = session.state.entries.value
                                runBlocking { session.close() }
                            }
                            runBlocking { harness.closeAll() }
                            dispatcher.runCurrent()
                            activeSession = null
                            openDeferred = null
                        }
                    }
                    stepsExecuted++
                } catch (e: StepAssertionException) {
                    return FixtureCaseResult(
                        name = testCase.name,
                        passed = false,
                        stepsExecuted = stepsExecuted,
                        failure = FixtureStepFailure(
                            caseName = testCase.name,
                            stepIndex = stepNum,
                            opName = opName,
                            message = e.message ?: "Assertion failed",
                            detail = e.detail,
                        ),
                    ) to lastSnapshot
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    return FixtureCaseResult(
                        name = testCase.name,
                        passed = false,
                        stepsExecuted = stepsExecuted,
                        failure = FixtureStepFailure(
                            caseName = testCase.name,
                            stepIndex = stepNum,
                            opName = opName,
                            message = t.message ?: t.javaClass.simpleName,
                            detail = t.cause?.message,
                        ),
                    ) to lastSnapshot
                }
            }

            // Settle end-of-case invariants
            try {
                if (openDeferred != null && activeSession == null) {
                    dispatcher.runCurrent()
                    if (!openDeferred.isCompleted) {
                        throw StepAssertionException("Connection initialization did not finish before end of case")
                    }
                    activeSession = runBlocking { openDeferred.await() }
                }
                checkPendingAction(forceSettle = true, clear = true)
                activeSession?.let { lastSnapshot = it.state.entries.value }
            } catch (e: StepAssertionException) {
                return FixtureCaseResult(
                    name = testCase.name,
                    passed = false,
                    stepsExecuted = stepsExecuted,
                    failure = FixtureStepFailure(
                        caseName = testCase.name,
                        stepIndex = testCase.steps.size,
                        opName = "finalize",
                        message = e.message ?: "Case finalization failed",
                        detail = e.detail,
                    ),
                ) to lastSnapshot
            } catch (t: Throwable) {
                return FixtureCaseResult(
                    name = testCase.name,
                    passed = false,
                    stepsExecuted = stepsExecuted,
                    failure = FixtureStepFailure(
                        caseName = testCase.name,
                        stepIndex = testCase.steps.size,
                        opName = "finalize",
                        message = t.message ?: t.javaClass.simpleName,
                    ),
                ) to lastSnapshot
            }

            return FixtureCaseResult(
                name = testCase.name,
                passed = true,
                stepsExecuted = stepsExecuted,
            ) to lastSnapshot
        } finally {
            runCatching {
                val sess = activeSession ?: openDeferred?.takeIf { it.isCompleted && !it.isCancelled }?.let {
                    runCatching { runBlocking { it.await() } }.getOrNull()
                }
                if (sess != null) {
                    if (lastSnapshot.isEmpty()) lastSnapshot = sess.state.entries.value
                    runBlocking { sess.close() }
                }
            }
            runCatching { runBlocking { harness.closeAll() } }
            runCatching { scope.cancel() }
        }
    }

    private data class PendingAction(
        val id: String,
        val expect: String,
        val deferred: Deferred<ActionResult>,
        var verified: Boolean = false,
    )

    private class StepAssertionException(
        message: String,
        val detail: String? = null,
    ) : RuntimeException(message)

    private fun verifyActionOutcome(id: String, expect: String, result: ActionResult) {
        when (expect) {
            "success" -> if (result is ActionResult.Failure) {
                throw StepAssertionException("Action '$id' failed unexpectedly: ${result.error.code} (${result.error.message})")
            }
            "failure" -> if (result is ActionResult.Success) {
                throw StepAssertionException("Expected action '$id' to fail, but it succeeded")
            }
        }
    }

    private fun convertActionParams(
        actionDef: ActionDefinition,
        rawParams: Map<String, JsonValue>,
    ): Map<String, StateValue> = rawParams.mapValues { (name, json) ->
        val declaredType = actionDef.parameters.firstOrNull { it.name == name }?.type
        jsonToStateValue(json, declaredType, "action '${actionDef.id}' param '$name'")
    }

    private fun jsonToStateValue(
        json: JsonValue,
        hint: StateDefinitionType?,
        ctx: String,
    ): StateValue = when (json) {
        is JsonValue.BooleanValue -> StateValue.BooleanValue(json.value)
        is JsonValue.StringValue -> when (hint) {
            StateDefinitionType.BYTES -> StateValue.BytesValue(HexPattern.parseConcreteBytes(json.value))
            else -> StateValue.StringValue(json.value)
        }
        is JsonValue.NumberValue -> when (hint) {
            StateDefinitionType.NUMBER -> StateValue.DoubleValue(json.raw.toDouble())
            StateDefinitionType.INTEGER -> json.raw.toIntOrNull()?.let { StateValue.IntValue(it) }
                ?: json.raw.toLongOrNull()?.let { StateValue.LongValue(it) }
                ?: throw StepAssertionException("$ctx: expected integer, got '${json.raw}'")
            else -> json.raw.toIntOrNull()?.let { StateValue.IntValue(it) }
                ?: json.raw.toLongOrNull()?.let { StateValue.LongValue(it) }
                ?: StateValue.DoubleValue(json.raw.toDouble())
        }
        is JsonValue.Array -> if (hint == StateDefinitionType.BYTES) {
            val bytes = ByteArray(json.values.size) { idx ->
                val num = (json.values[idx] as? JsonValue.NumberValue)?.raw?.toIntOrNull()
                    ?: throw StepAssertionException("$ctx[$idx]: expected byte integer")
                require(num in 0..255) { "$ctx[$idx]: byte $num out of range 0..255" }
                num.toByte()
            }
            StateValue.BytesValue(bytes)
        } else {
            StateValue.ListValue(json.values.mapIndexed { idx, item -> jsonToStateValue(item, null, "$ctx[$idx]") })
        }
        is JsonValue.Object -> StateValue.MapValue(
            json.values.mapValues { (k, v) -> jsonToStateValue(v, null, "$ctx.$k") },
        )
        JsonValue.NullValue -> throw StepAssertionException("$ctx: null parameter value is not supported")
    }

    private fun verifyStateValue(key: String, expectedJson: JsonValue, actual: StateValue?) {
        if (expectedJson is JsonValue.NullValue) {
            if (actual != null) {
                throw StepAssertionException("State '$key' mismatch: expected null, actual $actual")
            }
            return
        }
        if (actual == null) {
            throw StepAssertionException("State '$key' mismatch: expected ${formatJsonValue(expectedJson)}, actual <unset>")
        }
        val matches = when (actual) {
            is StateValue.BooleanValue -> expectedJson is JsonValue.BooleanValue && expectedJson.value == actual.value
            is StateValue.IntValue -> expectedJson is JsonValue.NumberValue &&
                expectedJson.raw.toDoubleOrNull()?.let { abs(it - actual.value.toDouble()) < 1e-9 } == true
            is StateValue.LongValue -> expectedJson is JsonValue.NumberValue &&
                (expectedJson.raw.toLongOrNull() == actual.value ||
                    expectedJson.raw.toDoubleOrNull()?.let { abs(it - actual.value.toDouble()) < 1e-9 } == true)
            is StateValue.FloatValue -> expectedJson is JsonValue.NumberValue &&
                expectedJson.raw.toDoubleOrNull()?.let { abs(it - actual.value.toDouble()) < 1e-4 } == true
            is StateValue.DoubleValue -> expectedJson is JsonValue.NumberValue &&
                expectedJson.raw.toDoubleOrNull()?.let { abs(it - actual.value) < 1e-6 } == true
            is StateValue.StringValue -> expectedJson is JsonValue.StringValue && expectedJson.value == actual.value
            is StateValue.BytesValue -> when (expectedJson) {
                is JsonValue.StringValue -> runCatching {
                    HexPattern.parseConcreteBytes(expectedJson.value).contentEquals(actual.value)
                }.getOrDefault(false)
                is JsonValue.Array -> runCatching {
                    val expectedBytes = ByteArray(expectedJson.values.size) { idx ->
                        val n = (expectedJson.values[idx] as JsonValue.NumberValue).raw.toInt()
                        require(n in 0..255)
                        n.toByte()
                    }
                    expectedBytes.contentEquals(actual.value)
                }.getOrDefault(false)
                else -> false
            }
            else -> false
        }
        if (!matches) {
            throw StepAssertionException(
                "State '$key' mismatch: expected ${formatJsonValue(expectedJson)}, actual ${formatStateValue(actual)}",
            )
        }
    }

    private fun formatJsonValue(v: JsonValue): String = when (v) {
        is JsonValue.StringValue -> "\"${v.value}\""
        is JsonValue.NumberValue -> v.raw
        is JsonValue.BooleanValue -> v.value.toString()
        is JsonValue.NullValue -> "null"
        is JsonValue.Array -> v.values.joinToString(", ", "[", "]") { formatJsonValue(it) }
        is JsonValue.Object -> v.values.entries.joinToString(", ", "{", "}") { "${it.key}: ${formatJsonValue(it.value)}" }
    }

    private fun formatStateValue(v: StateValue): String = when (v) {
        is StateValue.BooleanValue -> v.value.toString()
        is StateValue.IntValue -> v.value.toString()
        is StateValue.LongValue -> v.value.toString()
        is StateValue.FloatValue -> v.value.toString()
        is StateValue.DoubleValue -> v.value.toString()
        is StateValue.StringValue -> "\"${v.value}\""
        is StateValue.BytesValue -> v.value.toHex()
        is StateValue.ListValue -> v.value.joinToString(", ", "[", "]") { formatStateValue(it) }
        is StateValue.MapValue -> v.value.entries.joinToString(", ", "{", "}") { "${it.key}: ${formatStateValue(it.value)}" }
    }

    private fun stepOpName(step: FixtureStep): String = when (step) {
        is FixtureStep.Connect -> "connect"
        is FixtureStep.AwaitReady -> "awaitReady"
        is FixtureStep.AssertTx -> "assertTx"
        is FixtureStep.AssertNoTx -> "assertNoTx"
        is FixtureStep.Rx -> "rx"
        is FixtureStep.AssertState -> "assertState"
        is FixtureStep.Action -> "action(${step.id})"
        is FixtureStep.AwaitAction -> "awaitAction"
        is FixtureStep.AdvanceTimeMs -> "advanceTimeMs(${step.ms})"
        is FixtureStep.AssertLifecycle -> "assertLifecycle"
        is FixtureStep.Disconnect -> "disconnect"
    }

    private fun ByteArray.toHex(): String = joinToString(" ") { "%02X".format(it.toInt() and 0xff) }
}
