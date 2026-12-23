@file:Suppress("PackageDirectoryMismatch")

package org.w3c.dom

open class Node internal constructor()

class Text internal constructor(internal val value: String) : Node()

class NodeList internal constructor(private val nodes: List<Node>) {
    val length: Int get() = nodes.size
    fun item(index: Int): Node = nodes[index]
}

class Element internal constructor(val namespaceURI: String?, val localName: String) : Node() {
    internal val children = ArrayList<Node>()

    val childNodes: NodeList get() = NodeList(children)
    val textContent: String get() = buildString { appendText(this@Element) }

    private fun StringBuilder.appendText(element: Element) {
        for (child in element.children) when (child) {
            is Text -> append(child.value)
            is Element -> appendText(child)
            else -> Unit
        }
    }

    internal fun collect(namespace: String, name: String, into: MutableList<Node>) {
        if (localName == name && namespaceURI == namespace) into += this
        for (child in children) if (child is Element) child.collect(namespace, name, into)
    }
}

class Document internal constructor(val documentElement: Element) {
    fun getElementsByTagNameNS(namespace: String, name: String): NodeList = NodeList(buildList { documentElement.collect(namespace, name, this) })
}
