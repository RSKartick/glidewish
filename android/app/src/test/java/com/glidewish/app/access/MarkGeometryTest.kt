package com.glidewish.app.access

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MarkGeometryTest {
    private val screen = Box(0, 0, 1000, 2000)
    private val bounds = Box(400, 800, 600, 1000)

    @Test fun arrowChoosesFirstVisibleCandidateInPriorityOrder() {
        val point = MarkGeometry.arrowApproach(bounds, screen, pad = 100) { _, _ -> true }
        assertEquals(ScreenPoint(bounds.centerX, bounds.top - 100), point)
    }

    @Test fun arrowSkipsOffScreenTopAndPicksLeft() {
        val nearTop = Box(150, 0, 350, 200)
        val point = MarkGeometry.arrowApproach(nearTop, screen, pad = 100) { x, y ->
            x == nearTop.left - 100 && y == nearTop.centerY
        }
        // Top candidate is at y = -100, outside the screen; the left candidate is on-screen.
        assertEquals(ScreenPoint(50, 100), point)
    }

    @Test fun arrowReturnsNullWhenNothingIsVisible() {
        assertNull(MarkGeometry.arrowApproach(bounds, screen, pad = 100) { _, _ -> false })
    }

    @Test fun noteChoosesFirstVisibleCandidateInPriorityOrder() {
        val point = MarkGeometry.noteAnchor(bounds, screen, gap = 50) { _, _ -> true }
        assertEquals(ScreenPoint(bounds.left, bounds.top - 50), point)
    }

    @Test fun noteFallsBackBelowControlWhenTopIsOffScreen() {
        val corner = Box(0, 0, 200, 200)
        val point = MarkGeometry.noteAnchor(corner, screen, gap = 100) { x, y ->
            x == corner.left && y == corner.bottom + 100 / 4
        }
        assertEquals(ScreenPoint(corner.left, corner.bottom + 25), point)
    }

    @Test fun noteReturnsNullWhenNothingIsVisible() {
        assertNull(MarkGeometry.noteAnchor(bounds, screen, gap = 50) { _, _ -> false })
    }

    @Test fun candidateAtExactScreenEdgeInsideIsChosen() {
        val edge = Box(0, 100, 200, 300)
        val point = MarkGeometry.arrowApproach(edge, screen, pad = 100) { x, y ->
            x == edge.centerX && y == 0
        }
        // Box.contains includes the top edge: y = 0 is inside the screen.
        assertEquals(ScreenPoint(edge.centerX, 0), point)
    }

    @Test fun arrowCandidateAtExactBottomEdgeIsOutsideAndSkipped() {
        // bounds.bottom + pad lands exactly on screen.bottom, which Box.contains excludes.
        val bottomEdge = Box(0, 1700, 200, 1900)
        val point = MarkGeometry.arrowApproach(bottomEdge, screen, pad = 100) { x, y ->
            x == bottomEdge.centerX && y == screen.bottom
        }
        assertNull(point)
    }

    @Test fun noteAnchorAtScreenTopEdgeInsideIsChosen() {
        val edge = Box(0, 50, 200, 150)
        val point = MarkGeometry.noteAnchor(edge, screen, gap = 50) { x, y ->
            x == 0 && y == 0
        }
        assertEquals(ScreenPoint(0, 0), point)
        assertNull(MarkGeometry.noteAnchor(edge, screen, gap = 51) { x, y ->
            x == 0 && y == -1
        })
    }

    @Test fun emptyOrDegenerateBoundsNeverThrowAndReturnNull() {
        assertNull(MarkGeometry.arrowApproach(Box(10, 10, 10, 10), screen, pad = 100) { _, _ -> true })
        assertNull(MarkGeometry.noteAnchor(Box(10, 10, 5, 5), screen, gap = 50) { _, _ -> true })
        assertNull(MarkGeometry.arrowApproach(bounds, Box(10, 10, 5, 5), pad = 100) { _, _ -> true })
    }
}
