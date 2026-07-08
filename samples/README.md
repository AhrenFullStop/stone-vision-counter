# Sample photos

Real-world photos used to develop and regression-test the counting pipeline
(`prototype/test_counting.py`).

To add more from the Google Drive folder: drop the image files directly into
this folder (JPEG/PNG). Prefer a spread of conditions — few stones, ~200
stones, stones touching in clumps, different lighting, both a pale and a dark
mat/surface. If you know the true count, add a case for it to
`prototype/test_counting.py::test_real_samples` so future changes can't
silently regress accuracy on it.
