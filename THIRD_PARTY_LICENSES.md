# Third-Party Licenses & Attributions

This project (`mahjong-assist-android`) is licensed under the **GNU AGPL-3.0** (`LICENSE`).

## Bundled AI Model & Training Data
- **`mahjong-yolon-best.onnx`** (`nikmomo/Mahjong-YOLO`)
  - URL: https://github.com/nikmomo/Mahjong-YOLO
  - License: Repository MIT / Model weights derived from Ultralytics YOLOv11n (**GNU AGPL-3.0**)
  - Training dataset: `shinz114514/mahjong-hand-photos-taken-with-mobile-camera` (Kaggle, MIT)

## Algorithm Port
- **`ShantenCalculator.kt`**
  - Ported from `MahjongRepository/mahjong` (`mahjong/shanten.py`)
  - URL: https://github.com/MahjongRepository/mahjong
  - License: **MIT**

## Android Libraries (Declared in `app/build.gradle.kts`)
- **ONNX Runtime Android** (`com.microsoft.onnxruntime:onnxruntime-android:1.20.0`) — MIT
- **Kotlinx Coroutines Android** (`org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0`) — Apache 2.0
- **AndroidX Core KTX / AppCompat / ConstraintLayout** — Apache 2.0
- **Material Components for Android** — Apache 2.0
- **JUnit 4** (`junit:junit:4.13.2`, test only) — EPL 1.0
