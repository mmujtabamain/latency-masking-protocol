# Performance baselines

Environment: macOS 27.2.1, Apple Silicon (arm64), C3 `0.8.6`, release builds
(`-O3`), pinned GPUI.NET host release.

Workload: build a `div` tree with `N` children. Each child has `size(10, 10)`
and one background operation, so the arena contains `N + 1` nodes, `3 * N`
operations, and `N` child records. The benchmark measures C3 construction plus
`validate_render`; it does not measure native decoding, materialization, layout,
paint, or GPU submission.

`tools/bench.sh` output (best-of-five and average-of-five):

```text
runs=5 (construction + validate_render only)
elements=100 nodes=101 ops=300 children=100 construct_best_us=1.0 validate_best_us=12.5 construct_avg_us=2.1 validate_avg_us=154.8
elements=1000 nodes=1001 ops=3000 children=1000 construct_best_us=9.3 validate_best_us=106.8 construct_avg_us=13.4 validate_avg_us=109.6
elements=10000 nodes=10001 ops=30000 children=10000 construct_best_us=95.1 validate_best_us=1061.8 construct_avg_us=116.0 validate_avg_us=1088.2
```

The first 100-element run includes buffer warm-up, which is why its average
validation time is much higher than its best time. The 1,000- and 10,000-element
runs show amortized growth.

These numbers are a baseline for this machine and revision, not a claim of
parity with native Rust GPUI. They should be re-run after changing the arena,
the callback registry, or the host patch.
