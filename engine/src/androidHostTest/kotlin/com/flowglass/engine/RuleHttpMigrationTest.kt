package com.flowglass.engine

import kotlinx.serialization.json.*
import kotlin.test.*

class RuleHttpMigrationTest {
    @Test fun v8RequestParamMigratesToStructuredFields() {
        val legacy = """
            {"formatVersion":8,"rules":[{"id":"r1","name":"旧 HTTP","type":"auto","actions":[
              {"type":"action.http_request","params":{"request":"POST https://api.example.test/hook {\"ok\":true}"}}
            ]}]}
        """
        val decoded = RuleJson.decodeWithMigration(legacy)
        assertEquals(8, decoded.migratedFrom)
        assertEquals(CURRENT_FORMAT_VERSION, decoded.document.formatVersion)
        val action = decoded.document.rules.single().actions.single()
        assertFalse(action.params.containsKey("request"))
        assertEquals(JsonPrimitive("post"), action.params["method"])
        assertEquals(JsonPrimitive("https://api.example.test/hook"), action.params["url"])
        assertEquals(JsonPrimitive("{\"ok\":true}"), action.params["body"])
        assertEquals(JsonPrimitive(""), action.params["headers"])
        assertEquals(JsonPrimitive(30), action.params["timeout"])
        val roundTrip = RuleJson.decode(RuleJson.encode(decoded.document))
        assertEquals(action.params, roundTrip.rules.single().actions.single().params)
    }

    @Test fun v8LegacyHttpInsideBlocksQuitAndHooksMigrates() {
        val legacy = """
            {"formatVersion":8,"rules":[{"id":"r2","name":"嵌套","type":"auto",
              "actions":[{"type":"block.if","params":{},"conditions":[],
                "children":[{"type":"action.http_request","params":{"request":"POST https://api.example.test/a body"}}]}],
              "quit":{"enabled":true,"triggers":[],"conditions":[],"actions":[
                {"type":"action.http_request","params":{"request":"GET https://api.example.test/q"}}]},
              "hooks":{"onEnabled":{"actions":[
                {"type":"action.http_request","params":{"request":"GET https://api.example.test/h"}}]}}}
            ]}
        """
        val rule = RuleJson.decodeWithMigration(legacy).document.rules.single()
        val nested = rule.actions.single().children.single()
        assertEquals(JsonPrimitive("post"), nested.params["method"])
        assertEquals(JsonPrimitive("body"), nested.params["body"])
        assertEquals(JsonPrimitive("https://api.example.test/q"), rule.quit!!.actions.single().params["url"])
        assertEquals(JsonPrimitive("https://api.example.test/h"), rule.hooks!!.onEnabled.actions.single().params["url"])
    }

    @Test fun unparseableLegacyRequestFallsBackToEmptyUrlWithoutFailingLoad() {
        val legacy = """
            {"formatVersion":8,"rules":[{"id":"r3","name":"坏文本","type":"auto","actions":[
              {"type":"action.http_request","params":{"request":"not a request"}}
            ]}]}
        """
        val action = RuleJson.decodeWithMigration(legacy).document.rules.single().actions.single()
        assertFalse(action.params.containsKey("request"))
        assertEquals(JsonPrimitive("get"), action.params["method"])
        assertEquals(JsonPrimitive(""), action.params["url"])
        assertEquals(JsonPrimitive(30), action.params["timeout"])
    }
}
