package com.ahrenfullstop.stonevisioncounter.vision

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Stone counting pipeline. Kotlin port of prototype/count_stones.py — keep the
 * two in step-by-step sync when tuning. Only the fixed-after-tuning code path
 * is implemented here (MASK_MODE=union, R_EST_MODE=peaks, FLOOD_ON=image,
 * saddle-merge disabled, border-drop disabled); see the prototype for the
 * alternatives that were tried and rejected.
 *
 * Pipeline:
 *   1. downscale (work at <=WORK_MAX_DIM), grayscale, light blur
 *   2. foreground mask: background subtraction against top-hat AND median-blur
 *      estimates of the mat, unioned, Otsu-thresholded, polarity from the
 *      image histogram
 *   3. cleanup: open, close, fill holes; sparkle consolidation when blobs are
 *      speck-sized (transparent faceted stones)
 *   4. stone-scale estimate from the distance transform
 *   5. seeds -> watershed to split touching stones
 *   6. component filter: area band around the median stone + compactness
 *   7. output count + centroids in original image coordinates
 */
object StoneCounter {

    const val DEFAULT_SENSITIVITY = 50
    private const val WORK_MAX_DIM = 1400.0

    private const val PEAK_WIN_F = 0.5
    private const val MIN_PEAK_F = 0.40
    private const val MIN_FILL_RATIO = 0.40
    private const val MAX_ASPECT = 3.5
    private const val AREA_LO_F = 0.30
    private const val AREA_HI_F = 6.0

    data class StonePoint(val x: Float, val y: Float)

    data class CountResult(
        val count: Int,
        val centroids: List<StonePoint>,
        val stoneRadius: Float = 0f,
    )

    /**
     * Count stones in a top-down photo of stones on a plain matte surface.
     *
     * @param imageBgr 8-bit 3-channel (BGR) input image, any resolution.
     * @param sensitivity 0..100. Low = conservative (undercounts rather than
     *   invents stones); high = keeps smaller components, splits clumps more
     *   eagerly.
     */
    fun count(imageBgr: Mat, sensitivity: Int = DEFAULT_SENSITIVITY): CountResult {
        val sens = sensitivity.coerceIn(0, 100)
        var scale = 1.0
        val work: Mat
        val maxDim = max(imageBgr.rows(), imageBgr.cols()).toDouble()
        if (maxDim > WORK_MAX_DIM) {
            scale = WORK_MAX_DIM / maxDim
            work = Mat()
            Imgproc.resize(imageBgr, work, Size(), scale, scale, Imgproc.INTER_AREA)
        } else {
            work = imageBgr
        }

        val gray = Mat()
        Imgproc.cvtColor(work, gray, Imgproc.COLOR_BGR2GRAY)
        Imgproc.GaussianBlur(gray, gray, Size(5.0, 5.0), 0.0)

        var bw = foregroundMask(gray)

        val k3 = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))
        Imgproc.morphologyEx(bw, bw, Imgproc.MORPH_OPEN, k3)
        Imgproc.morphologyEx(bw, bw, Imgproc.MORPH_CLOSE, k3)
        bw = fillHoles(bw)

        if (Core.countNonZero(bw) == 0) return CountResult(0, emptyList(), 0f)

        var dist = Mat()
        Imgproc.distanceTransform(bw, dist, Imgproc.DIST_L2, 5)
        var rEst = stoneRadius(dist)
        if (rEst <= 0) return CountResult(0, emptyList(), 0f)

        // Sparkle case: transparent faceted stones binarize as clusters of tiny
        // specks — close with a kernel scaled to the speck cluster so the
        // pipeline sees one blob per stone. (Normal case: cr computes to 0 and
        // this consolidation step is skipped — CONSOL_F is fixed at 0.)
        if (rEst < 5.0) {
            val cr = round(max(3.0, rEst * 2.5)).toInt()
            val kc = Imgproc.getStructuringElement(
                Imgproc.MORPH_ELLIPSE, Size((2 * cr + 1).toDouble(), (2 * cr + 1).toDouble())
            )
            Imgproc.morphologyEx(bw, bw, Imgproc.MORPH_CLOSE, kc)
            bw = fillHoles(bw)
            dist = Mat()
            Imgproc.distanceTransform(bw, dist, Imgproc.DIST_L2, 5)
            rEst = stoneRadius(dist)
            if (rEst <= 0) return CountResult(0, emptyList(), 0f)
        }

        // Remove specks far below stone scale before seeding the watershed.
        // Single pass over the label buffer rather than one compare() per
        // component: raw noise components can number in the hundreds.
        run {
            val minArea0 = PI * (rEst * 0.35) * (rEst * 0.35)
            val labels = Mat()
            val stats = Mat()
            val centroids = Mat()
            val n = Imgproc.connectedComponentsWithStats(
                bw, labels, stats, centroids, 8, CvType.CV_32S
            )
            val keepLabel = BooleanArray(n)
            for (lab in 1 until n) {
                keepLabel[lab] = stats.get(lab, Imgproc.CC_STAT_AREA)[0] >= minArea0
            }
            val h = bw.rows()
            val w = bw.cols()
            val labelBuf = IntArray(h * w)
            labels.get(0, 0, labelBuf)
            val outBuf = ByteArray(h * w)
            for (i in labelBuf.indices) {
                val lab = labelBuf[i]
                if (lab > 0 && keepLabel[lab]) outBuf[i] = 0xFF.toByte()
            }
            val kept = Mat(bw.size(), CvType.CV_8U)
            kept.put(0, 0, outBuf)
            bw = kept
        }
        dist = Mat()
        Imgproc.distanceTransform(bw, dist, Imgproc.DIST_L2, 5)

        // --- Watershed seeds -----------------------------------------------
        val peakWin = max(
            3, round(rEst * (PEAK_WIN_F + 0.3 * (50 - sens) / 100.0)).toInt()
        )
        val minPeak = rEst * (MIN_PEAK_F + 0.20 * (50 - sens) / 100.0)
        val peaks = peakMarkers(dist, peakWin, minPeak)

        val seedLabels = Mat()
        val nSeeds = Imgproc.connectedComponents(peaks, seedLabels, 8, CvType.CV_32S)
        if (nSeeds <= 1) return CountResult(0, emptyList(), (rEst / scale).toFloat())

        // Watershed labels: 1 = definite background, 2.. = seeds, 0 = to flood.
        val markers = Mat()
        Core.add(seedLabels, Scalar(1.0), markers)
        markers.convertTo(markers, CvType.CV_32S)
        run {
            val bwMask = Mat()
            Core.compare(bw, Scalar(0.0), bwMask, Core.CMP_GT)
            val peaksZero = Mat()
            Core.compare(peaks, Scalar(0.0), peaksZero, Core.CMP_EQ)
            val toFlood = Mat()
            Core.bitwise_and(bwMask, peaksZero, toFlood)
            markers.setTo(Scalar(0.0), toFlood)
        }
        Imgproc.watershed(work, markers)

        // --- Final component filtering --------------------------------------
        val areas = HashMap<Int, Int>()
        run {
            val h = markers.rows()
            val w = markers.cols()
            val buf = IntArray(h * w)
            markers.get(0, 0, buf)
            for (v in buf) {
                if (v >= 2) areas[v] = (areas[v] ?: 0) + 1
            }
        }
        if (areas.isEmpty()) return CountResult(0, emptyList(), (rEst / scale).toFloat())

        val sortedAreas = areas.values.sorted()
        val med = sortedAreas[sortedAreas.size / 2].toDouble()
        val minFrac = AREA_LO_F - 0.22 * sens / 100.0
        val lo = max(9.0, med * minFrac)
        val hi = med * AREA_HI_F

        val centroidsOut = ArrayList<StonePoint>()
        for ((lab, area) in areas) {
            if (area < lo || area > hi) continue
            val m = Mat()
            Core.compare(markers, Scalar(lab.toDouble()), m, Core.CMP_EQ)

            val contours = ArrayList<MatOfPoint>()
            val hierarchy = Mat()
            Imgproc.findContours(
                m, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE
            )
            if (contours.isEmpty()) continue
            val biggest = contours.maxByOrNull { Imgproc.contourArea(it) } ?: continue

            val points2f = MatOfPoint2f(*biggest.toArray())
            val rect = Imgproc.minAreaRect(points2f)
            val rw = rect.size.width
            val rh = rect.size.height
            if (min(rw, rh) > 0 && max(rw, rh) / min(rw, rh) > MAX_ASPECT) continue
            if (rw * rh > 0 && area / (rw * rh) < MIN_FILL_RATIO) continue

            val moments = Imgproc.moments(m, true)
            if (moments.m00 == 0.0) continue
            centroidsOut.add(
                StonePoint(
                    (moments.m10 / moments.m00 / scale).toFloat(),
                    (moments.m01 / moments.m00 / scale).toFloat(),
                )
            )
        }

        return CountResult(centroidsOut.size, centroidsOut, (rEst / scale).toFloat())
    }

    /**
     * Stone-scale foreground via background subtraction: two complementary
     * background estimates of the mat, each Otsu-thresholded, unioned.
     *   - top-hat (morphological open/close): reaches the mat through the tiny
     *     gaps between stones, so it sees stones even inside dense piles where
     *     a median background cancels to the stones themselves;
     *   - median blur: tracks the mat faithfully elsewhere and catches pale
     *     stones whose top-hat residual falls below its Otsu threshold.
     */
    private fun foregroundMask(gray: Mat): Mat {
        val h = gray.rows()
        val w = gray.cols()
        var k = min(h, w) / 7
        if (k < 31) k = 31
        if (k % 2 == 0) k += 1

        // Polarity vote from the histogram: the mat dominates the frame, so
        // its level is the global median; stones are whichever side has more
        // mass away from it.
        val mat = grayMedian(gray)
        val dev = Mat()
        Core.absdiff(gray, Scalar(mat.toDouble()), dev)
        val t0 = max(Imgproc.threshold(dev, Mat(), 0.0, 255.0, Imgproc.THRESH_BINARY + Imgproc.THRESH_OTSU), 10.0)

        val g16 = Mat()
        gray.convertTo(g16, CvType.CV_16S)
        val matMat16 = Mat(gray.size(), CvType.CV_16S, Scalar(mat.toDouble()))
        val gMinusMat = Mat()
        Core.subtract(g16, matMat16, gMinusMat)
        val matMinusG = Mat()
        Core.subtract(matMat16, g16, matMinusG)
        val brightStones = countAbove(gMinusMat, t0) >= countAbove(matMinusG, t0)

        val kern = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(k.toDouble(), k.toDouble()))

        val thBg = Mat()
        Imgproc.morphologyEx(gray, thBg, if (brightStones) Imgproc.MORPH_OPEN else Imgproc.MORPH_CLOSE, kern)
        val thBg16 = Mat()
        thBg.convertTo(thBg16, CvType.CV_16S)
        val thResid = Mat()
        if (brightStones) Core.subtract(g16, thBg16, thResid) else Core.subtract(thBg16, g16, thResid)

        val mdBg = Mat()
        Imgproc.medianBlur(gray, mdBg, k)
        val mdBg16 = Mat()
        mdBg.convertTo(mdBg16, CvType.CV_16S)
        val mdResid = Mat()
        if (brightStones) Core.subtract(g16, mdBg16, mdResid) else Core.subtract(mdBg16, g16, mdResid)

        val mask = Mat.zeros(gray.size(), CvType.CV_8U)
        for (resid in listOf(thResid, mdResid)) {
            val r8 = clipTo8U(resid)
            val t = Imgproc.threshold(r8, Mat(), 0.0, 255.0, Imgproc.THRESH_BINARY + Imgproc.THRESH_OTSU)
            val effT = max(t, 10.0)
            val bin = Mat()
            Imgproc.threshold(r8, bin, effT, 255.0, Imgproc.THRESH_BINARY)
            Core.bitwise_or(mask, bin, mask)
        }
        return mask
    }

    /** Median gray level (0..255) via histogram, since OpenCV has no direct median. */
    private fun grayMedian(gray: Mat): Int {
        val hist = Mat()
        val images = listOf(gray)
        val channels = MatOfInt(0)
        val histSize = MatOfInt(256)
        val ranges = MatOfFloat(0f, 256f)
        Imgproc.calcHist(images, channels, Mat(), hist, histSize, ranges)
        val total = gray.rows().toLong() * gray.cols().toLong()
        val half = total / 2.0
        var cum = 0.0
        for (i in 0 until 256) {
            cum += hist.get(i, 0)[0]
            if (cum >= half) return i
        }
        return 255
    }

    /** Count of pixels in a signed (CV_16S) residual strictly above [t]. */
    private fun countAbove(residual16: Mat, t: Double): Int {
        val mask = Mat()
        Imgproc.threshold(residual16, mask, t, 255.0, Imgproc.THRESH_BINARY)
        return Core.countNonZero(mask)
    }

    /** Clip a signed 16-bit residual to [0,255] and convert to 8-bit. */
    private fun clipTo8U(residual16: Mat): Mat {
        val loClipped = Mat()
        Imgproc.threshold(residual16, loClipped, 0.0, 0.0, Imgproc.THRESH_TOZERO)
        val hiClipped = Mat()
        Imgproc.threshold(loClipped, hiClipped, 255.0, 255.0, Imgproc.THRESH_TRUNC)
        val r8 = Mat()
        hiClipped.convertTo(r8, CvType.CV_8U)
        return r8
    }

    private fun fillHoles(bw: Mat): Mat {
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        Imgproc.findContours(bw, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
        val filled = Mat.zeros(bw.size(), CvType.CV_8U)
        Imgproc.drawContours(filled, contours, -1, Scalar(255.0), -1)
        return filled
    }

    /** Local maxima of the distance transform as a 0/255 mask. */
    private fun peakMarkers(dist: Mat, win: Int, minHeight: Double): Mat {
        val k = Imgproc.getStructuringElement(
            Imgproc.MORPH_ELLIPSE, Size((2 * win + 1).toDouble(), (2 * win + 1).toDouble())
        )
        val localMax = Mat()
        Imgproc.dilate(dist, localMax, k)

        val isMax = Mat()
        Core.compare(dist, localMax, isMax, Core.CMP_GE) // dist >= localMax (equality on the peak pixel itself)
        val isTall = Mat()
        Imgproc.threshold(dist, isTall, minHeight, 255.0, Imgproc.THRESH_BINARY)
        isTall.convertTo(isTall, CvType.CV_8U)

        val peaks = Mat()
        Core.bitwise_and(isMax, isTall, peaks)
        val k5 = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(5.0, 5.0))
        Imgproc.morphologyEx(peaks, peaks, Imgproc.MORPH_CLOSE, k5)
        return peaks
    }

    /** Typical stone radius (px): median of local-max distance-transform heights. */
    private fun stoneRadius(dist: Mat): Double {
        val peaks = peakMarkers(dist, 5, 2.0)
        val h = dist.rows()
        val w = dist.cols()
        val distBuf = FloatArray(h * w)
        dist.get(0, 0, distBuf)
        val peakBuf = ByteArray(h * w)
        peaks.get(0, 0, peakBuf)
        val heights = ArrayList<Float>()
        for (i in distBuf.indices) {
            if (peakBuf[i].toInt() != 0) heights.add(distBuf[i])
        }
        if (heights.isEmpty()) return 0.0
        heights.sort()
        return heights[heights.size / 2].toDouble()
    }
}
