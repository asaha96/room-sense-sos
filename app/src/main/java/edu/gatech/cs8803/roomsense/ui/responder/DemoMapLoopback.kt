package edu.gatech.cs8803.roomsense.ui.responder

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.asImageBitmap
import edu.gatech.cs8803.roomsense.data.ble.FloorPlanCompressor
import edu.gatech.cs8803.roomsense.di.AppGraph
import edu.gatech.cs8803.roomsense.domain.beacon.MapWire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shows this phone's own demo SOS on the responder map screen.
 * Used only while demo mode is on, so an emulator with no BLE radio can
 * still render the map. The real GATT client is not involved.
 */
class DemoMapLoopback(
    private val graph: AppGraph,
    private val code: String,
    private val scope: CoroutineScope,
) : RemoteMapSource {
    private val _state = MutableStateFlow(
        RemoteMapState(
            code = code,
            phase = RemotePhase.Connecting,
            message = "Loading this phone's demo map…",
            loopback = true,
        ),
    )
    override val state: StateFlow<RemoteMapState> = _state.asStateFlow()
    private var job: Job? = null

    override fun start() {
        job?.cancel()
        job = scope.launch {
            val floor = withContext(Dispatchers.Default) {
                val bytes = runCatching {
                    FloorPlanCompressor.compress(graph.settings.floorPlanPath)
                }.getOrElse { ByteArray(0) }
                if (bytes.isEmpty()) null
                else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }
            while (isActive) {
                val snapshot = graph.session.state.value
                val rooms = graph.repository.roomsOnce().map { room ->
                    MapWire.WireRoom(
                        id = room.id,
                        name = room.name,
                        color = room.color,
                        x = room.x,
                        y = room.y,
                        width = room.width,
                        height = room.height,
                    )
                }
                _state.value = RemoteMapState(
                    code = code,
                    phase = RemotePhase.Live,
                    message = "Demo loopback on this phone. Bluetooth was not used.",
                    roomId = snapshot.roomId,
                    roomName = snapshot.roomName,
                    confidence = snapshot.confidence,
                    updatedAt = snapshot.updatedAt,
                    demoMode = true,
                    rooms = rooms,
                    layoutLoaded = true,
                    floor = floor,
                    lastHeardAt = System.currentTimeMillis(),
                    loopback = true,
                )
                delay(1_000)
            }
        }
    }

    override fun stop() {
        job?.cancel()
        job = null
    }
}
