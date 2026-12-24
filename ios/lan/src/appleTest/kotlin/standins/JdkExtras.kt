@file:Suppress("PackageDirectoryMismatch")

package moe.ouom.neriplayer.kmp.jdk

import java.io.InputStream
import java.nio.ByteBuffer
import okhttp3.EventListener
import okhttp3.OkHttpClient

fun ByteBuffer.putDouble(value: Double): ByteBuffer = putLong(value.toRawBits())

class TextLines(private val input: InputStream) : AutoCloseable {
    fun readLines(): List<String> = input.readBytes().decodeToString().removeSuffix("\n").split('\n')
    override fun close() = input.close()
}

fun InputStream.bufferedReader(): TextLines = TextLines(this)

/** 系统的网络栈不报细节，交给它发出去就当请求头发完了 */
fun OkHttpClient.Builder.eventListener(listener: EventListener): OkHttpClient.Builder = addInterceptor { chain ->
    listener.requestHeadersEnd(OkHttpClient().newCall(chain.request()), chain.request())
    chain.proceed(chain.request())
}

@Suppress("UnusedReceiverParameter")
fun java.util.concurrent.Executors.newFixedThreadPool(@Suppress("UNUSED_PARAMETER") size: Int) = java.util.concurrent.ExecutorService()
