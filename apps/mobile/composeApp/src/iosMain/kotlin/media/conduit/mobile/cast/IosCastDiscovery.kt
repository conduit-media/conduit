@file:OptIn(ExperimentalForeignApi::class)

package media.conduit.mobile.cast

import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Network.nw_browse_descriptor_create_bonjour_service
import platform.Network.nw_browse_descriptor_set_include_txt_record
import platform.Network.nw_browse_result_copy_endpoint
import platform.Network.nw_browse_result_copy_txt_record_object
import platform.Network.nw_browse_result_t
import platform.Network.nw_browser_cancel
import platform.Network.nw_browser_create
import platform.Network.nw_browser_set_browse_results_changed_handler
import platform.Network.nw_browser_set_queue
import platform.Network.nw_browser_start
import platform.Network.nw_browser_t
import platform.Network.nw_connection_cancel
import platform.Network.nw_connection_create
import platform.Network.nw_connection_receive
import platform.Network.nw_connection_send
import platform.Network.nw_connection_set_queue
import platform.Network.nw_connection_set_state_changed_handler
import platform.Network.nw_connection_start
import platform.Network.nw_connection_state_cancelled
import platform.Network.nw_connection_state_failed
import platform.Network.nw_connection_state_ready
import platform.Network.nw_connection_t
import platform.Network.nw_endpoint_get_bonjour_service_name
import platform.Network.nw_endpoint_t
import platform.Network._nw_content_context_default_stream
import platform.Network._nw_parameters_configure_protocol_default_configuration
import platform.Network._nw_parameters_configure_protocol_disable
import platform.Network.nw_parameters_create_secure_tcp
import platform.Network.nw_tls_copy_sec_protocol_options
import platform.Network.nw_txt_record_apply
import platform.Security.sec_protocol_options_set_verify_block
import platform.darwin.dispatch_data_create
import platform.darwin.dispatch_data_create_map
import platform.darwin.dispatch_data_t
import platform.darwin.dispatch_get_main_queue
import platform.posix.size_tVar

private const val ServiceType = "_googlecast._tcp"

internal class CastConnectionException : Exception("The Cast device closed the connection")

/** Finds Cast devices with Bonjour. iOS asks for local network access the first time. */
internal class IosCastDiscovery : CastDiscovery {
    override val devices = MutableStateFlow<List<CastDevice>>(emptyList())
    private var browser: nw_browser_t = null
    private val endpoints = mutableMapOf<String, nw_endpoint_t>()
    private val found = mutableMapOf<String, CastDevice>()

    override fun start() {
        if (browser != null) return
        found.clear()
        devices.value = emptyList()
        val descriptor = nw_browse_descriptor_create_bonjour_service(ServiceType, null)
        nw_browse_descriptor_set_include_txt_record(descriptor, true)
        val plain = nw_parameters_create_secure_tcp(
            _nw_parameters_configure_protocol_disable,
            _nw_parameters_configure_protocol_default_configuration,
        )
        val next = nw_browser_create(descriptor, plain)
        nw_browser_set_queue(next, dispatch_get_main_queue())
        nw_browser_set_browse_results_changed_handler(next) { old, new, _ ->
            if (new != null) add(new) else old?.let { serviceName(it)?.let(found::remove) }
            devices.value = found.values.sortedBy { it.name.lowercase() }
        }
        browser = next
        nw_browser_start(next)
    }

    override fun stop() {
        browser?.let(::nw_browser_cancel)
        browser = null
    }

    override suspend fun open(device: CastDevice): CastSocket =
        IosCastSocket.connect(endpoints[device.id] ?: throw CastConnectionException())

    private fun add(result: nw_browse_result_t) {
        val id = serviceName(result) ?: return
        val attributes = mutableMapOf<String, String>()
        nw_browse_result_copy_txt_record_object(result)?.let { record ->
            nw_txt_record_apply(record) { key, _, value, size ->
                if (key != null && value != null) attributes[key.toKString()] = value.readBytes(size.toInt()).decodeToString()
                true
            }
        }
        endpoints[id] = nw_browse_result_copy_endpoint(result)
        if (castDeviceShowsVideo(attributes["ca"])) {
            found[id] = CastDevice(id, attributes["fn"]?.ifBlank { null } ?: id, CastKind.GoogleCast)
        }
    }

    private fun serviceName(result: nw_browse_result_t): String? =
        nw_endpoint_get_bonjour_service_name(nw_browse_result_copy_endpoint(result))?.toKString()
}

private class IosCastSocket(private val connection: nw_connection_t) : CastSocket {
    override val incoming = Channel<ByteArray>(Channel.UNLIMITED)

    fun receive() {
        nw_connection_receive(connection, 1u, 64u * 1024u) { content, _, complete, error ->
            content?.let { incoming.trySend(it.bytes()) }
            if (complete || error != null) close() else receive()
        }
    }

    override suspend fun send(bytes: ByteArray) {
        // Copies the bytes, because there is no destructor to release them.
        val data = bytes.usePinned { dispatch_data_create(it.addressOf(0), bytes.size.toULong(), null, null) }
        // Messages are parts of one stream, which ends only when the connection does.
        nw_connection_send(connection, data, _nw_content_context_default_stream, false) { error -> if (error != null) close() }
    }

    override fun close() {
        incoming.close()
        nw_connection_cancel(connection)
    }

    companion object {
        suspend fun connect(endpoint: nw_endpoint_t): CastSocket = suspendCancellableCoroutine { waiting ->
            val parameters = nw_parameters_create_secure_tcp(
                { options ->
                    // Cast devices use a certificate they made themselves, so there is none to check it against.
                    sec_protocol_options_set_verify_block(
                        nw_tls_copy_sec_protocol_options(options),
                        { _, _, complete -> complete?.invoke(true) },
                        dispatch_get_main_queue(),
                    )
                },
                _nw_parameters_configure_protocol_default_configuration,
            )
            val connection = nw_connection_create(endpoint, parameters)
            val socket = IosCastSocket(connection)
            nw_connection_set_queue(connection, dispatch_get_main_queue())
            nw_connection_set_state_changed_handler(connection) { state, _ ->
                when (state) {
                    nw_connection_state_ready -> if (waiting.isActive) {
                        socket.receive()
                        waiting.resume(socket)
                    }
                    nw_connection_state_failed, nw_connection_state_cancelled -> {
                        socket.incoming.close()
                        if (waiting.isActive) waiting.resumeWithException(CastConnectionException())
                    }
                    else -> Unit
                }
            }
            waiting.invokeOnCancellation { nw_connection_cancel(connection) }
            nw_connection_start(connection)
        }
    }
}

private fun dispatch_data_t.bytes(): ByteArray = memScoped {
    val buffer = alloc<COpaquePointerVar>()
    val size = alloc<size_tVar>()
    // Keeps the mapped memory alive until it is copied.
    val mapped = dispatch_data_create_map(this@bytes, buffer.ptr, size.ptr)
    val copy = buffer.value?.readBytes(size.value.toInt()) ?: ByteArray(0)
    if (mapped == null) ByteArray(0) else copy
}
