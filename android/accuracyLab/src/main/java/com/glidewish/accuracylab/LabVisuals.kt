package com.glidewish.accuracylab

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View

internal enum class LabSkin(val accent: Int, val tint: Int, val canvas: Int, val icon: LabIcon) {
    HOME(0xff3146a6.toInt(), 0xffe9edff.toInt(), 0xfff2f4fb.toInt(), LabIcon.GRID),
    CHAT(0xff17664c.toInt(), 0xffdeefe5.toInt(), 0xffedf4f0.toInt(), LabIcon.CHAT),
    MAIL(0xff4743a6.toInt(), 0xffeeebff.toInt(), 0xfff6f4fb.toInt(), LabIcon.MAIL),
    SHOP(0xff943b21.toInt(), 0xffffe9df.toInt(), 0xfffff5ec.toInt(), LabIcon.BAG),
    STORE(0xff1458a0.toInt(), 0xffe0efff.toInt(), 0xfff1f7fd.toInt(), LabIcon.GRID),
    FILES(0xff285da1.toInt(), 0xffdfeeff.toInt(), 0xffeef4fb.toInt(), LabIcon.FOLDER),
}

internal enum class LabIcon { GRID, CHAT, MAIL, BAG, FOLDER, SEARCH, DOCUMENT, CHEVRON }

internal object LabVisuals {
    val ink = 0xff151e31.toInt()
    val secondary = 0xff4e5d70.toInt()
    val border = 0xffdde4ee.toInt()
    val heading = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun dp(context: Context, value: Int): Int =
        (context.resources.displayMetrics.density * value + 0.5f).toInt()

    fun surface(context: Context, color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(context, radius).toFloat()
        stroke?.let { setStroke(dp(context, 1), it) }
    }

    fun pressable(context: Context, color: Int, radius: Int, stroke: Int? = null) = RippleDrawable(
        ColorStateList.valueOf(0x24000000),
        surface(context, color, radius, stroke),
        null,
    )

    fun icon(context: Context, icon: LabIcon, ink: Int, fill: Int? = null) = object : View(context) {
        private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            style = Paint.Style.STROKE
            strokeWidth = 1.65f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            fill?.let { background = surface(context, it, 12) }
        }

        override fun onDraw(canvas: Canvas) {
            val size = minOf(width, height, dp(context, 24)).toFloat()
            canvas.save()
            canvas.translate((width - size) / 2f, (height - size) / 2f)
            canvas.scale(size / 24, size / 24)
            path.rewind()
            when (icon) {
                LabIcon.GRID -> {
                    for (x in listOf(4f, 13f)) for (y in listOf(4f, 13f)) {
                        canvas.drawRoundRect(x, y, x + 7, y + 7, 1.5f, 1.5f, brush)
                    }
                }
                LabIcon.CHAT -> {
                    path.moveTo(5f, 18f); path.lineTo(3f, 21f); path.lineTo(3f, 8f)
                    path.quadTo(3f, 4f, 7f, 4f); path.lineTo(17f, 4f)
                    path.quadTo(21f, 4f, 21f, 8f); path.lineTo(21f, 14f)
                    path.quadTo(21f, 18f, 17f, 18f); path.close()
                    canvas.drawLine(7f, 9f, 17f, 9f, brush)
                    canvas.drawLine(7f, 13f, 13f, 13f, brush)
                }
                LabIcon.MAIL -> {
                    canvas.drawRoundRect(3f, 5f, 21f, 19f, 2f, 2f, brush)
                    path.moveTo(4f, 7f); path.lineTo(12f, 13f); path.lineTo(20f, 7f)
                }
                LabIcon.BAG -> {
                    canvas.drawRoundRect(4f, 8f, 20f, 21f, 2f, 2f, brush)
                    canvas.drawArc(8f, 3f, 16f, 12f, 180f, 180f, false, brush)
                }
                LabIcon.FOLDER -> {
                    path.moveTo(3f, 18f); path.lineTo(3f, 5f); path.lineTo(10f, 5f)
                    path.lineTo(12f, 8f); path.lineTo(21f, 8f); path.lineTo(21f, 18f); path.close()
                }
                LabIcon.SEARCH -> {
                    canvas.drawCircle(10f, 10f, 5.5f, brush)
                    canvas.drawLine(14f, 14f, 20f, 20f, brush)
                }
                LabIcon.DOCUMENT -> {
                    path.moveTo(6f, 3f); path.lineTo(14f, 3f); path.lineTo(19f, 8f)
                    path.lineTo(19f, 21f); path.lineTo(6f, 21f); path.close()
                    canvas.drawLine(9f, 12f, 16f, 12f, brush)
                    canvas.drawLine(9f, 16f, 16f, 16f, brush)
                }
                LabIcon.CHEVRON -> {
                    path.moveTo(9f, 6f); path.lineTo(15f, 12f); path.lineTo(9f, 18f)
                }
            }
            canvas.drawPath(path, brush)
            canvas.restore()
        }
    }

    // Keep the generated photo sheet intact and select one cell when Android draws the view.
    private var photoAtlas: android.graphics.Bitmap? = null

    fun photo(context: Context, cell: Int, round: Boolean = false) = object : View(context) {
        private val atlas = photoAtlas ?: BitmapFactory.decodeResource(resources, R.drawable.fixture_photo_atlas)
            .also { photoAtlas = it }
        private val brush = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val clip = Path()
        private val src = Rect()
        private val dest = RectF()

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        override fun onDraw(canvas: Canvas) {
            val size = minOf(width, height).toFloat()
            val x = (width - size) / 2
            val y = (height - size) / 2
            val column = cell % 3
            val row = cell / 3
            src.set(atlas.width * column / 3 + 1, atlas.height * row / 3 + 1,
                atlas.width * (column + 1) / 3 - 1, atlas.height * (row + 1) / 3 - 1)
            dest.set(x, y, x + size, y + size)
            clip.rewind()
            val radius = if (round) size / 2 else dp(context, 14).toFloat()
            clip.addRoundRect(dest, radius, radius, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clip)
            canvas.drawBitmap(atlas, src, dest, brush)
            canvas.restore()
        }
    }
}
