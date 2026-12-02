package com.refermate.attribution

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Minimal recursive JSON parser strictly for test fixture loading
 * (`Resources/contract-vectors.json`) so `:core` keeps zero JSON library deps.
 */
private object TestJsonReader {
    fun parse(raw: String): Any? = Parser(raw).parseValue()

    private class Parser(private val src: String) {
        private var pos = 0

        fun parseValue(): Any? {
            skipWs()
            if (pos >= src.length) error("Unexpected EOF")
            return when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> { pos += 4; true }
                'f' -> { pos += 5; false }
                'n' -> { pos += 4; null }
                else -> parseNumber()
            }
        }

        private fun skipWs() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // '{'
            skipWs()
            val map = LinkedHashMap<String, Any?>()
            if (src[pos] == '}') { pos++; return map }
            while (true) {
                skipWs()
                val k = parseString()
                skipWs()
                check(src[pos++] == ':')
                val v = parseValue()
                map[k] = v
                skipWs()
                when (src[pos++]) {
                    ',' -> continue
                    '}' -> return map
                    else -> error("Expected , or }")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            pos++ // '['
            skipWs()
            val list = ArrayList<Any?>()
            if (src[pos] == ']') { pos++; return list }
            while (true) {
                list.add(parseValue())
                skipWs()
                when (src[pos++]) {
                    ',' -> continue
                    ']' -> return list
                    else -> error("Expected , or ]")
                }
            }
        }

        private fun parseString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                if (ch == '"') return sb.toString()
                if (ch == '\\') {
                    when (val esc = src[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            val code = src.substring(pos, pos + 4).toInt(16)
                            sb.append(code.toChar())
                            pos += 4
                        }
                        else -> error("Bad escape \\$esc")
                    }
                } else {
                    sb.append(ch)
                }
            }
            error("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (src[pos] == '-') pos++
            while (pos < src.length && (src[pos].isDigit() || src[pos] == '.' || src[pos] == 'e' || src[pos] == 'E' || src[pos] == '+' || src[pos] == '-')) {
                if ((src[pos] == '+' || src[pos] == '-') && pos > start && src[pos - 1] != 'e' && src[pos - 1] != 'E') break
                pos++
            }
            val token = src.substring(start, pos)
            return token.toLongOrNull() ?: token.toDouble()
        }
    }
}

@Suppress("UNCHECKED_CAST")
class RefermateAttributionTest {
    private fun loadVectors(): Map<String, Any?> {
        val stream = checkNotNull(javaClass.classLoader.getResourceAsStream("contract-vectors.json")) {
            "Missing bundled contract-vectors.json test resource"
        }
        val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        return TestJsonReader.parse(text) as Map<String, Any?>
    }

    @Test
    fun contractVectorsClickIdParsing() {
        val cases = loadVectors()["clickIdParsing"] as List<Map<String, Any?>>
        for (c in cases) {
            val input = c["input"] as String
            val allowTest = c["allowTest"] as Boolean
            val expected = c["expected"] as String?
            assertEquals(expected, RefermateClickParser.parseClickId(input, allowTest), "input=$input")
        }
    }

    @Test
    fun contractVectorsPlayInstallReferrer() {
        val cases = loadVectors()["playInstallReferrer"] as List<Map<String, Any?>>
        for (c in cases) {
            val input = c["input"] as String
            val allowTest = c["allowTest"] as Boolean
            val expected = c["expected"] as String?
            assertEquals(expected, RefermateClickParser.parsePlayInstallReferrerClick(input, allowTest), "input=$input")
        }
    }

    @Test
    fun contractVectorsUrlExtraction() {
        val cases = loadVectors()["urlExtraction"] as List<Map<String, Any?>>
        for (c in cases) {
            val input = c["input"] as String
            val allowTest = c["allowTest"] as Boolean
            val expected = c["expected"] as String?
            assertEquals(expected, RefermateClickParser.extractClickFromUrl(input, allowTest), "input=$input")
        }
    }

    @Test
    fun contractVectorsIosDeferredClipboardPayload() {
        val cases = loadVectors()["iosDeferredClipboardPayload"] as List<Map<String, Any?>>
        for (c in cases) {
            val input = c["input"] as String
            val allowedHosts = (c["allowedHosts"] as List<String>?)
            val allowBareToken = c["allowBareToken"] as Boolean
            val allowTest = c["allowTest"] as Boolean
            val expected = c["expected"] as String?
            assertEquals(
                expected,
                RefermateClickParser.parseIosDeferredClickPayload(input, allowedHosts, allowBareToken, allowTest),
                "input=$input",
            )
        }
    }

    @Test
    fun contractVectorsStoredStateMigration() {
        val cases = loadVectors()["storedStateMigration"] as List<Map<String, Any?>>
        for (c in cases) {
            val name = c["name"] as String
            val raw = c["raw"] as String?
            val expected = c["expected"] as Map<String, Any?>
            val decoded = StoredAttributionState.decode(raw)
            assertEquals(expected["click"], decoded.click, "[$name] click")
            assertEquals(expected["captureMethod"], decoded.captureMethod?.wireValue, "[$name] captureMethod")
            assertEquals(expected["matchConfidence"], decoded.matchConfidence?.wireValue, "[$name] matchConfidence")
            assertEquals(expected["iosDeferredChecked"], decoded.iosDeferredChecked, "[$name] iosDeferredChecked")
            assertEquals(expected["iosProbabilisticChecked"], decoded.iosProbabilisticChecked, "[$name] iosProbabilisticChecked")
            assertEquals(expected["playChecked"], decoded.playChecked, "[$name] playChecked")
        }
    }

    @Test
    fun contractVectorsServerEventIdDeterminism() {
        val cases = loadVectors()["serverEventIdDeterminism"] as List<Map<String, Any?>>
        for (c in cases) {
            assertEquals(
                c["expected"] as String,
                RefermateClickParser.partnerAppEventId(
                    event = c["event"] as String,
                    clickId = c["clickId"] as String?,
                    customerId = c["customerId"] as String?,
                    test = c["test"] as Boolean,
                ),
            )
        }
    }

    @Test
    fun flatJsonCodecHandlesEscapesAndNullWithoutOrgJsonCoercion() {
        val encoded = StoredAttributionState(
            click = null,
            installTimeMs = 1_750_000_000_123L,
            iosDeferredChecked = false,
            iosProbabilisticChecked = true,
            playChecked = true,
        ).encode()
        val decoded = StoredAttributionState.decode(encoded)
        assertNull(decoded.click)
        assertEquals(1_750_000_000_123L, decoded.installTimeMs)
        assertFalse(decoded.iosDeferredChecked)
        assertTrue(decoded.iosProbabilisticChecked)
        assertTrue(decoded.playChecked)

        val escaped = FlatJsonCodec.encodeFlatObject(mapOf("note" to "line1\n\"quoted\"\\slash\t\u0001"))
        val roundTrip = FlatJsonCodec.decodeFlatObject(escaped)
        assertNotNull(roundTrip)
        assertEquals("line1\n\"quoted\"\\slash\t\u0001", roundTrip["note"])
    }

    @Test
    fun playInstallReferrerCapturesCoalescesAndRespectsTerminalVsTransientErrors() = runTest {
        var providerCalls = 0
        val storage = InMemoryAttributionStorage()
        val transientClient = RefermateAttributionClient(
            storage = storage,
            playReferrerProvider = {
                providerCalls += 1
                PlayInstallReferrerResult.TransientError
            },
        )
        assertNull(transientClient.capturePlayInstallReferrer())
        assertFalse(transientClient.getAttributionState().playChecked)

        val okClient = RefermateAttributionClient(
            storage = storage,
            playReferrerProvider = {
                providerCalls += 1
                delay(25)
                PlayInstallReferrerResult.Ok("utm_source=refermate&rm_click=0123456789abcdef")
            },
        )
        val first = async { okClient.capturePlayInstallReferrer() }
        val second = async { okClient.capturePlayInstallReferrer() }
        assertEquals("0123456789abcdef", first.await())
        assertEquals("0123456789abcdef", second.await())
        assertEquals(2, providerCalls) // 1 transient + 1 coalesced ok
        val snapshot = okClient.getAttributionState()
        assertTrue(snapshot.playChecked)
        assertEquals(RefermateCaptureMethod.PLAY_REFERRER, snapshot.captureMethod)
        assertEquals(RefermateMatchConfidence.DETERMINISTIC, snapshot.matchConfidence)

        val terminalStorage = InMemoryAttributionStorage()
        val terminalClient = RefermateAttributionClient(
            storage = terminalStorage,
            playReferrerProvider = { PlayInstallReferrerResult.TerminalUnavailable },
        )
        assertNull(terminalClient.capturePlayInstallReferrer())
        assertTrue(terminalClient.getAttributionState().playChecked)
    }

    @Test
    fun reinstallDetectedViaFirstInstallTimeResetsStaleState() = runTest {
        val storage = InMemoryAttributionStorage(
            StoredAttributionState(
                click = "aaaaaaaaaaaaaaaa",
                captureMethod = RefermateCaptureMethod.PLAY_REFERRER,
                matchConfidence = RefermateMatchConfidence.DETERMINISTIC,
                installTimeMs = 1_700_000_000_000L,
                playChecked = true,
            ).encode(),
        )
        val client = RefermateAttributionClient(
            storage = storage,
            installTimeProvider = { 1_750_000_000_000L },
        )
        val snapshot = client.getAttributionState()
        assertNull(snapshot.clickId)
        assertFalse(snapshot.playChecked)
    }

    @Test
    fun revisionSafeSyncDoesNotClearNewerCapture() = runTest {
        val storage = InMemoryAttributionStorage(
            StoredAttributionState(
                click = "aaaaaaaaaaaaaaaa",
                captureMethod = RefermateCaptureMethod.PLAY_REFERRER,
                matchConfidence = RefermateMatchConfidence.DETERMINISTIC,
                playChecked = true,
            ).encode(),
        )
        val client = RefermateAttributionClient(storage = storage)
        val result = client.syncClickId { ctx ->
            assertEquals("aaaaaaaaaaaaaaaa", ctx.clickId)
            // Newer deep link arrives while network sync is in flight.
            client.captureUrl("https://brand.example/open?rm_click=bbbbbbbbbbbbbbbb")
            true
        }
        assertEquals(RefermateSyncResult.ACKNOWLEDGED, result)
        assertEquals("bbbbbbbbbbbbbbbb", client.getClickId())
    }
}
