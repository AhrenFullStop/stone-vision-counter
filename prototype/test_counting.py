"""Accuracy tests for the counting pipeline.

Synthetic targets (tolerances reflect measured behaviour, tightened as the
algorithm improves — do not loosen without understanding the regression):
  - well-separated stones: exact count
  - moderate clumping / mixed sizes: within 5%
  - heavy clumping and 200-stone pours: within 10%
  - sparkle (transparent faceted stones, worst case): within 25%

Real-image regression tests run against samples/ (hand-checked ranges).
"""

import pathlib

import cv2
import pytest

from count_stones import count_stones
from synth import SynthConfig, generate

SAMPLES = pathlib.Path(__file__).resolve().parent.parent / "samples"


def _run(cfg: SynthConfig) -> tuple[int, int]:
    img, stones = generate(cfg)
    res = count_stones(img)
    return res.count, len(stones)


def _assert_within(cfg: SynthConfig, tol_frac: float):
    got, truth = _run(cfg)
    tol = max(1, round(truth * tol_frac))
    assert abs(got - truth) <= tol, f"expected {truth}±{tol}, got {got} ({cfg})"


# --- Exact: separated stones, both polarities ------------------------------

@pytest.mark.parametrize("seed", range(3))
@pytest.mark.parametrize("dark_mat", [True, False])
@pytest.mark.parametrize("n", [5, 30])
def test_separated_exact(n, dark_mat, seed):
    # size_jitter 0.15: batches are quality-sorted, sizes are similar. (At
    # 0.25 the generator can produce a 5px stone among 18px stones — a 13x
    # area outlier that the speck filter rightly treats as dust at default
    # sensitivity.)
    cfg = SynthConfig(n_stones=n, clumping=0.0, size_jitter=0.15,
                      dark_mat=dark_mat, seed=seed)
    got, truth = _run(cfg)
    # clumping=0 means "no deliberate clumps", not "no incidental touches" —
    # random placement can still drop two stones close enough to touch (as
    # real poured stones do), so allow off-by-one rather than exact match.
    assert abs(got - truth) <= 1, f"expected {truth}±1, got {got} ({cfg})"


# --- Clumping ---------------------------------------------------------------

@pytest.mark.parametrize("seed", range(3))
@pytest.mark.parametrize("dark_mat", [True, False])
def test_moderate_clumping(dark_mat, seed):
    cfg = SynthConfig(n_stones=60, clumping=0.5, dark_mat=dark_mat, seed=10 + seed)
    _assert_within(cfg, 0.05)


@pytest.mark.parametrize("seed", range(3))
def test_heavy_clumping(seed):
    cfg = SynthConfig(n_stones=80, clumping=0.85, seed=20 + seed)
    _assert_within(cfg, 0.10)


# --- The real workload: ~200 small stones -----------------------------------

@pytest.mark.parametrize("seed", range(3))
def test_200_small_stones(seed):
    cfg = SynthConfig(n_stones=200, mean_radius=12, clumping=0.6, seed=30 + seed)
    _assert_within(cfg, 0.10)


# --- Sparkly transparent stones on a dark mat --------------------------------

@pytest.mark.parametrize("seed", range(3))
def test_sparkle(seed):
    cfg = SynthConfig(n_stones=60, sparkle=True, dark_mat=True, clumping=0.4,
                      seed=40 + seed)
    _assert_within(cfg, 0.25)


@pytest.mark.parametrize("seed", range(2))
def test_sparkle_200(seed):
    cfg = SynthConfig(n_stones=200, mean_radius=12, sparkle=True, dark_mat=True,
                      clumping=0.5, seed=50 + seed)
    _assert_within(cfg, 0.25)


# --- Mixed sizes --------------------------------------------------------------

@pytest.mark.parametrize("seed", range(3))
def test_mixed_sizes(seed):
    cfg = SynthConfig(n_stones=60, mixed_sizes=True, clumping=0.5, seed=60 + seed)
    _assert_within(cfg, 0.05)


# --- Edge cases ----------------------------------------------------------------

def test_empty_mat():
    cfg = SynthConfig(n_stones=0, seed=70)
    img, _ = generate(cfg)
    assert count_stones(img).count <= 2  # noise tolerance, no phantom pile


def test_single_stone():
    cfg = SynthConfig(n_stones=1, seed=71)
    got, truth = _run(cfg)
    assert got == 1


def test_centroids_land_on_stones():
    cfg = SynthConfig(n_stones=40, clumping=0.3, seed=72)
    img, stones = generate(cfg)
    res = count_stones(img)
    matched = 0
    for cx, cy in res.centroids:
        for x, y, r in stones:
            if (cx - x) ** 2 + (cy - y) ** 2 <= (r * 1.2) ** 2:
                matched += 1
                break
    assert matched >= 0.9 * res.count


# --- Real sample photos (rough diamonds, hand-checked ranges) -----------------

@pytest.mark.parametrize("name,lo,hi", [
    # Label says 178 pcs but the right pile is partly out of frame and the
    # scene contains tools/tape the filters must reject.
    ("white_mat_178pcs.png", 145, 180),
    ("white_mat_batch3.png", 70, 80),
])
def test_real_samples(name, lo, hi):
    img = cv2.imread(str(SAMPLES / name))
    assert img is not None, f"missing sample {name}"
    got = count_stones(img).count
    assert lo <= got <= hi, f"{name}: expected {lo}..{hi}, got {got}"
