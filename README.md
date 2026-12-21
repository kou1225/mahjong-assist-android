# 麻雀アシスト Android版（オフライン練習用・v15）

Windows PC版 **v10**（`mahjong-assist-pc-v10-source.zip`）の機能を、そのまま **Android（Kotlin）** 向けに移植したソースコード一式です。

> **注意**：このアプリは**オフライン・CPU対戦の練習専用**です。雀魂などのオンライン対人戦では使わないでください。
>
> **通信なし**：`AndroidManifest.xml` に **`INTERNET` 権限を一切宣言していません**。すべて端末の中だけで動きます。
>
> **ライセンス**：同梱 AI モデル（`mahjong-yolon-best.onnx`）が Ultralytics YOLOv11n 由来のため、**アプリ全体が GNU AGPL-3.0** です。

## v15 の変更
- **速さ（ハイブリッド）**：前回と同じ場所・同じ見た目の牌は、登録画像との照合をやり直さず前回の結果を使います。見た目が変わった牌だけ照合し直すので、精度は変わりません
- **速さ（AI）**：スマホのCPU向けの速い計算方式（XNNPACK）が使える端末では、それを使います。最初に1回だけ、ふつうの方式と同じ結果が出るか・本当に速いかを確かめてから使うので、精度は変わりません。使えない端末や速くならない端末では、今までの方式のままです。メイン画面の下の「AIの計算」に、使っている方式が出ます
- **止めたのに赤枠が残る問題**：止めたときに読み取りの途中だった結果が、あとから枠を出し直していました。「画面取り込みを停止」・通知の「停止」・画面の共有を止めたとき・最近使ったアプリの一覧からアプリを閉じたときは、枠と案内を必ず消して、すべて止めるようにしました

## v14 の変更
- **登録した画像の一覧**：「牌の画像を登録する」で、牌37種とボタン5種を、登録した画像つきの一覧で見られるようにしました。登録済みは緑の枠、未登録は灰色です。一覧を押して種類を選び、囲んで「保存」で登録（やり直し）、「削除」で消せます（消す前に確認します）

## v13 の変更
- **AIが読まない問題**：読み取り範囲を決めたときなどに、牌がAIにとって大きすぎる状態で渡していたため読めていませんでした。牌の大きさをAIに合う大きさ（約30px）へ自動で合わせて読むようにしました
- **速さ**：1回の読み取りでAIを5回前後動かしていたのを、ふつうは1〜2回にしました。読み取りにかかった時間をメイン画面の下に出します
- **通知から使える**：通知の「読み取る」「自動ON／自動OFF」「停止」で操作できます。「読み取る」は、押したあと通知を閉じるとゲーム画面を読みます。通知を押すとメイン画面が開きます
- **写真・ファイルから選べる**：「牌の画像を登録する」と「読み取り範囲を設定」で、ゲームのスクリーンショットなどを選んで使えます
- **拡大できる**：「牌の画像を登録する」と「読み取り範囲を設定」の画像を、2本指で拡大・移動できます（2回タップで元の大きさ）
- 「AIでまとめて自動登録」で登録できなかったときに、AIが読めた牌の数を出すようにしました

## v12 の変更
- アプリの中身は v11 と同じです。毎回同じ署名の鍵で作るようにしたので、次の版からはアンインストールせずに上書きで更新できます（v11 から v12 に変えるときだけ、一度アンインストールが必要です）

## v11 で直したこと（v10 移植版から）
- **登録画像の照合が終わらない問題**：1か所調べるたびに画面全体を白黒に変換し直していたのをやめ、縮めた画像で粗く探してから元の大きさで詰める方式にしました（「登録した画像で読む」とハイブリッドが実用的な速さになります）
- **アプリ自身の画面を読んでしまう問題**：このアプリの画面が出ている間は自動読み込みを止め、「読み取って計算」「読み取り範囲を設定」「牌の画像を登録する」は、直前に見えていたゲーム画面を使うようにしました
- **画面を回したときにずれる問題**：縦横が変わったら取り込みの大きさを合わせ直します（Android 14 以降のルールに合わせた方法）
- **枠の位置のずれ**：カメラ穴（切り欠き）やステータスバーがあっても、枠が牌の上に重なるようにしました
- **取り込み開始前に変えた設定が消える問題**：開始前に選んだ「読み取り方」「狙う役」なども覚えておくようにしました
- **Android 15 で上の文字やボタンがかくれる問題**を直しました
- **AIの読み取り**：範囲指定時などは PC版 v10 と同じく画面を640px の窓に分けて読むようにしました（牌を小さくしすぎない）
- **前回の取り込みの停止通知**が、新しく始めた取り込みを止めてしまうことがあったのを直しました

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
├── VERSION                         # 15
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
- GitHub に push すると Actions（`.github/workflows/build-apk.yml`）がテストとビルドをして、APK を「Artifacts」に置きます。
- `VERSION` の番号を上げて main に push すると、その版の APK を Releases に出します（同じ番号は1回だけ）。
- 手元でビルドする場合（JDK 17 と Android SDK が必要）：`./gradlew testDebugUnitTest assembleDebug`

## AIモデルとデータの出所
- AIモデル `mahjong-yolon-best.onnx` は [nikmomo/Mahjong-YOLO](https://github.com/nikmomo/Mahjong-YOLO) のもの（Ultralytics YOLOv11n 由来、AGPL-3.0）です。
- 学習データは Kaggle の `shinz114514/mahjong-hand-photos-taken-with-mobile-camera`（MIT）です。
- 詳しくは `THIRD_PARTY_LICENSES.md` を見てください。ゲームの画像はこのリポジトリに入れていません。
