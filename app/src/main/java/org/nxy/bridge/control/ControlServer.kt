package org.nxy.bridge.control

import com.google.gson.GsonBuilder
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.Response.Status
import java.io.IOException
import java.net.BindException
import java.security.MessageDigest
import java.util.logging.Level
import java.util.logging.Logger

internal typealias Info = Map<String, Any?>

internal data class ScreenshotOptions(val format: String, val quality: Int, val width: Int?)

internal class ControlServer private constructor(
    port: Int,
    private val password: String,
    private val groups: Map<String, () -> Info>,
    private val capture: (ScreenshotOptions) -> ByteArray?
) : NanoHTTPD(port) {
    companion object {
        const val PATH = "/api/v1"
        private val gson = GsonBuilder().serializeNulls().create()

        fun listen(
            password: String,
            groups: Map<String, () -> Info>,
            capture: (ScreenshotOptions) -> ByteArray?
        ): ControlServer {
            for (port in 11451..65535) {
                val server = ControlServer(port, password, groups, capture)
                try {
                    server.start()
                    return server
                } catch (error: IOException) {
                    server.stop()
                    if (error !is BindException) throw error
                }
            }
            throw BindException("No available port")
        }
    }

    override fun serve(session: IHTTPSession): Response {
        val response = try {
            route(session)
        } catch (error: Exception) {
            Logger.getLogger("ControlServer").log(Level.WARNING, "Request failed", error)
            failure(Status.INTERNAL_ERROR, "INTERNAL_ERROR", "请求处理失败")
        }
        response.addHeader("Cache-Control", "no-store")
        response.addHeader("Access-Control-Allow-Origin", "*")
        response.addHeader("Access-Control-Expose-Headers", "*")
        return response
    }

    private fun route(session: IHTTPSession): Response {
        if (session.method == Method.OPTIONS) {
            return newFixedLengthResponse(Status.NO_CONTENT, null, null, 0).apply {
                addHeader("Access-Control-Allow-Methods", "GET, OPTIONS, *")
                addHeader("Access-Control-Allow-Headers", "Authorization, Content-Type, *")
                addHeader("Access-Control-Allow-Private-Network", "true")
            }
        }

        val authorization = session.headers["authorization"].orEmpty()
        if (!authorization.startsWith("Bearer ", ignoreCase = true) ||
            !MessageDigest.isEqual(authorization.substring(7).toByteArray(), password.toByteArray())
        ) {
            return failure(Status.UNAUTHORIZED, "UNAUTHORIZED", "认证失败").apply {
                addHeader("WWW-Authenticate", "Bearer")
            }
        }
        if (session.method != Method.GET) {
            return failure(Status.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", "仅支持 GET").apply {
                addHeader("Allow", "GET, OPTIONS")
            }
        }

        val path = session.uri.removePrefix("$PATH/")
        if (path != session.uri) {
            when (path) {
                "browser/screenshot" -> return screenshot(session.parameters)
                "status" -> return status(session.parameters["fields"])
                else -> groups[path]?.let { return json(it()) }
            }
        }
        return failure(Status.NOT_FOUND, "NOT_FOUND", "接口不存在")
    }

    private fun status(requested: List<String>?): Response {
        val fields = requested?.flatMap { it.split(',') }?.toSet() ?: groups.keys
        if (!groups.keys.containsAll(fields)) {
            return failure(Status.BAD_REQUEST, "INVALID_FIELDS", "信息组无效")
        }
        return json(fields.associateWith { groups.getValue(it)() })
    }

    private fun screenshot(params: Map<String, List<String>>): Response {
        val format = params["format"]?.firstOrNull() ?: "jpeg"
        val quality = (params["quality"]?.firstOrNull() ?: "80").toIntOrNull()
        val width = params["width"]?.firstOrNull()?.toIntOrNull()
        if (format !in setOf("jpeg", "png", "webp") || quality == null || quality !in 1..100 ||
            ("width" in params && (width == null || width <= 0))
        ) {
            return failure(Status.BAD_REQUEST, "INVALID_PARAMETERS", "截图参数无效")
        }

        val bytes = capture(ScreenshotOptions(format, quality, width))
            ?: return failure(Status.CONFLICT, "BROWSER_UNAVAILABLE", "浏览器当前不可截图")
        return newFixedLengthResponse(
            Status.OK,
            "image/$format",
            bytes.inputStream(),
            bytes.size.toLong()
        )
    }

    private fun failure(status: Status, code: String, message: String) =
        json(mapOf("error" to code, "message" to message), status)

    private fun json(data: Info, status: Status = Status.OK): Response =
        newFixedLengthResponse(status, "application/json; charset=utf-8", gson.toJson(data))
}