package com.example.trigger_timer.manager;

import android.content.Context;
import android.os.CountDownTimer;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

public class TimerManager {
    private static final String TAG = "TimerManager";
    private static final long COUNTDOWN_TICK_INTERVAL_MS = 250L;

    public enum TimerState {
        IDLE,       // Initial state or ready
        RUNNING,    // Counting down
        FINISHING,  // 00:00 reached, playing feedback & ducking audio
        STOPPED     // Manually stopped
    }

    public interface Clock {
        long elapsedRealtime();
    }

    public interface FeedbackBridge {
        void playCompletionFeedback(Runnable onComplete);
        void cancelFeedback();
    }

    public interface TimerListener {
        void onTimerStarted(int totalSeconds);
        void onTimerTick(int remainingSeconds, int totalSeconds);
        void onTimerStopped(int remainingSeconds);
        void onTimerFinished();
        void onTimerStateChanged(TimerState newState);
    }

    private static TimerManager instance;
    private final Context appContext;
    private final CopyOnWriteArrayList<TimerListener> listeners = new CopyOnWriteArrayList<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private Clock clock = SystemClock::elapsedRealtime;
    private Consumer<Runnable> mainThreadPoster = null;
    private FeedbackBridge feedbackBridgeForTesting = null;

    private CountDownTimer countDownTimer;
    private volatile TimerState currentState = TimerState.IDLE;
    private int totalSeconds = 30;
    private int remainingSeconds = 30;
    private int lastNotifiedRemainingSeconds = -1;
    private long endElapsedRealtimeMs = 0L;

    private TimerManager(Context context) {
        this.appContext = context != null ? context.getApplicationContext() : null;
        if (this.appContext != null) {
            this.totalSeconds = SettingsManager.getInstance(appContext).getDurationSeconds();
        } else {
            this.totalSeconds = 30;
        }
        this.remainingSeconds = totalSeconds;
    }

    public static synchronized TimerManager getInstance(Context context) {
        if (instance == null) {
            instance = new TimerManager(context);
        }
        return instance;
    }

    public static int computeRemainingSeconds(long endElapsedRealtimeMs, long nowElapsedRealtimeMs) {
        long remainingMs = Math.max(0L, endElapsedRealtimeMs - nowElapsedRealtimeMs);
        return (int) Math.ceil(remainingMs / 1000.0);
    }

    public synchronized void setClockForTesting(Clock clock) {
        this.clock = (clock != null) ? clock : SystemClock::elapsedRealtime;
    }

    public synchronized void setMainThreadPosterForTesting(Consumer<Runnable> poster) {
        this.mainThreadPoster = poster;
    }

    public synchronized void setFeedbackBridgeForTesting(FeedbackBridge bridge) {
        this.feedbackBridgeForTesting = bridge;
    }

    public synchronized void resetTestingHooks() {
        this.clock = SystemClock::elapsedRealtime;
        this.mainThreadPoster = null;
        this.feedbackBridgeForTesting = null;
    }

    public synchronized void evaluateTickForTesting() {
        handleTickInternal();
    }

    public synchronized void simulateFinishForTesting() {
        handleFinishInternal();
    }

    public void addListener(TimerListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(TimerListener listener) {
        listeners.remove(listener);
    }

    public synchronized void start(int seconds) {
        if (currentState == TimerState.FINISHING) {
            Log.w(TAG, "Cannot start timer while in FINISHING state.");
            return;
        }

        if (currentState == TimerState.RUNNING && this.totalSeconds == seconds && this.remainingSeconds == seconds) {
            Log.d(TAG, "Timer is already running at full duration, skipping redundant start.");
            return;
        }

        cancelInternal();
        this.totalSeconds = seconds;
        this.remainingSeconds = seconds;
        this.lastNotifiedRemainingSeconds = seconds;
        long millisInFuture = (long) seconds * 1000L;
        this.endElapsedRealtimeMs = clock.elapsedRealtime() + millisInFuture;
        setState(TimerState.RUNNING);

        Log.d(TAG, "Starting timer: " + totalSeconds + "s");

        final int snapTotal = totalSeconds;
        final int snapRemaining = remainingSeconds;
        postToMain(() -> {
            for (TimerListener l : listeners) {
                l.onTimerStarted(snapTotal);
                l.onTimerTick(snapRemaining, snapTotal);
            }
        });

        countDownTimer = new CountDownTimer(millisInFuture, COUNTDOWN_TICK_INTERVAL_MS) {
            @Override
            public void onTick(long millisUntilFinished) {
                handleTickInternal();
            }

            @Override
            public void onFinish() {
                handleFinishInternal();
            }
        };

        countDownTimer.start();
    }

    private synchronized void handleTickInternal() {
        if (currentState != TimerState.RUNNING) {
            return;
        }
        int secs = computeRemainingSeconds(endElapsedRealtimeMs, clock.elapsedRealtime());
        if (secs != lastNotifiedRemainingSeconds) {
            remainingSeconds = secs;
            lastNotifiedRemainingSeconds = secs;
            final int snapRemaining = remainingSeconds;
            final int snapTotal = totalSeconds;
            postToMain(() -> {
                for (TimerListener l : listeners) {
                    l.onTimerTick(snapRemaining, snapTotal);
                }
            });
        }
    }

    private void handleFinishInternal() {
        final int snapTotal;
        final boolean shouldNotifyZeroTick;
        synchronized (this) {
            if (currentState != TimerState.RUNNING) {
                return;
            }
            remainingSeconds = 0;
            shouldNotifyZeroTick = (lastNotifiedRemainingSeconds != 0);
            lastNotifiedRemainingSeconds = 0;
            snapTotal = totalSeconds;
            setState(TimerState.FINISHING);
        }
        Log.d(TAG, "Timer reached 0:00 -> Transitioned to FINISHING");

        postToMain(() -> {
            for (TimerListener l : listeners) {
                if (shouldNotifyZeroTick) {
                    l.onTimerTick(0, snapTotal);
                }
                l.onTimerFinished();
            }
        });

        Runnable onFeedbackDone = () -> {
            synchronized (TimerManager.this) {
                if (currentState == TimerState.FINISHING) {
                    setState(TimerState.IDLE);
                    remainingSeconds = totalSeconds;
                    lastNotifiedRemainingSeconds = totalSeconds;
                    Log.d(TAG, "Audio feedback finished -> Transitioned to IDLE");
                }
            }
        };

        FeedbackBridge bridge = feedbackBridgeForTesting;
        if (bridge != null) {
            bridge.playCompletionFeedback(onFeedbackDone);
        } else if (appContext != null) {
            AudioFeedbackManager.getInstance(appContext).playTimerCompletionFeedback(onFeedbackDone);
        } else {
            onFeedbackDone.run();
        }
    }

    public synchronized void start() {
        int duration = SettingsManager.getInstance(appContext).getDurationSeconds();
        start(duration);
    }

    public synchronized void stop() {
        if (currentState != TimerState.RUNNING && currentState != TimerState.FINISHING) {
            return;
        }
        boolean wasFinishing = (currentState == TimerState.FINISHING);
        cancelInternal();
        if (wasFinishing) {
            cancelFeedbackInternal();
        }
        setState(TimerState.STOPPED);
        Log.d(TAG, "Timer stopped at " + remainingSeconds + "s");
        final int snapRemaining = remainingSeconds;
        postToMain(() -> {
            for (TimerListener l : listeners) {
                l.onTimerStopped(snapRemaining);
            }
        });
    }

    public synchronized void restart() {
        restart(this.totalSeconds);
    }

    public synchronized void restart(int seconds) {
        if (seconds <= 0) {
            seconds = (appContext != null) ? SettingsManager.getInstance(appContext).getDurationSeconds() : 30;
        }
        boolean wasFinishing = (currentState == TimerState.FINISHING);
        cancelInternal();
        if (wasFinishing) {
            cancelFeedbackInternal();
        }
        this.totalSeconds = seconds;
        this.remainingSeconds = seconds;
        this.lastNotifiedRemainingSeconds = seconds;
        setState(TimerState.STOPPED);

        Log.d(TAG, "Restarted timer to pre-start state: " + remainingSeconds + "s (STOPPED)");
        final int snapRemaining = remainingSeconds;
        final int snapTotal = totalSeconds;
        postToMain(() -> {
            for (TimerListener l : listeners) {
                l.onTimerTick(snapRemaining, snapTotal);
                l.onTimerStopped(snapRemaining);
            }
        });
    }

    public synchronized void reset() {
        boolean wasFinishing = (currentState == TimerState.FINISHING);
        cancelInternal();
        if (wasFinishing) {
            cancelFeedbackInternal();
        }
        this.totalSeconds = (appContext != null) ? SettingsManager.getInstance(appContext).getDurationSeconds() : 30;
        this.remainingSeconds = totalSeconds;
        this.lastNotifiedRemainingSeconds = totalSeconds;
        setState(TimerState.IDLE);
        final int snapRemaining = remainingSeconds;
        final int snapTotal = totalSeconds;
        postToMain(() -> {
            for (TimerListener l : listeners) {
                l.onTimerTick(snapRemaining, snapTotal);
            }
        });
    }

    public synchronized void setDuration(int seconds) {
        if (appContext != null) {
            SettingsManager.getInstance(appContext).setDurationSeconds(seconds);
        }
        if (currentState != TimerState.RUNNING && currentState != TimerState.FINISHING) {
            this.totalSeconds = seconds;
            this.remainingSeconds = seconds;
            this.lastNotifiedRemainingSeconds = seconds;
            final int snapRemaining = remainingSeconds;
            final int snapTotal = totalSeconds;
            postToMain(() -> {
                for (TimerListener l : listeners) {
                    l.onTimerTick(snapRemaining, snapTotal);
                }
            });
        }
    }

    private synchronized void cancelInternal() {
        if (countDownTimer != null) {
            countDownTimer.cancel();
            countDownTimer = null;
        }
    }

    private void cancelFeedbackInternal() {
        FeedbackBridge bridge = feedbackBridgeForTesting;
        if (bridge != null) {
            bridge.cancelFeedback();
        } else if (appContext != null) {
            AudioFeedbackManager.getInstance(appContext).cancelFeedback();
        }
    }

    private void setState(TimerState state) {
        this.currentState = state;
        postToMain(() -> {
            for (TimerListener l : listeners) {
                l.onTimerStateChanged(state);
            }
        });
    }

    private void postToMain(Runnable runnable) {
        Consumer<Runnable> poster = mainThreadPoster;
        if (poster != null) {
            poster.accept(runnable);
        } else {
            mainHandler.post(runnable);
        }
    }

    public synchronized TimerState getState() {
        return currentState;
    }

    public synchronized boolean isRunning() {
        return currentState == TimerState.RUNNING;
    }

    public synchronized int getRemainingSeconds() {
        return remainingSeconds;
    }

    public synchronized int getTotalSeconds() {
        return totalSeconds;
    }
}
