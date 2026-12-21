# 麻雀アシスト Android版（オフライン練習用・v10移植版）

Windows PC版 **v10**（`mahjong-assist-pc-v10-source.zip`）の機能を、そのまま **Android（Kotlin）** 向けに移植したソースコード一式です。

> **注意**：このアプリは**オフライン・CPU対戦の練習専用**です。雀魂などのオンライン対人戦では使わないでください。
>
> **通信なし**：`AndroidManifest.xml` に **`INTERNET` 権限を一切宣言していません**。すべて端末の中だけで動きます。
>
> **ライセンス**：同梱 AI モデル（`mahjong-yolon-best.onnx`）が Ultralytics YOLOv11n 由来のため、**アプリ全体が GNU AGPL-3.0** です。

## v10 から移植した機能
- **3つの読み取り方**：ハイブリッド（AI＋登録画像・初期値）／AIで読む（登録なし）／登録した画像で読む
- **8種類の「狙う役」選択**：おまかせ／リーチ（鳴かずに早く上がる）／タンヤオ／役牌／チートイツ／ホンイツ・チンイツ／トイトイ／国士無双
- **鳴きの補助 ON / OFF**：ポン・チー・カンの案内と枠をまとめて切り替え（リーチ・ロン案内は維持）
- **リーチ狙い中は鳴かない**：ポン・チー・カンを抑止して「リーチ狙い中（鳴かずにツモ待ち）」と表示
- **色分けクリック透過オーバーレイ**：赤＝切る牌 ／ 青＝ポン ／ 緑＝チー ／ ピンク＝カン（見出しと小ラベルの文字も同色で色分け）
- **5種ボタン登録・検知**：ポン・チー・カン・リーチ・ロン
- **ゲーム別プロファイル**：追加・名前変更・削除（最初の「デフォルト」は保護）
- **リセット（再起動）ボタン**：v10 の**読み取り中リセットの世代番号ガード**込み
- **AI 鳴き牌分離ルール**：v10 の `divmod(full - leftLen, 3)` 判定（`10+3` や `11+3` は分離し、`4+5` は誤分離しない）
- **自動読み込み（約0.5秒ごと）**＋**未登録の牌の自動登録（上書きなし）**＋**手動修正**

## フォルダ構成
```text
mahjong-assist-android/
├── LICENSE                         # GNU AGPL-3.0
├── THIRD_PARTY_LICENSES.md         # 利用ライブラリ・モデル表記
├── HANDOFF_FOR_AI.md               # 次のAI向け引き継ぎ・ビルド手順
├── README.md                       # この説明書
├── VERSION                         # 10
├── build.gradle.kts / settings.gradle.kts / gradle.properties
├── gradle/wrapper/gradle-wrapper.properties
├── .github/workflows/build-apk.yml # GitHub Actions で APK ビルドする設定
└── app/
    ├── build.gradle.kts
    ├── proguard-rules.pro
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml (INTERNET権限なし)
        │   ├── assets/models/mahjong-yolon-best.onnx (10.6MB)
        │   ├── res/ (drawable, values, layout)
        │   └── java/com/mahjongassist/
        │       ├── model/Tiles.kt
        │       ├── engine/ShantenCalculator.kt, DiscardCalculator.kt, CallAdvisor.kt
        │       ├── vision/VisionModels.kt, TemplateMatcher.kt, AiRecognizer.kt
        │       ├── data/GameProfileStore.kt, AutoRegister.kt
        │       ├── capture/ScreenCaptureManager.kt
        │       ├── overlay/OverlayFrameView.kt, OverlayManager.kt
        │       ├── service/AssistForegroundService.kt
        │       └── ui/MainActivity.kt, RegionSelectorActivity.kt, TileRegisterActivity.kt
        └── test/java/com/mahjongassist/MahjongEngineTest.kt
```

## ビルド方法（APKにしたい場合）
このPCには Java / Android SDK が入っていないため、**APK作成と実機確認はまだ行っていません**。
- Android Studio でこのフォルダを開くか、GitHub に上げて Actions（`.github/workflows/build-apk.yml`）を動かすか、別のAIに `HANDOFF_FOR_AI.md` と一緒に渡してビルドしてください。
