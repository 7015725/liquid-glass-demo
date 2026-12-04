package com.flowglass.demo.system.trigger

import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerSource
import org.junit.Assert.assertEquals
import org.junit.Test

class HttpTriggerRequestEventTest {
    @Test fun sameParsedRequestKeepsThePortOfEachReceivingEndpoint() {
        val request = HttpTriggerServer.Request("GET", "/status", "", "")
        for (port in listOf(8765, 9123)) {
            val event = request.toEvent(localPort = port, remoteAddress = "127.0.0.1")
            assertEquals(TriggerKinds.HTTP_REQUEST, event.kind)
            assertEquals(TriggerSource.HTTP, event.source)
            assertEquals("GET", event.data["http.method"])
            assertEquals("/status", event.data["http.path"])
            assertEquals("Receiving port is listener metadata", port, event.httpLocalPort)
        }
    }
}
