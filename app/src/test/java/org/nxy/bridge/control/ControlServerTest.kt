package org.nxy.bridge.control

import com.google.gson.JsonParser
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL

class ControlServerTest {
    private val password = "secret"
    private val image = byteArrayOf(1, 2, 3)
    private val groups: Map<String, () -> Info> = mapOf(
        "battery" to { mapOf("level" to 80, "charging" to null) },
        "network" to { mapOf("ssid" to "bridge") }
    )
    private val paths = listOf("/api/v1/battery", "/api/v1/status", "/api/v1/browser/screenshot")
    private val captured = mutableListOf<ScreenshotOptions>()
    private lateinit var server: ControlServer

    @Before
    fun setUp() {
        start()
    }

    @After
    fun tearDown() {
        server.stop()
    }

    @Test
    fun listen_usesPort11451() {
        assertEquals(11451, server.listeningPort)
    }

    @Test
    fun listen_movesToNextPortWhenOccupied() {
        server.stop()
        ServerSocket(11451).use {
            assertEquals(11452, start().listeningPort)
        }
    }

    @Test
    fun group_returnsCollectedInfo() {
        assertEquals(JsonParser.parseString("""{"level":80,"charging":null}"""), call("/api/v1/battery").json())
    }

    @Test
    fun status_includesAllGroupsWhenFieldsOmitted() {
        val expected = JsonParser.parseString("""{"battery":{"level":80,"charging":null},"network":{"ssid":"bridge"}}""")
        assertEquals(expected, call("/api/v1/status").json())
    }

    @Test
    fun status_returnsOnlyRequestedGroups() {
        assertEquals(JsonParser.parseString("""{"network":{"ssid":"bridge"}}"""), call("/api/v1/status?fields=network").json())
    }

    @Test
    fun status_acceptsCommaSeparatedFields() {
        val expected = JsonParser.parseString("""{"battery":{"level":80,"charging":null},"network":{"ssid":"bridge"}}""")
        assertEquals(expected, call("/api/v1/status?fields=network,battery").json())
    }

    @Test
    fun status_groupMatchesSingleGroup() {
        val single = call("/api/v1/battery").json()
        val grouped = call("/api/v1/status?fields=battery").json().asJsonObject["battery"]
        assertEquals(single, grouped)
    }

    @Test
    fun status_keepsNull() {
        assertTrue(call("/api/v1/status").json().asJsonObject["battery"].asJsonObject["charging"].isJsonNull)
    }

    @Test
    fun status_rejectsUnknownGroup() {
        assertEquals(400, call("/api/v1/status?fields=unknown").responseCode)
    }

    @Test
    fun screenshot_usesDefaultOptions() {
        assertEquals(200, call("/api/v1/browser/screenshot").responseCode)
        assertEquals(ScreenshotOptions("jpeg", 80, null), captured.single())
    }

    @Test
    fun screenshot_acceptsEveryFormat() {
        for (format in listOf("jpeg", "png", "webp")) {
            assertEquals(format, 200, call("/api/v1/browser/screenshot?format=$format").responseCode)
        }
    }

    @Test
    fun screenshot_passesQualityAndWidth() {
        assertEquals(200, call("/api/v1/browser/screenshot?quality=60&width=720").responseCode)
        assertEquals(ScreenshotOptions("jpeg", 60, 720), captured.single())
    }

    @Test
    fun screenshot_acceptsQualityBounds() {
        for (quality in listOf(1, 100)) {
            assertEquals("quality=$quality", 200, call("/api/v1/browser/screenshot?quality=$quality").responseCode)
        }
    }

    @Test
    fun screenshot_returnsCapturedImage() {
        assertArrayEquals(image, call("/api/v1/browser/screenshot").inputStream.readBytes())
    }

    @Test
    fun screenshot_rejectsUnknownFormat() {
        assertEquals(400, call("/api/v1/browser/screenshot?format=gif").responseCode)
    }

    @Test
    fun screenshot_rejectsQualityOutOfRange() {
        for (quality in listOf(0, 101)) {
            assertEquals("quality=$quality", 400, call("/api/v1/browser/screenshot?quality=$quality").responseCode)
        }
    }

    @Test
    fun screenshot_rejectsNonNumericQuality() {
        assertEquals(400, call("/api/v1/browser/screenshot?quality=abc").responseCode)
    }

    @Test
    fun screenshot_rejectsNonPositiveWidth() {
        assertEquals(400, call("/api/v1/browser/screenshot?width=0").responseCode)
    }

    @Test
    fun screenshot_rejectsNonNumericWidth() {
        assertEquals(400, call("/api/v1/browser/screenshot?width=abc").responseCode)
    }

    @Test
    fun screenshot_unavailable_isConflict() {
        server.stop()
        start { null }

        assertEquals(409, call("/api/v1/browser/screenshot").responseCode)
    }

    @Test
    fun missingAuth_isUnauthorized() {
        for (path in paths) assertEquals(path, 401, call(path, auth = null).responseCode)
    }

    @Test
    fun wrongPassword_isUnauthorized() {
        for (path in paths) assertEquals(path, 401, call(path, auth = "Bearer wrong").responseCode)
    }

    @Test
    fun post_isMethodNotAllowed() {
        for (path in paths) assertEquals(path, 405, call(path, method = "POST").responseCode)
    }

    @Test
    fun unknownPath_isNotFound() {
        assertEquals(404, call("/api/v1/unknown").responseCode)
    }

    @Test
    fun response_isNoStore() {
        for (path in paths) assertEquals(path, "no-store", call(path).getHeaderField("Cache-Control"))
    }

    @Test
    fun response_allowsAnyOrigin() {
        for (path in paths) assertEquals(path, "*", call(path).getHeaderField("Access-Control-Allow-Origin"))
    }

    @Test
    fun response_exposesHeaders() {
        for (path in paths) assertEquals(path, "*", call(path).getHeaderField("Access-Control-Expose-Headers"))
    }

    @Test
    fun errorResponse_isNoStore() {
        assertEquals("no-store", call("/api/v1/unknown").getHeaderField("Cache-Control"))
    }

    @Test
    fun errorResponse_allowsAnyOrigin() {
        assertEquals("*", call("/api/v1/unknown").getHeaderField("Access-Control-Allow-Origin"))
    }

    @Test
    fun errorResponse_exposesHeaders() {
        assertEquals("*", call("/api/v1/unknown").getHeaderField("Access-Control-Expose-Headers"))
    }

    @Test
    fun options_needsNoAuth() {
        assertEquals(204, preflight().responseCode)
    }

    @Test
    fun options_returnsNoContent() {
        assertEquals("", preflight().inputStream.reader().readText())
    }

    @Test
    fun options_allowsAnyOrigin() {
        assertEquals("*", preflight().getHeaderField("Access-Control-Allow-Origin"))
    }

    @Test
    fun options_allowsAnyMethod() {
        assertTrue(preflight().getHeaderField("Access-Control-Allow-Methods").contains("*"))
    }

    @Test
    fun options_allowsAnyHeader() {
        assertTrue(preflight().getHeaderField("Access-Control-Allow-Headers").contains("*"))
    }

    @Test
    fun options_allowsAuthorizationHeader() {
        assertTrue(preflight().getHeaderField("Access-Control-Allow-Headers").contains("Authorization"))
    }

    @Test
    fun options_allowsPrivateNetwork() {
        assertEquals("true", preflight().getHeaderField("Access-Control-Allow-Private-Network"))
    }

    private fun start(capture: (ScreenshotOptions) -> ByteArray? = { image }): ControlServer {
        server = ControlServer.listen(password, groups) { options ->
            captured += options
            capture(options)
        }
        return server
    }

    private fun call(path: String, method: String = "GET", auth: String? = "Bearer $password"): HttpURLConnection {
        val connection = URL("http://127.0.0.1:${server.listeningPort}$path").openConnection() as HttpURLConnection
        connection.requestMethod = method
        if (auth != null) connection.setRequestProperty("Authorization", auth)
        return connection
    }

    private fun preflight() = call("/api/v1/status", method = "OPTIONS", auth = null)

    private fun HttpURLConnection.json() = JsonParser.parseString(inputStream.reader().readText())
}
