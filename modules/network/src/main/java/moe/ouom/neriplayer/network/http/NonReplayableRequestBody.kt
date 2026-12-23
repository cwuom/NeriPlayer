package moe.ouom.neriplayer.network.http

import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okio.BufferedSink

// 禁止 OkHttp 在重定向或服务端重试响应后重复提交没有幂等键的写入
fun RequestBody.nonReplayable(): RequestBody {
    val body = this
    return object : RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
    }
}

/** 每个请求只发一次，断在半路、被重定向或者被要求稍后再试时都不自动重发。连接池仍与原来的客户端共用 */
fun OkHttpClient.sendingOnce(): OkHttpClient = newBuilder()
    .retryOnConnectionFailure(false)
    .followRedirects(false)
    .addInterceptor { chain ->
        val request = chain.request()
        chain.proceed(request.newBuilder().method(request.method, request.body?.nonReplayable()).build())
    }
    .build()
