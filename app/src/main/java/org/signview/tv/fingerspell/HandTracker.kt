package org.signview.tv.fingerspell

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.LifecycleOwner
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import java.util.concurrent.Executors

/**
 * Camera frames in, hand landmarks out, all on the device. Uses the front camera if
 * there is one, else a USB webcam, else any camera.
 */
class HandTracker(
    private val context: Context,
    private val owner: LifecycleOwner,
    private val onFrame: (Seen) -> Unit,
    private val onError: (String) -> Unit,
) {
    /**
     * One analysed frame. [picture]: upright, as the camera saw it (mirror it to show a
     * front camera like a mirror). [landmarks]: 21 points in [picture] pixels, or null.
     */
    class Seen(val picture: Bitmap, val mirrored: Boolean, val landmarks: FloatArray?, val rightLabel: Boolean, val time: Long)

    private val executor = Executors.newSingleThreadExecutor()
    private var landmarker: HandLandmarker? = null
    private var provider: ProcessCameraProvider? = null
    @Volatile private var stopped = false

    fun start() {
        executor.execute {
            try {
                landmarker = HandLandmarker.createFromOptions(context, HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath("fingerspell/hand_landmarker.task").build())
                    .setRunningMode(RunningMode.VIDEO)
                    .setNumHands(1)
                    .setMinHandDetectionConfidence(0.5f)
                    .setMinTrackingConfidence(0.5f)
                    .build())
            } catch (e: Throwable) {
                onError("The hand tracker could not start: ${e.message}")
                return@execute
            }
        }
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val p = future.get().also { provider = it }
                val infos = p.availableCameraInfos
                if (infos.isEmpty()) { onError("No camera found. Plug a USB webcam into the TV."); return@addListener }
                val chosen = infos.firstOrNull { it.lensFacing == CameraSelector.LENS_FACING_FRONT }
                    ?: infos.firstOrNull { it.lensFacing == CameraSelector.LENS_FACING_EXTERNAL }
                    ?: infos.first()
                val mirrored = chosen.lensFacing != CameraSelector.LENS_FACING_BACK
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(640, 480))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                analysis.setAnalyzer(executor) { image -> analyse(image, mirrored) }
                p.unbindAll()
                p.bindToLifecycle(owner, chosen.cameraSelector, analysis)
            } catch (e: Throwable) {
                onError("The camera could not start: ${e.message ?: e.javaClass.simpleName}. Another app (Teams?) may be using it.")
            }
        }, context.mainExecutor)
    }

    private fun analyse(image: ImageProxy, mirrored: Boolean) {
        try {
            if (stopped) return
            val raw = image.toBitmap()
            val rotation = image.imageInfo.rotationDegrees
            val upright = if (rotation == 0) raw else
                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
            val time = SystemClock.uptimeMillis()
            var points: FloatArray? = null
            var right = false
            landmarker?.let { lm ->
                val result = lm.detectForVideo(BitmapImageBuilder(upright).build(), time)
                val hand = result.landmarks().firstOrNull()
                if (hand != null && hand.size == 21) {
                    val w = upright.width.toFloat(); val h = upright.height.toFloat()
                    points = FloatArray(63).also { p ->
                        hand.forEachIndexed { i, l -> p[3 * i] = l.x() * w; p[3 * i + 1] = l.y() * h; p[3 * i + 2] = l.z() * w }
                    }
                    right = result.handedness().firstOrNull()?.firstOrNull()?.categoryName() == "Right"
                }
            }
            onFrame(Seen(upright, mirrored, points, right, time))
        } catch (e: Throwable) {
            onError("Hand tracking stopped: ${e.message ?: e.javaClass.simpleName}")
            stopped = true
        } finally {
            image.close()
        }
    }

    fun stop() {
        stopped = true
        runCatching { provider?.unbindAll() }
        executor.execute { runCatching { landmarker?.close() }; landmarker = null }
        executor.shutdown()
    }
}
