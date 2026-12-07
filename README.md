# Trigger Timer（トリガータイマー）

イヤフォン操作でスマホに触れず使える、Gemini AI 搭載トレーニングタイマー ＆ 栄養管理 Android アプリ

Trigger Timer は、筋力トレーニングのセット間インターバルを正確に計測するバックグラウンドタイマー機能と、Google GenAI SDK（Gemini）を活用したパーソナル AI コーチング・食事栄養管理機能を統合した Android アプリケーションです。

事前登録したトレーニングメニューのインターバルをイヤフォンの音量操作で制御できるため、セットの合間にスマートフォンを操作せずトレーニングへ集中できます。

---

## 主な機能

### 1. ハンズフリー対応・バックグラウンドトレーニングタイマー
- イヤフォン音量ボタン連携: 登録済みメニューのインターバルをイヤフォンの音量アップ・ダウンで制御でき、スマホ画面に触れずワークアウトを継続できます。
- フォアグラウンドサービス動作 (`TimerService`): アプリのバックグラウンド移行時や画面消灯時でもタイマーが停止せず、正確なカウントダウンを維持します。
- アラート・通知連携: インターバル終了時に音・バイブレーション・通知でお知らせします。メディア再生との連携にも対応しています。

### 2. トレーニングレシピ（メニュー）管理
- カスタムメニュー作成 (`RecipeListActivity`, `RecipeEditActivity`): 種目・セット数・重量・インターバル時間などを組み合わせた「トレーニングレシピ」を登録・編集できます。
- クイック実行: 登録したレシピを選択するだけでスムーズにワークアウトを開始できます。

### 3. Gemini AI パーソナルコーチ ＆ 食事栄養解析
- 対話型 AI チャット (`AiChatActivity`): Gemini（Gemini 3.6 Flash 等）を活用し、トレーニングのアドバイスやフォーム確認、メニュー提案をリアルタイムに行います。
- 食事写真の AI 栄養分析: 食事の写真を送信するだけで、AI が画像を解析し栄養素や改善アドバイスを提供します。
- 長期記憶 ＆ 会話自動圧縮 (`ConversationCompressionManager`): 会話が長くなっても要約処理により目標や好みを JSON 形式で抽出・保持し、トークン消費を抑えながら一貫したサポートを行います。
- API キー管理 ＆ モデル自動フォールバック (`GeminiKeyManager`, `GeminiModelManager`): 複数 API キーの暗号化管理・切り替えおよびモデル自動フォールバックに対応し、エラーや一時的な制限（429 等）発生時にも接続の継続性を高めています。

### 4. 栄養・アクティビティカレンダー
- ログの視覚化 (`NutritionCalendarActivity`): 日々の食事内容・カロリー・栄養バランス・トレーニング実績をカレンダー上で一元管理し、振り返りができます。

---

## 技術スタック / 開発環境

| 項目 | 仕様・使用ライブラリ |
| :--- | :--- |
| プラットフォーム | Android（Kotlin / Java） |
| Package Name | `com.example.trigger_timer` |
| Compile SDK | 36 |
| Min SDK | 26（Android 8.0 Oreo 以上） |
| Target SDK | 35 |
| AI SDK | Google GenAI SDK (`com.google.genai:google-genai:1.70.0`) |
| UI Framework | Material Design Components, ConstraintLayout, AppCompat |
| バックグラウンド処理 | Android Foreground Service (`mediaPlayback`) |
| その他ライブラリ | Guava (`31.1-android`), JSoup (`1.17.2`) |

---

## プロジェクト構成

```text
app/src/main/
├── java/com/example/trigger_timer/
│   ├── MainActivity.kt / .java              # メインエントリーポイント
│   ├── ui/
│   │   ├── RecipeListActivity.kt            # レシピ一覧画面
│   │   ├── RecipeEditActivity.kt            # レシピ編集・作成画面
│   │   ├── AiChatActivity.kt                # AIチャット画面
│   │   └── NutritionCalendarActivity.kt     # 栄養・ログカレンダー画面
│   ├── service/
│   │   └── TimerService.kt                  # フォアグラウンドタイマーサービス
│   ├── manager/
│   │   ├── GeminiModelManager.kt            # AIモデル切り替え・接続管理
│   │   └── GeminiKeyManager.kt              # APIキーの管理・暗号化・切り替え
│   └── ai/
│       ├── ConversationCompressionManager   # 会話コンテキスト圧縮・要約
│       └── GeminiPromptBuilder.kt           # 画像解析・プロンプト生成
└── res/
    └── layout/                              # アクティビティ・ダイアログのUIレイアウト