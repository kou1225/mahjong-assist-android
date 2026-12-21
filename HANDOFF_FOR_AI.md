# HANDOFF_FOR_AI.md（次のAI・開発者向け引き継ぎメモ）

このフォルダは Windows PC 版 **v10**（`mahjong-assist-pc-v10-source.zip`）を、Android（Kotlin / SDK 35 / minSdk 29 / AGP 8.7.3 / Kotlin 2.0.21 / Gradle 8.9）向けに新規移植したプロジェクトです。

## 元のPCで「確認できなかったこと」（重要）
元の作業PCには `java` / `javac` / `kotlinc` / `gradle` / `adb` / Android SDK が入っていないため、以下は**未実施**です。
1. Gradle 同期・Kotlin コンパイル・APK ビルド
2. `MahjongEngineTest.kt`（JUnit 4）の実行
3. Android 実機・エミュレータでの `MediaProjection` 画面取り込み、`TYPE_APPLICATION_OVERLAY` クリック透過枠、`mahjong-yolon-best.onnx` 推論の動作確認

## 次に実行してほしいコマンド
```bash
# JDK 17 + Android SDK (API 35) + Gradle 8.9 がある環境で：
gradle testDebugUnitTest assembleDebug --no-daemon
```
（または GitHub に push すると `.github/workflows/build-apk.yml` が自動でテスト＆デバッグAPKビルドを実行します。）

## 特に確認・微調整してほしいポイント
1. **`gradle-wrapper.jar` / `gradlew`** は同梱していません（バイナリを置かないため）。ローカルで `gradle wrapper` を実行するか、`gradle` コマンドを直接使ってください。
2. **`AiRecognizer.kt` の ONNX 出力配列形状**: `mahjong-yolon-best.onnx` の出力を `(1, 41, 8400)`（`Array<Array<FloatArray>>`）として読んでいます。推論時に形状や `inputNames` が異なる場合は `ensureSession` / `detectOnCrop` を確認してください。
3. **`TemplateMatcher.kt` の速度**: OpenCV AAR を避けるため純 Kotlin NCC 実装にしています。実機でテンプレートモードや横帯フォールバックが遅い場合は、粗探索のステップ幅や並列化（`Dispatchers.Default`）を調整してください。
4. **`ScreenCaptureManager.kt`（Android 14/15）**: `MediaProjection` は1回取得につき1回 `createVirtualDisplay` を実行する構成にしています。画面回転時の再構築や `Display.getRealMetrics` の API 30+（`WindowMetrics`）移行は実機確認時に必要に応じて対応してください。
5. **v10 修正済み仕様（壊さないでください）**:
   - `AiRecognizer.isPlausibleMeldSplit`: `full in (13, 14)` で `divmod(full - leftLen, 3)` の組数と `3*melds..4*melds` をチェック（`10+3` / `11+3` は分離、`4+5` は誤分離しない）。
   - `AssistForegroundService.resetAndRescan`: `scanGeneration` カウンタで読み取り中リセット時の古い結果を確実に破棄。
   - `AndroidManifest.xml`: **オフライン専用のため `INTERNET` 権限は入れない**。
6. **ライセンス**: 同梱 ONNX モデル由来でプロジェクト全体が **GNU AGPL-3.0** です。`LICENSE` と `THIRD_PARTY_LICENSES.md` を残してください。

## v11（Claude 確認版）で変えたこと・まだ確かめていないこと
- GitHub Actions でユニットテストと APK ビルドを実行（`./gradlew` を同梱）。
- ONNX の入出力は実物で確認済み：入力 `images` (1,3,640,640) float、出力 `output0` (1,41,8400)、クラス名の並びもコードと一致。
- `GrayMatch.kt`：テンプレート照合を「縮小で粗探し→元の大きさで詰める」方式に変更（JVM テスト `GrayMatchTest` あり）。
- `AppVisibility`：アプリ自身の画面が出ている間は読まない。手動の読み取り・範囲設定・牌登録は直前のゲーム画面を使う。
- 画面回転時は `VirtualDisplay.resize` + `setSurface` で取り込みの大きさを合わせ直す。
- 実機（Xperia 5 IV / Redmi Note 10T）での動作・速さはまだ未確認。
