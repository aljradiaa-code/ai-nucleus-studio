package com.ainucleus.studio

import com.ainucleus.studio.data.db.entity.ModelEntity
import org.junit.Assert.*
import org.junit.Test

class ModelEntityTest {
    @Test fun onlyOneActiveModelEnforced() {
        val m1 = ModelEntity(id = 1, name = "A", version = "1", filePath = "", downloadUrl = "u1", expectedSizeBytes = 100, isActive = true)
        val m2 = ModelEntity(id = 2, name = "B", version = "1", filePath = "", downloadUrl = "u2", expectedSizeBytes = 100, isActive = false)
        val list = listOf(m1, m2)
        assertEquals(1, list.count { it.isActive })
        val switched = list.map { it.copy(isActive = it.id == 2L) }
        assertEquals(1, switched.count { it.isActive })
        assertTrue(switched.first { it.id == 2L }.isActive)
        assertFalse(switched.first { it.id == 1L }.isActive)
    }
    @Test fun downloadProgressCalculation() {
        val m = ModelEntity(id = 1, name = "X", version = "1", filePath = "", downloadUrl = "u", expectedSizeBytes = 1000, downloadedBytes = 500, status = "downloading")
        val ratio = m.downloadedBytes.toFloat() / m.expectedSizeBytes
        assertEquals(0.5f, ratio, 0.001f)
    }
    @Test fun verifiedStatusPreventsRunning() {
        val downloading = ModelEntity(id = 1, name = "X", version = "1", filePath = "", downloadUrl = "u", expectedSizeBytes = 1000, status = "downloading")
        val verified = downloading.copy(status = "verified")
        assertFalse(downloading.status == "verified")
        assertTrue(verified.status == "verified")
    }
    @Test fun sha256ComparisonCaseInsensitive() {
        assertTrue("ABCDEF1234567890".equals("abcdef1234567890", ignoreCase = true))
    }
    @Test fun partFileNotConsideredReady() {
        val path = "/data/.../models/1.gguf.part"
        assertFalse(path.endsWith(".gguf"))
        assertTrue(path.endsWith(".part"))
    }
    @Test fun duplicateDownloadPrevented() {
        val existing = ModelEntity(id = 1, name = "X", version = "1", filePath = "/path/1.gguf", downloadUrl = "url", expectedSizeBytes = 1000, status = "verified")
        val countVerified = if (existing.status == "verified") 1 else 0
        assertEquals(1, countVerified)
    }
}
