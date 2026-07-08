"""Synthetic stone-image generator for tuning the counting pipeline.

Generates top-down photos of small gemstones poured onto a plain matte mat:
- both polarities (light stones on dark mat, dark stones on light mat)
- clumps of touching stones (the hard case)
- faceted/sparkly transparent stones (bright specular specks per stone)
- mixed stone sizes within one batch
- camera noise, uneven lighting, soft shadows
"""

from __future__ import annotations

import dataclasses
import math
import random

import cv2
import numpy as np


@dataclasses.dataclass
class SynthConfig:
    width: int = 1280
    height: int = 960
    n_stones: int = 50
    mean_radius: float = 18.0        # px
    size_jitter: float = 0.25        # relative std-dev of radius
    mixed_sizes: bool = False        # add a second, distinct size population
    clumping: float = 0.5            # 0 = well separated, 1 = heavy clumps
    dark_mat: bool = True            # True: dark mat + light stones
    sparkle: bool = False            # faceted transparent stones (specular specks)
    noise_sigma: float = 4.0
    seed: int = 0


def _place_stones(cfg: SynthConfig, rng: random.Random) -> list[tuple[float, float, float]]:
    """Return (x, y, radius) for each stone. Stones may touch but not deeply overlap."""
    radii = []
    for _ in range(cfg.n_stones):
        r = rng.gauss(cfg.mean_radius, cfg.mean_radius * cfg.size_jitter)
        if cfg.mixed_sizes and rng.random() < 0.35:
            r *= 1.8  # a second population of visibly larger stones
        radii.append(max(5.0, r))
    # Place biggest first so clusters can pack around them.
    radii.sort(reverse=True)

    if not radii:
        return []
    margin = max(radii) + 10
    placed: list[tuple[float, float, float]] = []
    for r in radii:
        for _attempt in range(4000):
            if placed and rng.random() < cfg.clumping:
                # Attach next to an existing stone: touching distance + small gap
                ax, ay, ar = placed[rng.randrange(len(placed))]
                ang = rng.uniform(0, 2 * math.pi)
                gap = rng.uniform(-0.05, 0.15) * r  # slight overlap to small gap
                d = ar + r + gap
                x, y = ax + d * math.cos(ang), ay + d * math.sin(ang)
            else:
                x = rng.uniform(margin, cfg.width - margin)
                y = rng.uniform(margin, cfg.height - margin)
            if not (margin <= x <= cfg.width - margin and margin <= y <= cfg.height - margin):
                continue
            # Reject deep overlaps (> ~25% of the smaller radius)
            ok = True
            for px, py, pr in placed:
                d2 = (x - px) ** 2 + (y - py) ** 2
                min_d = (r + pr) - 0.25 * min(r, pr)
                if d2 < min_d * min_d:
                    ok = False
                    break
            if ok:
                placed.append((x, y, r))
                break
        else:
            raise RuntimeError(
                f"could not place {cfg.n_stones} stones of radius ~{cfg.mean_radius} "
                f"in {cfg.width}x{cfg.height}"
            )
    return placed


def generate(cfg: SynthConfig) -> tuple[np.ndarray, list[tuple[float, float, float]]]:
    """Render a synthetic image. Returns (BGR image, list of (x, y, radius))."""
    rng = random.Random(cfg.seed)
    np_rng = np.random.default_rng(cfg.seed)
    stones = _place_stones(cfg, rng)

    h, w = cfg.height, cfg.width
    if cfg.dark_mat:
        mat_level = rng.uniform(25, 55)
        stone_base = rng.uniform(150, 200)
    else:
        mat_level = rng.uniform(190, 230)
        stone_base = rng.uniform(60, 110)

    img = np.full((h, w), mat_level, np.float32)
    # Uneven lighting: smooth gradient across the mat
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    gx, gy = rng.uniform(-1, 1), rng.uniform(-1, 1)
    img += (gx * xx / w + gy * yy / h) * rng.uniform(5, 18)
    # Mat texture
    img += np_rng.normal(0, 2.0, (h, w)).astype(np.float32)

    for x, y, r in stones:
        cx, cy, ri = int(round(x)), int(round(y)), int(round(r))
        # Soft shadow slightly offset (dark mats hide it; light mats show it)
        if not cfg.dark_mat:
            shadow = np.zeros((h, w), np.float32)
            cv2.circle(shadow, (cx + 3, cy + 4), ri, 18.0, -1)
            shadow = cv2.GaussianBlur(shadow, (0, 0), 4)
            img -= shadow
        level = stone_base + rng.uniform(-20, 20)
        if cfg.sparkle:
            # Transparent faceted stone: body barely offset from the mat,
            # plus bright specular specks from facets.
            body = mat_level + (18 if cfg.dark_mat else -18) + rng.uniform(-6, 6)
            cv2.circle(img, (cx, cy), ri, float(body), -1)
            n_specks = max(3, int(r * r / 25))
            for _ in range(n_specks):
                ang = rng.uniform(0, 2 * math.pi)
                rr = rng.uniform(0, r * 0.8)
                sx = int(round(x + rr * math.cos(ang)))
                sy = int(round(y + rr * math.sin(ang)))
                sr = max(1, int(r * rng.uniform(0.08, 0.22)))
                bright = 255 if cfg.dark_mat else 15
                cv2.circle(img, (sx, sy), sr, float(bright), -1)
        else:
            # Opaque stone with a slight radial shading + one highlight
            cv2.circle(img, (cx, cy), ri, float(level), -1)
            hlx = int(round(x - r * 0.3))
            hly = int(round(y - r * 0.3))
            delta = 35 if cfg.dark_mat else -25
            cv2.circle(img, (hlx, hly), max(1, ri // 3), float(level + delta), -1)

    img = cv2.GaussianBlur(img, (0, 0), 1.2)
    img += np_rng.normal(0, cfg.noise_sigma, (h, w)).astype(np.float32)
    img = np.clip(img, 0, 255).astype(np.uint8)
    return cv2.cvtColor(img, cv2.COLOR_GRAY2BGR), stones


if __name__ == "__main__":
    import pathlib

    out = pathlib.Path(__file__).parent / "out"
    out.mkdir(exist_ok=True)
    demos = {
        "separated_dark": SynthConfig(n_stones=30, clumping=0.1, dark_mat=True, seed=1),
        "clumped_light": SynthConfig(n_stones=80, clumping=0.8, dark_mat=False, seed=2),
        "sparkle_200": SynthConfig(n_stones=200, mean_radius=12, clumping=0.6,
                                   sparkle=True, dark_mat=True, seed=3),
        "mixed_sizes": SynthConfig(n_stones=60, mixed_sizes=True, clumping=0.5, seed=4),
    }
    for name, cfg in demos.items():
        img, stones = generate(cfg)
        cv2.imwrite(str(out / f"{name}.png"), img)
        print(f"{name}: {len(stones)} stones -> {out / f'{name}.png'}")
