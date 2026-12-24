package com.ainucleus.studio.data.tools

interface Tool {
    val name: String
    val description: String
    fun execute(input: Map<String, String>): ToolResult
}

data class ToolResult(
    val success: Boolean,
    val output: String,
    val data: Map<String, Any> = emptyMap()
)

data class ToolCall(
    val name: String,
    val args: Map<String, String>
)
