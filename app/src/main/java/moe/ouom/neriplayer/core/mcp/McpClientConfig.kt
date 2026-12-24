package moe.ouom.neriplayer.core.mcp

/** 大多数支持 MCP 的客户端都认这一种写法 */
internal fun mcpClientConfig(address: String, token: String): String = """
    {
      "mcpServers": {
        "neriplayer": {
          "type": "http",
          "url": "$address",
          "headers": { "Authorization": "Bearer $token" }
        }
      }
    }
""".trimIndent()
