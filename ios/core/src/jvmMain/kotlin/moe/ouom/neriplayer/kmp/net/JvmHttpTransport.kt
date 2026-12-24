package moe.ouom.neriplayer.kmp.net

import java.io.IOException
import java.net.HttpCookie
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpTimeoutException
import java.time.Duration
import kotlinx.coroutines.future.await

internal actual fun createPlatformHttpTransport(): HttpTransport = JvmHttpTransport()

/** 只给本机测试用 */
internal class JvmHttpTransport : HttpTransport {
    private val client = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(10))
        .build()

    override suspend fun execute(request: HttpRequest): HttpResponse {
        val body = request.body?.let { java.net.http.HttpRequest.BodyPublishers.ofByteArray(it) }
            ?: java.net.http.HttpRequest.BodyPublishers.noBody()
        val native = java.net.http.HttpRequest.newBuilder(URI.create(request.url))
            .timeout(Duration.ofSeconds(request.timeoutSeconds.toLong()))
            .method(request.method, body)
            .apply { request.headers.forEach { (name, value) -> header(name, value) } }
            .build()
        val response = try {
            client.sendAsync(native, java.net.http.HttpResponse.BodyHandlers.ofByteArray()).await()
        } catch (error: HttpTimeoutException) {
            throw NeriException(ErrorKind.TIMEOUT, error.toString(), error)
        } catch (error: IOException) {
            throw NeriException(ErrorKind.OFFLINE, error.toString(), error)
        }
        val cookies = response.headers().allValues("set-cookie")
            .flatMap { runCatching { HttpCookie.parse(it) }.getOrDefault(emptyList()) }
            .filter { !it.hasExpired() && it.value.isNotBlank() }
            .associate { it.name to it.value }
        val headers = response.headers().map().mapValues { it.value.first() }.mapKeys { it.key.lowercase() }
        return HttpResponse(response.statusCode(), headers, cookies, response.body(), response.uri().toString())
    }
}
