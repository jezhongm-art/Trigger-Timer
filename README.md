Trigger Timer (トリガータイマー)

Gemini AIを搭載したスマート・トレーニングタイマー ＆ 栄養管理アシスタント

Trigger Timer は、筋トレやエクササイズのセット間インターバルを正確に計測するバックグラウンドタイマー機能と、Google GenAI SDK（Gemini）を活用したパーソナルAIコーチングおよび栄養・食事管理機能を統合したAndroidアプリケーションです。

主な機能
確実なバックグラウンド・トレーニングタイマー
フォアグラウンドサービス動作 (TimerService): アプリのバックグラウンド移行時や画面消灯時でもタイマーが停止せず、正確なカウントダウンを維持します。
通知 ＆ バイブレーション通知: インターバル終了時に音・振動・通知でお知らせ。メディア再生との連携にも対応しています。
トレーニングレシピ（メニュー）管理
カスタムメニュー作成 (RecipeListActivity, RecipeEditActivity): 種目、セット数、重量、インターバル時間などを組み合わせた自分だけの「トレーニングレシピ」を登録・編集できます。
クイック実行: 登録したレシピを選択してスムーズにワークアウトを開始できます。
Gemini AI パーソナルコーチ ＆ 栄養解析
対話型AIチャット (AiChatActivity): 最先端のLLM（Gemini 3.6 Flash等）を活用し、トレーニングのアドバイスやフォームの確認、メニュー提案をリアルタイムで行います。
食事写真のAI栄養分析: 食事の写真を送信するだけで、AIが画像を解析して栄養素やアドバイスを提供します。
長期記憶 ＆ 会話自動圧縮機能 (ConversationCompressionManager): 対話が長くなっても要約エンジンが目標や好みをJSON形式で抽出・維持し、トークン消費を抑えながら一貫したサポートを提供します。
マルチAPIキー＆自動フォールバック (GeminiKeyManager, GeminiModelManager): 複数のAPIキー自動ローテーションやモデル切り替え機能を備え、レート制限（429）やサーバーエラー時にも接続を維持します。
栄養・アクティビティカレンダー
ログの視覚化 (NutritionCalendarActivity): 日々の食事内容やカロリー・栄養バランス、トレーニング実績をカレンダー上でまとめて管理・追跡できます。
テクノロジー / 開発環境

項目	仕様・使用ライブラリ
プラットフォーム	Android (Kotlin / Java)
Package Name	com.example.trigger_timer
Compile SDK	36
Min SDK	26 (Android 8.0 Oreo 以上)
Target SDK	35
AI SDK	Google GenAI SDK (com.google.genai:google-genai:1.70.0)
UI Framework	Material Design Components, ConstraintLayout, AppCompat
非同期・バックグラウンド	Android Foreground Service (mediaPlayback)
その他ライブラリ	Guava (31.1-android), JSoup (1.17.2)

プロジェクト構造
app/src/main/
├── java/com/example/trigger_timer/
│   ├── MainActivity.kt / .java           # メインエントリーポイント
│   ├── ui/
│   │   ├── RecipeListActivity.kt         # レシピ一覧画面
│   │   ├── RecipeEditActivity.kt         # レシピ編集・作成画面
│   │   ├── AiChatActivity.kt             # AIチャット画面
│   │   └── NutritionCalendarActivity.kt  # 栄養・ログカレンダー画面
│   ├── service/
│   │   └── TimerService.kt               # フォアグラウンドタイマーサービス
│   ├── manager/
│   │   ├── GeminiModelManager.kt         # AIモデル切り替え・接続管理
│   │   └── GeminiKeyManager.kt           # APIキーの管理・暗号化・ローテーション
│   └── ai/
│       ├── ConversationCompressionManager # 会話コンテキスト圧縮・要約
│       └── GeminiPromptBuilder.kt        # 画像解析・プロンプト生成
└── res/layout/                           # アクティビティおよびダイアログのUIレイアウト

開発・セットアップ手順
リポジトリの取得
git clone https://github.com/your-username/Trigger_Timer.git
cd Trigger_Timer
プロジェクトのビルド
Android Studio（Ladybug以降推奨）でプロジェクトを開きます。
Gradle Sync を実行し、必要な依存関係を自動取得します。
Gemini APIキーの設定
アプリ起動後、設定ダイアログ（dialog_gemini_settings）よりご自身の Google Gemini APIキー を入力・保存してください。
必要な権限 (Permissions)
android.permission.INTERNET: Gemini API通信および外部データ取得
android.permission.FOREGROUND_SERVICE / FOREGROUND_SERVICE_MEDIA_PLAYBACK: タイマーのバックグラウンド動作保持
android.permission.VIBRATE: タイマー終了時のバイブレーション通知
android.permission.POST_NOTIFICATIONS: カウントダウンおよびアラート通知の表示
