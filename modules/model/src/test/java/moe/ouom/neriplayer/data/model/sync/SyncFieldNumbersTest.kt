@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package moe.ouom.neriplayer.data.model.sync

import java.io.File
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.protobuf.ProtoNumber
import org.junit.Assert.assertEquals
import org.junit.Test

/** 桌面端按同一份编号读写，这里改了编号却没改共用的规格，两端就会互相读不懂 */
class SyncFieldNumbersTest {
    @Test
    fun `every synchronized message follows the shared field numbers`() {
        assertEquals(published(), LinkedHashMap<String, List<String>>().also { describe(SyncData.serializer().descriptor, it) }.toSortedMap())
    }

    private fun published() = Regex("""(?m)^(?:message|enum) (\w+) \{\n(.*?)^\}""", RegexOption.DOT_MATCHES_ALL)
        .findAll(File(System.getProperty("neri.core.protocol"), "sync_data.proto").readText())
        .associate { (it.groupValues[1]) to it.groupValues[2].lines().map { line -> line.substringBefore("//").trim() }.filter(String::isNotEmpty) }
        .toSortedMap()

    private fun describe(message: SerialDescriptor, into: MutableMap<String, List<String>>) {
        if (message.shortName in into) return
        into[message.shortName] = List(message.elementsCount) { index ->
            val name = message.getElementName(index)
            // 没有写明编号时，枚举从 0 数起，字段从 1 数起
            val written = message.getElementAnnotations(index).filterIsInstance<ProtoNumber>().singleOrNull()?.number
            if (message.kind == SerialKind.ENUM) return@List "$name = ${written ?: index};"
            val number = written ?: (index + 1)
            val field = message.getElementDescriptor(index)
            val type = if (field.kind == StructureKind.LIST) field.getElementDescriptor(0) else field
            if (type.kind == StructureKind.CLASS || type.kind == SerialKind.ENUM) describe(type, into)
            val label = if (field.kind == StructureKind.LIST) "repeated " else if (field.isNullable) "optional " else ""
            "$label${type.protoType} $name = $number;"
        }
    }

    private val SerialDescriptor.shortName get() = serialName.removeSuffix("?").substringAfterLast('.')

    private val SerialDescriptor.protoType
        get() = when (val kind = kind) {
            PrimitiveKind.INT -> "int32"
            PrimitiveKind.LONG -> "int64"
            PrimitiveKind.STRING -> "string"
            PrimitiveKind.BOOLEAN -> "bool"
            StructureKind.CLASS, SerialKind.ENUM -> shortName
            is PolymorphicKind, is PrimitiveKind, is StructureKind, SerialKind.CONTEXTUAL -> error("$serialName has no type in the shared protocol: $kind")
        }
}
