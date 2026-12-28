# Canvasまさお標準素材・Runtime

原作者: 福田直人氏（まさおコンストラクション）

本アプリは、 `mc_canvas-master/Samples/` にある標準素材
全12種のGIF（pattern、pattern_pc3、mapchip、title、ending、gameover、chizu、haikeiとその各variant）と、
`mc_canvas-master/Outputs/CanvasMasao.js` を、変更せず `app/src/main/assets/masao/` に同梱します。
提供元: https://github.com/Ryo-9399/mc_canvas

まさおメーカーMobileで使用する公式素材は福田直人氏に権利が帰属します。
Canvasまさおのランタイムは上記プロジェクトの方針に準じます。

## 年越しカレンダーⅧ2026-2027

READMEの `docs/images/advent-banner8.png` は[主催者が配布しているバナー](https://c94.masao.space/advent/i/advent_banner8.png)です。[参加案内](https://c94.masao.space/advent/)に従って掲載しています。アプリ独自部分のCC0の対象外です。

## ビルドツールと依存ライブラリ

jsoup 1.23.2（MIT）、Mozilla Rhino 1.9.0（MPL 2.0）、OkHttp 4.12.0 / Okio 3.6.0（Apache 2.0）、desugar_jdk_libs 2.1.5（Apache 2.0）を使用します。各ライブラリの原ソースは改変していません。Rhinoは構文解析だけに使用します。ライセンス本文、出典、Rhinoの対応ソースへのリンクを `app/src/main/assets/licenses/` に同梱します。第三者作品の利用条件はURL取込プレビューでも確認を求めます。