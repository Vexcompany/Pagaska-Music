package com.metrolist.music.listentogether

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JSON protocol v2 codec tests. The previous version of this file
 * tested the retired protobuf codec (MessageCodec(compressionEnabled),
 * ByteArray frames, generated Listentogether.* messages) and no longer
 * compiled against the JSON MessageCodec that shipped in the Dec 20
 * bundle, which kept the PR unit-test step red.
 */
class MessageCodecTest {
    private val codec = MessageCodec()

    @Test
    fun `playback timing fields survive a JSON round trip`() {
        val action =
            PlaybackActionPayload(
                action = PlaybackActions.PLAY,
                trackId = "track",
                position = 1_234L,
                serverTime = 9_000L,
                revision = 12L,
                capturedAtServerTime = 8_950L,
            )

        val (type, payload) = codec.decode(codec.encode(MessageTypes.PLAYBACK_ACTION, action))
        val decoded = codec.decodePayload(MessageTypes.SYNC_PLAYBACK, payload) as PlaybackActionPayload

        assertEquals(MessageTypes.PLAYBACK_ACTION, type)
        assertEquals(action.action, decoded.action)
        assertEquals(action.trackId, decoded.trackId)
        assertEquals(action.position, decoded.position)
        assertEquals(action.serverTime, decoded.serverTime)
        assertEquals(action.revision, decoded.revision)
        // The sync_playback mapping does not carry captured_at_server_time
        // back into the model; it is an outgoing-only field.
        assertEquals(null, decoded.capturedAtServerTime)
    }

    @Test
    fun `timestamped ping is encoded and pong is decoded`() {
        val ping = PingPayload(clientTime = 1_000L, sequence = 3L)
        val (pingType, pingPayload) = codec.decode(codec.encode(MessageTypes.PING, ping))

        assertEquals(MessageTypes.PING, pingType)
        assertEquals(1_000L, pingPayload["client_time"]?.toString()?.toLong())
        assertEquals(3L, pingPayload["sequence"]?.toString()?.toLong())

        val pongFrame =
            """{"type":"pong","payload":{"client_time":1000,""" +
                """"server_receive_time":10000,"server_send_time":10001,"sequence":3}}"""
        val (type, pongBytes) = codec.decode(pongFrame)
        val decoded = codec.decodePayload(type, pongBytes) as PongPayload

        assertEquals(MessageTypes.PONG, type)
        assertEquals(PongPayload(1_000L, 10_000L, 10_001L, 3L), decoded)
        assertTrue(decoded.serverSendTime >= decoded.serverReceiveTime)
    }
}
