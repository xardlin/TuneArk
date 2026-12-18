package com.savewave.app

import com.savewave.app.media.LrcParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcParserTest {

    @Test
    fun parseExpandsMultiTimestampsAppliesOffsetAndDeduplicates() {
        val raw = """
            [offset:500]
            [00:10.00][01:00.50]Chorus line
            [00:05.250]Verse one
            [00:10.00]Harmony
            [00:75.00]Invalid seconds ignored
            [00:02.00]
        """.trimIndent()
        assertTrue(LrcParser.isSynced(raw))
        val parsed = LrcParser.parse(raw)
        assertEquals(3, parsed.size)
        // offset: 5250+500=5750, 10000+500=10500 (Chorus), 10000+500=10500 (Harmony merged?), wait: Chorus came before [00:10.00]Harmony!
        assertEquals(5750L, parsed[0].timeMs)
        assertEquals("Verse one", parsed[0].text)
        assertEquals(10500L, parsed[1].timeMs)
        assertTrue(parsed[1].text.contains("Chorus line") && parsed[1].text.contains("Harmony"))
        assertEquals(61000L, parsed[2].timeMs)
        assertEquals("Chorus line", parsed[2].text)

        assertEquals(-1, LrcParser.activeLineIndex(emptyList(), 1000L))
        assertEquals(-1, LrcParser.activeLineIndex(parsed, 1000L))
        assertEquals(0, LrcParser.activeLineIndex(parsed, 5750L))
        assertEquals(1, LrcParser.activeLineIndex(parsed, 25000L))
        assertEquals(2, LrcParser.activeLineIndex(parsed, 999999L))
        assertFalse(LrcParser.isSynced("Plain text without timestamps"))
    }
}
