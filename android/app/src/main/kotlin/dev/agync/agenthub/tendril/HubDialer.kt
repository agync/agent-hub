package dev.agync.agenthub.tendril

import dev.tendril.TendrilEndpoint

const val WIRE_1 = 1
const val WIRE_2 = 2

/** The two ways to open a session to a paired hub, one for each Tendril wire. */
interface HubDialer {
  fun v1(hostId: String): TendrilPipe

  fun v2(hostId: String): TendrilPipe
}

/**
 * Opens the session on the wire the hub was paired over. A Wire v2 hub is never dialled over Wire v1:
 * Tendril would refuse the downgrade anyway, and a quiet second try would hide why the first failed.
 */
fun HubDialer.open(hostId: String, wire: Int): TendrilPipe = if (wire == WIRE_2) v2(hostId) else v1(hostId)

class EndpointDialer(private val endpoint: TendrilEndpoint) : HubDialer {
  override fun v1(hostId: String): TendrilPipe = SessionPipe(endpoint.connect(targetHostId = hostId))

  override fun v2(hostId: String): TendrilPipe = SessionPipe(endpoint.connectV2(targetHostId = hostId))
}
