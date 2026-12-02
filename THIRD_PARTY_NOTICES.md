# Canvasまさお標準素材・Runtime

原作者: 福田直人氏（まさおコンストラクション）

本アプリは、ユーザー提供の `mc_canvas-master/Samples/` にある標準素材
全12種のGIF（pattern、pattern_pc3、mapchip、title、ending、gameover、chizu、haikeiとその各variant）と、
`mc_canvas-master/Outputs/CanvasMasao.js` を、変更せず `app/src/main/assets/masao/` に同梱します。
提供元: https://github.com/Ryo-9399/mc_canvas

2026-10-04にプロジェクト所有者から、原作者が標準素材を「再頒布自由」として公開し、
提供されたCanvasまさおプロジェクトもその条件で使用しているとの確認・利用指示を受けました。
本プロジェクトもその条件に従って標準素材を利用します。著作権は原作者に帰属します。

Phase 2の明示的な利用指示に従い、標準画像とCanvasMasao.js等の必要Runtimeを本プロジェクトでは再頒布可能として扱います。
CanvasまさおJavaScript移植の出典・配布元は上記mc_canvasです。原本にRuntime patchはありません。
この条件をユーザーが別途Importする第三者素材・Extension JavaScriptへ自動適用しません。
参考Webエディタや今回作成したアプリ独自コードのライセンスを変更するものではありません。

v0.4.1の設定項目一覧は、ユーザー提供の `mc_canvas-master/Documents/_設定項目初期値.html` と
その表を生成する `Documents/InitialValue.js` を出典として、306項目の初期値・説明・型・有効範囲を
ネイティブ参照データへ変換したものです。元資料の「説明はサンプルのまま（一部を除く）」という注記と
出典をアプリにも表示します。提供された原ファイルは改変していません。

v0.4.2は標準効果音16種×WAV／MP3／Oggの48ファイルも変更せず同梱します。
出典はCanvasまさお公式配布ページ https://ryo-9399.github.io/ のFX 1.00.0 ZIP
https://ryo-9399.github.io/mc_revo_1000.zip 内の `Samples/` です（2026-10-05取得）。
標準素材に対する上記の利用指示に従います。公開版に同梱した各ファイルのSHA-256は
`tools/approved-binaries.json` に記録しています。BGMは同梱していません。

## Phase 7の解析・通信ライブラリ

jsoup 1.23.2（MIT）、Mozilla Rhino 1.9.0（MPL 2.0）、OkHttp 4.12.0 / Okio 3.6.0（Apache 2.0）、desugar_jdk_libs 2.1.5（Apache 2.0）を使用します。各ライブラリの原ソースは改変していません。Rhinoは構文解析だけに使用します。ライセンス本文、出典、Rhinoの対応ソースへのリンクを `app/src/main/assets/licenses/` に同梱します。第三者作品の利用条件はURL取込プレビューでも確認を求めます。
## Phase 10 — Version 2.8

同じユーザー提供mc_canvas-masterのOutputs/CanvasMasao_v28.jsとSamples_v28のpattern.gif/title.gif/ending.gif/gameover.gifを変更せずassets/masao-v28へ同梱します。原作者の標準素材に対する既存の再頒布自由の利用指示に従います。FX／V28それぞれのNOTICEを維持し、両RuntimeのSHA-256は core/fixtures.sha256 に記録しています。第三者取込素材へ条件を自動適用しません。

## 公開版の適用範囲

独自のAndroid/Core実装・UI・解析・テスト・文書・独自スクリプトと自作サンプルにはCC0-1.0が適用されます。公式標準資産と上記Runtimeについては、まさおコンストラクション原作者およびCanvasまさお開発者への帰属と既存NOTICEを保持します。所有者確認に基づき、公式素材の使用・加工・再頒布を認める従来の利用条件で同梱しています。

ランチャーアイコンはアプリ独自の背景図形に、標準pattern.gifの「メッセージ1」フレーム36の画素を合成したものです。パーツプレビューと計測テスト用の比較画像は対応する公式Runtimeの描画・座標と標準パターンを元にしています。設定カタログは提供元の公式Documents/InitialValue.jsの表から変換したものです。これらに含まれる公式素材・定義・説明には元の条件が適用されます。

Gradle WrapperはGradleの配布物で、Apache License 2.0に従います。AndroidX、Kotlin等の依存はビルド時に公式リポジトリから解決し、各配布物のライセンスと通知を維持します。Android SDK・JDKは開発環境で用意します。外部テスト入力の取得に使うリビジョンとハッシュはcoreのビルド設定とfixtures.sha256に記録しています。上流のテスト作品はテスト時に取得します。
