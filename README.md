<img src="docs/images/icon.png" width="80" height="80" alt="まさおメーカー Mobile のアイコン">

# まさおメーカー Mobile

**Masao Maker Mobile** は、AndroidのスマートフォンやタブレットでCanvasまさおの作品を作る独立開発のネイティブエディタです。画面にパーツを置き、その場で遊び、ジャンプや死亡地点を確かめながらコースを調整できます。

[画像付き操作ガイド](docs/guide.md)では、足場を置いて最初のコースを作るところから、テストプレイ、記録の見方、Web公開用の書き出しまで順に説明します。

[![年越しカレンダーⅧ 2026–2027](docs/images/advent-banner8.png)](https://c94.masao.space/advent/)

まさおメーカー Mobile は、[年越しカレンダーⅧ2026-2027](https://c94.masao.space/advent/) の12月29日参加作品です。

## APKダウンロード・インストール

**v0.10.0 Public Preview** の配布先は以下のリリースページです。公開後、**Assets** にある `MasaoMakerMobile-v0.10.0.apk` を選んでください。同じ場所の `SHA256SUMS.txt` でダウンロードしたAPKを照合できます。[v0.10.0 のリリースページ](https://github.com/Cugry/MasaoMakerMobile/releases/tag/v0.10.0)

1. Android 8.0（API 26）以降の端末でAPKをダウンロードし、開きます。
2. インストールの許可を求められたら、APKを開いたブラウザまたはファイル管理アプリについて「この提供元のアプリを許可」を有効にします。インストール後にこの許可を戻せます。
3. 「まさおメーカー Mobile」を起動し、「マイステージ」の「＋」から新しいステージを作成します。

**開発用Debug版をお使いの方へ**　署名が異なるため、配布版は通常そのまま上書きできません。作品とプレイ記録は別々にバックアップします。削除を伴う操作の前に、別の環境で復元を確認してください。[Debug版からの移行手順](docs/migration.md)

## 編集画面

タブレットではパーツ一覧・キャンバス・設定パネルを並べて編集できます。動く床の赤い矢印は、配置後に床が動く範囲を示します。

![架空ステージ「雲の回廊」をタブレット幅で編集する画面。左からパーツ一覧、キャンバス、Inspector](docs/images/tablet-editor.png)

| スマートフォンで配置 | パーツを選ぶ | Test Playで確認 |
| --- | --- | --- |
| <img src="docs/images/phone-editor.png" width="235" alt="雲とコインを配置したステージの編集画面"> | <img src="docs/images/parts.png" width="235" alt="絵と名前から地形やアイテムを選ぶパーツライブラリ"> | <img src="docs/images/test-play.png" width="235" alt="縦画面の十字キーとアクションボタンでゴールの星を目指す様子"> |

横画面では左手で十字キー、右手で「Z」「X」「跳ぶ」を操作できます。

![横画面のTest Play。中央にゲーム、左に十字キー、右にアクションボタン](docs/images/test-play-landscape.png)

掲載画面はAndroid 15の専用エミュレータで撮影しました。作例「雲の回廊」と「新しいステージ」には公式標準素材を使っています。

## 最初のステージを作る

1. 新規作成で作品名と **FX** または **Version 2.8** を選びます。
2. 下の「パーツ」から地形を選び、キャンバスをタップして足場を置きます。その上に「主人公」と「星（ゴール）」を配置します。指2本で移動・ズームできます。
3. 「描く」「消す」「矩形」「塗る」「選択」で配置を調整します。Undo／Redo、ステージ切替、対応形式のレイヤー編集も使えます。
4. 「その他」→「設定項目一覧」で作品のパラメータを変更します。FXの仕掛けは設定に応じて絵や可動範囲が変わります。パターン画像や背景画像の差し替えにも対応します。
5. 「▶ Play」で作品を開始し、「停止」で編集に戻ります。FXでは条件を満たす足場の上を長押しして、その地点からテストすることもできます。

## FXとVersion 2.8

形式ごとに使えるパーツ・設定を絞り込みます。Test PlayはWebViewで各形式の無改造Original Runtimeを起動し、Web Publishにもその作品用のRuntimeを同梱します。

| | FX | Version 2.8 |
| --- | --- | --- |
| Runtime | `CanvasMasao.js` | `CanvasMasao_v28.js` |
| ステージ | サイズ指定・拡張マップ・背景レイヤーに対応 | 180×30マス固定、最大4ステージ。背景レイヤー・カスタムパーツ・効果音は非対応 |
| プレイ解析 | 位置・死亡を記録。条件の合う入力付きTraceでExact Replay、変更後の地形でCounterfactual Replay | 位置記録・死亡やステージ遷移の観測。Exact Replayは非対応。ジャンプ予測の対応は未確定 |

エディタで保持できるステージ数と原本Runtimeで実行できる構成には差があります。書き出し前にアプリの互換性チェックで対象形式の指摘を確認してください。

## 作品の読み込み・書き出し

- **ファイル・URLから読み込む**　作品JSONや対応するHTML・旧アプレット形式を読み込みます。URL Importは公開ページの作品定義を静的に抽出し、候補と素材を確認してから取り込みます。動的に生成される作品、独自JavaScriptや未対応の仕掛けは完全に復元できない場合があります。
- **ブラウザで遊べる形にする**　「Web公開Package」でHTML、作品データ、対応Runtime、必要素材をZIPにまとめます。公開先でZIPを展開し、同じフォルダ構成で配信します。依存ファイルと取り込んだ作品・素材の利用条件を事前に確認してください。JSONとHTMLの個別書き出しもできます。
- **編集を引き継ぐ**　Project Archiveは作品、作品設定、素材、保存済み編集履歴をまとめます。Analysis Archiveは選択したTraceやReplayの参照を別に保存します。作品のバックアップには取込元の記録が含まれることがあります。

## プレイを記録してコースを調整する

「解析」で「次の Test Play を記録」を有効にしてからプレイします。停止後、軌跡と死亡地点を編集画面に重ねると、着地点や同じ場所での失敗を確認できます。Heatmapの数字は死亡回数です。FXのPhysics Labでは、実測されたジャンプと予測された到達範囲を見ながら足場を調整できます。入力や実行条件が足りない記録では、位置表示など利用できる機能に限りがあります。

| 作品の設定を検索 | 架空作品での実測Traceと死亡地点 |
| --- | --- |
| <img src="docs/images/settings.png" width="235" alt="まさおコンストラクションの設定項目を名前・説明で検索する画面"> | <img src="docs/images/trace.png" width="235" alt="編集画面にテストプレイの軌跡と死亡地点を重ねた画面"> |

## 動作環境と開発者向けビルド

対応OSの下限はAndroid 8.0（API 26）です。このプレビューの編集画面・Runtime回帰の検証環境はAndroid 15（API 35）のエミュレータです。機種ごとのタッチ・ペン・折りたたみの動作には差があり得ます。

JDK 17、Android SDK Platform 36、Build Tools 35.0.0、付属のGradle Wrapperを使用します。SDKの場所を `ANDROID_HOME` またはローカルの `local.properties` で指定してください。初回はGradle・Maven依存と、Coreテストが照合する固定版の上流fixtureを取得します。fixtureはGradleユーザーホームに保存し、ファイルごとのSHA-256を検証します。

```sh
./gradlew :core:test :app:lintDebug :app:assembleDebug :app:assembleRelease
./gradlew :app:assembleDebugAndroidTest :app:assembleBenchmark :macrobenchmark:assembleBenchmark
```

Windowsでは `gradlew.bat` を使います。Android計測テストは空の専用エミュレータで実行します。外部サイト、プロセス再起動・折りたたみの試験は個別の実行条件があります。検証資料の保管、署名と公開前チェックの手順も参照してください。[開発・配布時の確認事項](docs/maintenance.md)

## ライセンス

まさおメーカー Mobileの独自開発部分はCC0 1.0 Universalに基づき公開されています。個人・商用を問わず、自由に利用、改変、再頒布できます。独自部分の作者への許可申請・報告・クレジット表記は不要です。無保証に関する条件を含む正式全文を収録しています。SPDX識別子は `CC0-1.0` です。[LICENSE](LICENSE)・[Creative Commons公式](https://creativecommons.org/publicdomain/zero/1.0/)

年越しカレンダーのバナーは主催者の配布画像です。[配布元・利用案内](https://c94.masao.space/advent/)

同梱のCanvasまさおFX／Version 2.8 Runtime、福田直人氏の標準画像・効果音、それらを用いた図柄、Gradle Wrapperおよび外部ライブラリには、それぞれの利用条件が適用されます。既存の帰属表示、ライセンス本文、対応ソースの案内を同梱しています。[第三者ソフトウェア・素材の出典](THIRD_PARTY_NOTICES.md)

