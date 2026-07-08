package com.ahrenfullstop.stonevisioncounter.vision

import nu.pattern.OpenCV
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import java.io.File
import kotlin.random.Random

/**
 * JVM tests for the real StoneCounter algorithm, running against the desktop
 * OpenCV build (org.openpnp:opencv — same org.opencv.* API as the Android AAR
 * StoneCounter is compiled against, see app/build.gradle.kts). This lets the
 * Kotlin port be verified directly, without an Android emulator, against both
 * synthetic test images and the real gemstone photos in samples/.
 *
 * Keep in sync with prototype/test_counting.py's expectations where the two
 * overlap — this is the same algorithm, ported.
 */
class StoneCounterTest {

    companion object {
        @BeforeClass
        @JvmStatic
        fun loadOpenCv() {
            OpenCV.loadLocally()
        }

        private val SAMPLES_DIR: File by lazy {
            var dir: File = File("").absoluteFile
            while (!File(dir, "samples").isDirectory) {
                dir = dir.parentFile ?: break
            }
            File(dir, "samples")
        }
    }

    // --- Synthetic circles: simple, dependency-free sanity checks -----------

    private fun blankMat(w: Int = 900, h: Int = 700, matLevel: Double = 40.0): Mat {
        val m = Mat(h, w, org.opencv.core.CvType.CV_8UC3, Scalar(matLevel, matLevel, matLevel))
        return m
    }

    private fun drawStone(img: Mat, cx: Int, cy: Int, r: Int, level: Double = 190.0) {
        Imgproc.circle(img, Point(cx.toDouble(), cy.toDouble()), r, Scalar(level, level, level), -1)
        Imgproc.circle(
            img, Point((cx - r * 0.3).toInt().toDouble(), (cy - r * 0.3).toInt().toDouble()),
            maxOf(1, r / 3), Scalar(level + 35, level + 35, level + 35), -1
        )
    }

    @Test
    fun singleStone_countsOne() {
        val img = blankMat()
        drawStone(img, 450, 350, 40)
        Imgproc.GaussianBlur(img, img, Size(3.0, 3.0), 0.0)
        val result = StoneCounter.count(img)
        assertEquals(1, result.count)
    }

    @Test
    fun emptyMat_countsZero() {
        val img = blankMat()
        val result = StoneCounter.count(img)
        assertEquals(0, result.count)
    }

    @Test
    fun separatedStones_exactCount() {
        val rng = Random(42)
        val img = blankMat(1200, 900)
        val placed = ArrayList<Triple<Int, Int, Int>>()
        var attempts = 0
        while (placed.size < 25 && attempts < 5000) {
            attempts++
            val r = 22
            val x = rng.nextInt(r + 20, 1200 - r - 20)
            val y = rng.nextInt(r + 20, 900 - r - 20)
            if (placed.none { (px, py, _) -> (px - x) * (px - x) + (py - y) * (py - y) < (2 * r + 12) * (2 * r + 12) }) {
                placed.add(Triple(x, y, r))
            }
        }
        for ((x, y, r) in placed) drawStone(img, x, y, r)
        Imgproc.GaussianBlur(img, img, Size(3.0, 3.0), 0.0)
        val result = StoneCounter.count(img)
        assertEquals(placed.size, result.count)
    }

    @Test
    fun darkStonesOnLightMat_alsoWorks() {
        val img = blankMat(matLevel = 225.0) // default 900x700
        val rng = Random(7)
        val placed = ArrayList<Pair<Int, Int>>()
        var attempts = 0
        while (placed.size < 15 && attempts < 5000) {
            attempts++
            val x = rng.nextInt(60, 840)
            val y = rng.nextInt(60, 640)
            if (placed.none { (px, py) -> (px - x) * (px - x) + (py - y) * (py - y) < 70 * 70 }) {
                placed.add(x to y)
            }
        }
        for ((x, y) in placed) {
            Imgproc.circle(img, Point(x.toDouble(), y.toDouble()), 25, Scalar(60.0, 60.0, 60.0), -1)
        }
        Imgproc.GaussianBlur(img, img, Size(3.0, 3.0), 0.0)
        val result = StoneCounter.count(img)
        assertEquals(placed.size, result.count)
    }

    @Test
    fun centroidsLandInsideFrame() {
        val img = blankMat()
        drawStone(img, 450, 350, 35)
        drawStone(img, 200, 200, 30)
        val result = StoneCounter.count(img)
        for (p in result.centroids) {
            assertTrue(p.x in 0f..900f)
            assertTrue(p.y in 0f..700f)
        }
    }

    // --- Real gemstone photos -------------------------------------------------

    private fun loadSample(name: String): Mat {
        val file = File(SAMPLES_DIR, name)
        assertTrue("missing sample $file (is samples/ populated?)", file.exists())
        val img = Imgcodecs.imread(file.absolutePath)
        assertTrue("failed to decode $file", !img.empty())
        return img
    }

    @Test
    fun realSample_178pcsTray() {
        val img = loadSample("white_mat_178pcs.png")
        val result = StoneCounter.count(img)
        assertTrue("expected 145..180, got ${result.count}", result.count in 145..180)
    }

    @Test
    fun realSample_batch3() {
        val img = loadSample("white_mat_batch3.png")
        val result = StoneCounter.count(img)
        assertTrue("expected 70..80, got ${result.count}", result.count in 70..80)
    }

    @Test
    fun sensitivitySlider_higherSensitivityNeverDecreasesCount() {
        // Higher sensitivity keeps smaller components and splits clumps more
        // eagerly, so it should never find *fewer* stones than a lower
        // setting on the same image.
        val img = loadSample("white_mat_batch3.png")
        val low = StoneCounter.count(img, sensitivity = 20).count
        val mid = StoneCounter.count(img, sensitivity = 50).count
        val high = StoneCounter.count(img, sensitivity = 80).count
        assertTrue("low=$low mid=$mid high=$high", low <= mid && mid <= high)
    }
}
