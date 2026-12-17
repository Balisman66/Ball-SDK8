package expo.modules.santaoverlay

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import expo.modules.kotlin.activityresult.AppContextActivityResultContract
import expo.modules.kotlin.activityresult.AppContextActivityResultLauncher
import expo.modules.kotlin.functions.Coroutine
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition

private data class ProjectionConsentResult(val resultCode: Int, val data: Intent?)

private class ProjectionConsentContract : AppContextActivityResultContract<Int, ProjectionConsentResult> {
  override fun createIntent(context: Context, input: Int): Intent =
    (context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager)
      .createScreenCaptureIntent()

  override fun parseResult(input: Int, resultCode: Int, intent: Intent?): ProjectionConsentResult =
    ProjectionConsentResult(resultCode, intent)
}

class SantaAimOverlayModule : Module() {
  private lateinit var projectionLauncher: AppContextActivityResultLauncher<Int, ProjectionConsentResult>

  override fun definition() = ModuleDefinition {
    Name("SantaAimOverlay")

    RegisterActivityContracts {
      projectionLauncher = registerForActivityResult(ProjectionConsentContract())
    }

    AsyncFunction("getStatus") {
      val context = appContext.reactContext ?: appContext.applicationContext
      mapOf(
        "platformSupported" to true,
        "overlayPermissionGranted" to Settings.canDrawOverlays(context),
        "overlayRunning" to SantaOverlayService.isRunning,
        "floatingControlVisible" to SantaOverlayService.isBubbleVisible,
        "screenCaptureRunning" to SantaOverlayService.isProjectionRunning
      )
    }

    AsyncFunction("openOverlaySettings") {
      val context = appContext.reactContext ?: appContext.applicationContext
      val intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}")
      ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      context.startActivity(intent)
    }

    AsyncFunction("requestScreenCapture") Coroutine { ->
      val consent = projectionLauncher.launch(0)
      if (consent.resultCode != Activity.RESULT_OK || consent.data == null) return@Coroutine false
      val context = appContext.reactContext ?: appContext.applicationContext
      val intent = Intent(context, SantaOverlayService::class.java)
        .setAction(SantaOverlayService.ACTION_CAPTURE)
        .putExtra(SantaOverlayService.EXTRA_RESULT_CODE, consent.resultCode)
        .putExtra(SantaOverlayService.EXTRA_RESULT_DATA, consent.data)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
      else context.startService(intent)
      true
    }

    AsyncFunction("startOverlay") {
      val context = appContext.reactContext ?: appContext.applicationContext
      if (!Settings.canDrawOverlays(context)) throw IllegalStateException("امنح إذن الظهور فوق التطبيقات أولًا.")
      if (!SantaOverlayService.isProjectionRunning) {
        throw IllegalStateException("امنح موافقة التقاط الشاشة لهذه الجلسة قبل تشغيل مؤشر الهدف.")
      }
      val intent = Intent(context, SantaOverlayService::class.java).setAction(SantaOverlayService.ACTION_START)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
      else context.startService(intent)
    }

    AsyncFunction("minimizeOverlay") {
      val context = appContext.reactContext ?: appContext.applicationContext
      if (!SantaOverlayService.isProjectionRunning ||
        (!SantaOverlayService.isRunning && !SantaOverlayService.isBubbleVisible)) {
        throw IllegalStateException("لا توجد جلسة تصويب نشطة لتصغيرها.")
      }
      context.startService(Intent(context, SantaOverlayService::class.java).setAction(SantaOverlayService.ACTION_MINIMIZE))
    }

    AsyncFunction("showOverlay") {
      val context = appContext.reactContext ?: appContext.applicationContext
      if (!Settings.canDrawOverlays(context)) throw IllegalStateException("إذن الظهور فوق التطبيقات غير متاح.")
      if (!SantaOverlayService.isProjectionRunning ||
        (!SantaOverlayService.isRunning && !SantaOverlayService.isBubbleVisible)) {
        throw IllegalStateException("جلسة التقاط الشاشة أو خدمة التراكب غير نشطة؛ أعد تشغيلها من التطبيق.")
      }
      context.startService(Intent(context, SantaOverlayService::class.java).setAction(SantaOverlayService.ACTION_SHOW))
    }

    AsyncFunction("stopOverlay") {
      val context = appContext.reactContext ?: appContext.applicationContext
      context.stopService(Intent(context, SantaOverlayService::class.java))
    }
  }

}
