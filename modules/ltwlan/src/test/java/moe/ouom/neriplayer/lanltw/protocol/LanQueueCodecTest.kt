package moe.ouom.neriplayer.lanltw.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class LanQueueCodecTest {
    @Test fun queueCommandsSurviveControlMessageRoundTrip() {
        val raw = """{"type":"LAN_QUEUE_EDIT","queueEdit":{"type":"REMOVE","baseRevision":7,"ids":["1","2"]}}"""
        val decoded = requireNotNull(LanCodec.decode(raw))
        val encoded = Json.parseToJsonElement(LanCodec.encode(decoded)).jsonObject
        assertEquals(Json.parseToJsonElement(raw).jsonObject["queueEdit"], encoded["queueEdit"])
    }

    @Test fun oversizedOrInvalidQueueTransactionsAreRejectedBeforeBuffering() {
        val invalid = listOf(
            """{"transferId":"transaction","kind":"EDIT","index":0,"count":65,"byteLength":1,"data":"eA=="}""",
            """{"transferId":"transaction","kind":"EDIT","index":0,"count":1,"byteLength":2097153,"data":"eA=="}""",
            """{"transferId":"transaction","kind":"EDIT","index":-1,"count":1,"byteLength":1,"data":"eA=="}""",
            """{"transferId":"transaction","kind":"EDIT","index":0,"count":1,"byteLength":1,"data":"%%%"}"""
        )
        for (chunk in invalid) {
            assertNull(chunk, LanCodec.decode("""{"type":"LAN_QUEUE_CHUNK","queueChunk":$chunk}"""))
        }
    }

    @Test fun queueRequestIdsAndResultRevisionsSurviveTheWireRoundTrip() {
        for (raw in listOf(
            """{"type":"LAN_QUEUE_EDIT","queueEdit":{"type":"MOVE","targetId":"1","placement":"prepend","requestId":"request_1"}}""",
            """{"type":"LAN_QUEUE_EDIT_RESULT","queueEditResult":{"requestId":"request_1","revision":9}}""",
            """{"type":"LAN_QUEUE_EDIT_RESULT","queueEditResult":{"requestId":"request_2","revision":9,"code":"STALE"}}"""
        )) {
            val decoded = requireNotNull(LanCodec.decode(raw))
            val expected = Json.parseToJsonElement(raw).jsonObject
            val actual = Json.parseToJsonElement(LanCodec.encode(decoded)).jsonObject
            for (field in listOf("queueEdit", "queueEditResult")) assertEquals(expected[field], actual[field])
        }
    }

    @Test fun invalidRequestIdentitiesAndQueueResultsAreRejectedBeforeDispatch() {
        for (requestId in listOf("", "x".repeat(65), "request/id", "私密请求")) {
            assertNull(LanCodec.decode("""{"type":"LAN_QUEUE_EDIT","queueEdit":{"type":"MOVE","targetId":"1","placement":"prepend","requestId":"$requestId"}}"""))
            assertNull(LanCodec.decode("""{"type":"LAN_QUEUE_EDIT_RESULT","queueEditResult":{"requestId":"$requestId","revision":1}}"""))
        }
        for (result in listOf(
            """{"requestId":"request_1","revision":-1}""",
            """{"requestId":"request_1","revision":1,"code":""}""",
            """{"requestId":"request_1","revision":1,"code":"${"X".repeat(65)}"}"""
        )) assertNull(LanCodec.decode("""{"type":"LAN_QUEUE_EDIT_RESULT","queueEditResult":$result}"""))
        assertNull(LanCodec.decode("""{"type":"LAN_QUEUE_EDIT_RESULT"}"""))
    }
}
