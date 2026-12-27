package com.glidewish.app.access

import com.glidewish.app.util.Coordinates
import org.junit.Assert.*
import org.junit.Test

class ControlAccuracyTest {
    @Test fun partiallyCoveredButtonUsesClearInteriorOnly() {
        val button = Box(0, 0, 240, 120)
        val cover = Box(60, 0, 240, 120)
        val p = requireNotNull(UiGeometry.tapPoint(button, screen, obstacles = listOf(cover)))
        assertTrue(p.first in 25..35 && p.second in 25..95)
        assertNull(UiGeometry.tapPoint(button, screen, obstacles = listOf(Box(2, 0, 240, 120))))
        assertNull(UiGeometry.tapPoint(button, screen, 120, 60, false, listOf(cover)))
    }

    private val screen = Box(0, 0, 1080, 2408)

    @Test fun nestedCarouselAndFeedUseDifferentAxes() {
        val feed = Box(0, 130, 1080, 2240)
        val carousel = Box(0, 320, 1080, 610)
        val views = listOf(feed, carousel, Box(-1000, 0, 5, 2400))
        assertEquals(feed, UiGeometry.pickScrollContainer(views, "UP", screen))
        assertEquals(carousel, UiGeometry.pickScrollContainer(views, "LEFT", screen))
        assertNull(UiGeometry.pickScrollContainer(views, "SIDEWAYS", screen))
    }

    @Test fun variedLayoutsKeepTapsAndStrokesInsideBounds() {
        val random = kotlin.random.Random(2026)
        repeat(10000) {
            val w = random.nextInt(480, 2161)
            val h = random.nextInt(720, 3201)
            val viewport = Box(0, 0, w, h)
            val x = random.nextInt(0, w - 192)
            val y = random.nextInt(0, h - 96)
            val button = Box(x, y, x + 96, y + 96)
            val neighbor = Box(x + 96, y, x + 192, y + 96)
            val point = requireNotNull(UiGeometry.tapPoint(button, viewport, obstacles = listOf(neighbor)))
            assertTrue(button.contains(point.first, point.second))
            val keyboard = random.nextInt(h / 2, h)
            val path = requireNotNull(UiGeometry.scrollSegment(
                listOf("UP", "DOWN", "LEFT", "RIGHT")[it % 4], viewport, imeTop = keyboard
            ))
            assertTrue(viewport.contains(path.x1, path.y1) && viewport.contains(path.x2, path.y2))
            assertTrue(maxOf(path.y1, path.y2) < keyboard)
        }
    }

    @Test fun adjacentButtons() {
        val buttons = listOf(Box(10, 50, 110, 140), Box(120, 50, 220, 140))
        assertNull(UiGeometry.nearestCompactControl(115, 80, buttons, screen, 18f))
        assertEquals(buttons[0], UiGeometry.nearestCompactControl(7, 80, buttons, screen, 18f))
        assertNull(UiGeometry.nearestCompactControl(7, 20, buttons, screen, 18f))
        assertEquals(buttons[1], UiGeometry.nearestCompactControl(121, 80, buttons, screen, 18f))
    }

    @Test fun overlapCannotRedirectTap() {
        val button = Box(100, 100, 280, 200)
        val neighbor = Box(165, 60, 360, 220)
        val point = requireNotNull(UiGeometry.tapPoint(button, screen, obstacles = listOf(neighbor)))
        assertTrue(button.contains(point.first, point.second))
        assertFalse(neighbor.contains(point.first, point.second))
        assertNull(UiGeometry.tapPoint(button, screen, obstacles = listOf(button)))
        assertNull(UiGeometry.tapPoint(Box(-50, 0, -5, 80), screen))
    }

    @Test fun preservesRawPositionInsideLargeContent() {
        assertEquals(123 to 501, UiGeometry.tapPoint(screen, screen, 123, 501, preferCenter = false))
        assertEquals(3, Coordinates.toPx(2.5f, 1080))
    }

    @Test fun scrollStaysAboveTheKeyboardAndInsideContent() {
        val list = Box(75, 240, 1020, 2200)
        for (dir in listOf("UP", "DOWN", "LEFT", "RIGHT")) {
            val s = requireNotNull(UiGeometry.scrollSegment(dir, screen, list, imeTop = 1240))
            assertTrue(list.contains(s.x1, s.y1) && list.contains(s.x2, s.y2))
            assertTrue(maxOf(s.y1, s.y2) < 1240)
            assertEquals(dir == "UP", s.y2 < s.y1)
            assertEquals(dir == "LEFT", s.x2 < s.x1)
        }
        assertNull(UiGeometry.scrollSegment("UP", screen, Box(0, 1400, 1080, 2200), imeTop = 1200))
    }

    @Test fun exactAndNonLatinLabelsStayDistinct() {
        assertTrue(LabelMatch.score("Send", "send") > LabelMatch.score("Send message", "send"))
        assertEquals(0, LabelMatch.score("Invite", "in"))
        assertEquals(0, LabelMatch.score("Send to all", "Send to Alex"))
        assertEquals(0, LabelMatch.score("Pay", "Pay later"))
        assertEquals(0, LabelMatch.score("保存 2", "删除 2"))
        assertTrue(LabelMatch.score("खोजें", "खोजें") > 0)
    }
}
