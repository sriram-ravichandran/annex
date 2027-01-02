package app.annex.wear.ble

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.select

data class GattResult(val status: Int, val bytes: ByteArray = byteArrayOf())
/** One outstanding Android GATT operation. A timeout retires the queue to prevent stale callbacks. */
class GattOperationQueue(private val scope: CoroutineScope, private val fatal: () -> Unit) {
    private data class Operation(val start: () -> Boolean, val result: CompletableDeferred<GattResult>)
    private val control = Channel<Operation>(32)
    private val normal = Channel<Operation>(64)
    @Volatile private var active: CompletableDeferred<GattResult>? = null
    private val worker = scope.launch {
        try {
            while (isActive) {
                val op = control.tryReceive().getOrNull() ?: select { control.onReceive { it }; normal.onReceive { it } }
                val callback = CompletableDeferred<GattResult>(); active = callback
                try {
                    // A rejected operation has no pending callback. Report it to
                    // its caller without killing unrelated queued operations.
                    if (!op.start()) {
                        op.result.completeExceptionally(IllegalStateException("gatt_operation_rejected"))
                        continue
                    }
                    val value = withTimeout(15000) { callback.await() }
                    op.result.complete(value)
                } catch (e: Exception) {
                    op.result.completeExceptionally(e)
                    if (isActive) fatal()
                    break
                }
                finally { active = null }
            }
        } finally {
            control.close(); normal.close()
            while (true) (control.tryReceive().getOrNull() ?: normal.tryReceive().getOrNull() ?: break).result.cancel()
        }
    }
    suspend fun execute(priority: Boolean = false, start: () -> Boolean): GattResult {
        val result = CompletableDeferred<GattResult>(); (if (priority) control else normal).send(Operation(start, result))
        return result.await()
    }
    fun completed(status: Int, bytes: ByteArray = byteArrayOf()) { active?.complete(GattResult(status,bytes)) }
    fun close() { worker.cancel(); active?.cancel(); control.close(); normal.close() }
}
