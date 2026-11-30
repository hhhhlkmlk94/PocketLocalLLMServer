package com.localapi.llmserver

import com.localapi.llmserver.engine.LogRedactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LogRedactorTest {

    @Test
    fun redactsConfiguredKeysBearerHeadersAndSkTokens() {
        val rawKey = "my-custom-secret-key-99"
        val line = "Auth Authorization: Bearer $rawKey token=sk-local-abcdef123456 --api-key=custom9999"
        val cleaned = LogRedactor.redact(line, rawKey)

        assertFalse(cleaned.contains(rawKey))
        assertFalse(cleaned.contains("sk-local-abcdef123456"))
        assertFalse(cleaned.contains("custom9999"))
        assertEquals(
            "Auth Authorization: Bearer [REDACTED_KEY] token=[REDACTED_KEY] --api-key=[REDACTED_KEY]",
            cleaned
        )
    }
}
