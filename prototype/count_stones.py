"""Stone counting pipeline (Python prototype).

Reference implementation of the algorithm that ships in the Android app
(`StoneCounter.kt`). Keep the two in step-by-step sync: every stage here maps
1:1 onto an OpenCV call available in the Java/Kotlin API.

Pipeline:
  1. downscale (work at <=1400px), grayscale, light blur
  2. foreground mask: background subtraction against a large-kernel estimate
     of the mat (median blur and/or morphological top-hat), Otsu threshold on
     the residual, polarity chosen from the image histogram
  3. cleanup: open, close, fill holes; sparkle consolidation when the blobs
     are speck-sized (transparent faceted stones)
  4. stone-scale estimate from the distance transform
  5. seeds -> watershed to split touching stones (optional saddle merge to
     undo over-segmentation)
  6. component filter: area band around the median stone + compactness
  7. output count + centroids in original image coordinates
"""

from __future__ import annotations

import dataclasses

import cv2
import numpy as np

DEFAULT_SENSITIVITY = 50
WORK_MAX_DIM = 1400  # px; full-res stills are downscaled to this for analysis

# --- Strategy knobs (fixed after tuning; sensitivity is the only user knob) --
MASK_MODE = "union"    # 'median' | 'tophat' | 'union'
R_EST_MODE = "peaks"   # 'peaks' (median local-max height) | 'blobmax'
PEAK_WIN_F = 0.5       # seed local-max window, fraction of stone radius
MIN_PEAK_F = 0.40      # minimum seed height, fraction of stone radius
CONSOL_F = 0.0         # fragment-consolidation close radius (fraction of r); 0=off
MERGE_RATIO = 1.1      # saddle >= ratio*min(peaks) => merge regions; >1 disables
OTSU_SCALE = 1.0       # residual threshold = OTSU_SCALE * Otsu (floor 10)
MIN_FILL_RATIO = 0.40  # component area / min-area-rect area (compactness)
MAX_ASPECT = 3.5       # max elongation of a stone component
AREA_LO_F = 0.30       # min area, fraction of median region area (at sens 50)
AREA_HI_F = 6.0        # max area, multiple of median region area
BORDER_DROP = False    # drop components touching the frame border (junk guard)
FLOOD_ON = "image"     # watershed relief: 'image' (photo gradients) | 'dist'


@dataclasses.dataclass
class CountResult:
    count: int
    centroids: list[tuple[float, float]]  # (x, y) in input-image pixels
    stone_radius: float = 0.0             # estimated typical stone radius (input px)
    mask: np.ndarray | None = None        # labeled stones at work scale (debug)


def _foreground_mask(gray: np.ndarray) -> np.ndarray:
    """Stone-scale foreground via background subtraction.

    Two complementary background estimates of the mat, each Otsu-thresholded,
    unioned (per MASK_MODE):
      - top-hat (morphological open/close): reaches the mat through the tiny
        gaps between stones, so it sees stones even inside dense piles where
        a median background cancels to the stones themselves;
      - median blur: tracks the mat faithfully elsewhere and catches pale
        stones whose top-hat residual falls below its Otsu threshold.
    Both leave mat gradients, soft shadows and flat large objects (trays) in
    the background, so only stone-scale detail survives thresholding.
    """
    h, w = gray.shape
    k = min(h, w) // 7
    k = max(31, k | 1)  # big enough to span several stones

    # Polarity vote from the histogram: the mat dominates the frame, so its
    # level is the global median; stones are whichever side has more mass
    # away from it. (Voting on residual masses instead would fail: closing
    # also fills the small dark gaps *between* bright stones.)
    mat = float(np.median(gray))
    dev = cv2.absdiff(gray, np.full_like(gray, int(round(mat))))
    t0, _ = cv2.threshold(dev, 0, 255, cv2.THRESH_BINARY + cv2.THRESH_OTSU)
    t0 = max(t0, 10.0)
    g = gray.astype(np.int16)
    bright_stones = int((g - mat > t0).sum()) >= int((mat - g > t0).sum())

    residuals = []
    kern = cv2.getStructuringElement(cv2.MORPH_RECT, (k, k))
    if MASK_MODE in ("tophat", "union"):
        op = cv2.MORPH_OPEN if bright_stones else cv2.MORPH_CLOSE
        th_bg = cv2.morphologyEx(gray, op, kern).astype(np.int16)
        residuals.append((g - th_bg) if bright_stones else (th_bg - g))
    if MASK_MODE in ("median", "union"):
        md_bg = cv2.medianBlur(gray, k).astype(np.int16)
        residuals.append((g - md_bg) if bright_stones else (md_bg - g))

    mask = np.zeros(gray.shape, bool)
    for resid in residuals:
        r8 = np.clip(resid, 0, 255).astype(np.uint8)
        t, _ = cv2.threshold(r8, 0, 255, cv2.THRESH_BINARY + cv2.THRESH_OTSU)
        mask |= r8 > max(t * OTSU_SCALE, 10.0)
    return mask.astype(np.uint8) * 255


def _fill_holes(bw: np.ndarray) -> np.ndarray:
    contours, _ = cv2.findContours(bw, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
    filled = np.zeros_like(bw)
    cv2.drawContours(filled, contours, -1, 255, cv2.FILLED)
    return filled


def _peak_markers(dist: np.ndarray, win: int, min_height: float) -> np.ndarray:
    """Local maxima of the distance transform as a uint8 mask."""
    k = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (2 * win + 1, 2 * win + 1))
    local_max = cv2.dilate(dist, k)
    peaks = ((dist >= local_max - 1e-6) & (dist >= min_height)).astype(np.uint8)
    # Merge plateau fragments of the same peak
    return cv2.morphologyEx(
        peaks, cv2.MORPH_CLOSE, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (5, 5)))


def _stone_radius(bw: np.ndarray, dist: np.ndarray) -> float:
    """Typical stone radius estimate (px) per R_EST_MODE."""
    if R_EST_MODE == "blobmax":
        n, labels = cv2.connectedComponents(bw)
        if n <= 1:
            return 0.0
        maxima = np.zeros(n, np.float64)
        np.maximum.at(maxima, labels.ravel(), dist.ravel())
        maxima = maxima[1:]
        maxima = maxima[maxima >= 2.0]
        return float(np.median(maxima)) if maxima.size else 0.0
    peaks = _peak_markers(dist, win=5, min_height=2.0)
    heights = dist[peaks > 0]
    return float(np.median(heights)) if heights.size else 0.0


def _saddle_merge(markers: np.ndarray, dist: np.ndarray, ratio: float) -> np.ndarray:
    """Merge adjacent watershed regions split by a too-high saddle.

    markers: watershed output (-1 boundaries, 1 background, >=2 regions).
    For every pair of adjacent regions, saddle = max distance-transform value
    on their shared boundary. If saddle >= ratio * min(peakA, peakB), the pair
    is one stone split by a cosmetic dent, not two stones meeting at a neck —
    merge them (union-find, cascading).
    """
    if ratio > 1.0:
        return markers
    h, w = markers.shape
    n = int(markers.max()) + 1

    peak = np.zeros(n, np.float64)
    valid = markers >= 2
    np.maximum.at(peak, markers[valid].ravel(), dist[valid].ravel())

    saddles: dict[tuple[int, int], float] = {}
    bys, bxs = np.nonzero(markers == -1)
    for y, x in zip(bys.tolist(), bxs.tolist()):
        y0, y1 = max(0, y - 1), min(h, y + 2)
        x0, x1 = max(0, x - 1), min(w, x + 2)
        nb = markers[y0:y1, x0:x1]
        labs = np.unique(nb[nb >= 2])
        if len(labs) < 2:
            continue
        d = float(dist[y, x])
        for i in range(len(labs)):
            for j in range(i + 1, len(labs)):
                key = (int(labs[i]), int(labs[j]))
                if saddles.get(key, -1.0) < d:
                    saddles[key] = d

    parent = list(range(n))

    def find(a: int) -> int:
        while parent[a] != a:
            parent[a] = parent[parent[a]]
            a = parent[a]
        return a

    for (a, b), s in sorted(saddles.items(), key=lambda kv: -kv[1]):
        ra, rb = find(a), find(b)
        if ra != rb and s >= ratio * min(peak[ra], peak[rb]):
            parent[rb] = ra
            peak[ra] = max(peak[ra], peak[rb])

    lut = np.arange(n, dtype=np.int32)
    for lab in range(2, n):
        lut[lab] = find(lab)
    out = markers.copy()
    out[valid] = lut[markers[valid]]
    return out


def count_stones(image_bgr: np.ndarray,
                 sensitivity: int = DEFAULT_SENSITIVITY,
                 return_mask: bool = False) -> CountResult:
    """Count stones in a top-down photo of stones on a plain matte surface.

    sensitivity 0..100:
      low  -> conservative (stricter noise/size rejection, undercounts rather
              than inventing stones)
      high -> aggressive (keeps smaller components, splits clumps more eagerly)
    """
    sensitivity = max(0, min(100, sensitivity))
    scale = 1.0
    work = image_bgr
    if max(image_bgr.shape[:2]) > WORK_MAX_DIM:
        scale = WORK_MAX_DIM / max(image_bgr.shape[:2])
        work = cv2.resize(image_bgr, None, fx=scale, fy=scale,
                          interpolation=cv2.INTER_AREA)

    gray = cv2.cvtColor(work, cv2.COLOR_BGR2GRAY)
    gray = cv2.GaussianBlur(gray, (5, 5), 0)

    bw = _foreground_mask(gray)

    # Basic cleanup: drop 1-2px specks, bridge tiny gaps inside a stone.
    k3 = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (3, 3))
    bw = cv2.morphologyEx(bw, cv2.MORPH_OPEN, k3)
    bw = cv2.morphologyEx(bw, cv2.MORPH_CLOSE, k3)
    bw = _fill_holes(bw)

    if not bw.any():
        return CountResult(0, [], 0.0, bw if return_mask else None)

    dist = cv2.distanceTransform(bw, cv2.DIST_L2, 5)
    r_est = _stone_radius(bw, dist)
    if r_est <= 0:
        return CountResult(0, [], 0.0, bw if return_mask else None)

    # Scale-aware consolidation. Sparkle case (r_est < 5): transparent faceted
    # stones binarize as clusters of tiny specks — close with a kernel scaled
    # to the speck cluster. Otherwise optional mild close for fragmented pale
    # stones (CONSOL_F).
    cr = int(round(max(3, r_est * 2.5))) if r_est < 5.0 else int(round(r_est * CONSOL_F))
    if cr >= 1:
        kc = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (2 * cr + 1, 2 * cr + 1))
        bw = cv2.morphologyEx(bw, cv2.MORPH_CLOSE, kc)
        bw = _fill_holes(bw)
        dist = cv2.distanceTransform(bw, cv2.DIST_L2, 5)
        r_est = _stone_radius(bw, dist)
        if r_est <= 0:
            return CountResult(0, [], 0.0, bw if return_mask else None)

    # Remove specks far below stone scale before seeding the watershed.
    min_area0 = np.pi * (r_est * 0.35) ** 2
    n, labels, stats, _ = cv2.connectedComponentsWithStats(bw)
    keep = np.zeros(n, np.uint8)
    keep[1:] = (stats[1:, cv2.CC_STAT_AREA] >= min_area0).astype(np.uint8)
    keep[0] = 0
    bw = keep[labels] * 255
    dist = cv2.distanceTransform(bw, cv2.DIST_L2, 5)

    # --- Watershed seeds -----------------------------------------------------
    peak_win = max(3, int(round(r_est * (PEAK_WIN_F + 0.3 * (50 - sensitivity) / 100))))
    min_peak = r_est * (MIN_PEAK_F + 0.20 * (50 - sensitivity) / 100)
    peaks = _peak_markers(dist, win=peak_win, min_height=min_peak)

    n_markers, markers = cv2.connectedComponents(peaks)
    if n_markers <= 1:
        return CountResult(0, [], r_est / scale, bw if return_mask else None)

    # Watershed labels: 1 = definite background, 2.. = seeds, 0 = to flood.
    markers = markers + 1
    markers[(bw > 0) & (peaks == 0)] = 0
    markers = markers.astype(np.int32)
    if FLOOD_ON == "dist":
        # Flood on the distance-transform relief: splitting becomes purely
        # geometric (necks between stones), immune to stones that show no
        # visible edge where they touch.
        dnorm = cv2.normalize(dist, None, 0, 255, cv2.NORM_MINMAX).astype(np.uint8)
        relief = cv2.cvtColor(255 - dnorm, cv2.COLOR_GRAY2BGR)
        cv2.watershed(relief, markers)
    else:
        cv2.watershed(work, markers)

    markers = _saddle_merge(markers, dist, MERGE_RATIO)

    # --- Final component filtering ------------------------------------------
    areas: dict[int, int] = {}
    flat = markers.ravel()
    counts = np.bincount(flat[flat >= 2])
    for lab in range(2, counts.size):
        if counts[lab] > 0:
            areas[lab] = int(counts[lab])
    if not areas:
        return CountResult(0, [], r_est / scale, None)

    med = float(np.median(list(areas.values())))
    min_frac = AREA_LO_F - 0.22 * sensitivity / 100
    lo = max(9.0, med * min_frac)
    hi = med * AREA_HI_F  # big junk (tape, tray edges, tools)

    centroids: list[tuple[float, float]] = []
    label_mask = np.zeros(markers.shape, np.int32) if return_mask else None
    hh, ww = markers.shape
    for lab, area in areas.items():
        if not (lo <= area <= hi):
            continue
        m = (markers == lab).astype(np.uint8)
        if BORDER_DROP:
            # watershed reserves the outermost pixels as boundary, so check
            # a small inset band instead of the literal border
            b = 3
            if (m[:b, :].any() or m[-b:, :].any()
                    or m[:, :b].any() or m[:, -b:].any()):
                continue
        cnts, _ = cv2.findContours(m, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
        if not cnts:
            continue
        # Compactness: stones are chunky; tools/tape edges are elongated,
        # arcs/rings/edges don't fill their bounding rect.
        (_, (rw, rh), _) = cv2.minAreaRect(max(cnts, key=cv2.contourArea))
        if min(rw, rh) > 0 and max(rw, rh) / min(rw, rh) > MAX_ASPECT:
            continue
        if rw * rh > 0 and area / (rw * rh) < MIN_FILL_RATIO:
            continue
        mm = cv2.moments(m, binaryImage=True)
        if mm["m00"] == 0:
            continue
        centroids.append((mm["m10"] / mm["m00"] / scale, mm["m01"] / mm["m00"] / scale))
        if label_mask is not None:
            label_mask[m > 0] = len(centroids)

    return CountResult(len(centroids), centroids, r_est / scale, label_mask)


def annotate(image_bgr: np.ndarray, result: CountResult) -> np.ndarray:
    """Draw a marker on every counted stone (visual check / app overlay)."""
    out = image_bgr.copy()
    r = max(4, int(round(result.stone_radius * 0.5)))
    for (x, y) in result.centroids:
        cv2.circle(out, (int(round(x)), int(round(y))), r, (0, 220, 60), 2)
        cv2.circle(out, (int(round(x)), int(round(y))), 2, (0, 60, 220), -1)
    cv2.putText(out, f"count: {result.count}", (20, 55),
                cv2.FONT_HERSHEY_SIMPLEX, 1.6, (0, 220, 60), 4)
    return out


if __name__ == "__main__":
    import pathlib
    import sys

    if len(sys.argv) > 1:
        for path in sys.argv[1:]:
            img = cv2.imread(path)
            res = count_stones(img)
            print(f"{path}: {res.count}  (est. stone radius {res.stone_radius:.1f}px)")
            outp = pathlib.Path(path).with_suffix(".counted.png")
            cv2.imwrite(str(outp), annotate(img, res))
    else:
        print("usage: python count_stones.py image [image...]")
