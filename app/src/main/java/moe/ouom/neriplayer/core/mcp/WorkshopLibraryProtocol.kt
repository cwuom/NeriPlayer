package moe.ouom.neriplayer.core.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import moe.ouom.neriplayer.mod.workshop.WorkshopArgumentException
import moe.ouom.neriplayer.mod.workshop.WorkshopPrompt
import moe.ouom.neriplayer.mod.workshop.WorkshopTools

/** 把开发模组的工具接到局域网服务上，资料和提示词这两类请求也由它答 */
internal class WorkshopMcpExtension(private val tools: WorkshopTools) : McpExtension {
    override val instructions: String get() = WorkshopTools.INSTRUCTIONS
    override val capabilities: List<String> = listOf("resources", "prompts")
    override val definitions: JsonArray get() = WorkshopTools.DEFINITIONS
    override val maxRequestBytes: Int get() = WorkshopTools.MAX_REQUEST_BYTES

    override suspend fun call(name: String, arguments: JsonObject): McpToolAnswer? = translating {
        tools.call(name, arguments)?.let { McpToolAnswer(it.text, it.structured, it.failed, it.jpeg) }
    }

    override fun answer(method: String, params: JsonObject?): JsonObject? = translating {
        when (method) {
            "resources/list" -> resources(tools)
            "resources/templates/list" -> buildJsonObject { put("resourceTemplates", JsonArray(emptyList())) }
            "resources/read" -> resource(tools, params?.text("uri").orEmpty())
            "prompts/list" -> prompts()
            "prompts/get" -> prompt(params?.text("name").orEmpty(), params?.get("arguments") as? JsonObject)
            else -> null
        }
    }

    private inline fun <T> translating(action: () -> T): T =
        try { action() } catch (invalid: WorkshopArgumentException) { throw McpArgumentException(invalid.message.orEmpty()) }
}

private fun resources(tools: WorkshopTools) = buildJsonObject {
    putJsonArray("resources") {
        tools.library.documents().forEach { document ->
            addJsonObject {
                put("uri", document.uri)
                put("name", document.name)
                put("description", document.about)
                put("mimeType", document.mimeType)
            }
        }
    }
}

private fun resource(tools: WorkshopTools, uri: String): JsonObject {
    val document = tools.library.document(uri) ?: throw WorkshopArgumentException("Resource not found: $uri")
    return buildJsonObject {
        putJsonArray("contents") {
            addJsonObject {
                put("uri", document.uri)
                put("mimeType", document.mimeType)
                put("text", document.read())
            }
        }
    }
}

private fun prompts() = buildJsonObject {
    putJsonArray("prompts") {
        WorkshopPrompt.ALL.forEach { prompt ->
            addJsonObject {
                put("name", prompt.name)
                put("description", prompt.about)
                putJsonArray("arguments") {
                    prompt.arguments.forEach { argument ->
                        addJsonObject {
                            put("name", argument.name)
                            put("description", argument.about)
                            put("required", argument.required)
                        }
                    }
                }
            }
        }
    }
}

private fun prompt(name: String, arguments: JsonObject?): JsonObject {
    val prompt = WorkshopPrompt.ALL.firstOrNull { it.name == name } ?: throw WorkshopArgumentException("Unknown prompt")
    val values = arguments.orEmpty().mapValues { (it.value as? JsonPrimitive)?.content.orEmpty() }
    return buildJsonObject {
        put("description", prompt.about)
        putJsonArray("messages") {
            addJsonObject {
                put("role", "user")
                put("content", textContent(prompt.fill(values)))
            }
        }
    }
}
