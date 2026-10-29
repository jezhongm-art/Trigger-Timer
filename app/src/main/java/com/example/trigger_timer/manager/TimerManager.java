package com.example.trigger_timer.manager;

import android.content.Context;
import android.os.CountDownTimer;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.concurrent.CopyOnWriteArrayList;

public class TimerManager {
    private static final String TAG = "TimerManager";

    public enum TimerState {
        IDLE,       // Initial state or ready
        RUNNING,    // Counting down
        FINISHING,  // 00:00 reached, playing feedback & ducking audio
        STOPPED     // Manually stopped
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

    private CountDownTimer countDownTimer;
    private volatile TimerState currentState = TimerState.IDLE;
    private int totalSeconds = 30;
    private int remainingSeconds = 30;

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

    public void addListener(TimerListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(TimerListener listener) {
        listeners.remove(listener);
    }

    public synchronized void start(int seconds) {
        // Prevent starting a new timer while finishing/playing completion feedback
        if (currentState == TimerState.FINISHING) {
            Log.w(TAG, "Cannot start timer while in FINISHING state.");
            return;
        }

        // If already running with the exact same configuration, ignore duplicate trigger
        if (currentState == TimerState.RUNNING && this.totalSeconds == seconds && this.remainingSeconds == seconds) {
            Log.d(TAG, "Timer is already running at full duration, skipping redundant start.");
            return;
        }

        cancelInternal();
        this.totalSeconds = seconds;
        this.remainingSeconds = seconds;
        setState(TimerState.RUNNING);

        Log.d(TAG, "Starting timer: " + totalSeconds + "s");

        mainHandler.post(() -> {
            for (TimerListener l : listeners) {
                l.onTimerStarted(totalSeconds);
                l.onTimerTick(remainingSeconds, totalSeconds);
            }
        });

        long millisInFuture = (long) seconds * 1000L;
        countDownTimer = new CountDownTimer(millisInFuture, 1000L) {
            @Override
            public void onTick(long millisUntilFinished) {
                int secs = (int) Math.round((double) millisUntilFinished / 1000.0);
                remainingSeconds = Math.max(0, secs);
                mainHandler.post(() -> {
                    for (TimerListener l : listeners) {
                        l.onTimerTick(remainingSeconds, totalSeconds);
                    }
                });
            }

            @Override
            public void onFinish() {
                synchronized (TimerManager.this) {
                    remainingSeconds = 0;
                    setState(TimerState.FINISHING);
                }
                Log.d(TAG, "Timer reached 0:00 -> Transitioned to FINISHING");

                mainHandler.post(() -> {
                    for (TimerListener l : listeners) {
                        l.onTimerTick(0, totalSeconds);
                        l.onTimerFinished();
                    }
                });

                if (appContext != null) {
                    AudioFeedbackManager.getInstance(appContext).playTimerCompletionFeedback(() -> {
                        synchronized (TimerManager.this) {
                            if (currentState == TimerState.FINISHING) {
                                setState(TimerState.IDLE);
                                remainingSeconds = totalSeconds;
                                Log.d(TAG, "Audio feedback finished -> Transitioned to IDLE");
                            }
                        }
                    });
                } else {
                    synchronized (TimerManager.this) {
                        if (currentState == TimerState.FINISHING) {
                            setState(TimerState.IDLE);
                            remainingSeconds = totalSeconds;
                        }
                    }
                }
            }
        };

        countDownTimer.start();
    }

    public synchronized void start() {
        int duration = SettingsManager.getInstance(appContext).getDurationSeconds();
        start(duration);
    }

    public synchronized void stop() {
        if (currentState != TimerState.RUNNING && currentState != TimerState.FINISHING) {
            return;
        }
        cancelInternal();
        setState(TimerState.STOPPED);
        Log.d(TAG, "Timer stopped at " + remainingSeconds + "s");
        mainHandler.post(() -> {
            for (TimerListener l : listeners) {
                l.onTimerStopped(remainingSeconds);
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
        cancelInternal();
        TimerState previousState = currentState;
        this.totalSeconds = seconds;
        this.remainingSeconds = seconds;

        if (previousState == TimerState.RUNNING) {
            setState(TimerState.RUNNING);
            Log.d(TAG, "Restarting running timer: " + totalSeconds + "s");

            mainHandler.post(() -> {
                for (TimerListener l : listeners) {
                    l.onTimerStarted(totalSeconds);
                    l.onTimerTick(remainingSeconds, totalSeconds);
                }
            });

            long millisInFuture = (long) seconds * 1000L;
            countDownTimer = new CountDownTimer(millisInFuture, 1000L) {
                @Override
                public void onTick(long millisUntilFinished) {
                    int secs = (int) Math.round((double) millisUntilFinished / 1000.0);
                    remainingSeconds = Math.max(0, secs);
                    mainHandler.post(() -> {
                        for (TimerListener l : listeners) {
                            l.onTimerTick(remainingSeconds, totalSeconds);
                        }
                    });
                }

                @Override
                public void onFinish() {
                    synchronized (TimerManager.this) {
                        remainingSeconds = 0;
                        setState(TimerState.FINISHING);
                    }
                    Log.d(TAG, "Timer reached 0:00 -> Transitioned to FINISHING");

                    mainHandler.post(() -> {
                        for (TimerListener l : listeners) {
                            l.onTimerTick(0, totalSeconds);
                            l.onTimerFinished();
                        }
                    });

                    AudioFeedbackManager.getInstance(appContext).playTimerCompletionFeedback(() -> {
                        synchronized (TimerManager.this) {
                            if (currentState == TimerState.FINISHING) {
                                setState(TimerState.IDLE);
                                remainingSeconds = totalSeconds;
                                Log.d(TAG, "Audio feedback finished -> Transitioned to IDLE");
                            }
                        }
                    });
                }
            };
            countDownTimer.start();
        } else {
            if (previousState == TimerState.FINISHING) {
                setState(TimerState.STOPPED);
            } else {
                setState(previousState);
            }
            Log.d(TAG, "Restarted timer in non-running state (" + currentState + "), remaining set to: " + remainingSeconds + "s");
            mainHandler.post(() -> {
                for (TimerListener l : listeners) {
                    l.onTimerTick(remainingSeconds, totalSeconds);
                    l.onTimerStopped(remainingSeconds);
                }
            });
        }
    }

    public synchronized void reset() {
        cancelInternal();
        this.totalSeconds = (appContext != null) ? SettingsManager.getInstance(appContext).getDurationSeconds() : 30;
        this.remainingSeconds = totalSeconds;
        setState(TimerState.IDLE);
        mainHandler.post(() -> {
            for (TimerListener l : listeners) {
                l.onTimerTick(remainingSeconds, totalSeconds);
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
            mainHandler.post(() -> {
                for (TimerListener l : listeners) {
                    l.onTimerTick(remainingSeconds, totalSeconds);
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

    private void setState(TimerState state) {
        this.currentState = state;
        mainHandler.post(() -> {
            for (TimerListener l : listeners) {
                l.onTimerStateChanged(state);
            }
        });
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
