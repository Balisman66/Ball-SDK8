package expo.modules.santaoverlay

import java.awt.image.BufferedImage
import java.io.File
import java.nio.ByteBuffer
import javax.imageio.ImageIO

fun main(args: Array<String>) {
  for (path in args) {
    val image: BufferedImage = ImageIO.read(File(path))
    val w = image.width
    val h = image.height
    val buffer = ByteBuffer.allocate(w * h * 4)
    for (y in 0 until h) for (x in 0 until w) {
      val argb = image.getRGB(x, y)
      buffer.put(((argb shr 16) and 255).toByte())
      buffer.put(((argb shr 8) and 255).toByte())
      buffer.put((argb and 255).toByte())
      buffer.put(((argb shr 24) and 255).toByte())
    }
    buffer.flip()
    val snapshot = AimVision.analyze(w, h, buffer, w * 4, 4)
    if (snapshot == null) {
      println("${File(path).name}: snapshot=null")
    } else {
      val trail = AimVision.objectBallTrail(snapshot, 4.2f)
      println("${File(path).name}: cue=${snapshot.cue} objects=${snapshot.objects.size} angle=${snapshot.cueAimAngle} bounds=${snapshot.bounds} trailDots=${trail?.dots?.size} target=${trail?.target} pocket=${trail?.pocketPoint}")
    }
  }
}
