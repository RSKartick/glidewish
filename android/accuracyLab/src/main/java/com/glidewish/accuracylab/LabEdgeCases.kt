package com.glidewish.accuracylab

import com.glidewish.app.access.Box
import com.glidewish.app.access.LabelMatch
import com.glidewish.app.access.UiGeometry
import com.glidewish.app.util.Coordinates

/** Fixed inputs and independent expectations for the shared targeting helpers. */
internal object LabEdgeCases {
    private const val REFUSED = "refused"
    data class Case(val name: String, val expected: String, val observe: () -> String)

    fun report(): String {
        val cases = scenarioCases() + labelCases() + geometryCases() + scrollCases() + catalogCases() +
            LabWorkflowCases.cases()
        var passed = 0
        var safeRefusals = 0
        val lines = cases.map { case ->
            val actual = try {
                case.observe()
            } catch (failure: Exception) {
                "exception ${failure.javaClass.simpleName}"
            }
            val matches = actual == case.expected
            if (matches) {
                passed++
                if (actual == REFUSED) safeRefusals++
            }
            val status = if (matches) "PASS" else "FAIL"
            "$status ${case.name} | expected=${case.expected} actual=$actual"
        }
        val failed = cases.size - passed
        return "edge checks=${cases.size} passed=$passed failed=$failed safe_refusals=$safeRefusals\n" +
            lines.joinToString("\n", postfix = "\n")
    }

    private fun scenarioCases() = listOf(
        Case("launcher opens the scenario menu", "true") { (LabScenario.fromLaunch(null) == null).toString() },
        Case("unknown scenario opens the menu", "true") { (LabScenario.fromLaunch("unknown") == null).toString() },
        Case("every menu choice opens its matching fixture", "true") {
            LabScenario.entries.all { LabScenario.fromLaunch(it.id) == it }.toString()
        },
        Case("legacy launch flags retain their fixtures", "drawing,permission,benchmark") {
            listOf(
                LabScenario.fromLaunch(null, canvas = true),
                LabScenario.fromLaunch(null, requestCamera = true),
                LabScenario.fromLaunch(null, benchmark = true),
            ).joinToString(",") { it?.id.orEmpty() }
        },
        Case("explicit manual gestures stay manual", "gestures") {
            LabScenario.fromLaunch("gestures", benchmark = true)?.id.orEmpty()
        },
    )

    private fun labelCases() = listOf(
        label("label exact beats prefix", "Send", "1", "Send message", "Send"),
        label("label duplicate exact matches", "Details", REFUSED, "Details", "Details"),
        label("label accents and case", "CAFE MAP", "1", "Cafe Map Pro", "Café Map"),
        label("label full width", "fullwidth", "0", "Ｆｕｌｌｗｉｄｔｈ", "Fullwidth help"),
        label("label short Latin query", "in", REFUSED, "Sign in", "Invite"),
        label("label blank query", "  ", REFUSED, "Settings"),
        label("label Hindi spelling stays distinct", "कील", REFUSED, "कल"),
        label("label short Han substring", "设置", "0", "系统设置", "系统查询"),
        label("label exact Han beats substring", "设置", "1", "系统设置", "设置"),
        label("label kana ignores internal separator", "メモ", "0", "新メ・モ帳", "新メニュー"),
        label("label short Hangul substring", "설정", "0", "기기설정", "즐겨찾기"),
    )

    private fun label(name: String, query: String, expected: String, vararg labels: String) =
        Case(name, expected) {
            val scores = labels.map { LabelMatch.score(it, query) }
            val best = scores.max()
            scores.indices.singleOrNull { best > 0 && scores[it] == best }?.toString() ?: REFUSED
        }

    private fun geometryCases(): List<Case> {
        val screen = Box(0, 0, 1000, 1600)
        val target = Box(80, 80, 300, 280)
        val cover = Box(154, 80, 228, 280)
        val left = Box(100, 100, 180, 180)
        val right = Box(200, 100, 280, 180)
        return listOf(
            Case("coordinate lower bound", "0") { Coordinates.toPx(-10f, 1000).toString() },
            Case("coordinate upper bound", "999") { Coordinates.toPx(1010f, 1000).toString() },
            Case("coordinate one pixel", "0") { Coordinates.toPx(1000f, 1).toString() },
            Case("coordinate zero-size axis", "0") { Coordinates.toPx(500f, 0).toString() },
            Case("tap clips partially off-screen target", "50,1580") {
                point(UiGeometry.tapPoint(Box(-30, 1560, 100, 1650), screen))
            },
            Case("tap excludes right screen boundary", REFUSED) {
                point(UiGeometry.tapPoint(Box(1000, 0, 1040, 30), screen))
            },
            Case("tap reaches final screen pixel", "999,1599") {
                point(UiGeometry.tapPoint(Box(999, 1599, 1000, 1600), screen))
            },
            Case("tap avoids a central obstruction", "clear point") {
                val tap = UiGeometry.tapPoint(target, screen, obstacles = listOf(cover))
                if (tap != null && target.contains(tap.first, tap.second) && screen.contains(tap.first, tap.second) &&
                    !cover.contains(tap.first, tap.second)) "clear point" else point(tap)
            },
            Case("tap refuses a fully covered target", REFUSED) {
                point(UiGeometry.tapPoint(target, screen, obstacles = listOf(target)))
            },
            Case("tap preserves an unobstructed raw point", "110,130") {
                point(UiGeometry.tapPoint(target, screen, 110, 130, preferCenter = false))
            },
            Case("tap refuses a raw point inside an obstruction", REFUSED) {
                point(UiGeometry.tapPoint(target, screen, 190, 130, preferCenter = false, obstacles = listOf(cover)))
            },
            Case("nearest tap in a gap is ambiguous", REFUSED) {
                UiGeometry.nearestCompactControl(189, 140, listOf(left, right), screen, 24f)?.toString() ?: REFUSED
            },
            Case("nearest tap inside two overlapping controls is ambiguous", REFUSED) {
                val overlap = Box(140, 100, 220, 180)
                UiGeometry.nearestCompactControl(160, 140, listOf(left, overlap), screen, 24f)?.toString() ?: REFUSED
            },
        )
    }

    private fun point(value: Pair<Int, Int>?): String =
        value?.let { "${it.first},${it.second}" } ?: REFUSED

    private fun scrollCases(): List<Case> {
        val screen = Box(0, 0, 1000, 1600)
        val landscape = Box(0, 0, 1600, 1000)
        val carousel = Box(200, 400, 1400, 690)
        return listOf(
            Case("scroll up ends above its start", "true") {
                UiGeometry.scrollSegment("UP", screen)?.let { it.x1 == it.x2 && it.y2 < it.y1 }.toString()
            },
            Case("scroll down stays above the keyboard", "true") {
                UiGeometry.scrollSegment("DOWN", screen, imeTop = 900)?.let {
                    it.x1 == it.x2 && it.y2 > it.y1 && it.y2 < 900
                }.toString()
            },
            Case("scroll right stays in a landscape carousel", "true") {
                UiGeometry.scrollSegment("RIGHT", landscape, carousel)?.let {
                    it.x2 > it.x1 && it.y2 == it.y1 &&
                        carousel.contains(it.x1, it.y1) && carousel.contains(it.x2, it.y2)
                }.toString()
            },
            Case("scroll left stays in a landscape carousel", "true") {
                UiGeometry.scrollSegment("LEFT", landscape, carousel)?.let {
                    it.x2 < it.x1 && it.y2 == it.y1 &&
                        carousel.contains(it.x1, it.y1) && carousel.contains(it.x2, it.y2)
                }.toString()
            },
            Case("scroll refuses a container behind the keyboard", REFUSED) {
                UiGeometry.scrollSegment("UP", screen, Box(0, 1100, 1000, 1500), imeTop = 900)
                    ?.toString() ?: REFUSED
            },
            Case("scroll refuses an invalid direction", REFUSED) {
                UiGeometry.scrollSegment("DIAGONAL", screen)?.toString() ?: REFUSED
            },
        )
    }

    private fun catalogCases() = listOf(
        Case("catalog empty query", "0") { LabCatalog().search(" ").size.toString() },
        Case("catalog no matching apps", "0") { LabCatalog().search("missing app").size.toString() },
        Case("catalog duplicate titles and near match", "orbit-north,orbit-south,orbit-lite") {
            LabCatalog().search("  ORBIT NOTES ").joinToString(",") { it.id }
        },
        Case("catalog short Han query", "system-settings") {
            LabCatalog().search("设置").joinToString(",") { it.id }
        },
        Case("catalog search leaves entries uninstalled", "false") {
            val catalog = LabCatalog()
            catalog.isInstalled(catalog.search("Orbit Notes").first()).toString()
        },
        Case("catalog install is once per listing", "true,false,false") {
            val catalog = LabCatalog()
            val (north, south) = catalog.search("Orbit Notes")
            "${catalog.install(north)},${catalog.install(north)},${catalog.isInstalled(south)}"
        },
    )
}
