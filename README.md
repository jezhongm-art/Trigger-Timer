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
- カスタムメニュー作成 (`RecipeListActivity`, `RecipeEditActivity`): 種目・セット数・インターバル時間を組み合わせた「トレーニングレシピ」を登録・編集できます。
- クイック実行: 登録したレシピを選択するだけでスムーズにワークアウトを開始できます。

### 3. Gemini AI パーソナルコーチ ＆ 食事栄養解析
- 対話型 AI チャット (`AiChatActivity`): `Gemini 3.5 Flash-Lite`（標準・高速）と `Gemini 4 Hydrogen`（高度・手動切替）の 2階層フォールバック構成を採用し、トレーニングのアドバイスやフォーム確認、メニュー提案をリアルタイムに行います。
- アクションモード切替 ＆ 写真解析: 「通常会話」「食事」「トレーニングメニュー」の 3モードに対応し、テキストや写真から食事記録カード・トレーニングレシピ候補カードを自動生成できます。
- 長期記憶 ＆ 会話自動圧縮 (`ConversationCompressionManager`): 会話が長くなっても要約処理により目標や好みを JSON 形式で抽出・保持し、トークン消費を抑えながら一貫したサポートを行います。
- API キー管理 ＆ モデル自動フォールバック (`GeminiKeyManager`, `GeminiModelManager`): 複数 API キーの暗号化管理・切り替えおよび 2階層モデル自動フォールバックに対応し、エラーや一時的な制限（429 等）発生時にも接続の継続性を高めています。

### 4. 栄養カレンダー
- ログの視覚化 (`NutritionCalendarActivity`): 日々の食事内容・カロリー・PFC 等の栄養バランスをカレンダー上で一元管理し、振り返りができます。

---

## 技術スタック / 開発環境

| 項目 | 仕様・使用ライブラリ |
| :--- | :--- |
| プラットフォーム | Android（Java 11） |
| Package Name | `com.example.trigger_timer` |
| Compile SDK | 36 |
| Min SDK | 26（Android 8.0 Oreo 以上） |
| Target SDK | 35 |
| AI SDK | Google GenAI SDK (`com.google.genai:google-genai:1.70.0`) |
| AI モデル | `Gemini 3.5 Flash-Lite`（標準・高速） / `Gemini 4 Hydrogen`（高度・手動切替）の 2階層フォールバック構成 |
| UI Framework | Material Design Components, ConstraintLayout, AppCompat |
| バックグラウンド処理 | Android Foreground Service (`mediaPlayback`) |
| その他ライブラリ | Guava (`31.1-android`) |

---

## プロジェクト構成

```text
app/src/main/
├── java/com/example/trigger_timer/
│   ├── MainActivity.java                       # メインエントリーポイント
│   ├── ui/
│   │   ├── RecipeListActivity.java             # レシピ一覧画面
│   │   ├── RecipeEditActivity.java             # レシピ編集・作成画面
│   │   ├── AiChatActivity.java                 # AIチャット画面
│   │   └── NutritionCalendarActivity.java      # 栄養カレンダー画面
│   ├── service/
│   │   └── TimerService.java                   # フォアグラウンドタイマーサービス
│   ├── manager/
│   │   ├── GeminiModelManager.java             # AIモデル切り替え・2階層フォールバック管理
│   │   └── GeminiKeyManager.java               # APIキーの管理・暗号化・切り替え
│   └── ai/
│       ├── ConversationCompressionManager.java # 会話コンテキスト圧縮・要約
│       └── GeminiPromptBuilder.java            # 画像解析・プロンプト生成
└── res/
    └── layout/                                 # アクティビティ・ダイアログのUIレイアウト
```
