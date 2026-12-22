package com.example.trigger_timer;

import com.example.trigger_timer.manager.AudioFeedbackManager;
import com.example.trigger_timer.manager.TimerManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class TimerAccuracyAndLifecycleUnitTest {

    private static class FakeClock implements TimerManager.Clock {
        long nowMs = 10_000L;

        @Override
        public long elapsedRealtime() {
            return nowMs;
        }
    }

    private TimerManager timerManager;
    private FakeClock fakeClock;
    private List<Integer> tickedSeconds;
    private AtomicInteger finishedCount;
    private AtomicInteger stoppedCount;
    private List<TimerManager.TimerState> stateHistory;
    private TimerManager.TimerListener listener;

    @Before
    public void setUp() {
        timerManager = TimerManager.getInstance(null);
        fakeClock = new FakeClock();
        timerManager.setClockForTesting(fakeClock);
        timerManager.setMainThreadPosterForTesting(Runnable::run);
        timerManager.setFeedbackBridgeForTesting(null);
        timerManager.reset();

        tickedSeconds = new ArrayList<>();
        finishedCount = new AtomicInteger(0);
        stoppedCount = new AtomicInteger(0);
        stateHistory = new ArrayList<>();

        listener = new TimerManager.TimerListener() {
            @Override
            public void onTimerStarted(int totalSeconds) {}

            @Override
            public void onTimerTick(int remainingSeconds, int totalSeconds) {
                tickedSeconds.add(remainingSeconds);
            }

            @Override
            public void onTimerStopped(int remainingSeconds) {
                stoppedCount.incrementAndGet();
            }

            @Override
            public void onTimerFinished() {
                finishedCount.incrementAndGet();
            }

            @Override
            public void onTimerStateChanged(TimerManager.TimerState newState) {
                stateHistory.add(newState);
            }
        };
        timerManager.addListener(listener);
    }

    @After
    public void tearDown() {
        timerManager.removeListener(listener);
        timerManager.reset();
        timerManager.resetTestingHooks();
    }

    // 1. ElapsedRealtime-based remaining seconds never skips a second even with uneven tick jitter
    @Test
    public void testElapsedRealtimeCountdownDoesNotSkipSeconds() {
        timerManager.start(5); // end = 15,000ms, initial tick emits 5
        assertEquals(1, tickedSeconds.size());
        assertEquals(Integer.valueOf(5), tickedSeconds.get(0));

        // Simulate jittery 250ms-ish ticks across full 5-second countdown
        long[] timestamps = {
                10_250L, 10_500L, 10_990L, // still >4000ms -> 5
                11_050L, 11_400L, 11_999L, // >3000ms -> 4
                12_010L, 12_600L,          // >2000ms -> 3
                13_100L, 13_800L,          // >1000ms -> 2
                14_050L, 14_750L,          // >0ms    -> 1
                15_000L                    // 0ms     -> 0
        };
        for (long ts : timestamps) {
            fakeClock.nowMs = ts;
            timerManager.evaluateTickForTesting();
        }

        assertEquals(List.of(5, 4, 3, 2, 1, 0), tickedSeconds);
    }

    // 2. Multiple 250ms ticks within the same second do NOT emit duplicate onTimerTick callbacks
    @Test
    public void testMultiple250msTicksWithinSameSecondDoNotDuplicate() {
        timerManager.start(10); // end = 20,000ms, initial tick = 10
        tickedSeconds.clear();

        // 4 ticks within the 9-second bucket (remaining 8950ms .. 8050ms -> ceil = 9)
        fakeClock.nowMs = 11_050L;
        timerManager.evaluateTickForTesting();
        fakeClock.nowMs = 11_300L;
        timerManager.evaluateTickForTesting();
        fakeClock.nowMs = 11_550L;
        timerManager.evaluateTickForTesting();
        fakeClock.nowMs = 11_800L;
        timerManager.evaluateTickForTesting();

        assertEquals("Only one tick should be emitted for remaining=9", 1, tickedSeconds.size());
        assertEquals(Integer.valueOf(9), tickedSeconds.get(0));
        assertEquals(9, timerManager.getRemainingSeconds());
    }

    // 3. computeRemainingSeconds boundary math
    @Test
    public void testComputeRemainingSecondsBoundaries() {
        assertEquals(10, TimerManager.computeRemainingSeconds(20_000L, 10_000L));
        assertEquals(10, TimerManager.computeRemainingSeconds(20_000L, 10_999L));
        assertEquals(9, TimerManager.computeRemainingSeconds(20_000L, 11_000L));
        assertEquals(1, TimerManager.computeRemainingSeconds(20_000L, 19_999L));
        assertEquals(0, TimerManager.computeRemainingSeconds(20_000L, 20_000L));
        assertEquals(0, TimerManager.computeRemainingSeconds(20_000L, 25_000L));
    }

    // 4. stop() during FINISHING cancels feedback and cleanly transitions to STOPPED
    @Test
    public void testStopDuringFinishingCancelsFeedbackAndTransitionsToStopped() {
        AtomicInteger playCount = new AtomicInteger(0);
        AtomicInteger cancelCount = new AtomicInteger(0);
        AtomicReference<Runnable> capturedOnComplete = new AtomicReference<>();

        timerManager.setFeedbackBridgeForTesting(new TimerManager.FeedbackBridge() {
            @Override
            public void playCompletionFeedback(Runnable onComplete) {
                playCount.incrementAndGet();
                capturedOnComplete.set(onComplete);
            }

            @Override
            public void cancelFeedback() {
                cancelCount.incrementAndGet();
            }
        });

        timerManager.start(3);
        fakeClock.nowMs = 13_000L;
        timerManager.simulateFinishForTesting();

        assertEquals(TimerManager.TimerState.FINISHING, timerManager.getState());
        assertEquals(1, playCount.get());
        assertEquals(1, finishedCount.get());

        // Stop while FINISHING
        timerManager.stop();
        assertEquals(TimerManager.TimerState.STOPPED, timerManager.getState());
        assertEquals(1, cancelCount.get());
        assertEquals(1, stoppedCount.get());

        // Even if stale onComplete callback fires afterwards, state must remain STOPPED
        if (capturedOnComplete.get() != null) {
            capturedOnComplete.get().run();
        }
        assertEquals(TimerManager.TimerState.STOPPED, timerManager.getState());
    }

    // 5. After stopping from FINISHING, starting a new timer succeeds cleanly
    @Test
    public void testCanStartNewTimerAfterStopFromFinishing() {
        timerManager.setFeedbackBridgeForTesting(new TimerManager.FeedbackBridge() {
            @Override
            public void playCompletionFeedback(Runnable onComplete) {
                // Intentionally hold FINISHING state until cancelled
            }

            @Override
            public void cancelFeedback() {}
        });

        timerManager.start(2);
        timerManager.simulateFinishForTesting();
        assertEquals(TimerManager.TimerState.FINISHING, timerManager.getState());

        // Start while FINISHING is rejected
        timerManager.start(10);
        assertEquals(TimerManager.TimerState.FINISHING, timerManager.getState());

        // Stop transitions to STOPPED, then start(10) succeeds
        timerManager.stop();
        assertEquals(TimerManager.TimerState.STOPPED, timerManager.getState());

        timerManager.start(10);
        assertTrue(timerManager.isRunning());
        assertEquals(10, timerManager.getTotalSeconds());
        assertEquals(10, timerManager.getRemainingSeconds());
    }

    // 6. Normal completion transitions FINISHING -> IDLE and restores remainingSeconds to totalSeconds
    @Test
    public void testNormalCompletionTransitionsFinishingToIdle() {
        AtomicReference<Runnable> capturedOnComplete = new AtomicReference<>();
        timerManager.setFeedbackBridgeForTesting(new TimerManager.FeedbackBridge() {
            @Override
            public void playCompletionFeedback(Runnable onComplete) {
                capturedOnComplete.set(onComplete);
            }

            @Override
            public void cancelFeedback() {}
        });

        timerManager.start(15);
        timerManager.simulateFinishForTesting();
        assertEquals(TimerManager.TimerState.FINISHING, timerManager.getState());
        assertEquals(0, timerManager.getRemainingSeconds());

        // Complete audio feedback normally
        capturedOnComplete.get().run();
        assertEquals(TimerManager.TimerState.IDLE, timerManager.getState());
        assertEquals(15, timerManager.getRemainingSeconds());
    }

    // 7. AudioFeedbackManager PCM chime buffer has expected duration (~720ms), calm pitch, strong audible peak, and smooth endpoints
    @Test
    public void testCompletionChimePcmGenerationSanity() {
        short[] pcm = AudioFeedbackManager.generateCompletionChimePcm();
        assertTrue("Chime PCM must be ~720ms", pcm.length >= 28000 && pcm.length <= 36000);
        assertEquals("Fade-in start sample should be zero", 0, pcm[0]);
        assertEquals("Trailing silence end sample should be zero", 0, pcm[pcm.length - 1]);

        int maxAbs = 0;
        for (short s : pcm) {
            int abs = Math.abs(s);
            if (abs > maxAbs) {
                maxAbs = abs;
            }
        }
        assertTrue("Chime peak should be clearly audible (>70% FS)", maxAbs > 23000);
        assertTrue("Chime peak should not hard-clip", maxAbs <= Short.MAX_VALUE);

        // Estimate fundamental pitch of note 1 (50ms..150ms) via zero-crossing rate: should be calm (~440Hz, well below 880Hz)
        int start = (44100 * 50) / 1000;
        int end = (44100 * 150) / 1000;
        int zeroCrossings = 0;
        for (int i = start + 1; i < end; i++) {
            if ((pcm[i - 1] <= 0 && pcm[i] > 0) || (pcm[i - 1] >= 0 && pcm[i] < 0)) {
                zeroCrossings++;
            }
        }
        double estimatedHz = (zeroCrossings / 2.0) / 0.1;
        assertTrue("Note 1 pitch should be calm mid-range (380..520Hz), was " + estimatedHz,
                estimatedHz >= 380.0 && estimatedHz <= 520.0);
    }
}
