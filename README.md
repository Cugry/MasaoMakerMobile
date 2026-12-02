# まさおメーカー Mobile

Androidのスマートフォンやタブレットで、Canvasまさおのステージを作成・編集し、その場でプレイできるネイティブ制作環境です。v0.10.0 はFXとVersion 2.8に対応します。新規作成時に作品形式を選びます。

## ステージを作る

1. マイステージで作品を新規作成します。パーツ一覧から地形・敵・アイテム・仕掛けを選び、キャンバスをタップして配置します。ステージの切替、レイヤー編集、範囲操作、Undo／Redoが使えます。
2. 「設定項目一覧」で作品のパラメータを変更します。FXの仕掛けは設定に応じてプレビューと可動範囲が変わります。標準のパターンや背景を自分の素材に差し替えることもできます。
3. Test Playで先頭または選んだ地点から実行します。作品形式に対応する無改造のCanvasまさおRuntimeをWebViewで起動します。
4. Traceを有効にすると軌跡や死亡地点を記録できます。FXでは入力・実行条件が対応するTraceでExact ReplayやCounterfactual Replayを利用できます。Physics Labではジャンプや到達範囲を調べられます。Version 2.8では位置記録を中心に扱い、使える解析・入力再現機能はRuntimeの能力に応じて変わります。

## 作品を読み込む・共有する

JSON・対応するHTML／旧アプレット形式の読み込みと書き出しに対応します。URL Importは公開ページの作品定義を静的に抽出し、内容と素材をプレビューしてから取り込みます。動的に組み立てるページ、カスタムJavaScript、未対応の仕掛けは完全に復元できない場合があります。

Web PublishはブラウザでプレイできるHTML、作品データ、対応Runtimeと必要素材をZIPにまとめます。配布前に依存ファイル・素材の利用条件を確認してください。Project Archiveは作品と編集用情報のバックアップに、Analysis ArchiveはTrace・Replay等の解析データの移送に使用します。作品バックアップには取込元の記録が含まれ得ます。

## 開発環境とビルド

Android 8.0（API 26）以降がアプリの対象です。開発にはJDK 17、Android SDK Platform 36、Build Tools 35.0.0、付属のGradle Wrapperを使用します。SDKの場所を `ANDROID_HOME` またはローカルの `local.properties` で指定してください。初回は公式Gradle・Maven依存と、Coreテストが照合する固定版の上流fixtureをダウンロードします。fixtureはGradleユーザーホームに保存し、個々のSHA-256を検証します。

```sh
./gradlew :core:test :app:lintDebug :app:assembleDebug :app:assembleRelease
./gradlew :app:assembleDebugAndroidTest :app:assembleBenchmark :macrobenchmark:assembleBenchmark
```

Windowsでは `gradlew.bat` を使います。Android計測テストは空の専用エミュレーターで実行します。外部サイトの状態を調べる任意テストやプロセス再起動・折りたたみなどの試験には、それぞれ専用の実行条件があります。Releaseの配布用署名は利用者の環境で設定します。

## 検証資料の保存

作品・Trace一覧、計測結果、Perfetto、Logcat、画面、AVD、取込キャッシュ、APK、開発セッション、監査報告はリポジトリの外で管理してください。Coreテストの検証結果は `-PmasaoEvidenceDir=<私有ディレクトリの絶対パス>` で指定できます。省略時はOSの一時ディレクトリに実行専用フォルダを作成します。端末の計測出力も私有領域に回収し、共有する場合は架空作品と匿名化済み集計を使用します。

公開候補を検査するには、Python 3.10以降で `python tools/check_publication.py` を実行してください。初回commitの直前や変更レビューには `python tools/check_publication.py --staged` でGitのindexを検査できます。

## ライセンス

まさおメーカー Mobileの独自開発部分はCC0 1.0 Universalに基づき公開されています。個人・商用を問わず、自由に利用、改変、再頒布できます。独自部分の作者への許可申請・報告・クレジット表記は不要です。無保証に関する条件を含む正式全文を収録しています。SPDX識別子は `CC0-1.0` です。[LICENSE](LICENSE)・[Creative Commons公式](https://creativecommons.org/publicdomain/zero/1.0/)

同梱のCanvasまさおFX／Version 2.8 Runtime、福田直人氏の標準画像・効果音、それらを用いた図柄、Gradle Wrapperおよび外部ライブラリには、それぞれの利用条件が適用されます。既存の帰属表示、ライセンス本文、対応ソースの案内を同梱しています。[第三者ソフトウェア・素材の出典](THIRD_PARTY_NOTICES.md)

