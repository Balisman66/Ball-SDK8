package expo.modules.santaoverlay

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Holds one aimed-at object ball steady while the player keeps the cue direction fixed.
 * A new target is accepted only after the cue direction has genuinely changed and the new
 * prediction is confirmed in consecutive analyzed frames. Short detector dropouts do not blink
 * the displayed path. This uses frame observations to read the game state; frame noise alone
 * cannot move the displayed path.
 */
internal class AimTrailTracker {
  private var activeTrail: ObjectBallTrail? = null
  private var stableAimAngle: Float? = null
  private var stableCue: Ball? = null
  private var lastValidAimAtMs = 0L
  private var missingFrames = 0
  private var candidateTarget: Ball? = null
  private var candidateFrames = 0
  private var candidateAimAngle: Float? = null
  private var candidateAimFrames = 0
  private var targetMotionObserved = false
  private var retainedPocketPoint: Point2? = null
  private var retainedPocketAtMs = 0L

  fun update(snapshot: VisionSnapshot?, nowMs: Long, dotSpacing: Float): List<Point2> {
    if (snapshot == null) return handleMissing(nowMs)

    val predicted = AimVision.objectBallTrail(snapshot, dotSpacing)
    if (predicted != null) {
      val currentCue = snapshot.cue ?: return handleMissing(nowMs, snapshot)
      missingFrames = 0
      retainedPocketPoint = null
      val oldTrail = activeTrail
      val oldAngle = stableAimAngle
      val oldCue = stableCue

      if (oldTrail == null || oldAngle == null || oldCue == null) {
        accept(predicted, snapshot, nowMs)
        return predicted.dots
      }

      val angleDelta = angleDifferenceDegrees(oldAngle, snapshot.cueAimAngle ?: oldAngle)
      val cueMoved = hypot(currentCue.x - oldCue.x, currentCue.y - oldCue.y) >= oldCue.radius * CUE_REPOSITION_RADII
      val sameTarget = distance(predicted.target, oldTrail.target) <= oldTrail.target.radius * SAME_TARGET_RADIUS_MULTIPLIER

      if (sameTarget && !cueMoved) {
        // Require a sustained, coherent angle change before replacing a stable trail.
        if (angleDelta >= AIM_UPDATE_DEGREES) {
          val aim = snapshot.cueAimAngle ?: oldAngle
          if (candidateAimAngle != null && angleDifferenceDegrees(candidateAimAngle!!, aim) <= AIM_CONFIRM_TOLERANCE_DEGREES) {
            candidateAimFrames++
            candidateAimAngle = aim
          } else {
            candidateAimAngle = aim
            candidateAimFrames = 1
          }
          if (candidateAimFrames >= AIM_UPDATE_CONFIRM_FRAMES) {
            accept(predicted, snapshot, nowMs)
            candidateAimAngle = null
            candidateAimFrames = 0
            return predicted.dots
          }
        } else {
          candidateAimAngle = null
          candidateAimFrames = 0
        }
        lastValidAimAtMs = nowMs
        targetMotionObserved = false
        candidateTarget = null
        candidateFrames = 0
        return activeTrail?.dots ?: predicted.dots
      }

      if (!cueMoved && angleDelta < TARGET_SWITCH_DEGREES) {
        // A different ball on an unchanged aim is detector noise, not a user target change.
        lastValidAimAtMs = nowMs
        candidateTarget = null
        candidateFrames = 0
        return oldTrail.dots
      }

      if (candidateTarget != null && distance(predicted.target, candidateTarget!!) <= predicted.target.radius * SAME_TARGET_RADIUS_MULTIPLIER) {
        candidateFrames++
      } else {
        candidateTarget = predicted.target
        candidateFrames = 1
      }

      if (candidateFrames >= TARGET_CONFIRM_FRAMES) {
        accept(predicted, snapshot, nowMs)
        candidateTarget = null
        candidateFrames = 0
        candidateAimAngle = null
        candidateAimFrames = 0
        return predicted.dots
      }

      // Retain the previous path during the short confirmation window rather than flashing away.
      lastValidAimAtMs = nowMs
      return oldTrail.dots
    }

    candidateTarget = null
    candidateFrames = 0
    return handleMissing(nowMs, snapshot)
  }

  private fun accept(trail: ObjectBallTrail, snapshot: VisionSnapshot, nowMs: Long) {
    activeTrail = trail
    stableAimAngle = snapshot.cueAimAngle
    stableCue = snapshot.cue
    lastValidAimAtMs = nowMs
    missingFrames = 0
    targetMotionObserved = false
    retainedPocketPoint = null
  }

  private fun handleMissing(nowMs: Long, snapshot: VisionSnapshot? = null): List<Point2> {
    retainedPocketPoint?.let { point ->
      if (nowMs - retainedPocketAtMs <= POCKET_DOT_RETENTION_MS) return listOf(point)
      retainedPocketPoint = null
    }

    val trail = activeTrail ?: return emptyList()
    val observedAngle = snapshot?.cueAimAngle
    if (observedAngle != null && stableAimAngle != null &&
      angleDifferenceDegrees(stableAimAngle!!, observedAngle) >= AIM_UPDATE_DEGREES) {
      if (candidateAimAngle != null && angleDifferenceDegrees(candidateAimAngle!!, observedAngle) <= AIM_CONFIRM_TOLERANCE_DEGREES) {
        candidateAimFrames++
        candidateAimAngle = observedAngle
      } else {
        candidateAimAngle = observedAngle
        candidateAimFrames = 1
      }
      if (candidateAimFrames >= AIM_UPDATE_CONFIRM_FRAMES) {
        // The white guide repeatedly points elsewhere and no ball is on that ray; the old path is stale.
        clearActiveTrail()
        return emptyList()
      }
    } else {
      candidateAimAngle = null
      candidateAimFrames = 0
    }
    missingFrames++
    val previousCue = stableCue
    val currentCue = snapshot?.cue
    if (previousCue != null && currentCue != null &&
      distance(previousCue, currentCue) >= trail.target.radius * MOTION_THRESHOLD_RADII) {
      targetMotionObserved = true
    }
    if (targetMotionObserved) {
      clearActiveTrail()
      return emptyList()
    }
    if (missingFrames <= MAX_MISSING_FRAMES && nowMs - lastValidAimAtMs <= AIM_LOSS_GRACE_MS) {
      // Keep the old trail only through a short transient loss of the white guide.
      return trail.dots
    }

    if (nowMs - lastValidAimAtMs > ACTIVE_TRAIL_TIMEOUT_MS) {
      clearActiveTrail()
      return emptyList()
    }
    return trail.dots
  }

  private fun clearActiveTrail() {
    activeTrail = null
    stableAimAngle = null
    stableCue = null
    lastValidAimAtMs = 0L
    missingFrames = 0
    candidateTarget = null
    candidateFrames = 0
    candidateAimAngle = null
    candidateAimFrames = 0
    targetMotionObserved = false
  }

  private fun distance(a: Ball, b: Ball) = hypot(a.x - b.x, a.y - b.y)

  private fun angleDifferenceDegrees(a: Float, b: Float): Float {
    val fullTurn = (Math.PI * 2.0).toFloat()
    var delta = abs((a - b) % fullTurn)
    if (delta > Math.PI.toFloat()) delta = fullTurn - delta
    return delta * (180f / Math.PI.toFloat())
  }

  private fun reset() {
    clearActiveTrail()
    retainedPocketPoint = null
    retainedPocketAtMs = 0L
  }

  private companion object {
    const val SAME_TARGET_RADIUS_MULTIPLIER = 2.1f
    const val CUE_REPOSITION_RADII = 1.8f
    const val AIM_UPDATE_DEGREES = 4f
    const val AIM_CONFIRM_TOLERANCE_DEGREES = 4f
    const val AIM_UPDATE_CONFIRM_FRAMES = 2
    const val TARGET_SWITCH_DEGREES = 4.5f
    const val TARGET_CONFIRM_FRAMES = 2
    const val MAX_MISSING_FRAMES = 12
    const val AIM_LOSS_GRACE_MS = 1500L
    const val MOTION_THRESHOLD_RADII = 0.35f
    const val ACTIVE_TRAIL_TIMEOUT_MS = 2500L
    const val POCKET_DOT_RETENTION_MS = 5000L
  }
}
