package com.ainucleus.studio

import com.ainucleus.studio.data.tools.FibonacciTool
import com.ainucleus.studio.data.tools.PivotPointsTool
import com.ainucleus.studio.data.tools.ToolRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolsTest {

    @Test
    fun fibonacciLevelsCorrect() {
        val tool = FibonacciTool()
        val result = tool.execute(mapOf("high" to "200", "low" to "100"))
        assertTrue(result.success)
        // expected: 200 - 100*0.618 = 138.2
        assertEquals(138.2f, result.data["0.618"] as Float, 0.01f)
        assertEquals(176.4f, result.data["0.236"] as Float, 0.01f)
        assertEquals(121.4f, result.data["0.786"] as Float, 0.01f)
        assertEquals(150f, tool.levels(200f, 100f)["0.5"]!!, 0.01f)
    }

    @Test
    fun pivotPointsCalculation() {
        val tool = PivotPointsTool()
        val result = tool.execute(mapOf("high" to "110", "low" to "90", "close" to "100"))
        assertTrue(result.success)
        // PP = (110 + 90 + 100) / 3 = 100
        assertEquals(100f, result.data["PP"] as Float, 0.0001f)
        // R1 = 2*PP - L = 200 - 90 = 110
        assertEquals(110f, result.data["R1"] as Float, 0.0001f)
        // S1 = 2*PP - H = 200 - 110 = 90
        assertEquals(90f, result.data["S1"] as Float, 0.0001f)
        // R2 = PP + (H - L) = 100 + 20 = 120
        assertEquals(120f, result.data["R2"] as Float, 0.0001f)
    }

    @Test
    fun toolRegistryParseCall() {
        val llmOutput = """أحتاج لحساب فيبوناتشي.
            TOOL: fibonacci(high=45200, low=44800)
            بعد ذلك سأفكر في القرار.
        """.trimIndent()
        val call = ToolRegistry.parseToolCall(llmOutput)
        assertNotNull(call)
        assertEquals("fibonacci", call!!.name)
        assertEquals(mapOf("high" to "45200", "low" to "44800"), call.args)

        val tool = ToolRegistry.tools.firstOrNull { it.name == call.name }
        assertNotNull(tool)
        val result = tool!!.execute(call.args)
        assertTrue(result.success)
        assertTrue(result.output.contains("0.618"))
    }

    @Test
    fun registryExposesAllTools() {
        val desc = ToolRegistry.availableToolsDescription()
        assertTrue(desc.contains("fibonacci"))
        assertTrue(desc.contains("pivot_points"))
        assertTrue(ToolRegistry.tools.size >= 4)
    }
}
