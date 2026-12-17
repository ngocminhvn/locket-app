package com.locket.app.core.network

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class MomentMutationAckTest {
    private fun confirms(json: String) = DeleteConfirmation.confirms(JsonParser.parseString(json), "m",
        DeleteConfirmation.Policy.MOMENT_MUTATION)
    @Test fun onlyExplicitTargetAckSucceeds() {
        assertTrue(confirms("""{"result":{"data":["m"]}}"""))
        assertTrue(confirms("""{"result":{"status":200,"data":["m","other"]}}"""))
        assertFalse(confirms("""{"result":{"status":200}}"""))
        assertFalse(confirms("""{"result":{"success":true}}"""))
        assertFalse(confirms("""{"result":{"status":201,"data":["m"]}}"""))
        assertFalse(confirms("""{"result":{"data":["other"]}}"""))
        assertFalse(confirms("""{"result":{"data":["m"],"errors":[]}}"""))
        assertFalse(confirms("""{"result":{"data":["m"],"status":null}}"""))
    }
}
