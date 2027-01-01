package de.xclipsen.ircbridge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MapSegmentsTest {
	@Test
	fun `distance goes to the line between the ends and to the ends beyond them`() {
		assertEquals(3.0, MapSegments.distance(5.0, 3.0, 0.0, 0.0, 10.0, 0.0), 1e-9)
		assertEquals(5.0, MapSegments.distance(13.0, 4.0, 0.0, 0.0, 10.0, 0.0), 1e-9)
		assertEquals(5.0, MapSegments.distance(-3.0, -4.0, 0.0, 0.0, 10.0, 0.0), 1e-9)
		assertEquals(0.25, MapSegments.along(2.5, 9.0, 0.0, 0.0, 10.0, 0.0), 1e-9)
	}

	@Test
	fun `two points on the same block are one place`() {
		assertEquals(5.0, MapSegments.distance(3.0, 4.0, 0.0, 0.0, 0.0, 0.0), 1e-9)
		assertEquals(0.0, MapSegments.along(3.0, 4.0, 0.0, 0.0, 0.0, 0.0), 1e-9)
	}
}
