# Improve Your Noise

Forge 1.20.1 • Java 17 • Android ARM64 • Rust JNI

## Testing the alpha

Run **Build IYN** manually in GitHub Actions. Download the artifact and install
the production JAR on a Forge 1.20.1 instance. For a local build, set up the
Android NDK, cargo-ndk, Rust with the aarch64-linux-android target and Java 17.
Run `bash gradlew build`. Gradle builds Rust in release mode and packages
`natives/android-aarch64/libiyn.so` in the production JAR.

Open a single-player world with commands enabled and run `/iyn benchmark`.
The command requires permission level 2 and measures the **server** CPU.
On multiplayer it would measure the remote server. Run one benchmark at a
time and keep the game running until the report appears in chat and latest.log.

## What it measures

Only the three-coordinate overload of ImprovedNoise is tested. World generation
is unchanged. The benchmark constructs independent seeded vanilla samplers
and copies their permutation tables using a Forge access transformer.
The Rust kernel uses the same offsets. NEON evaluates fade and interpolation
for two points at once. Gradient lookups and odd tails are scalar.

* Compare 38,484 sample evaluations per native implementation with Java using
  raw double bits, including odd batches, negative positions and lattice edges.
  Any mismatch skips timing and logs the first example per implementation.
* For batches of 64, 256 and 4096, run six warm-ups and nine timed rounds.
  Each round repeats a fixed batch to total 65,536 evaluations per backend.
  Execution order rotates. Results are medians in ms and millions of samples/s.
  Percentages compare throughput to Java. JNI and array copies are included.
* Coordinates and samplers are prepared outside the timer. The benchmark
  measures one worker thread, not chunk throughput. Repeat runs under similar
  thermal conditions. Passing these samples does not prove parity everywhere.

If the native probe fails, the command reports that the backend is unavailable.
No Java world generation path depends on the benchmark. Multi-octave PerlinNoise,
NormalNoise and terrain integration are outside this release.

License metadata: LGPL-3.0.
