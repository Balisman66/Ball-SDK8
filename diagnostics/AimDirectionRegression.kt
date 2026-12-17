package expo.modules.santaoverlay

import kotlin.math.abs

/** Standalone regression harness for the intended cue-ray trajectory semantics. */
fun main() {
  val cue = Ball(x = 50f, y = 50f, radius = 10f)
  val firstHit = Ball(x = 100f, y = 54f, radius = 10f)
  val offRayDecoy = Ball(x = 95f, y = 90f, radius = 10f)
  val snapshot = VisionSnapshot(
    cue = cue,
    objects = listOf(offRayDecoy, firstHit),
    bounds = TableBounds(left = 0f, top = 0f, right = 200f, bottom = 200f),
    width = 200,
    height = 200,
    cueAimAngle = 0f
  )

  val trail = checkNotNull(AimVision.objectBallTrail(snapshot, dotSpacing = 10f))
  check(trail.target == firstHit) { "Expected the first ball on the cue ray, got ${trail.target}" }
  check(abs(trail.dots.first().x - firstHit.x) < .001f && abs(trail.dots.first().y - firstHit.y) < .001f) {
    "The first dot must be centered on the hit ball: ${trail.dots.first()}"
  }
  val secondDot = trail.dots[1]
  check(abs(secondDot.x - (firstHit.x + 10f)) < .001f && abs(secondDot.y - firstHit.y) < .001f) {
    "Dots must continue in the white cue's aim direction, not the off-center collision normal: $secondDot"
  }
  val railIndex = trail.dots.indexOfFirst { abs(it.x - snapshot.bounds.right) < .001f }
  check(railIndex > 0) { "The trail must place a dot exactly at the rail before reflecting." }
  check(abs(trail.dots[railIndex - 1].x - (snapshot.bounds.right - 10f)) < .001f)
  check(abs(trail.dots[railIndex + 1].x - (snapshot.bounds.right - 10f)) < .001f) {
    "The trail should reverse direction only after reaching the rail."
  }

  val tracker = AimTrailTracker()
  val stableDots = tracker.update(snapshot, nowMs = 0L, dotSpacing = 10f)
  repeat(10) { frame ->
    check(tracker.update(null, nowMs = (frame + 1L) * 100L, dotSpacing = 10f) == stableDots) {
      "Transient frame loss should not make the trail blink (miss ${frame + 1})."
    }
  }
  val turnedAway = VisionSnapshot(
    cue = cue,
    objects = emptyList(),
    bounds = snapshot.bounds,
    width = snapshot.width,
    height = snapshot.height,
    cueAimAngle = (Math.PI / 2.0).toFloat()
  )
  check(tracker.update(turnedAway, nowMs = 1200L, dotSpacing = 10f) == stableDots) {
    "One noisy direction sample should not make the stable trail blink."
  }
  check(tracker.update(turnedAway, nowMs = 1320L, dotSpacing = 10f).isEmpty()) {
    "A confirmed white-guide turn to a ray with no target must clear the stale trail."
  }
  val movedCueWithoutAim = VisionSnapshot(
    cue = Ball(x = 80f, y = 50f, radius = 10f),
    objects = emptyList(),
    bounds = snapshot.bounds,
    width = snapshot.width,
    height = snapshot.height,
    cueAimAngle = null
  )
  check(tracker.update(movedCueWithoutAim, nowMs = 5100L, dotSpacing = 10f).isEmpty()) {
    "The retained trail should clear when cue-ball movement signals a shot."
  }
  println("PASS: cue-directed trail starts at the hit-ball center, touches and reflects at the rail, remains stable across brief loss, clears after a confirmed white-guide turn, and clears on cue-ball movement.")
}
