package com.example

import com.example.engine.Math3D
import com.example.engine.Vec3
import org.junit.Assert.assertEquals
import org.junit.Test

class ExampleRobolectricTest {

    @Test
    fun `math3d vector operations and normalization`() {
        val v = Vec3(3f, 4f, 0f)
        assertEquals(5f, v.length(), 0.001f)
        val norm = v.normalized()
        assertEquals(1f, norm.length(), 0.001f)
        assertEquals(0.6f, norm.x, 0.001f)
        assertEquals(0.8f, norm.y, 0.001f)
    }

    @Test
    fun `math3d rotation preserving length`() {
        val v = Vec3(1f, 2f, 3f)
        val rotated = Math3D.rotateY(v, 1.57f)
        assertEquals(v.length(), rotated.length(), 0.01f)
    }
}
