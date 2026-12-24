@file:Suppress("PackageDirectoryMismatch")

package javax.xml.parsers

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Text
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import moe.ouom.neriplayer.kmp.jdk.toNSData
import platform.Foundation.NSXMLParser
import platform.Foundation.NSXMLParserDelegateProtocol
import platform.darwin.NSObject

class DocumentBuilderFactory private constructor() {
    var isNamespaceAware = true
    var isExpandEntityReferences = false

    fun newDocumentBuilder(): DocumentBuilder = DocumentBuilder()

    companion object {
        fun newInstance(): DocumentBuilderFactory = DocumentBuilderFactory()
    }
}

/** 系统的 XML 解析器，外部实体始终不加载 */
class DocumentBuilder internal constructor() {
    fun setEntityResolver(@Suppress("UNUSED_PARAMETER") resolver: (String?, String?) -> InputSource) = Unit

    fun parse(source: InputSource): Document {
        // 正文已经按正确的编码解成文字，声明里的编码不再适用
        val text = source.text().trimStart('\uFEFF').replaceFirst(declaration, "")
        val builder = Builder()
        val parser = NSXMLParser(data = text.encodeToByteArray().toNSData())
        parser.shouldProcessNamespaces = true
        parser.shouldResolveExternalEntities = false
        parser.delegate = builder
        if (!parser.parse()) throw SAXException(parser.parserError?.localizedDescription ?: "invalid xml")
        return Document(builder.root ?: throw SAXException("empty document"))
    }

    private class Builder : NSObject(), NSXMLParserDelegateProtocol {
        var root: Element? = null
        private val open = ArrayList<Element>()

        override fun parser(parser: NSXMLParser, didStartElement: String, namespaceURI: String?, qualifiedName: String?, attributes: Map<Any?, *>) {
            val element = Element(namespaceURI?.ifEmpty { null }, didStartElement)
            if (open.isEmpty()) root = element else open.last().children += element
            if (open.size >= MAX_DEPTH) parser.abortParsing() else open += element
        }

        @Suppress("PARAMETER_NAME_CHANGED_ON_OVERRIDE")
        override fun parser(parser: NSXMLParser, didEndElement: String, namespaceURI: String?, qualifiedName: String?) {
            open.removeAt(open.lastIndex)
        }

        override fun parser(parser: NSXMLParser, foundCharacters: String) { open.lastOrNull()?.children?.add(Text(foundCharacters)) }
    }

    private companion object {
        const val MAX_DEPTH = 64
        val declaration = Regex("^\\s*<\\?xml[^>]*\\?>")
    }
}
