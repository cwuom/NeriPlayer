package okhttp3

/** 只报用得上的几件事。长连接的每条消息也算一段正文，直连的正文边收边读，不报收完 */
abstract class EventListener {
    open fun requestHeadersEnd(call: Call, request: Request) = Unit
    open fun requestBodyEnd(call: Call, byteCount: Long) = Unit
    open fun responseBodyEnd(call: Call, byteCount: Long) = Unit

    companion object {
        val NONE: EventListener = object : EventListener() {}
    }
}
