package com.ahrenfullstop.stonevisioncounter.vision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.camera.core.ImageProxy
import androidx.exifinterface.media.ExifInterface
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.io.File

/** Bitmap/ImageProxy <-> OpenCV Mat conversions used by the camera and result screens. */
object ImageConversion {

    /**
     * Decode a captured JPEG and apply its EXIF orientation, since CameraX
     * (like most camera pipelines) records physical sensor orientation as
     * EXIF metadata rather than rotating pixel data — BitmapFactory ignores
     * that tag on its own.
     */
    fun loadUprightBitmap(file: File): Bitmap {
        val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            ?: error("failed to decode $file")
        val orientation = ExifInterface(file.absolutePath)
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    /** Decode an already-upright Bitmap (EXIF rotation applied) into a BGR Mat. */
    fun bitmapToBgrMat(bitmap: Bitmap): Mat {
        val rgba = Mat()
        Utils.bitmapToMat(bitmap, rgba)
        val bgr = Mat()
        Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
        return bgr
    }

    fun bgrMatToBitmap(bgr: Mat): Bitmap {
        val rgba = Mat()
        Imgproc.cvtColor(bgr, rgba, Imgproc.COLOR_BGR2RGBA)
        val bitmap = Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(rgba, bitmap)
        return bitmap
    }

    /**
     * Extract just the luminance plane of a YUV_420_888 camera frame as a
     * grayscale Mat, upright (rotated per the frame's reported orientation).
     * Used for the live preview's rough count: the algorithm converts to
     * grayscale internally anyway, so skipping full YUV->RGB conversion on
     * every analyzed frame keeps the live pass cheap.
     */
    fun ImageProxy.toUprightGrayMat(): Mat {
        val plane = planes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val w = width
        val h = height
        val gray = Mat(h, w, CvType.CV_8UC1)

        if (pixelStride == 1 && rowStride == w) {
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            gray.put(0, 0, bytes)
        } else {
            val out = ByteArray(w * h)
            val rowBytes = ByteArray(rowStride)
            for (row in 0 until h) {
                buffer.position(row * rowStride)
                val n = minOf(rowStride, buffer.remaining())
                buffer.get(rowBytes, 0, n)
                for (col in 0 until w) {
                    out[row * w + col] = rowBytes[col * pixelStride]
                }
            }
            gray.put(0, 0, out)
        }

        return rotateMat(gray, imageInfo.rotationDegrees)
    }

    /** Grayscale Mat as a fake 3-channel BGR Mat (for StoneCounter's watershed step). */
    fun grayToBgr(gray: Mat): Mat {
        val bgr = Mat()
        Imgproc.cvtColor(gray, bgr, Imgproc.COLOR_GRAY2BGR)
        return bgr
    }

    fun rotateMat(mat: Mat, degrees: Int): Mat {
        val normalized = ((degrees % 360) + 360) % 360
        if (normalized == 0) return mat
        val out = Mat()
        val code = when (normalized) {
            90 -> Core.ROTATE_90_CLOCKWISE
            180 -> Core.ROTATE_180
            270 -> Core.ROTATE_90_COUNTERCLOCKWISE
            else -> return mat
        }
        Core.rotate(mat, out, code)
        return out
    }
}
