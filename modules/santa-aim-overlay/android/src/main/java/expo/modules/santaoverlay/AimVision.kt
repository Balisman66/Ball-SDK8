package expo.modules.santaoverlay

import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

internal data class Ball(val x: Float, val y: Float, val radius: Float, val confidence: Float = 1f)
internal data class Point2(val x: Float, val y: Float)
internal data class TableBounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
  val width: Float get() = right - left
  val height: Float get() = bottom - top
}
internal data class VisionSnapshot(
  val cue: Ball?,
  val objects: List<Ball>,
  val bounds: TableBounds,
  val width: Int,
  val height: Int,
  val cueAimAngle: Float?
)
internal data class AimSegment(val start: Point2, val end: Point2)
internal data class ObjectBallTrail(
  val target: Ball,
  val dots: List<Point2>,
  val route: List<AimSegment>,
  val pocketPoint: Point2?
)

private data class BallComponent(
  val id: Int,
  val minX: Int,
  val maxX: Int,
  val minY: Int,
  val maxY: Int,
  val count: Int,
  val sumX: Long,
  val sumY: Long
)
private data class CircleScore(val value: Float, val boundaryVotes: Int, val spread: Float)
private data class ObjectImpact(val ball: Ball, val distance: Float)
private data class BoundaryHit(val point: Point2, val reflectX: Boolean, val reflectY: Boolean)

/**
 * Conservative pixel heuristics for the green-felt Pool Live Tour Max table shown in the supplied
 * gameplay frames. Other felt colors are rejected; this is not a trained detector or device-validated.
 * Missing or ambiguous detections fail closed instead of retaining stale targets.
 */
internal object AimVision {
  private const val MAX_TRAIL_DOTS = 500
  private const val MAX_PATH_BOUNDARIES = 1200
  private const val AIM_COARSE_STEP_DEGREES = 2

  fun analyze(width: Int, height: Int, rgba: ByteBuffer, rowStride: Int, pixelStride: Int): VisionSnapshot? {
    if (width < 160 || height < 160 || rowStride <= 0 || pixelStride < 3) return null
    val scale = min(1f, min(760f / width, 760f / height))
    val w = (width * scale).toInt().coerceAtLeast(1)
    val h = (height * scale).toInt().coerceAtLeast(1)
    if (w < 160 || h < 120) return null

    val pixels = IntArray(w * h)
    for (y in 0 until h) {
      val sourceY = min(height - 1, (y / scale).toInt())
      for (x in 0 until w) {
        val sourceX = min(width - 1, (x / scale).toInt())
        val at = sourceY * rowStride + sourceX * pixelStride
        if (at < 0 || at + 2 >= rgba.limit()) continue
        val red = rgba.get(at).toInt() and 255
        val green = rgba.get(at + 1).toInt() and 255
        val blue = rgba.get(at + 2).toInt() and 255
        pixels[y * w + x] = (red shl 16) or (green shl 8) or blue
      }
    }

    // The green power meter sits left of the felt, while the reference table reaches the right edge.
    val searchLeft = (w * .20f).toInt()
    val searchRight = (w * .98f).toInt().coerceAtMost(w)
    val searchTop = (h * .13f).toInt()
    val searchBottom = (h * .92f).toInt().coerceAtMost(h)
    if (searchRight - searchLeft < 120 || searchBottom - searchTop < 80) return null

    val rowCounts = IntArray(h)
    val columnCounts = IntArray(w)
    for (y in searchTop until searchBottom) for (x in searchLeft until searchRight) {
      if (isFeltSurface(pixels[y * w + x])) {
        rowCounts[y]++
        columnCounts[x]++
      }
    }
    val rowThreshold = ((searchRight - searchLeft) * .38f).toInt()
    val columnThreshold = ((searchBottom - searchTop) * .38f).toInt()
    val rawTop = (searchTop until searchBottom).firstOrNull { rowCounts[it] >= rowThreshold } ?: return null
    val rawBottom = (searchBottom - 1 downTo searchTop).firstOrNull { rowCounts[it] >= rowThreshold } ?: return null
    val rawLeft = (searchLeft until searchRight).firstOrNull { columnCounts[it] >= columnThreshold } ?: return null
    val rawRight = (searchRight - 1 downTo searchLeft).firstOrNull { columnCounts[it] >= columnThreshold } ?: return null
    val rawWidth = rawRight - rawLeft
    val rawHeight = rawBottom - rawTop
    if (rawWidth < w * .42f || rawHeight < h * .23f) return null
    val aspectRatio = rawWidth.toFloat() / rawHeight
    if (aspectRatio !in .65f..2.6f) return null

    // The detected felt mask includes a thin outer rim; trim a small, dynamic margin rather
    // than using fixed coordinates from the supplied screenshot.
    val bounds = TableBounds(
      rawLeft + rawWidth * .012f,
      rawTop + rawHeight * .02f,
      rawRight - rawWidth * .012f,
      rawBottom - rawHeight * .02f
    )
    val radius = bounds.width * .0115f
    if (radius < 2.5f || bounds.width <= 0f || bounds.height <= 0f) return null
    val scanInset = max(2, (radius * .55f).toInt())
    val x0 = (bounds.left + scanInset).toInt().coerceAtLeast(0)
    val x1 = (bounds.right - scanInset).toInt().coerceAtMost(w - 1)
    val y0 = (bounds.top + scanInset).toInt().coerceAtLeast(0)
    val y1 = (bounds.bottom - scanInset).toInt().coerceAtMost(h - 1)
    if (x1 - x0 < radius * 4f || y1 - y0 < radius * 3f) return null

    val objects = findObjectBalls(pixels, w, x0, x1, y0, y1, radius, cue = null)
    val cue = findCue(pixels, w, x0, x1, y0, y1, radius, objects, bounds)
    if (cue == null && objects.isEmpty()) return null
    val cueAimAngle = cue?.let { detectCueAimAngle(pixels, w, bounds, it, objects) }

    fun toOriginal(ball: Ball) = Ball(ball.x / scale, ball.y / scale, ball.radius / scale, ball.confidence)
    return VisionSnapshot(
      cue = cue?.let(::toOriginal),
      objects = objects.map(::toOriginal),
      bounds = TableBounds(bounds.left / scale, bounds.top / scale, bounds.right / scale, bounds.bottom / scale),
      width = width,
      height = height,
      cueAimAngle = cueAimAngle
    )
  }

  /** Start at the first ball touched by the cue ray and continue in the cue's aim direction. */
  fun objectBallTrail(snapshot: VisionSnapshot, dotSpacing: Float): ObjectBallTrail? {
    val cue = snapshot.cue ?: return null
    val angle = snapshot.cueAimAngle?.takeIf { it.isFinite() } ?: return null
    val directionX = cos(angle)
    val directionY = sin(angle)
    val impact = firstCueImpact(cue, snapshot.objects, directionX, directionY) ?: return null
    return traceBallDots(
      impact.ball,
      snapshot.bounds,
      Point2(impact.ball.x, impact.ball.y),
      directionX,
      directionY,
      impact.ball.radius,
      dotSpacing
    )
  }

  fun ballFollowsTrail(trail: ObjectBallTrail, ball: Ball, tolerance: Float): Boolean {
    val toleranceSquared = tolerance * tolerance
    return trail.route.any { segment ->
      distanceSquaredToSegment(ball.x, ball.y, segment.start, segment.end) <= toleranceSquared
    }
  }

  private fun firstCueImpact(cue: Ball, objects: List<Ball>, directionX: Float, directionY: Float): ObjectImpact? {
    val candidates = objects.mapNotNull { target ->
      val relativeX = target.x - cue.x
      val relativeY = target.y - cue.y
      val alongRay = relativeX * directionX + relativeY * directionY
      // Ignore the cue stick tip and nearby aiming graphics; a real target ball must be farther away.
      if (alongRay <= cue.radius * 3f) return@mapNotNull null

      val perpendicularSquared = max(0f, relativeX * relativeX + relativeY * relativeY - alongRay * alongRay)
      val contactRadius = cue.radius + target.radius
      val chordSquared = contactRadius * contactRadius - perpendicularSquared
      if (chordSquared < 0f) return@mapNotNull null

      val contactDistance = (alongRay - sqrt(chordSquared)).coerceAtLeast(0f)
      ObjectImpact(target, contactDistance)
    }
    return candidates.minByOrNull { it.distance }
  }

  /** Place evenly spaced centers along the target path, carrying the spacing across every bank. */
  private fun traceBallDots(
    target: Ball,
    bounds: TableBounds,
    start: Point2,
    directionX: Float,
    directionY: Float,
    radius: Float,
    dotSpacing: Float
  ): ObjectBallTrail? {
    // These are ball-center dots, but the user wants the sequence to visibly reach the cushion.
    // Using a ball-radius inset made every bank appear to stop short of the wood.
    val playable = bounds
    if (playable.width <= 0f || playable.height <= 0f || start.x !in playable.left..playable.right || start.y !in playable.top..playable.bottom) {
      return null
    }

    val length = hypot(directionX, directionY)
    if (!length.isFinite() || length < 1e-4f) return null
    var dx = directionX / length
    var dy = directionY / length
    val spacing = dotSpacing.takeIf { it.isFinite() && it > 1f } ?: return null
    var current = start
    var segmentStart = start
    var distanceToNextDot = spacing
    var boundaryEvents = 0
    var pocketPoint: Point2? = null
    val dots = ArrayList<Point2>(MAX_TRAIL_DOTS)
    val route = ArrayList<AimSegment>(16)
    dots.add(start)

    while (dots.size < MAX_TRAIL_DOTS && boundaryEvents < MAX_PATH_BOUNDARIES) {
      val hit = nextBoundaryHit(playable, current, dx, dy) ?: break
      val distanceToBoundary = hypot(hit.point.x - current.x, hit.point.y - current.y)
      if (!distanceToBoundary.isFinite() || distanceToBoundary <= 1e-3f) break

      if (distanceToNextDot < distanceToBoundary - 1e-3f) {
        current = pointAt(current, dx, dy, distanceToNextDot)
        dots.add(current)
        distanceToNextDot = spacing
        continue
      }

      current = hit.point
      route.add(AimSegment(segmentStart, hit.point))
      if (dots.size < MAX_TRAIL_DOTS && hypot(dots.last().x - hit.point.x, dots.last().y - hit.point.y) > 1e-3f) {
        dots.add(hit.point)
      }
      boundaryEvents++

      if (isPocketOpening(playable, hit.point, radius)) {
        if (dots.size < MAX_TRAIL_DOTS && hypot(dots.last().x - hit.point.x, dots.last().y - hit.point.y) > 1e-3f) {
          dots.add(hit.point)
        }
        pocketPoint = hit.point
        break
      }
      if (hit.reflectX) dx = -dx
      if (hit.reflectY) dy = -dy
      segmentStart = hit.point
      distanceToNextDot = spacing
    }

    if (hypot(current.x - segmentStart.x, current.y - segmentStart.y) > 1e-3f) {
      route.add(AimSegment(segmentStart, current))
    }
    if (dots.isEmpty()) return null
    return ObjectBallTrail(target, dots, route, pocketPoint)
  }

  private fun nextBoundaryHit(bounds: TableBounds, start: Point2, dx: Float, dy: Float): BoundaryHit? {
    val tx = when {
      dx > 1e-5f -> (bounds.right - start.x) / dx
      dx < -1e-5f -> (bounds.left - start.x) / dx
      else -> Float.POSITIVE_INFINITY
    }
    val ty = when {
      dy > 1e-5f -> (bounds.bottom - start.y) / dy
      dy < -1e-5f -> (bounds.top - start.y) / dy
      else -> Float.POSITIVE_INFINITY
    }
    val distance = min(tx, ty)
    if (!distance.isFinite() || distance <= 1e-3f) return null
    val reflectX = abs(tx - distance) <= 1e-3f
    val reflectY = abs(ty - distance) <= 1e-3f
    if (!reflectX && !reflectY) return null
    return BoundaryHit(pointAt(start, dx, dy, distance), reflectX, reflectY)
  }

  /** Six-pocket approximation: corner pockets plus the two middle pockets on the long rails. */
  private fun isPocketOpening(bounds: TableBounds, point: Point2, ballRadius: Float): Boolean {
    val mouth = max(5f, ballRadius * 2.6f)
    val nearLeft = abs(point.x - bounds.left) <= mouth
    val nearRight = abs(point.x - bounds.right) <= mouth
    val nearTop = abs(point.y - bounds.top) <= mouth
    val nearBottom = abs(point.y - bounds.bottom) <= mouth
    val nearMiddle = abs(point.x - (bounds.left + bounds.right) * .5f) <= mouth
    return (nearTop || nearBottom) && (nearLeft || nearMiddle || nearRight)
  }

  /** Direction comes only from the game's white cue guide; colored target-ball arrows are ignored. */
  private fun detectCueAimAngle(
    pixels: IntArray,
    w: Int,
    bounds: TableBounds,
    cue: Ball,
    objects: List<Ball>
  ): Float? {
    return detectWhiteAimGuideAngle(pixels, w, bounds, cue, objects)
  }

  /** Extend the visible red cue shaft through the white cue ball to obtain the forward direction. */
  private fun detectRedCueShaftAngle(
    pixels: IntArray,
    w: Int,
    bounds: TableBounds,
    cue: Ball,
    objects: List<Ball>
  ): Float? {
    val h = pixels.size / w
    val start = max(cue.radius * 1.35f, 7f)
    val end = min(110f, min(bounds.width, bounds.height) * .48f)
    val step = max(2f, cue.radius * .38f)
    val angleStep = 2
    val scores = IntArray(360 / angleStep)
    for (index in scores.indices) {
      val angle = index * angleStep * PI.toFloat() / 180f
      val directionX = cos(angle)
      val directionY = sin(angle)
      var distance = start
      while (distance <= end) {
        val sampleX = cue.x + directionX * distance
        val sampleY = cue.y + directionY * distance
        if (objects.any { hypot(sampleX - it.x, sampleY - it.y) < it.radius * 1.25f }) {
          distance += step
          continue
        }
        var found = false
        for (offset in -2..2) {
          val x = (cue.x + directionX * distance - directionY * offset).toInt()
          val y = (cue.y + directionY * distance + directionX * offset).toInt()
          if (x !in 0 until w || y !in 0 until h) continue
          val color = pixels[y * w + x]
          val red = color shr 16 and 255
          val green = color shr 8 and 255
          val blue = color and 255
          if (red > 100 && red > green * 1.35f && red > blue * 1.25f && red - green > 28) {
            found = true
            break
          }
        }
        if (found) scores[index]++
        distance += step
      }
    }

    val best = scores.indices.maxByOrNull { scores[it] } ?: return null
    val bestScore = scores[best]
    var competingScore = 0
    for (index in scores.indices) {
      val difference = kotlin.math.abs(index - best)
      if (min(difference, scores.size - difference) > 4) {
        competingScore = max(competingScore, scores[index])
      }
    }
    if (bestScore < 5 || bestScore < competingScore * 1.12f) return null
    val forwardDegrees = (best * angleStep + 180) % 360
    return forwardDegrees * PI.toFloat() / 180f
  }

  /** Score the white aim guide across the table while ignoring detected object-ball interiors. */
  private fun detectWhiteAimGuideAngle(
    pixels: IntArray,
    w: Int,
    bounds: TableBounds,
    cue: Ball,
    objects: List<Ball>
  ): Float? {
    var seedAngle = 0f
    var bestScore = 0f
    var bestDegree = 0
    val coarseScores = FloatArray(360 / AIM_COARSE_STEP_DEGREES)
    for (index in coarseScores.indices) {
      val degree = index * AIM_COARSE_STEP_DEGREES
      val angle = degree * PI.toFloat() / 180f
      val score = scoreAimRay(pixels, w, bounds, cue, objects, angle)
      coarseScores[index] = score
      if (score > bestScore) {
        seedAngle = angle
        bestScore = score
        bestDegree = degree
      }
    }
    // Require a sustained guide signal rather than a few bright table decorations or ball glints.
    if (bestScore < 3f) return null
    var competingScore = 0f
    for (index in coarseScores.indices) {
      val degree = index * AIM_COARSE_STEP_DEGREES
      val directDistance = abs(degree - bestDegree)
      if (min(directDistance, 360 - directDistance) > 4) {
        competingScore = max(competingScore, coarseScores[index])
      }
    }
    if (bestScore < competingScore * 1.25f) return null

    var bestAngle = seedAngle
    for (step in -15..15) {
      val angle = seedAngle + step * PI.toFloat() / 1800f
      val score = scoreAimRay(pixels, w, bounds, cue, objects, angle)
      if (score > bestScore) {
        bestAngle = angle
        bestScore = score
      }
    }
    return bestAngle
  }

  private fun scoreAimRay(
    pixels: IntArray,
    w: Int,
    bounds: TableBounds,
    cue: Ball,
    objects: List<Ball>,
    angle: Float
  ): Float {
    val directionX = cos(angle)
    val directionY = sin(angle)
    val end = rayToBoundary(bounds, Point2(cue.x, cue.y), directionX, directionY) ?: return 0f
    val boundaryDistance = hypot(end.x - cue.x, end.y - cue.y)
    // The game's white guide often stops at the ghost-ball contact, not at the rail.
    val contactDistance = firstCueImpact(cue, objects, directionX, directionY)?.distance
    val rayLength = min(boundaryDistance, contactDistance ?: boundaryDistance)
    // Ignore the immediate cue-ball perimeter: the cue-stick tip can be pale/neutral there
    // and otherwise outscore the game's forward dashed/bright aiming guide.
    val startDistance = cue.radius * 2.5f
    val sampleStep = max(2f, cue.radius * .38f)
    val sampleCount = ((rayLength - startDistance) / sampleStep).toInt()
    if (sampleCount < 16) return 0f

    var hits = 0
    var validSamples = 0
    val h = pixels.size / w
    for (index in 0 until sampleCount) {
      val distance = startDistance + index * sampleStep
      val x = cue.x + directionX * distance
      val y = cue.y + directionY * distance
      if (objects.any { ball ->
          val dx = x - ball.x
          val dy = y - ball.y
          dx * dx + dy * dy < ball.radius * ball.radius * 2.4f
        }) continue

      val centerX = x.toInt()
      val centerY = y.toInt()
      if (centerX !in 1 until w - 1 || centerY !in 1 until h - 1) continue
      validSamples++
      var guidePixelFound = false
      for (offset in -2..2) {
        val sampleX = (x - directionY * offset).toInt().coerceIn(0, w - 1)
        val sampleY = (y + directionX * offset).toInt().coerceIn(0, h - 1)
        if (isNeutralGuidePixel(pixels[sampleY * w + sampleX])) {
          guidePixelFound = true
          break
        }
      }
      if (guidePixelFound) hits++
    }

    if (validSamples < 12 || hits < 8) return 0f
    val coverage = hits.toFloat() / validSamples
    if (coverage < .12f) return 0f
    return hits * coverage
  }

  private fun isNeutralGuidePixel(color: Int): Boolean {
    val red = color shr 16 and 255
    val green = color shr 8 and 255
    val blue = color and 255
    val minimum = min(red, min(green, blue))
    val maximum = max(red, max(green, blue))
    val neutral = minimum >= 90 && maximum >= 110 && maximum - minimum <= 52
    // The game's broad white aim beam is alpha-blended with green felt, so it appears pale
    // green rather than neutral gray in captured frames. Accept that tint only when bright.
    val paleGreenGuide = green >= 110 && red >= 55 && blue >= 55 &&
      green - max(red, blue) in 20..100 && abs(red - blue) <= 45
    return neutral || paleGreenGuide
  }

  private fun rayToBoundary(bounds: TableBounds, start: Point2, dx: Float, dy: Float): Point2? {
    if (start.x < bounds.left || start.x > bounds.right || start.y < bounds.top || start.y > bounds.bottom) return null
    val tx = when {
      dx > 1e-5f -> (bounds.right - start.x) / dx
      dx < -1e-5f -> (bounds.left - start.x) / dx
      else -> Float.POSITIVE_INFINITY
    }
    val ty = when {
      dy > 1e-5f -> (bounds.bottom - start.y) / dy
      dy < -1e-5f -> (bounds.top - start.y) / dy
      else -> Float.POSITIVE_INFINITY
    }
    val distance = min(tx, ty)
    if (!distance.isFinite() || distance <= 1e-3f) return null
    return pointAt(start, dx, dy, distance)
  }

  private fun pointAt(start: Point2, dx: Float, dy: Float, distance: Float) =
    Point2(start.x + dx * distance, start.y + dy * distance)

  private fun distanceSquaredToSegment(x: Float, y: Float, start: Point2, end: Point2): Float {
    val dx = end.x - start.x
    val dy = end.y - start.y
    val lengthSquared = dx * dx + dy * dy
    if (lengthSquared <= 1e-6f) {
      val px = x - start.x
      val py = y - start.y
      return px * px + py * py
    }
    val projection = (((x - start.x) * dx + (y - start.y) * dy) / lengthSquared).coerceIn(0f, 1f)
    val nearestX = start.x + projection * dx
    val nearestY = start.y + projection * dy
    val px = x - nearestX
    val py = y - nearestY
    return px * px + py * py
  }

  private fun findCue(
    pixels: IntArray,
    w: Int,
    x0: Int,
    x1: Int,
    y0: Int,
    y1: Int,
    radius: Float,
    objects: List<Ball>,
    bounds: TableBounds
  ): Ball? {
    val h = pixels.size / w
    val r = radius.coerceAtLeast(3f)
    val startX = (x0 + r).toInt()
    val endX = (x1 - r).toInt()
    val startY = (y0 + r).toInt()
    val endY = (y1 - r).toInt()
    val candidates = ArrayList<Pair<Ball, Float>>()
    for (y in startY until endY step 2) for (x in startX until endX step 2) {
      if (!brightNeutral(pixels[y * w + x])) continue
      var core = 0
      var rim = 0
      for (i in 0 until 12) {
        val angle = 2f * PI.toFloat() * i / 12f
        val coreX = (x + cos(angle) * r * .43f).toInt().coerceIn(0, w - 1)
        val coreY = (y + sin(angle) * r * .43f).toInt().coerceIn(0, h - 1)
        if (brightNeutral(pixels[coreY * w + coreX])) core++
        val rimX = (x + cos(angle) * r * 1.25f).toInt().coerceIn(0, w - 1)
        val rimY = (y + sin(angle) * r * 1.25f).toInt().coerceIn(0, h - 1)
        if (!brightNeutral(pixels[rimY * w + rimX])) rim++
      }
      val circleScore = core / 12f * .72f + rim / 12f * .28f
      if (core >= 6 && rim >= 8 && objects.none { hypot(x - it.x, y - it.y) < r * 1.8f }) {
        candidates.add(Ball(x.toFloat(), y.toFloat(), r, circleScore) to circleScore)
      }
    }
    // Repeated candidate pixels on the same bright ball are collapsed before applying the much
    // more expensive directional-guide test. Cap the shortlist to keep frame-time predictable.
    val shortlist = ArrayList<Ball>(6)
    for ((candidate, _) in candidates.sortedByDescending { it.second }) {
      if (shortlist.any { hypot(candidate.x - it.x, candidate.y - it.y) < r * .75f }) continue
      shortlist.add(candidate)
      if (shortlist.size == 6) break
    }
    return shortlist.firstOrNull { candidate ->
      detectWhiteAimGuideAngle(pixels, w, bounds, candidate, objects) != null
    }
  }

  /** Score red pixels extending radially from a white-ball candidate, as in the game's cue laser. */
  private fun cueShaftSupport(pixels: IntArray, w: Int, x: Int, y: Int, radius: Float): Int {
    val h = pixels.size / w
    val firstDistance = max(radius * 1.45f, 7f)
    val lastDistance = min(92f, radius * 7.5f)
    val step = max(2f, radius * .45f)
    var best = 0
    for (degree in 0 until 360 step 6) {
      val angle = degree * PI.toFloat() / 180f
      val dx = cos(angle)
      val dy = sin(angle)
      var hits = 0
      var distance = firstDistance
      while (distance <= lastDistance) {
        var redFound = false
        for (offset in -1..1) {
          val sx = (x + dx * distance - dy * offset).toInt()
          val sy = (y + dy * distance + dx * offset).toInt()
          if (sx !in 0 until w || sy !in 0 until h) continue
          val color = pixels[sy * w + sx]
          val red = color shr 16 and 255
          val green = color shr 8 and 255
          val blue = color and 255
          if (red > 105 && red > green * 1.3f && red > blue * 1.2f && red - green > 24) {
            redFound = true
            break
          }
        }
        if (redFound) hits++
        distance += step
      }
      best = max(best, hits)
    }
    return best
  }

  private fun findObjectBalls(
    pixels: IntArray,
    w: Int,
    x0: Int,
    x1: Int,
    y0: Int,
    y1: Int,
    radius: Float,
    cue: Ball?
  ): List<Ball> {
    val h = pixels.size / w
    val mask = BooleanArray(pixels.size)
    for (y in y0..y1) for (x in x0..x1) mask[y * w + x] = isObjectPixel(pixels[y * w + x])

    // A label map preserves component membership while the local circular score splits a
    // compact rack cluster into individual ball centers.
    val labels = IntArray(pixels.size)
    val queue = IntArray(pixels.size)
    val components = ArrayList<BallComponent>()
    var nextId = 0
    for (sy in y0..y1) for (sx in x0..x1) {
      val seed = sy * w + sx
      if (!mask[seed] || labels[seed] != 0) continue
      val id = ++nextId
      var head = 0
      var tail = 0
      queue[tail++] = seed
      labels[seed] = id
      var minX = sx; var maxX = sx; var minY = sy; var maxY = sy
      var sumX = 0L; var sumY = 0L
      while (head < tail) {
        val at = queue[head++]
        val x = at % w
        val y = at / w
        minX = min(minX, x); maxX = max(maxX, x)
        minY = min(minY, y); maxY = max(maxY, y)
        sumX += x; sumY += y
        for (ny in max(y0, y - 1)..min(y1, y + 1)) for (nx in max(x0, x - 1)..min(x1, x + 1)) {
          val neighbor = ny * w + nx
          if (mask[neighbor] && labels[neighbor] == 0) {
            labels[neighbor] = id
            queue[tail++] = neighbor
          }
        }
      }
      val boxWidth = maxX - minX + 1
      val boxHeight = maxY - minY + 1
      val aspect = boxWidth.toFloat() / boxHeight
      if (tail >= 6 && boxWidth >= 3 && boxHeight >= 3 && aspect in .48f..2.05f) {
        components.add(BallComponent(id, minX, maxX, minY, maxY, tail, sumX, sumY))
      }
    }

    val candidates = ArrayList<Pair<Ball, Float>>()
    val maxComponentSide = radius * 2.85f
    for (component in components) {
      val boxWidth = component.maxX - component.minX + 1
      val boxHeight = component.maxY - component.minY + 1
      val compactness = component.count.toFloat() / (boxWidth * boxHeight).coerceAtLeast(1)
      if (max(boxWidth, boxHeight) <= maxComponentSide && compactness >= .18f) {
        var bestCircle: Pair<Point2, CircleScore>? = null
        for (y in component.minY..component.maxY) for (x in component.minX..component.maxX) {
          if (labels[y * w + x] != component.id) continue
          val score = scoreCircle(pixels, mask, labels, w, h, x, y, radius, component.id) ?: continue
          if (bestCircle == null || score.value > bestCircle!!.second.value) {
            bestCircle = Point2(x.toFloat(), y.toFloat()) to score
          }
        }
        val center = bestCircle?.first ?: Point2(component.sumX.toFloat() / component.count, component.sumY.toFloat() / component.count)
        val confidence = bestCircle?.second?.value?.let { (it / 18f).coerceIn(.42f, .96f) }
          ?: (compactness * .72f).coerceIn(.40f, .78f)
        candidates.add(Ball(center.x, center.y, radius, confidence) to (bestCircle?.second?.value ?: 8f + compactness))
      } else {
        // Larger colored components are scanned only within their own pixels; background and
        // table decoration cannot seed candidate centers outside that component.
        for (y in component.minY..component.maxY) for (x in component.minX..component.maxX) {
          if (labels[y * w + x] != component.id) continue
          val score = scoreCircle(pixels, mask, labels, w, h, x, y, radius, component.id) ?: continue
          candidates.add(Ball(x.toFloat(), y.toFloat(), radius, (score.value / 18f).coerceIn(.42f, .96f)) to score.value)
        }
      }
    }

    val selected = ArrayList<Pair<Ball, Float>>()
    for ((ball, score) in candidates.sortedByDescending { it.second }) {
      if (cue != null && hypot(ball.x - cue.x, ball.y - cue.y) < radius * 1.8f) continue
      if (selected.any { hypot(it.first.x - ball.x, it.first.y - ball.y) < radius * 1.45f }) continue
      selected.add(ball to score)
      if (selected.size >= 32) break
    }
    return selected.map { it.first }
  }

  private fun scoreCircle(
    pixels: IntArray,
    mask: BooleanArray,
    labels: IntArray,
    w: Int,
    h: Int,
    x: Int,
    y: Int,
    radius: Float,
    componentId: Int
  ): CircleScore? {
    if (labels[y * w + x] != componentId) return null
    val r = radius.coerceAtLeast(2.5f)
    val sampleR = IntArray(12)
    val sampleG = IntArray(12)
    val sampleB = IntArray(12)
    var support = 0
    var boundaryVotes = 0
    var chromatic = 0
    for (i in 0 until 12) {
      val angle = 2f * PI.toFloat() * i / 12f
      val innerX = (x + cos(angle) * r * .62f).toInt().coerceIn(0, w - 1)
      val innerY = (y + sin(angle) * r * .62f).toInt().coerceIn(0, h - 1)
      val outerX = (x + cos(angle) * r * 1.28f).toInt().coerceIn(0, w - 1)
      val outerY = (y + sin(angle) * r * 1.28f).toInt().coerceIn(0, h - 1)
      val innerIndex = innerY * w + innerX
      val outerIndex = outerY * w + outerX
      val innerColor = pixels[innerIndex]
      if (mask[innerIndex]) {
        support++
        val red = innerColor shr 16 and 255
        val green = innerColor shr 8 and 255
        val blue = innerColor and 255
        val maximum = max(red, max(green, blue))
        val minimum = min(red, min(green, blue))
        if (maximum > 0 && (maximum - minimum).toFloat() / maximum > .22f) chromatic++
      }
      if (mask[innerIndex] && !mask[outerIndex]) boundaryVotes++
      sampleR[i] = innerColor shr 16 and 255
      sampleG[i] = innerColor shr 8 and 255
      sampleB[i] = innerColor and 255
    }
    if (support < 9 || boundaryVotes < 6 || chromatic < 7) return null
    val meanR = sampleR.average().toFloat()
    val meanG = sampleG.average().toFloat()
    val meanB = sampleB.average().toFloat()
    var spread = 0f
    for (i in 0 until 12) {
      val dr = sampleR[i] - meanR
      val dg = sampleG[i] - meanG
      val db = sampleB[i] - meanB
      spread += sqrt((dr * dr + dg * dg + db * db).toFloat())
    }
    spread /= 12f
    if (spread > 58f) return null
    val value = boundaryVotes * 1.35f + support * .20f + chromatic * .06f - spread * .035f
    return CircleScore(value, boundaryVotes, spread)
  }

  private fun isObjectPixel(color: Int): Boolean {
    val red = color shr 16 and 255
    val green = color shr 8 and 255
    val blue = color and 255
    val maximum = max(red, max(green, blue))
    val minimum = min(red, min(green, blue))
    val saturation = if (maximum == 0) 0f else (maximum - minimum).toFloat() / maximum
    // The felt itself is green; only accept the much more saturated, brighter green used by the ball.
    val brightGreenBall = green > 220 && green > red * 1.75f && green > blue * 1.75f && red < 100 && blue < 100
    val brightBlueBall = blue > 170 && blue > red * 1.5f && blue > green * 1.4f && red < 100 && green < 150
    val coloredBall = maximum > 62 && saturation > .32f && (!isFeltSurface(color) || brightGreenBall || brightBlueBall)
    val darkBall = maximum in 8..46 && green < 44 && red < 52 && blue < 52
    return coloredBall || darkBall
  }

  private fun isFeltGreen(color: Int): Boolean {
    val red = color shr 16 and 255
    val green = color shr 8 and 255
    val blue = color and 255
    val maximum = max(red, max(green, blue))
    val minimum = min(red, min(green, blue))
    return green > 38 && green > red * 1.18f && green > blue * 1.12f && maximum - minimum > 30
  }

  // Only the green felt in the user's Pool Live Tour Max reference is a valid table surface.
  private fun isFeltSurface(color: Int) = isFeltGreen(color)

  private fun brightNeutral(color: Int): Boolean {
    val red = color shr 16 and 255
    val green = color shr 8 and 255
    val blue = color and 255
    val minimum = min(red, min(green, blue))
    val maximum = max(red, max(green, blue))
    return minimum > 205 && maximum - minimum < 64
  }
}
