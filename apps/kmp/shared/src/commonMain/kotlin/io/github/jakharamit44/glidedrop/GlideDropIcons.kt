package io.github.jakharamit44.glidedrop

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Self-contained SF-style vector icons for GlideDrop (replaces compose-cupertino).
 * Every icon renders on a 24dp viewport with rounded stroke caps/joins and lazy-cached
 * ImageVector backing fields so zero external icon-pack DEX/JAR bloat ships in builds.
 */
object GlideDropIcons {

    private val BlackBrush = SolidColor(Color.Black)
    private const val STROKE_WIDTH = 1.75f

    private inline fun buildVector(
        name: String,
        block: ImageVector.Builder.() -> Unit
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply(block).build()

    private inline fun ImageVector.Builder.stroke(
        lineWidth: Float = STROKE_WIDTH,
        crossinline block: PathBuilder.() -> Unit
    ) {
        path(
            fill = null,
            stroke = BlackBrush,
            strokeLineWidth = lineWidth,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            block()
        }
    }

    private inline fun ImageVector.Builder.fill(
        fillType: PathFillType = PathFillType.NonZero,
        crossinline block: PathBuilder.() -> Unit
    ) {
        path(
            fill = BlackBrush,
            pathFillType = fillType
        ) {
            block()
        }
    }

    private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
        moveTo(cx + r, cy)
        arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, cx - r, cy)
        arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, cx + r, cy)
        close()
    }

    private fun PathBuilder.roundedRect(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radius: Float
    ) {
        val r = radius.coerceAtMost(minOf((right - left) / 2f, (bottom - top) / 2f))
        moveTo(left + r, top)
        lineTo(right - r, top)
        arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, right, top + r)
        lineTo(right, bottom - r)
        arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, right - r, bottom)
        lineTo(left + r, bottom)
        arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, left, bottom - r)
        lineTo(left, top + r)
        arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, left + r, top)
        close()
    }

    private fun PathBuilder.pill(left: Float, top: Float, right: Float, bottom: Float) {
        val r = (bottom - top) / 2f
        roundedRect(left, top, right, bottom, r)
    }

    object Outlined {
        private var _paperplane: ImageVector? = null
        val Paperplane: ImageVector
            get() = _paperplane ?: buildVector("GlideDrop.Outlined.Paperplane") {
                stroke {
                    moveTo(20.5f, 3.5f)
                    lineTo(3.3f, 10.6f)
                    lineTo(10.5f, 13.5f)
                    lineTo(13.4f, 20.7f)
                    close()
                    moveTo(20.5f, 3.5f)
                    lineTo(10.5f, 13.5f)
                }
            }.also { _paperplane = it }

        private var _dotRadiowavesLeftAndRight: ImageVector? = null
        val DotRadiowavesLeftAndRight: ImageVector
            get() = _dotRadiowavesLeftAndRight ?: buildVector("GlideDrop.Outlined.DotRadiowavesLeftAndRight") {
                fill { circle(12f, 12f, 1.5f) }
                stroke {
                    // Inner waves
                    moveTo(14.7f, 8.8f)
                    arcTo(4.2f, 4.2f, 0f, isMoreThanHalf = false, isPositiveArc = true, 14.7f, 15.2f)
                    moveTo(9.3f, 8.8f)
                    arcTo(4.2f, 4.2f, 0f, isMoreThanHalf = false, isPositiveArc = false, 9.3f, 15.2f)
                    // Outer waves
                    moveTo(16.8f, 5.9f)
                    arcTo(7.8f, 7.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 16.8f, 18.1f)
                    moveTo(7.2f, 5.9f)
                    arcTo(7.8f, 7.8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 7.2f, 18.1f)
                }
            }.also { _dotRadiowavesLeftAndRight = it }

        private var _clock: ImageVector? = null
        val Clock: ImageVector
            get() = _clock ?: buildVector("GlideDrop.Outlined.Clock") {
                stroke {
                    circle(12f, 12f, 8.8f)
                    moveTo(12f, 7.3f)
                    lineTo(12f, 12.1f)
                    lineTo(15.4f, 14.0f)
                }
            }.also { _clock = it }

        private var _gearshape: ImageVector? = null
        val Gearshape: ImageVector
            get() = _gearshape ?: buildVector("GlideDrop.Outlined.Gearshape") {
                stroke {
                    gearOutlinePath()
                    circle(12f, 12f, 3.0f)
                }
            }.also { _gearshape = it }

        private var _photo: ImageVector? = null
        val Photo: ImageVector
            get() = _photo ?: buildVector("GlideDrop.Outlined.Photo") {
                stroke {
                    roundedRect(3.0f, 4.5f, 21.0f, 19.5f, 2.5f)
                    circle(8.2f, 9.3f, 1.4f)
                    moveTo(3.6f, 17.5f)
                    lineTo(8.5f, 13.0f)
                    lineTo(12.2f, 16.2f)
                    lineTo(16.0f, 11.7f)
                    lineTo(20.4f, 17.5f)
                }
            }.also { _photo = it }

        private var _playCircle: ImageVector? = null
        val PlayCircle: ImageVector
            get() = _playCircle ?: buildVector("GlideDrop.Outlined.PlayCircle") {
                stroke {
                    circle(12f, 12f, 8.8f)
                    moveTo(10.1f, 8.7f)
                    lineTo(16.1f, 12.0f)
                    lineTo(10.1f, 15.3f)
                    close()
                }
            }.also { _playCircle = it }

        private var _docText: ImageVector? = null
        val DocText: ImageVector
            get() = _docText ?: buildVector("GlideDrop.Outlined.DocText") {
                stroke {
                    moveTo(6.0f, 3.2f)
                    lineTo(14.0f, 3.2f)
                    lineTo(18.2f, 7.4f)
                    lineTo(18.2f, 19.8f)
                    arcTo(1.2f, 1.2f, 0f, isMoreThanHalf = false, isPositiveArc = true, 17.0f, 21.0f)
                    lineTo(6.0f, 21.0f)
                    arcTo(1.2f, 1.2f, 0f, isMoreThanHalf = false, isPositiveArc = true, 4.8f, 19.8f)
                    lineTo(4.8f, 4.4f)
                    arcTo(1.2f, 1.2f, 0f, isMoreThanHalf = false, isPositiveArc = true, 6.0f, 3.2f)
                    close()
                    moveTo(13.8f, 3.4f)
                    lineTo(13.8f, 7.6f)
                    lineTo(18.0f, 7.6f)
                    moveTo(8.2f, 11.5f)
                    lineTo(14.8f, 11.5f)
                    moveTo(8.2f, 14.5f)
                    lineTo(14.8f, 14.5f)
                    moveTo(8.2f, 17.5f)
                    lineTo(12.4f, 17.5f)
                }
            }.also { _docText = it }

        private var _musicNote: ImageVector? = null
        val MusicNote: ImageVector
            get() = _musicNote ?: buildVector("GlideDrop.Outlined.MusicNote") {
                stroke {
                    circle(7.3f, 17.5f, 2.3f)
                    circle(16.3f, 16.0f, 2.3f)
                    moveTo(9.6f, 17.5f)
                    lineTo(9.6f, 6.2f)
                    lineTo(18.6f, 4.4f)
                    lineTo(18.6f, 16.0f)
                    moveTo(9.6f, 9.6f)
                    lineTo(18.6f, 7.8f)
                }
            }.also { _musicNote = it }

        private var _link: ImageVector? = null
        val Link: ImageVector
            get() = _link ?: buildVector("GlideDrop.Outlined.Link") {
                stroke {
                    // Upper-right chain loop
                    moveTo(10.6f, 13.4f)
                    arcTo(4.0f, 4.0f, 0f, isMoreThanHalf = false, isPositiveArc = false, 16.2f, 13.4f)
                    lineTo(18.6f, 11.0f)
                    arcTo(4.0f, 4.0f, 0f, isMoreThanHalf = false, isPositiveArc = false, 13.0f, 5.4f)
                    lineTo(11.3f, 7.1f)
                    // Lower-left chain loop
                    moveTo(13.4f, 10.6f)
                    arcTo(4.0f, 4.0f, 0f, isMoreThanHalf = false, isPositiveArc = false, 7.8f, 10.6f)
                    lineTo(5.4f, 13.0f)
                    arcTo(4.0f, 4.0f, 0f, isMoreThanHalf = false, isPositiveArc = false, 11.0f, 18.6f)
                    lineTo(12.7f, 16.9f)
                }
            }.also { _link = it }

        private var _folder: ImageVector? = null
        val Folder: ImageVector
            get() = _folder ?: buildVector("GlideDrop.Outlined.Folder") {
                stroke {
                    moveTo(3.2f, 6.5f)
                    arcTo(1.8f, 1.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 5.0f, 4.7f)
                    lineTo(9.2f, 4.7f)
                    lineTo(11.3f, 7.0f)
                    lineTo(19.0f, 7.0f)
                    arcTo(1.8f, 1.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 20.8f, 8.8f)
                    lineTo(20.8f, 17.5f)
                    arcTo(1.8f, 1.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 19.0f, 19.3f)
                    lineTo(5.0f, 19.3f)
                    arcTo(1.8f, 1.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 3.2f, 17.5f)
                    close()
                }
            }.also { _folder = it }

        private var _sunMax: ImageVector? = null
        val SunMax: ImageVector
            get() = _sunMax ?: buildVector("GlideDrop.Outlined.SunMax") {
                stroke {
                    circle(12f, 12f, 4.0f)
                    sunRays()
                }
            }.also { _sunMax = it }

        private var _moonStars: ImageVector? = null
        val MoonStars: ImageVector
            get() = _moonStars ?: buildVector("GlideDrop.Outlined.MoonStars") {
                stroke {
                    moveTo(18.6f, 14.6f)
                    arcTo(7.4f, 7.4f, 0f, isMoreThanHalf = true, isPositiveArc = true, 10.6f, 4.4f)
                    arcTo(5.8f, 5.8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 18.6f, 14.6f)
                    close()
                    // Sparkle cross
                    moveTo(17.5f, 4.6f)
                    lineTo(17.5f, 7.8f)
                    moveTo(15.9f, 6.2f)
                    lineTo(19.1f, 6.2f)
                }
            }.also { _moonStars = it }

        private var _arrowClockwise: ImageVector? = null
        val ArrowClockwise: ImageVector
            get() = _arrowClockwise ?: buildVector("GlideDrop.Outlined.ArrowClockwise") {
                stroke {
                    moveTo(19.0f, 9.2f)
                    arcTo(7.5f, 7.5f, 0f, isMoreThanHalf = true, isPositiveArc = false, 18.6f, 15.6f)
                    moveTo(19.3f, 4.8f)
                    lineTo(19.3f, 9.3f)
                    lineTo(14.8f, 9.3f)
                }
            }.also { _arrowClockwise = it }

        private var _xmark: ImageVector? = null
        val Xmark: ImageVector
            get() = _xmark ?: buildVector("GlideDrop.Outlined.Xmark") {
                stroke {
                    moveTo(6.2f, 6.2f)
                    lineTo(17.8f, 17.8f)
                    moveTo(17.8f, 6.2f)
                    lineTo(6.2f, 17.8f)
                }
            }.also { _xmark = it }

        private var _plus: ImageVector? = null
        val Plus: ImageVector
            get() = _plus ?: buildVector("GlideDrop.Outlined.Plus") {
                stroke {
                    moveTo(12f, 5.2f)
                    lineTo(12f, 18.8f)
                    moveTo(5.2f, 12f)
                    lineTo(18.8f, 12f)
                }
            }.also { _plus = it }

        private var _magnifyingGlass: ImageVector? = null
        val MagnifyingGlass: ImageVector
            get() = _magnifyingGlass ?: buildVector("GlideDrop.Outlined.MagnifyingGlass") {
                stroke {
                    circle(10.6f, 10.6f, 6.1f)
                    moveTo(15.1f, 15.1f)
                    lineTo(19.6f, 19.6f)
                }
            }.also { _magnifyingGlass = it }

        private var _arrowUpDoc: ImageVector? = null
        val ArrowUpDoc: ImageVector
            get() = _arrowUpDoc ?: buildVector("GlideDrop.Outlined.ArrowUpDoc") {
                stroke {
                    moveTo(6.0f, 3.2f)
                    lineTo(14.0f, 3.2f)
                    lineTo(18.2f, 7.4f)
                    lineTo(18.2f, 19.8f)
                    arcTo(1.2f, 1.2f, 0f, isMoreThanHalf = false, isPositiveArc = true, 17.0f, 21.0f)
                    lineTo(6.0f, 21.0f)
                    arcTo(1.2f, 1.2f, 0f, isMoreThanHalf = false, isPositiveArc = true, 4.8f, 19.8f)
                    lineTo(4.8f, 4.4f)
                    arcTo(1.2f, 1.2f, 0f, isMoreThanHalf = false, isPositiveArc = true, 6.0f, 3.2f)
                    close()
                    moveTo(13.8f, 3.4f)
                    lineTo(13.8f, 7.6f)
                    lineTo(18.0f, 7.6f)
                    // Up arrow inside document
                    moveTo(11.5f, 17.2f)
                    lineTo(11.5f, 10.8f)
                    moveTo(8.8f, 13.4f)
                    lineTo(11.5f, 10.7f)
                    lineTo(14.2f, 13.4f)
                }
            }.also { _arrowUpDoc = it }

        private var _arrowDownToLine: ImageVector? = null
        val ArrowDownToLine: ImageVector
            get() = _arrowDownToLine ?: buildVector("GlideDrop.Outlined.ArrowDownToLine") {
                stroke {
                    moveTo(12f, 4.2f)
                    lineTo(12f, 15.4f)
                    moveTo(7.4f, 11.0f)
                    lineTo(12f, 15.6f)
                    lineTo(16.6f, 11.0f)
                    moveTo(5.2f, 19.4f)
                    lineTo(18.8f, 19.4f)
                }
            }.also { _arrowDownToLine = it }

        private var _chevronForward: ImageVector? = null
        val ChevronForward: ImageVector
            get() = _chevronForward ?: buildVector("GlideDrop.Outlined.ChevronForward") {
                stroke {
                    moveTo(9.2f, 5.8f)
                    lineTo(15.4f, 12.0f)
                    lineTo(9.2f, 18.2f)
                }
            }.also { _chevronForward = it }

        private var _chevronDown: ImageVector? = null
        val ChevronDown: ImageVector
            get() = _chevronDown ?: buildVector("GlideDrop.Outlined.ChevronDown") {
                stroke {
                    moveTo(5.8f, 9.2f)
                    lineTo(12.0f, 15.4f)
                    lineTo(18.2f, 9.2f)
                }
            }.also { _chevronDown = it }

        private var _chevronUp: ImageVector? = null
        val ChevronUp: ImageVector
            get() = _chevronUp ?: buildVector("GlideDrop.Outlined.ChevronUp") {
                stroke {
                    moveTo(5.8f, 14.8f)
                    lineTo(12.0f, 8.6f)
                    lineTo(18.2f, 14.8f)
                }
            }.also { _chevronUp = it }

        private var _eye: ImageVector? = null
        val Eye: ImageVector
            get() = _eye ?: buildVector("GlideDrop.Outlined.Eye") {
                stroke {
                    moveTo(2.5f, 12.0f)
                    quadTo(12.0f, 4.5f, 21.5f, 12.0f)
                    quadTo(12.0f, 19.5f, 2.5f, 12.0f)
                    close()
                    circle(12f, 12f, 3.0f)
                }
            }.also { _eye = it }

        private var _iphone: ImageVector? = null
        val Iphone: ImageVector
            get() = _iphone ?: buildVector("GlideDrop.Outlined.Iphone") {
                stroke {
                    roundedRect(6.8f, 2.8f, 17.2f, 21.2f, 2.3f)
                    moveTo(10.3f, 5.4f)
                    lineTo(13.7f, 5.4f)
                    moveTo(10.2f, 18.7f)
                    lineTo(13.8f, 18.7f)
                }
            }.also { _iphone = it }

        private var _laptopcomputer: ImageVector? = null
        val Laptopcomputer: ImageVector
            get() = _laptopcomputer ?: buildVector("GlideDrop.Outlined.Laptopcomputer") {
                stroke {
                    roundedRect(4.5f, 5.2f, 19.5f, 15.8f, 1.5f)
                    moveTo(2.4f, 18.4f)
                    lineTo(21.6f, 18.4f)
                }
            }.also { _laptopcomputer = it }

        private var _checkmarkShield: ImageVector? = null
        val CheckmarkShield: ImageVector
            get() = _checkmarkShield ?: buildVector("GlideDrop.Outlined.CheckmarkShield") {
                stroke {
                    shieldPath()
                    moveTo(8.7f, 12.1f)
                    lineTo(11.1f, 14.5f)
                    lineTo(15.6f, 9.5f)
                }
            }.also { _checkmarkShield = it }

        private var _wifi: ImageVector? = null
        val Wifi: ImageVector
            get() = _wifi ?: buildVector("GlideDrop.Outlined.Wifi") {
                stroke {
                    moveTo(3.5f, 9.2f)
                    arcTo(12.0f, 12.0f, 0f, isMoreThanHalf = false, isPositiveArc = true, 20.5f, 9.2f)
                    moveTo(6.3f, 12.4f)
                    arcTo(8.1f, 8.1f, 0f, isMoreThanHalf = false, isPositiveArc = true, 17.7f, 12.4f)
                    moveTo(9.2f, 15.6f)
                    arcTo(4.2f, 4.2f, 0f, isMoreThanHalf = false, isPositiveArc = true, 14.8f, 15.6f)
                }
                fill { circle(12f, 18.6f, 1.35f) }
            }.also { _wifi = it }

        private var _ellipsis: ImageVector? = null
        val Ellipsis: ImageVector
            get() = _ellipsis ?: buildVector("GlideDrop.Outlined.Ellipsis") {
                fill {
                    circle(6.0f, 12f, 1.5f)
                    circle(12.0f, 12f, 1.5f)
                    circle(18.0f, 12f, 1.5f)
                }
            }.also { _ellipsis = it }

        private var _checkmark: ImageVector? = null
        val Checkmark: ImageVector
            get() = _checkmark ?: buildVector("GlideDrop.Outlined.Checkmark") {
                stroke {
                    moveTo(5.2f, 12.6f)
                    lineTo(9.8f, 17.2f)
                    lineTo(18.8f, 7.2f)
                }
            }.also { _checkmark = it }

        private var _docOnDoc: ImageVector? = null
        val DocOnDoc: ImageVector
            get() = _docOnDoc ?: buildVector("GlideDrop.Outlined.DocOnDoc") {
                stroke {
                    roundedRect(8.4f, 6.8f, 18.8f, 20.5f, 1.6f)
                    moveTo(5.4f, 17.0f)
                    lineTo(5.4f, 5.1f)
                    arcTo(1.6f, 1.6f, 0f, isMoreThanHalf = false, isPositiveArc = true, 7.0f, 3.5f)
                    lineTo(15.2f, 3.5f)
                }
            }.also { _docOnDoc = it }

        private var _squareAndArrowUp: ImageVector? = null
        val SquareAndArrowUp: ImageVector
            get() = _squareAndArrowUp ?: buildVector("GlideDrop.Outlined.SquareAndArrowUp") {
                stroke {
                    moveTo(8.5f, 10.2f)
                    lineTo(6.6f, 10.2f)
                    arcTo(1.6f, 1.6f, 0f, isMoreThanHalf = false, isPositiveArc = false, 5.0f, 11.8f)
                    lineTo(5.0f, 18.8f)
                    arcTo(1.6f, 1.6f, 0f, isMoreThanHalf = false, isPositiveArc = false, 6.6f, 20.4f)
                    lineTo(17.4f, 20.4f)
                    arcTo(1.6f, 1.6f, 0f, isMoreThanHalf = false, isPositiveArc = false, 19.0f, 18.8f)
                    lineTo(19.0f, 11.8f)
                    arcTo(1.6f, 1.6f, 0f, isMoreThanHalf = false, isPositiveArc = false, 17.4f, 10.2f)
                    lineTo(15.5f, 10.2f)
                    // Up arrow
                    moveTo(12f, 14.4f)
                    lineTo(12f, 3.8f)
                    moveTo(8.5f, 7.3f)
                    lineTo(12f, 3.8f)
                    lineTo(15.5f, 7.3f)
                }
            }.also { _squareAndArrowUp = it }

        private var _trash: ImageVector? = null
        val Trash: ImageVector
            get() = _trash ?: buildVector("GlideDrop.Outlined.Trash") {
                stroke {
                    moveTo(4.5f, 6.6f)
                    lineTo(19.5f, 6.6f)
                    moveTo(9.4f, 6.6f)
                    lineTo(9.4f, 4.4f)
                    arcTo(0.8f, 0.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 10.2f, 3.6f)
                    lineTo(13.8f, 3.6f)
                    arcTo(0.8f, 0.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 14.6f, 4.4f)
                    lineTo(14.6f, 6.6f)
                    moveTo(6.2f, 6.6f)
                    lineTo(7.1f, 18.8f)
                    arcTo(1.4f, 1.4f, 0f, isMoreThanHalf = false, isPositiveArc = false, 8.5f, 20.2f)
                    lineTo(15.5f, 20.2f)
                    arcTo(1.4f, 1.4f, 0f, isMoreThanHalf = false, isPositiveArc = false, 16.9f, 18.8f)
                    lineTo(17.8f, 6.6f)
                    moveTo(10.2f, 10.2f)
                    lineTo(10.5f, 16.6f)
                    moveTo(13.8f, 10.2f)
                    lineTo(13.5f, 16.6f)
                }
            }.also { _trash = it }

        private var _terminal: ImageVector? = null
        val Terminal: ImageVector
            get() = _terminal ?: buildVector("GlideDrop.Outlined.Terminal") {
                stroke {
                    roundedRect(3.2f, 4.5f, 20.8f, 19.5f, 2.4f)
                    moveTo(7.2f, 9.2f)
                    lineTo(10.4f, 12.0f)
                    lineTo(7.2f, 14.8f)
                    moveTo(12.2f, 14.8f)
                    lineTo(16.6f, 14.8f)
                }
            }.also { _terminal = it }

        private var _exclamationmarkTriangle: ImageVector? = null
        val ExclamationmarkTriangle: ImageVector
            get() = _exclamationmarkTriangle ?: buildVector("GlideDrop.Outlined.ExclamationmarkTriangle") {
                stroke {
                    warningTrianglePath()
                    moveTo(12f, 9.4f)
                    lineTo(12f, 13.8f)
                }
                fill { circle(12f, 16.7f, 1.0f) }
            }.also { _exclamationmarkTriangle = it }

        private var _qrCode: ImageVector? = null
        val QrCode: ImageVector
            get() = _qrCode ?: buildVector("GlideDrop.Outlined.QrCode") {
                stroke {
                    roundedRect(3.6f, 3.6f, 9.6f, 9.6f, 1.2f)
                    roundedRect(14.4f, 3.6f, 20.4f, 9.6f, 1.2f)
                    roundedRect(3.6f, 14.4f, 9.6f, 20.4f, 1.2f)
                    moveTo(14.6f, 14.6f)
                    lineTo(17.2f, 14.6f)
                    moveTo(20.2f, 14.6f)
                    lineTo(20.2f, 17.2f)
                    moveTo(14.6f, 17.6f)
                    lineTo(14.6f, 20.2f)
                    moveTo(17.4f, 20.2f)
                    lineTo(20.2f, 20.2f)
                    lineTo(20.2f, 19.6f)
                }
                fill {
                    roundedRect(5.7f, 5.7f, 7.5f, 7.5f, 0.3f)
                    roundedRect(16.5f, 5.7f, 18.3f, 7.5f, 0.3f)
                    roundedRect(5.7f, 16.5f, 7.5f, 18.3f, 0.3f)
                }
            }.also { _qrCode = it }

        private var _qrScan: ImageVector? = null
        val QrScan: ImageVector
            get() = _qrScan ?: buildVector("GlideDrop.Outlined.QrScan") {
                stroke {
                    // Top-left corner
                    moveTo(4.0f, 8.2f)
                    lineTo(4.0f, 5.4f)
                    arcTo(1.4f, 1.4f, 0f, isMoreThanHalf = false, isPositiveArc = true, 5.4f, 4.0f)
                    lineTo(8.2f, 4.0f)
                    // Top-right corner
                    moveTo(15.8f, 4.0f)
                    lineTo(18.6f, 4.0f)
                    arcTo(1.4f, 1.4f, 0f, isMoreThanHalf = false, isPositiveArc = true, 20.0f, 5.4f)
                    lineTo(20.0f, 8.2f)
                    // Bottom-right corner
                    moveTo(20.0f, 15.8f)
                    lineTo(20.0f, 18.6f)
                    arcTo(1.4f, 1.4f, 0f, isMoreThanHalf = false, isPositiveArc = true, 18.6f, 20.0f)
                    lineTo(15.8f, 20.0f)
                    // Bottom-left corner
                    moveTo(8.2f, 20.0f)
                    lineTo(5.4f, 20.0f)
                    arcTo(1.4f, 1.4f, 0f, isMoreThanHalf = false, isPositiveArc = true, 4.0f, 18.6f)
                    lineTo(4.0f, 15.8f)
                    // Scan beam
                    moveTo(6.2f, 12.0f)
                    lineTo(17.8f, 12.0f)
                }
            }.also { _qrScan = it }

        private var _folderPlus: ImageVector? = null
        val FolderPlus: ImageVector
            get() = _folderPlus ?: buildVector("GlideDrop.Outlined.FolderPlus") {
                stroke {
                    moveTo(3.2f, 6.5f)
                    arcTo(1.8f, 1.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 5.0f, 4.7f)
                    lineTo(9.2f, 4.7f)
                    lineTo(11.3f, 7.0f)
                    lineTo(19.0f, 7.0f)
                    arcTo(1.8f, 1.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 20.8f, 8.8f)
                    lineTo(20.8f, 17.5f)
                    arcTo(1.8f, 1.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 19.0f, 19.3f)
                    lineTo(5.0f, 19.3f)
                    arcTo(1.8f, 1.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 3.2f, 17.5f)
                    close()
                    moveTo(12.0f, 10.6f)
                    lineTo(12.0f, 15.8f)
                    moveTo(9.4f, 13.2f)
                    lineTo(14.6f, 13.2f)
                }
            }.also { _folderPlus = it }

        private var _gridView: ImageVector? = null
        val GridView: ImageVector
            get() = _gridView ?: buildVector("GlideDrop.Outlined.GridView") {
                stroke {
                    roundedRect(3.8f, 3.8f, 10.6f, 10.6f, 1.8f)
                    roundedRect(13.4f, 3.8f, 20.2f, 10.6f, 1.8f)
                    roundedRect(3.8f, 13.4f, 10.6f, 20.2f, 1.8f)
                    roundedRect(13.4f, 13.4f, 20.2f, 20.2f, 1.8f)
                }
            }.also { _gridView = it }

        private var _listView: ImageVector? = null
        val ListView: ImageVector
            get() = _listView ?: buildVector("GlideDrop.Outlined.ListView") {
                stroke {
                    moveTo(8.4f, 6.8f); lineTo(20.0f, 6.8f)
                    moveTo(8.4f, 12.0f); lineTo(20.0f, 12.0f)
                    moveTo(8.4f, 17.2f); lineTo(20.0f, 17.2f)
                }
                fill {
                    circle(4.8f, 6.8f, 1.2f)
                    circle(4.8f, 12.0f, 1.2f)
                    circle(4.8f, 17.2f, 1.2f)
                }
            }.also { _listView = it }

        private var _drive: ImageVector? = null
        val Drive: ImageVector
            get() = _drive ?: buildVector("GlideDrop.Outlined.Drive") {
                stroke {
                    roundedRect(3.2f, 5.4f, 20.8f, 18.6f, 2.4f)
                    moveTo(3.4f, 13.4f); lineTo(20.6f, 13.4f)
                    moveTo(7.0f, 16.0f); lineTo(11.4f, 16.0f)
                }
                fill { circle(17.2f, 16.0f, 1.2f) }
            }.also { _drive = it }

        private var _sort: ImageVector? = null
        val Sort: ImageVector
            get() = _sort ?: buildVector("GlideDrop.Outlined.Sort") {
                stroke {
                    moveTo(7.8f, 5.0f); lineTo(7.8f, 18.8f)
                    moveTo(4.6f, 8.2f); lineTo(7.8f, 5.0f); lineTo(11.0f, 8.2f)
                    moveTo(16.2f, 19.0f); lineTo(16.2f, 5.2f)
                    moveTo(13.0f, 15.8f); lineTo(16.2f, 19.0f); lineTo(19.4f, 15.8f)
                }
            }.also { _sort = it }

        private var _pencil: ImageVector? = null
        val Pencil: ImageVector
            get() = _pencil ?: buildVector("GlideDrop.Outlined.Pencil") {
                stroke {
                    moveTo(4.4f, 19.6f)
                    lineTo(5.6f, 14.8f)
                    lineTo(15.8f, 4.6f)
                    arcTo(1.7f, 1.7f, 0f, isMoreThanHalf = false, isPositiveArc = true, 18.2f, 4.6f)
                    lineTo(19.4f, 5.8f)
                    arcTo(1.7f, 1.7f, 0f, isMoreThanHalf = false, isPositiveArc = true, 19.4f, 8.2f)
                    lineTo(9.2f, 18.4f)
                    close()
                    moveTo(13.8f, 6.6f)
                    lineTo(17.4f, 10.2f)
                }
            }.also { _pencil = it }

        private var _infoCircle: ImageVector? = null
        val InfoCircle: ImageVector
            get() = _infoCircle ?: buildVector("GlideDrop.Outlined.InfoCircle") {
                stroke {
                    circle(12f, 12f, 8.8f)
                    moveTo(12f, 11.2f); lineTo(12f, 16.4f)
                }
                fill { circle(12f, 7.9f, 1.15f) }
            }.also { _infoCircle = it }

        private var _chevronBackward: ImageVector? = null
        val ChevronBackward: ImageVector
            get() = _chevronBackward ?: buildVector("GlideDrop.Outlined.ChevronBackward") {
                stroke {
                    moveTo(14.8f, 5.8f)
                    lineTo(8.6f, 12.0f)
                    lineTo(14.8f, 18.2f)
                }
            }.also { _chevronBackward = it }

        private var _arrowUp: ImageVector? = null
        val ArrowUp: ImageVector
            get() = _arrowUp ?: buildVector("GlideDrop.Outlined.ArrowUp") {
                stroke {
                    moveTo(12f, 19.0f); lineTo(12f, 5.2f)
                    moveTo(6.6f, 10.6f); lineTo(12f, 5.2f); lineTo(17.4f, 10.6f)
                }
            }.also { _arrowUp = it }

        private var _externalOpen: ImageVector? = null
        val ExternalOpen: ImageVector
            get() = _externalOpen ?: buildVector("GlideDrop.Outlined.ExternalOpen") {
                stroke {
                    moveTo(10.0f, 5.0f)
                    lineTo(6.2f, 5.0f)
                    arcTo(1.8f, 1.8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 4.4f, 6.8f)
                    lineTo(4.4f, 17.8f)
                    arcTo(1.8f, 1.8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 6.2f, 19.6f)
                    lineTo(17.2f, 19.6f)
                    arcTo(1.8f, 1.8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 19.0f, 17.8f)
                    lineTo(19.0f, 14.0f)
                    moveTo(13.8f, 4.6f); lineTo(19.4f, 4.6f); lineTo(19.4f, 10.2f)
                    moveTo(19.2f, 4.8f); lineTo(11.0f, 13.0f)
                }
            }.also { _externalOpen = it }

        private var _archivebox: ImageVector? = null
        val Archivebox: ImageVector
            get() = _archivebox ?: buildVector("GlideDrop.Outlined.Archivebox") {
                stroke {
                    roundedRect(3.2f, 4.2f, 20.8f, 8.2f, 1.4f)
                    moveTo(4.6f, 8.2f)
                    lineTo(4.6f, 18.2f)
                    arcTo(1.8f, 1.8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 6.4f, 20.0f)
                    lineTo(17.6f, 20.0f)
                    arcTo(1.8f, 1.8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 19.4f, 18.2f)
                    lineTo(19.4f, 8.2f)
                    moveTo(9.4f, 12.2f); lineTo(14.6f, 12.2f)
                }
            }.also { _archivebox = it }

        private var _eyeSlash: ImageVector? = null
        val EyeSlash: ImageVector
            get() = _eyeSlash ?: buildVector("GlideDrop.Outlined.EyeSlash") {
                stroke {
                    moveTo(3.4f, 3.4f); lineTo(20.6f, 20.6f)
                    moveTo(9.9f, 5.4f)
                    quadTo(16.2f, 4.8f, 21.2f, 12.0f)
                    quadTo(19.6f, 14.3f, 17.6f, 15.7f)
                    moveTo(6.4f, 8.3f)
                    quadTo(4.4f, 9.7f, 2.8f, 12.0f)
                    quadTo(7.8f, 19.2f, 14.1f, 18.6f)
                    moveTo(9.8f, 9.8f)
                    arcTo(3.0f, 3.0f, 0f, isMoreThanHalf = false, isPositiveArc = false, 14.2f, 14.2f)
                }
            }.also { _eyeSlash = it }
    }

    object Filled {
        private var _paperplane: ImageVector? = null
        val Paperplane: ImageVector
            get() = _paperplane ?: buildVector("GlideDrop.Filled.Paperplane") {
                fill {
                    moveTo(20.7f, 3.3f)
                    lineTo(3.0f, 10.5f)
                    lineTo(10.4f, 13.6f)
                    lineTo(13.5f, 21.0f)
                    close()
                }
            }.also { _paperplane = it }

        private var _clock: ImageVector? = null
        val Clock: ImageVector
            get() = _clock ?: buildVector("GlideDrop.Filled.Clock") {
                fill(PathFillType.EvenOdd) {
                    circle(12f, 12f, 9.4f)
                    // Cutout hands
                    moveTo(11.1f, 6.8f)
                    lineTo(12.8f, 6.8f)
                    lineTo(12.8f, 11.4f)
                    lineTo(16.2f, 13.4f)
                    lineTo(15.3f, 14.9f)
                    lineTo(11.1f, 12.4f)
                    close()
                }
            }.also { _clock = it }

        private var _gearshape: ImageVector? = null
        val Gearshape: ImageVector
            get() = _gearshape ?: buildVector("GlideDrop.Filled.Gearshape") {
                fill(PathFillType.EvenOdd) {
                    gearOutlinePath()
                    circle(12f, 12f, 3.3f)
                }
            }.also { _gearshape = it }

        private var _photo: ImageVector? = null
        val Photo: ImageVector
            get() = _photo ?: buildVector("GlideDrop.Filled.Photo") {
                fill(PathFillType.EvenOdd) {
                    roundedRect(2.6f, 4.2f, 21.4f, 19.8f, 2.6f)
                    circle(8.2f, 9.2f, 1.5f)
                    moveTo(4.0f, 17.8f)
                    lineTo(8.5f, 13.0f)
                    lineTo(12.2f, 16.2f)
                    lineTo(16.0f, 11.7f)
                    lineTo(20.0f, 17.8f)
                    close()
                }
            }.also { _photo = it }

        private var _playCircle: ImageVector? = null
        val PlayCircle: ImageVector
            get() = _playCircle ?: buildVector("GlideDrop.Filled.PlayCircle") {
                fill(PathFillType.EvenOdd) {
                    circle(12f, 12f, 9.4f)
                    moveTo(9.8f, 8.2f)
                    lineTo(16.5f, 12.0f)
                    lineTo(9.8f, 15.8f)
                    close()
                }
            }.also { _playCircle = it }

        private var _docText: ImageVector? = null
        val DocText: ImageVector
            get() = _docText ?: buildVector("GlideDrop.Filled.DocText") {
                fill(PathFillType.EvenOdd) {
                    moveTo(5.8f, 2.8f)
                    lineTo(13.8f, 2.8f)
                    lineTo(18.6f, 7.6f)
                    lineTo(18.6f, 20.0f)
                    arcTo(1.4f, 1.4f, 0f, isMoreThanHalf = false, isPositiveArc = true, 17.2f, 21.4f)
                    lineTo(5.8f, 21.4f)
                    arcTo(1.4f, 1.4f, 0f, isMoreThanHalf = false, isPositiveArc = true, 4.4f, 20.0f)
                    lineTo(4.4f, 4.2f)
                    arcTo(1.4f, 1.4f, 0f, isMoreThanHalf = false, isPositiveArc = true, 5.8f, 2.8f)
                    close()
                    pill(7.8f, 10.6f, 15.2f, 12.1f)
                    pill(7.8f, 13.7f, 15.2f, 15.2f)
                    pill(7.8f, 16.8f, 12.8f, 18.3f)
                }
            }.also { _docText = it }

        private var _folder: ImageVector? = null
        val Folder: ImageVector
            get() = _folder ?: buildVector("GlideDrop.Filled.Folder") {
                fill {
                    moveTo(2.8f, 6.4f)
                    arcTo(2.0f, 2.0f, 0f, isMoreThanHalf = false, isPositiveArc = true, 4.8f, 4.4f)
                    lineTo(9.3f, 4.4f)
                    lineTo(11.4f, 6.8f)
                    lineTo(19.2f, 6.8f)
                    arcTo(2.0f, 2.0f, 0f, isMoreThanHalf = false, isPositiveArc = true, 21.2f, 8.8f)
                    lineTo(21.2f, 17.6f)
                    arcTo(2.0f, 2.0f, 0f, isMoreThanHalf = false, isPositiveArc = true, 19.2f, 19.6f)
                    lineTo(4.8f, 19.6f)
                    arcTo(2.0f, 2.0f, 0f, isMoreThanHalf = false, isPositiveArc = true, 2.8f, 17.6f)
                    close()
                }
            }.also { _folder = it }

        private var _sunMax: ImageVector? = null
        val SunMax: ImageVector
            get() = _sunMax ?: buildVector("GlideDrop.Filled.SunMax") {
                fill { circle(12f, 12f, 4.5f) }
                stroke(lineWidth = 2.0f) {
                    sunRays()
                }
            }.also { _sunMax = it }

        private var _moonStars: ImageVector? = null
        val MoonStars: ImageVector
            get() = _moonStars ?: buildVector("GlideDrop.Filled.MoonStars") {
                fill {
                    moveTo(18.8f, 14.6f)
                    arcTo(7.6f, 7.6f, 0f, isMoreThanHalf = true, isPositiveArc = true, 10.6f, 4.2f)
                    arcTo(5.9f, 5.9f, 0f, isMoreThanHalf = false, isPositiveArc = false, 18.8f, 14.6f)
                    close()
                    // 4-point sparkle
                    moveTo(17.5f, 3.8f)
                    lineTo(18.2f, 5.5f)
                    lineTo(19.9f, 6.2f)
                    lineTo(18.2f, 6.9f)
                    lineTo(17.5f, 8.6f)
                    lineTo(16.8f, 6.9f)
                    lineTo(15.1f, 6.2f)
                    lineTo(16.8f, 5.5f)
                    close()
                }
            }.also { _moonStars = it }

        private var _circleLefthalfed: ImageVector? = null
        val CircleLefthalfed: ImageVector
            get() = _circleLefthalfed ?: buildVector("GlideDrop.Filled.CircleLefthalfed") {
                stroke {
                    circle(12f, 12f, 8.8f)
                }
                fill {
                    moveTo(12f, 3.2f)
                    arcTo(8.8f, 8.8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 12f, 20.8f)
                    close()
                }
            }.also { _circleLefthalfed = it }

        private var _arrowUpDoc: ImageVector? = null
        val ArrowUpDoc: ImageVector
            get() = _arrowUpDoc ?: buildVector("GlideDrop.Filled.ArrowUpDoc") {
                fill(PathFillType.EvenOdd) {
                    moveTo(5.8f, 2.8f)
                    lineTo(13.8f, 2.8f)
                    lineTo(18.6f, 7.6f)
                    lineTo(18.6f, 20.0f)
                    arcTo(1.4f, 1.4f, 0f, isMoreThanHalf = false, isPositiveArc = true, 17.2f, 21.4f)
                    lineTo(5.8f, 21.4f)
                    arcTo(1.4f, 1.4f, 0f, isMoreThanHalf = false, isPositiveArc = true, 4.4f, 20.0f)
                    lineTo(4.4f, 4.2f)
                    arcTo(1.4f, 1.4f, 0f, isMoreThanHalf = false, isPositiveArc = true, 5.8f, 2.8f)
                    close()
                    // Up arrow cutout
                    moveTo(11.5f, 9.8f)
                    lineTo(15.0f, 13.3f)
                    lineTo(13.8f, 14.5f)
                    lineTo(12.3f, 13.0f)
                    lineTo(12.3f, 17.8f)
                    lineTo(10.7f, 17.8f)
                    lineTo(10.7f, 13.0f)
                    lineTo(9.2f, 14.5f)
                    lineTo(8.0f, 13.3f)
                    close()
                }
            }.also { _arrowUpDoc = it }

        private var _eye: ImageVector? = null
        val Eye: ImageVector
            get() = _eye ?: buildVector("GlideDrop.Filled.Eye") {
                fill(PathFillType.EvenOdd) {
                    moveTo(2.2f, 12.0f)
                    quadTo(12.0f, 4.2f, 21.8f, 12.0f)
                    quadTo(12.0f, 19.8f, 2.2f, 12.0f)
                    close()
                    circle(12f, 12f, 3.4f)
                    circle(12f, 12f, 1.4f)
                }
            }.also { _eye = it }

        private var _checkmarkShield: ImageVector? = null
        val CheckmarkShield: ImageVector
            get() = _checkmarkShield ?: buildVector("GlideDrop.Filled.CheckmarkShield") {
                fill(PathFillType.EvenOdd) {
                    shieldPath()
                    // Cutout checkmark
                    moveTo(15.3f, 8.8f)
                    lineTo(16.5f, 10.0f)
                    lineTo(11.1f, 15.6f)
                    lineTo(7.9f, 12.4f)
                    lineTo(9.1f, 11.2f)
                    lineTo(11.1f, 13.2f)
                    close()
                }
            }.also { _checkmarkShield = it }

        private var _docOnDoc: ImageVector? = null
        val DocOnDoc: ImageVector
            get() = _docOnDoc ?: buildVector("GlideDrop.Filled.DocOnDoc") {
                fill {
                    roundedRect(8.4f, 6.6f, 19.2f, 21.0f, 1.8f)
                    moveTo(4.8f, 17.2f)
                    lineTo(4.8f, 4.8f)
                    arcTo(1.8f, 1.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 6.6f, 3.0f)
                    lineTo(14.8f, 3.0f)
                    arcTo(1.6f, 1.6f, 0f, isMoreThanHalf = false, isPositiveArc = true, 16.2f, 4.8f)
                    lineTo(8.4f, 4.8f)
                    arcTo(1.8f, 1.8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 6.6f, 6.6f)
                    lineTo(6.6f, 17.2f)
                    close()
                }
            }.also { _docOnDoc = it }

        private var _squareAndArrowUp: ImageVector? = null
        val SquareAndArrowUp: ImageVector
            get() = _squareAndArrowUp ?: buildVector("GlideDrop.Filled.SquareAndArrowUp") {
                fill(PathFillType.EvenOdd) {
                    roundedRect(4.8f, 9.6f, 19.2f, 20.8f, 2.0f)
                    pill(11.1f, 9.6f, 12.9f, 15.2f)
                }
                stroke(lineWidth = 1.9f) {
                    moveTo(12f, 14.0f)
                    lineTo(12f, 3.6f)
                    moveTo(8.5f, 7.1f)
                    lineTo(12f, 3.6f)
                    lineTo(15.5f, 7.1f)
                }
            }.also { _squareAndArrowUp = it }

        private var _trash: ImageVector? = null
        val Trash: ImageVector
            get() = _trash ?: buildVector("GlideDrop.Filled.Trash") {
                stroke {
                    moveTo(4.5f, 6.4f)
                    lineTo(19.5f, 6.4f)
                    moveTo(9.4f, 6.4f)
                    lineTo(9.4f, 4.3f)
                    arcTo(0.8f, 0.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 10.2f, 3.5f)
                    lineTo(13.8f, 3.5f)
                    arcTo(0.8f, 0.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 14.6f, 4.3f)
                    lineTo(14.6f, 6.4f)
                }
                fill(PathFillType.EvenOdd) {
                    moveTo(6.0f, 8.0f)
                    lineTo(18.0f, 8.0f)
                    lineTo(17.0f, 19.0f)
                    arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 15.5f, 20.4f)
                    lineTo(8.5f, 20.4f)
                    arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 7.0f, 19.0f)
                    close()
                    pill(9.3f, 10.2f, 10.8f, 17.6f)
                    pill(13.2f, 10.2f, 14.7f, 17.6f)
                }
            }.also { _trash = it }

        private var _terminal: ImageVector? = null
        val Terminal: ImageVector
            get() = _terminal ?: buildVector("GlideDrop.Filled.Terminal") {
                fill(PathFillType.EvenOdd) {
                    roundedRect(2.8f, 4.2f, 21.2f, 19.8f, 2.6f)
                    // '>' chevron cutout
                    moveTo(6.9f, 9.7f)
                    lineTo(8.1f, 8.5f)
                    lineTo(11.6f, 12.0f)
                    lineTo(8.1f, 15.5f)
                    lineTo(6.9f, 14.3f)
                    lineTo(9.2f, 12.0f)
                    close()
                    // '_' underscore cutout
                    pill(12.2f, 14.0f, 17.0f, 15.6f)
                }
            }.also { _terminal = it }

        private var _exclamationmarkTriangle: ImageVector? = null
        val ExclamationmarkTriangle: ImageVector
            get() = _exclamationmarkTriangle ?: buildVector("GlideDrop.Filled.ExclamationmarkTriangle") {
                fill(PathFillType.EvenOdd) {
                    warningTrianglePath()
                    pill(11.1f, 8.8f, 12.9f, 14.2f)
                    circle(12f, 16.8f, 1.1f)
                }
            }.also { _exclamationmarkTriangle = it }
    }

    private fun PathBuilder.sunRays() {
        moveTo(12f, 2.6f); lineTo(12f, 5.0f)
        moveTo(12f, 19.0f); lineTo(12f, 21.4f)
        moveTo(2.6f, 12f); lineTo(5.0f, 12f)
        moveTo(19.0f, 12f); lineTo(21.4f, 12f)
        moveTo(5.35f, 5.35f); lineTo(7.05f, 7.05f)
        moveTo(16.95f, 16.95f); lineTo(18.65f, 18.65f)
        moveTo(18.65f, 5.35f); lineTo(16.95f, 7.05f)
        moveTo(7.05f, 16.95f); lineTo(5.35f, 18.65f)
    }

    private fun PathBuilder.shieldPath() {
        moveTo(12.0f, 2.9f)
        lineTo(19.4f, 5.6f)
        lineTo(19.4f, 11.4f)
        curveTo(19.4f, 15.9f, 16.2f, 19.4f, 12.0f, 21.1f)
        curveTo(7.8f, 19.4f, 4.6f, 15.9f, 4.6f, 11.4f)
        lineTo(4.6f, 5.6f)
        close()
    }

    private fun PathBuilder.warningTrianglePath() {
        moveTo(10.6f, 4.4f)
        curveTo(11.2f, 3.3f, 12.8f, 3.3f, 13.4f, 4.4f)
        lineTo(20.8f, 17.6f)
        curveTo(21.4f, 18.7f, 20.6f, 20.0f, 19.4f, 20.0f)
        lineTo(4.6f, 20.0f)
        curveTo(3.4f, 20.0f, 2.6f, 18.7f, 3.2f, 17.6f)
        close()
    }

    private fun PathBuilder.gearOutlinePath() {
        // Symmetrical 8-tooth gear centered at (12, 12), outer r ~ 9.2, valley r ~ 6.9
        moveTo(10.6f, 3.0f)
        lineTo(13.4f, 3.0f)
        lineTo(13.9f, 5.2f)
        lineTo(15.6f, 5.9f)
        lineTo(17.5f, 4.7f)
        lineTo(19.3f, 6.5f)
        lineTo(18.1f, 8.4f)
        lineTo(18.8f, 10.1f)
        lineTo(21.0f, 10.6f)
        lineTo(21.0f, 13.4f)
        lineTo(18.8f, 13.9f)
        lineTo(18.1f, 15.6f)
        lineTo(19.3f, 17.5f)
        lineTo(17.5f, 19.3f)
        lineTo(15.6f, 18.1f)
        lineTo(13.9f, 18.8f)
        lineTo(13.4f, 21.0f)
        lineTo(10.6f, 21.0f)
        lineTo(10.1f, 18.8f)
        lineTo(8.4f, 18.1f)
        lineTo(6.5f, 19.3f)
        lineTo(4.7f, 17.5f)
        lineTo(5.9f, 15.6f)
        lineTo(5.2f, 13.9f)
        lineTo(3.0f, 13.4f)
        lineTo(3.0f, 10.6f)
        lineTo(5.2f, 10.1f)
        lineTo(5.9f, 8.4f)
        lineTo(4.7f, 6.5f)
        lineTo(6.5f, 4.7f)
        lineTo(8.4f, 5.9f)
        lineTo(10.1f, 5.2f)
        close()
    }
}
