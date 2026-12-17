package expo.modules.santaoverlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

class SantaOverlayService : Service() {
  private lateinit var windowManager: WindowManager
  private var overlayView: AimOverlayView? = null
  private var overlayAttached = false
  private var bubbleView: BubbleView? = null
  private var bubbleAttached = false
  private var bubbleParams: WindowManager.LayoutParams? = null
  @Volatile private var overlayRequestedVisible = true
  private var projection: MediaProjection? = null
  private var virtualDisplay: VirtualDisplay? = null
  private var imageReader: ImageReader? = null
  private var frameThread: HandlerThread? = null
  private var frameHandler: Handler? = null
  @Volatile private var currentVision: VisionSnapshot? = null
  @Volatile private var currentTrailDots: List<Point2> = emptyList()
  private val trailTracker = AimTrailTracker()
  private var lastFrameAnalysisMs = 0L

  override fun onCreate() {
    super.onCreate()
    windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    createNotificationChannel()
    promoteToForeground(false)
  }

  @Suppress("DEPRECATION")
  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
      ACTION_CAPTURE -> {
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        else intent.getParcelableExtra(EXTRA_RESULT_DATA)
        if (data == null || !beginProjection(resultCode, data)) stopSelf()
      }
      ACTION_START -> {
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return START_NOT_STICKY }
        overlayRequestedVisible = true
        detachBubble()
        attachOverlay()
      }
      ACTION_MINIMIZE -> {
        overlayRequestedVisible = false
        detachOverlay()
        attachBubble()
      }
      ACTION_SHOW -> {
        if (projection == null || !isProjectionRunning || !Settings.canDrawOverlays(this)) return START_NOT_STICKY
        overlayRequestedVisible = true
        detachBubble()
        attachOverlay()
      }
    }
    return START_NOT_STICKY
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onDestroy() {
    overlayRequestedVisible = false
    isRunning = false
    isProjectionRunning = false
    detachOverlay()
    detachBubble()
    currentVision = null
    currentTrailDots = emptyList()
    closeProjection()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
    else { @Suppress("DEPRECATION") stopForeground(true) }
    super.onDestroy()
  }

  @Suppress("DEPRECATION")
  private fun promoteToForeground(withProjection: Boolean) {
    val stopIntent = Intent(this, SantaOverlayService::class.java).setAction(ACTION_STOP)
    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
    val pending = PendingIntent.getService(this, STOP_REQUEST_CODE, stopIntent, flags)
    val minimizeIntent = Intent(this, SantaOverlayService::class.java).setAction(ACTION_MINIMIZE)
    val minimizePending = PendingIntent.getService(this, MINIMIZE_REQUEST_CODE, minimizeIntent, flags)
    val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID)
      else Notification.Builder(this)
    val notification = builder
      .setSmallIcon(android.R.drawable.ic_menu_compass)
      .setContentTitle(getString(R.string.santa_notification_title))
      .setContentText(getString(R.string.santa_notification_text))
      .setCategory(Notification.CATEGORY_SERVICE)
      .setOngoing(true)
      .addAction(android.R.drawable.ic_menu_view, getString(R.string.santa_minimize_action), minimizePending)
      .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.santa_stop_action), pending)
      .build()
    if (Build.VERSION.SDK_INT >= 34) {
      val type = if (withProjection) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        else ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
      startForeground(NOTIFICATION_ID, notification, type)
    } else startForeground(NOTIFICATION_ID, notification)
  }

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val channel = NotificationChannel(CHANNEL_ID, getString(R.string.santa_notification_channel), NotificationManager.IMPORTANCE_LOW)
      (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
    }
  }

  private fun beginProjection(resultCode: Int, consentData: Intent): Boolean {
    if (projection != null) return true
    return try {
      if (Build.VERSION.SDK_INT >= 29) promoteToForeground(true)
      val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
      val activeProjection = manager.getMediaProjection(resultCode, consentData) ?: return false
      projection = activeProjection
      frameThread = HandlerThread("SantaAimFrames").also { it.start() }
      frameHandler = Handler(frameThread!!.looper)
      val metrics = DisplayMetrics()
      @Suppress("DEPRECATION")
      (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
      val width = metrics.widthPixels
      val height = metrics.heightPixels
      if (width <= 0 || height <= 0) return false
      val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
      imageReader = reader
      reader.setOnImageAvailableListener({ source ->
        val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
        val now = System.currentTimeMillis()
        if (now - lastFrameAnalysisMs < FRAME_ANALYSIS_INTERVAL_MS) { image.close(); return@setOnImageAvailableListener }
        lastFrameAnalysisMs = now
        val snapshot = try {
          val plane = image.planes.first()
          AimVision.analyze(image.width, image.height, plane.buffer.duplicate(), plane.rowStride, plane.pixelStride)
        } catch (_: RuntimeException) {
          null
        } finally {
          image.close()
        }
        currentVision = snapshot
        currentTrailDots = trailTracker.update(
          snapshot,
          now,
          DOT_DIAMETER_PX
        )
        overlayView?.postInvalidate()
      }, frameHandler)
      activeProjection.registerCallback(object : MediaProjection.Callback() {
        override fun onStop() {
          isProjectionRunning = false
          currentVision = null
          overlayView?.postInvalidate()
          stopSelf()
        }
      }, frameHandler)
      virtualDisplay = activeProjection.createVirtualDisplay(
        "SantaClausAimFrames", width, height, metrics.densityDpi,
        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, frameHandler
      )
      isProjectionRunning = virtualDisplay != null
      isProjectionRunning
    } catch (_: SecurityException) {
      false
    } catch (_: RuntimeException) {
      false
    }
  }

  private fun closeProjection() {
    try { virtualDisplay?.release() } catch (_: RuntimeException) { }
    virtualDisplay = null
    try { imageReader?.setOnImageAvailableListener(null, null); imageReader?.close() } catch (_: RuntimeException) { }
    imageReader = null
    try { projection?.stop() } catch (_: RuntimeException) { }
    projection = null
    frameThread?.quitSafely()
    frameThread = null
    frameHandler = null
  }

  private fun attachOverlay() {
    if (overlayAttached || !Settings.canDrawOverlays(this)) return
    val view = overlayView ?: AimOverlayView().also { overlayView = it }
    val params = WindowManager.LayoutParams(
      WindowManager.LayoutParams.MATCH_PARENT,
      WindowManager.LayoutParams.MATCH_PARENT,
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
      WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
      PixelFormat.TRANSLUCENT
    ).apply {
      gravity = Gravity.TOP or Gravity.START
      // Keep pass-through touches within Android 12+'s maximum obscuring-opacity threshold.
      alpha = 0.7f
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }
    try {
      windowManager.addView(view, params)
      overlayAttached = true
      isRunning = true
    } catch (_: RuntimeException) { stopSelf() }
  }

  private fun detachOverlay() {
    val view = overlayView
    if (view != null && overlayAttached) {
      try { windowManager.removeView(view) } catch (_: RuntimeException) { }
      overlayAttached = false
    }
    isRunning = false
  }

  private fun attachBubble() {
    if (bubbleAttached) return
    if (!Settings.canDrawOverlays(this)) {
      isBubbleVisible = false
      stopSelf()
      return
    }
    val size = (42f * resources.displayMetrics.density).roundToInt()
    val view = bubbleView ?: BubbleView().also { bubbleView = it }
    val params = WindowManager.LayoutParams(
      size,
      size,
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
      PixelFormat.TRANSLUCENT
    ).apply {
      gravity = Gravity.TOP or Gravity.LEFT
      x = (16f * resources.displayMetrics.density).roundToInt()
      y = (120f * resources.displayMetrics.density).roundToInt()
    }
    try {
      windowManager.addView(view, params)
      bubbleParams = params
      bubbleAttached = true
      isBubbleVisible = true
    } catch (_: RuntimeException) {
      isBubbleVisible = false
      stopSelf()
    }
  }

  private fun detachBubble() {
    val view = bubbleView
    if (view != null && bubbleAttached) {
      try { windowManager.removeView(view) } catch (_: RuntimeException) { }
      bubbleAttached = false
    }
    bubbleParams = null
    isBubbleVisible = false
  }

  private fun moveBubble(view: View, deltaX: Float, deltaY: Float) {
    val params = bubbleParams ?: return
    val metrics = DisplayMetrics()
    @Suppress("DEPRECATION")
    windowManager.defaultDisplay.getRealMetrics(metrics)
    params.x = (params.x + deltaX.roundToInt()).coerceIn(0, (metrics.widthPixels - params.width).coerceAtLeast(0))
    params.y = (params.y + deltaY.roundToInt()).coerceIn(0, (metrics.heightPixels - params.height).coerceAtLeast(0))
    try { windowManager.updateViewLayout(view, params) } catch (_: RuntimeException) { }
  }

  private fun restoreOverlayIfRequested() {
    if (overlayRequestedVisible && isProjectionRunning && projection != null) attachOverlay()
  }

  private inner class BubbleView : View(this@SantaOverlayService) {
    private val density = resources.displayMetrics.density
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x7720252B.toInt(); style = Paint.Style.FILL }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xBBFFD54F.toInt(); style = Paint.Style.STROKE; strokeWidth = 1.5f * density }
    private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xDDFFF4C2.toInt(); style = Paint.Style.FILL }
    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var dragging = false

    override fun onDraw(canvas: Canvas) {
      super.onDraw(canvas)
      val inset = 2.5f * density
      canvas.drawCircle(width / 2f, height / 2f, width / 2f - inset, bubblePaint)
      canvas.drawCircle(width / 2f, height / 2f, width / 2f - 4f * density, accentPaint)
      canvas.drawCircle(width / 2f, height / 2f, 3f * density, centerPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          downRawX = event.rawX; downRawY = event.rawY
          lastRawX = event.rawX; lastRawY = event.rawY
          dragging = false
          return true
        }
        MotionEvent.ACTION_MOVE -> {
          val totalX = event.rawX - downRawX
          val totalY = event.rawY - downRawY
          if (hypot(totalX, totalY) > 8f * density) dragging = true
          if (dragging) {
            moveBubble(this, event.rawX - lastRawX, event.rawY - lastRawY)
            lastRawX = event.rawX; lastRawY = event.rawY
          }
          return true
        }
        MotionEvent.ACTION_UP -> {
          if (!dragging) {
            overlayRequestedVisible = true
            detachBubble()
            restoreOverlayIfRequested()
          }
          return true
        }
        MotionEvent.ACTION_CANCEL -> { dragging = false; return true }
      }
      return true
    }
  }

  private inner class AimOverlayView : View(this@SantaOverlayService) {
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF000000.toInt(); style = Paint.Style.FILL }
    private val dotRadius = DOT_RADIUS_PX

    override fun onDraw(canvas: Canvas) {
      super.onDraw(canvas)
      val snapshot = currentVision
      if (snapshot != null && width > 0 && height > 0) {
        val scaleX = width.toFloat() / snapshot.width
        val scaleY = height.toFloat() / snapshot.height
        for (point in currentTrailDots) {
          drawPoint(canvas, point.x * scaleX, point.y * scaleY)
        }
        snapshot.cue?.let { drawPoint(canvas, it.x * scaleX, it.y * scaleY) }
        for (ball in snapshot.objects) drawPoint(canvas, ball.x * scaleX, ball.y * scaleY)
      }
    }

    private fun drawPoint(canvas: Canvas, x: Float, y: Float) = canvas.drawCircle(x, y, dotRadius, dotPaint)

  }

  companion object {
    private const val FRAME_ANALYSIS_INTERVAL_MS = 120L
    private const val DOT_RADIUS_PX = 2.1f
    private const val DOT_DIAMETER_PX = DOT_RADIUS_PX * 2f
    const val ACTION_START = "expo.modules.santaoverlay.action.START"
    const val ACTION_STOP = "expo.modules.santaoverlay.action.STOP"
    const val ACTION_CAPTURE = "expo.modules.santaoverlay.action.CAPTURE"
    const val ACTION_MINIMIZE = "expo.modules.santaoverlay.action.MINIMIZE"
    const val ACTION_SHOW = "expo.modules.santaoverlay.action.SHOW"
    const val EXTRA_RESULT_CODE = "projection_result_code"
    const val EXTRA_RESULT_DATA = "projection_result_data"
    private const val CHANNEL_ID = "santa_aim_overlay"
    private const val NOTIFICATION_ID = 5811
    private const val STOP_REQUEST_CODE = 5812
    private const val MINIMIZE_REQUEST_CODE = 5813
    @Volatile var isRunning = false
      private set
    @Volatile var isBubbleVisible = false
      private set
    @Volatile var isProjectionRunning = false
      private set
  }
}
