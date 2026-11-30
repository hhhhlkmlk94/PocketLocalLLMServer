package com.localapi.llmserver

import com.localapi.llmserver.engine.CustomArgsParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomArgsParserTest {

    @Test
    fun parsesQuotedAndEscapedArgsAndStripsProtectedFlags() {
        val res = CustomArgsParser.parseAndSanitize(
            "--host 0.0.0.0 --port=9999 --no-api-key --temp 0.6 --chat-template-kwargs \"{\\\"enable_thinking\\\":false}\" -m /evil.gguf"
        )

        assertEquals(
            listOf("--temp", "0.6", "--chat-template-kwargs", "{\"enable_thinking\":false}"),
            res.acceptedArgs
        )
        assertTrue(res.strippedProtectedFlags.containsAll(listOf("--host", "--port", "--no-api-key", "-m")))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnclosedQuotes() {
        CustomArgsParser.parseAndSanitize("--temp \"0.6")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTrailingBackslash() {
        CustomArgsParser.parseAndSanitize("--temp 0.6\\")
    }
}
