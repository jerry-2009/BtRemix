package com.Fusion.Btremix.driver

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Process
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Fixed, bounded wire format. No class names, maps or object deserialization. */
private object DriverWire {
    fun encode(commands: List<DriverCommand>): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { out ->
            out.writeInt(commands.size)
            commands.forEach {
                out.writeByte(it.op.ordinal)
                out.writeUTF(it.key)
                out.writeUTF(it.value)
                out.writeUTF(it.type)
            }
        }
        return buffer.toByteArray().also { require(it.size <= DriverLimits.MESSAGE_BYTES) }
    }

    fun decode(data: ByteArray): List<DriverCommand> {
        require(data.size <= DriverLimits.MESSAGE_BYTES)
        return DataInputStream(data.inputStream()).use { input ->
            val count = input.readInt()
            require(count in 0..DriverLimits.OPERATIONS)
            List(count) {
                DriverCommand(Operation.entries[input.readUnsignedByte()], input.readUTF(), input.readUTF(), input.readUTF())
            }.also { require(input.available() == 0) }
        }
    }
}

class DriverSandboxService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val watchdog = Executors.newSingleThreadScheduledExecutor()
    private val vm by lazy { QuickJsVm() }
    private val endpoint = object : IDriverService.Stub() {
        // Host-only cancellation path. Never exposed to JS or other applications.
        override fun terminate() {
            check(Process.isIsolated())
            Process.killProcess(Process.myPid())
        }

        override fun execute(load: Boolean, input: ByteArray, reply: IDriverReply) {
            scope.launch {
                // Backstop if native code ever stops polling the 100 ms interrupt.
                val kill = watchdog.schedule({ Process.killProcess(Process.myPid()) }, 2, TimeUnit.SECONDS)
                try {
                    val commands = if (load) {
                        require(input.size <= DriverBundleWire.MAX_ENCODED_BYTES) {
                            "Driver load payload exceeds ${DriverBundleWire.MAX_ENCODED_BYTES} bytes"
                        }
                        if (DriverBundleWire.isEncoded(input)) {
                            vm.loadBundle(DriverBundleWire.decode(input))
                        } else {
                            vm.load(input)
                        }
                    } else {
                        vm.dispatch(input)
                    }
                    reply.complete("", DriverWire.encode(commands))
                } catch (error: Throwable) {
                    runCatching { reply.complete((error as? DriverFailure)?.code ?: "driver.fault", byteArrayOf()) }
                } finally {
                    kill.cancel(false)
                }
            }
        }
    }

    override fun onBind(intent: Intent): IBinder {
        check(Process.isIsolated())
        return endpoint
    }

    override fun onDestroy() {
        scope.cancel()
        vm.close()
        watchdog.shutdown()
        super.onDestroy()
    }
}

/** One unique isolated UID per live session. The app never evaluates JS locally. */
class IsolatedDriverFactory(private val context: Context) : DriverVmFactory {
    override suspend fun open(): DriverVm {
        val client = Client(context)
        try {
            client.bind()
            return client
        } catch (error: Throwable) {
            client.close()
            throw error
        }
    }

    internal class Client(private val context: Context) : DriverVm, ServiceConnection {
        private val connection = CompletableDeferred<IDriverService>()
        private val death = CompletableDeferred<DriverFailure>()
        private val bound = AtomicBoolean()
        private val mutex = Mutex()
        override val failures = MutableSharedFlow<DriverFailure>(replay = 1)

        suspend fun bind() {
            val name = UUID.randomUUID().toString().replace("-", "")
            val intent = Intent(context, DriverSandboxService::class.java)
            if (!context.bindIsolatedService(intent, Context.BIND_AUTO_CREATE, name, context.mainExecutor, this)) {
                throw DriverFailure("driver.fault", "Cannot bind isolated process")
            }
            bound.set(true)
            withTimeoutOrNull(10_000) { connection.await() }
                ?: throw DriverFailure("driver.timeout", "Isolated service startup timed out")
        }

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            runCatching {
                service.linkToDeath({ died() }, 0)
                connection.complete(IDriverService.Stub.asInterface(service))
            }.onFailure { died() }
        }

        override fun onServiceDisconnected(name: ComponentName) = died()
        override fun onBindingDied(name: ComponentName) = died()
        override fun onNullBinding(name: ComponentName) = died()

        private fun died() {
            val reason = DriverFailure("driver.fault", "Isolated driver exited")
            if (death.complete(reason)) {
                connection.completeExceptionally(reason)
                failures.tryEmit(reason)
            }
        }

        override suspend fun load(source: ByteArray): List<DriverCommand> {
            require(source.size <= DriverLimits.SCRIPT_BYTES)
            return request(true, DriverBundleWire.encode(DriverLoadBundle(baseSource = source)))
        }

        override suspend fun loadBundle(bundle: DriverLoadBundle): List<DriverCommand> =
            request(true, DriverBundleWire.encode(bundle))

        override suspend fun dispatch(event: ByteArray) = request(false, event)

        private suspend fun request(load: Boolean, bytes: ByteArray): List<DriverCommand> = mutex.withLock {
            require(bytes.size <= if (load) DriverBundleWire.MAX_ENCODED_BYTES else DriverLimits.MESSAGE_BYTES)
            val reply = CompletableDeferred<ByteArray>()
            connection.await().execute(load, bytes, object : IDriverReply.Stub() {
                override fun complete(error: String, output: ByteArray) {
                    if (error.isEmpty()) reply.complete(output)
                    else reply.completeExceptionally(DriverFailure(error))
                }
            })
            val data = withTimeoutOrNull(2500) {
                select<ByteArray> {
                    reply.onAwait { it }
                    death.onAwait { throw it }
                }
            } ?: run {
                terminate()
                throw DriverFailure("driver.timeout")
            }
            DriverWire.decode(data)
        }

        internal suspend fun terminate() {
            runCatching { connection.await().terminate() }
        }

        override fun close() {
            if (bound.compareAndSet(true, false)) context.unbindService(this)
        }
    }
}
