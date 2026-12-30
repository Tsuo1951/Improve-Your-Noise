# Improve Your Noise

Forge 1.20.1 (47.4.32) • Java 17 • Android ARM64 • Rust JNI

## 0.1.0-alpha.5 — experimental terrain sampling

Run **Build IYN** manually in GitHub Actions, extract the artifact and install
the production JAR in place of the previous version. Test on a disposable world
or back up your save first. For a local build use the Android NDK, cargo-ndk,
Rust with the aarch64-linux-android target and Java 17. Run `bash gradlew build`.
The JAR contains `natives/android-aarch64/libiyn.so`.

### Check it in game

With commands enabled (permission level 2), run `/iyn status` before and after
generating **new** chunks. Increasing batch and sample counts show actual use
of the hook. The counters cover the current JVM session and exclude the benchmark.
Zero batches can mean that no eligible arrays reached the hook. See latest.log
for startup verification, mixin problems and native failures.

* `-Dimyonoise.verifyAll=true` compares every accelerated terrain batch with
  Java. Recommended for initial testing. This does extra work and affects timing.
* `-Dimyonoise.worldgen=false` keeps terrain sampling in Java while allowing
  the benchmark. Set these JVM arguments before launching the game.
* For chunk throughput comparisons use separate fresh worlds with the same seed,
  route, settings and mods. Keep temperature and background work comparable.

### Scope and correctness

When the native library loads, IYN tests PerlinNoise and NormalNoise on three
seeds with dense and sparse octave stacks, wrap boundaries and odd batch lengths.
All 5,244 scalar/NEON comparisons must match Java's raw double bits. The first
terrain batch per sampler per worker is checked again. A detected mismatch or
JNI error disables native terrain sampling for the session. If a batch fails,
its Java values are retained or recalculated from the captured coordinates.
These checks cannot prove equivalence for all inputs or mod combinations.

The NoiseChunk.wrapNew mixin wraps resolved Noise nodes for vanilla NoiseChunk
cell/slice providers with 2–4096 samples and supported NormalNoise instances.
RangeChoice groups direct Noise branches separately. MIN, MAX and MUL batch
only a direct Noise right operand where vanilla would evaluate it. Coordinates
are copied during traversal and results scattered back in original index order.
The status command counts branch arrays, selected points and scalar Noise calls.
Selected points include Java fallback. Only completed JNI batches count as native.
Individual compute calls, shifted noise, blended noise and other paths stay
unchanged. The vanilla provider still controls traversal and interpolation state.
Sampler snapshots are weakly cached per worker. One JNI call processes both
Perlin stacks, including the second input scale and final normalization. Array
contents are copied for each batch. Native scratch space is reused by thread.
FP64 NEON pairs handle fade and interpolation. Gradient lookups and odd tails
are scalar. Octave sums preserve Java's order of operations.

### Benchmark

Run `/iyn benchmark` on the server being measured. The command uses a separate
worker and reports in chat and latest.log. It checks 38,484 ImprovedNoise points
per native implementation and repeats the multi-octave checks before timing.
It times ImprovedNoise (64, 256 and 4096 points) and NormalNoise (64 and 128
points, two stacks of four active octaves). Each workload runs six warm-ups
and nine timed rounds in rotating order, with 65,536 samples per round per
backend. Medians include JNI and array copies but exclude sampler setup and
coordinate collection. Percentages compare sample throughput against Java.
This benchmark does not measure chunk generation speed.

License metadata: LGPL-3.0.
