// Adapted from NewTube (MIT), 5d0f3ff71ae5f48640b617212c97269a6bb0bbfc.
// Copyright (c) 2020-present yuliskov. See assets/licenses/newtube-MIT.txt.
package com.hhst.youtubelite.cast.protocol

/**
 * One CASTV2 protobuf message (field numbers are the wire contract, ref thibauts/node-castv2):
 * 1 protocol_version, 2 source_id, 3 destination_id, 4 namespace, 5 payload_type, 6 payload_utf8, 7 payload_binary (decode-tolerated, never sent).
 */
class CastMessage(
    val protocolVersion: Int,
    sourceId: String?,
    destinationId: String?,
    namespace: String?,
    val payloadType: Int,
    val payloadUtf8: String? = null,
    val payloadBinary: ByteArray? = null,
) {

    /** Cast v2 addresses are never null on the wire; a missing id collapses to the empty string. */
    val sourceId: String = sourceId ?: ""
    val destinationId: String = destinationId ?: ""
    val namespace: String = namespace ?: ""

    override fun toString(): String {
        val payload = if (payloadType == PAYLOAD_TYPE_STRING) {
            payloadUtf8
        } else {
            "<" + (payloadBinary?.size ?: 0) + " bytes>"
        }
        return "CastMessage{$sourceId -> $destinationId [$namespace] $payload}"
    }

    companion object {
        const val PROTOCOL_VERSION_CASTV2_1_0 = 0

        const val PAYLOAD_TYPE_STRING = 0
        const val PAYLOAD_TYPE_BINARY = 1

        fun utf8(sourceId: String, destinationId: String, namespace: String, payloadUtf8: String) =
            CastMessage(
                protocolVersion = PROTOCOL_VERSION_CASTV2_1_0,
                sourceId = sourceId,
                destinationId = destinationId,
                namespace = namespace,
                payloadType = PAYLOAD_TYPE_STRING,
                payloadUtf8 = payloadUtf8,
            )
    }
}
