# ONNX Model Weights

The neural network weights used by **zj-app** are not stored in Git history so
repository clones stay small and fast. Instead, they are published openly as
GitHub Release assets on
[`Inego/zj-app` (`models-v1`)](https://github.com/Inego/zj-app/releases/tag/models-v1)
and downloaded automatically into this directory on the first Gradle build.

Every file is verified against pinned byte sizes and SHA-256 digests in
[`gradle/onnx-models.gradle`](../gradle/onnx-models.gradle) (and, for Pattern
Practice runtime delivery on Android and Web, in
[`ReverseModelManifest.kt`](../core/src/main/kotlin/inego/zungjunggame/platform/ReverseModelManifest.kt)).

## Files

### Neural policy & coach (`onnx-models/`)
- `v3-xl-coach-fp16w.onnx` (8,431,007 B) — bundled into Desktop, Android, and
  Web builds (`V3-XL Gen 210`, 1425 Elo, Schema 3, 19 outputs, FP16 weights /
  FP32 compute).

### Pattern Practice reverse generator (`onnx-models/reverse/v1/`)
- `stage1_encode.onnx` (8,827,930 B)
- `stage1_step.onnx` (11,633,622 B)
- `stage2_encode.onnx` (5,117,314 B)
- `stage2_state.onnx` (3,604,622 B)
- `stage2_step.onnx` (13,889,611 B)

Desktop bundles these five graphs onto the classpath during build; Android and
Web download them on demand at runtime from
`https://www.zungjung.org/models/reverse/v1/` (and same-origin
`/models/reverse/v1/` on `play.zungjung.org`).

## Pre-fetching & mirrors

- Pre-fetch all models explicitly: `./gradlew fetchModels`
- Override the download mirror: `./gradlew fetchModels -PmodelsBaseUrl=<url>/`
- Offline builds work once the verified `.onnx` files are present here.

## License

These model weights are part of the **Zung Jung Mahjong** client distribution
and are released under the same license as this repository:
**Creative Commons Attribution-NonCommercial-ShareAlike 3.0 Hong Kong
(CC BY-NC-SA 3.0 HK)** — see [`LICENSE`](../LICENSE).
