package com.glidewish.accuracylab

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.glidewish.app.access.Box
import com.glidewish.app.access.LabelMatch
import com.glidewish.app.access.UiGeometry
import com.glidewish.app.util.Coordinates
import kotlin.random.Random

/** Test inputs and results stay inside the fixture's activity. */
class LabActivity : Activity() {
    private val names = listOf("Blue", "Blue Jay", "Berry", "Blueberry", "Mint", "Pine", "Rose", "Rose Gold")
    private val scores = linkedMapOf<String, Counts>()
    private val hits = mutableListOf<String>()
    private lateinit var board: FrameLayout
    private lateinit var status: TextView
    private lateinit var list: ScrollView
    private lateinit var buttons: List<Button>
    private val rng = Random(8675309)
    private var running = false
    private var sequence = 0

    private class Counts {
        var correct = 0
        var wrong = 0
        var missed = 0
        var refused = 0
        override fun toString() = "correct=$correct wrong=$wrong missed=$missed refused=$refused"
    }

    private fun record(name: String, wanted: String, sent: Boolean) {
        val count = scores.getOrPut(name) { Counts() }
        when {
            !sent -> count.refused++
            hits.isEmpty() -> count.missed++
            hits.size == 1 && hits.single() == wanted -> count.correct++
            else -> count.wrong++
        }
    }

    private fun hit(id: String) {
        hits.add(id)
        if (!running) {
            status.text = "Input ${++sequence} · $id"
            filesDir.resolve("manual.txt").appendText("$sequence $id\n")
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        filesDir.resolve("manual.txt").appendText("Activity created at ${SystemClock.elapsedRealtime()} ms\n")
        status = TextView(this).apply {
            textSize = 18f
            setPadding(32, 12, 32, 12)
            text = "Target Lab · ready"
        }
        if (intent.getBooleanExtra("canvas", false)) {
            showDrawingFixture()
            return
        }
        if (intent.getBooleanExtra("requestCamera", false)) {
            setContentView(status)
            status.text = "Runtime permission fixture"
            status.post { requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA_REQUEST) }
            return
        }
        board = FrameLayout(this)
        buttons = names.map { name ->
            Button(this).apply {
                text = name
                isSoundEffectsEnabled = false
                isHapticFeedbackEnabled = false
                isAllCaps = false
                textSize = 13f
                setPadding(0, 0, 0, 0)
                setOnClickListener { hit("tap $name") }
                setOnLongClickListener { hit("hold $name"); true }
                board.addView(this, FrameLayout.LayoutParams(1, 1))
            }
        }
        list = ScrollView(this).apply {
            addView(LinearLayout(this@LabActivity).apply {
                orientation = LinearLayout.VERTICAL
                repeat(60) { i ->
                    addView(TextView(context).apply {
                        text = "Sample row ${i + 1}"
                        textSize = 18f
                        setPadding(40, 24, 24, 24)
                    })
                }
            })
        }
        var lastDirection = 0
        list.setOnScrollChangeListener { _, _, y, _, oldY ->
            val direction = y.compareTo(oldY)
            if (!running && direction != 0 && direction != lastDirection) {
                hit(if (direction > 0) "later rows" else "earlier rows")
                lastDirection = direction
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(status)
            addView(board, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        board.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> arrange() }
        board.post {
            arrange()
            if (intent.getBooleanExtra("benchmark", false) && state == null) {
                running = true
                filesDir.resolve("results.txt").writeText("running")
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                status.text = "Testing local controls…"
                board.postDelayed({ trial(0) }, 350)
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode != CAMERA_REQUEST) return
        val outcome = when (results.firstOrNull()) {
            PackageManager.PERMISSION_GRANTED -> "camera granted"
            PackageManager.PERMISSION_DENIED -> "camera denied"
            else -> "camera request cancelled"
        }
        hit(outcome)
    }

    private fun showDrawingFixture() {
        val canvas = object : View(this) {
            private val lines = Path()
            private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(20, 80, 130)
                strokeWidth = 6f
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }

            init {
                contentDescription = "Drawing canvas"
                setBackgroundColor(Color.WHITE)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            }

            override fun onDraw(canvas: Canvas) {
                canvas.drawPath(lines, ink)
            }

            override fun performClick(): Boolean = super.performClick()

            override fun onTouchEvent(event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> lines.moveTo(event.x, event.y)
                    MotionEvent.ACTION_MOVE -> {
                        for (index in 0 until event.historySize)
                            lines.lineTo(event.getHistoricalX(index), event.getHistoricalY(index))
                        lines.lineTo(event.x, event.y)
                    }
                    MotionEvent.ACTION_UP -> {
                        lines.lineTo(event.x, event.y)
                        performClick()
                        hit("stroke")
                    }
                    MotionEvent.ACTION_CANCEL -> hit("interrupted stroke")
                }
                invalidate()
                return true
            }
        }
        val touchOnly = object : Button(this) {
            override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean =
                if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) false
                else super.performAccessibilityAction(action, arguments)
        }.apply {
            text = "Touch test"
            setOnClickListener { hit("touch test") }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(status)
            addView(touchOnly)
            addView(canvas, LinearLayout.LayoutParams(-1, 0, 1f))
        })
    }

    private fun arrange() {
        val w = board.width / 2
        val h = board.height / 4
        buttons.forEachIndexed { i, b ->
            val x = (i % 2) * w
            val y = (i / 2) * h
            b.layoutParams = FrameLayout.LayoutParams(w - 4, h - 4).apply {
                leftMargin = x + 2
                topMargin = y + 2
            }
        }
    }

    private fun event(view: View, action: Int, x: Int, y: Int, start: Long, time: Long = SystemClock.uptimeMillis()) {
        val e = MotionEvent.obtain(start, time, action, x.toFloat(), y.toFloat(), 0)
        try { view.dispatchTouchEvent(e) } finally { e.recycle() }
    }

    private fun trial(index: Int) {
        if (!running || isFinishing) return
        if (!hasWindowFocus()) { finishRun("interrupted"); return }
        if (index == 6100) { finishRun("complete"); return }
        if (index % 500 == 0) {
            status.text = "Testing · $index / 6100"
            filesDir.resolve("results.txt").writeText("running $index")
        }
        hits.clear()
        if (index in 6000..6089) {
            val up = index % 2 == 0
            val viewport = Box(0, 0, list.width, list.height)
            val path = UiGeometry.scrollSegment(if (up) "UP" else "DOWN", viewport,
                viewport, density = resources.displayMetrics.density)
            list.scrollTo(0, list.height)
            val before = list.scrollY
            if (path != null) {
                val start = SystemClock.uptimeMillis() - path.durationMs
                event(list, MotionEvent.ACTION_DOWN, path.x1, path.y1, start, start)
                for (i in 1..8) event(list, MotionEvent.ACTION_MOVE, path.x1,
                    path.y1 + (path.y2 - path.y1) * i / 8, start, start + i * path.durationMs / 8)
                event(list, MotionEvent.ACTION_CANCEL, path.x2, path.y2, start)
                if (before != list.scrollY) hits.add(if (list.scrollY > before) "up" else "down")
            }
            record("scroll", if (up) "up" else "down", path != null)
            board.post { trial(index + 1) }
            return
        }

        val hold = index >= 6090
        val byText = !hold && index % 2 == 0
        val kind = if (hold) "hold" else if (byText) "label" else "point"
        val wanted = rng.nextInt(buttons.size)
        val boxes = buttons.map { Box(it.left, it.top, it.right, it.bottom) }
        val area = Box(0, 0, board.width, board.height)
        val target = boxes[wanted]
        val rawX = rng.nextInt(target.left, target.right)
        val rawY = rng.nextInt(target.top, target.bottom)
        val chosen = if (byText) {
            val scores = buttons.map { LabelMatch.score(it.text.toString(), names[wanted].lowercase()) }
            scores.indices.singleOrNull { scores[it] > 0 && scores[it] == scores.max() }?.let { boxes[it] }
        } else {
            val x = Coordinates.toPx(rawX * 1000f / area.width, area.width)
            val y = Coordinates.toPx(rawY * 1000f / area.height, area.height)
            boxes.singleOrNull { it.contains(x, y) }
        }
        val point = chosen?.let { UiGeometry.tapPoint(it, area, obstacles = boxes - it) }
        fun next() {
            record(kind, (if (hold) "hold " else "tap ") + names[wanted], point != null)
            trial(index + 1)
        }
        if (point == null) { board.post { next() }; return }
        val start = SystemClock.uptimeMillis()
        event(board, MotionEvent.ACTION_DOWN, point.first, point.second, start)
        fun release() {
            event(board, MotionEvent.ACTION_UP, point.first, point.second, start)
            board.post { next() }
        }
        if (hold) board.postDelayed({ release() }, ViewConfiguration.getLongPressTimeout() + 150L)
        else release()
    }

    private fun finishRun(outcome: String) {
        list.scrollTo(0, 0)
        running = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        status.text = "Target Lab · $outcome"
        filesDir.resolve("results.txt").writeText(outcome + "\n" +
            scores.entries.joinToString("\n") { "${it.key} ${it.value}" })
    }

    private companion object {
        const val CAMERA_REQUEST = 7
    }
}
