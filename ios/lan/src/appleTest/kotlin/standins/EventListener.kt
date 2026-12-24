@file:Suppress("PackageDirectoryMismatch")

package okhttp3

abstract class EventListener {
    open fun requestHeadersEnd(call: Call, request: Request) = Unit
}
