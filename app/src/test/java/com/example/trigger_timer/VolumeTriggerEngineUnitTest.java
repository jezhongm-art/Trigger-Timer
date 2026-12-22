package com.example.trigger_timer;

import android.view.KeyEvent;

import com.example.trigger_timer.manager.VolumeTriggerEngine;
import com.example.trigger_timer.model.TriggerEvent;

import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class VolumeTriggerEngineUnitTest {

    private VolumeTriggerEngine engine;

    @Before
    public void setUp() {
        engine = new VolumeTriggerEngine();
    }

    // 1. computeSafeAnchor: min=0, max=15 -> 0->1, 15->14, 7->7
    @Test
    public void testComputeSafeAnchorStandardRange() {
        assertEquals(1, VolumeTriggerEngine.computeSafeAnchor(0, 0, 15));
        assertEquals(14, VolumeTriggerEngine.computeSafeAnchor(15, 0, 15));
        assertEquals(7, VolumeTriggerEngine.computeSafeAnchor(7, 0, 15));
    }

    // 2. computeSafeAnchor: min=1, max=15 -> 1->2; high-step max=150 -> 150->149, 0->1; narrow range -> unchanged
    @Test
    public void testComputeSafeAnchorNonZeroMinAndHighStepDevices() {
        assertEquals(2, VolumeTriggerEngine.computeSafeAnchor(1, 1, 15));
        assertEquals(149, VolumeTriggerEngine.computeSafeAnchor(150, 0, 150));
        assertEquals(1, VolumeTriggerEngine.computeSafeAnchor(0, 0, 150));
        assertEquals(0, VolumeTriggerEngine.computeSafeAnchor(0, 0, 1));
        assertEquals(1, VolumeTriggerEngine.computeSafeAnchor(1, 0, 1));
    }

    // 3. Normal VOLUME_UP detection (+1, +2)
    @Test
    public void testEvaluateVolumeUpPositiveDeltas() {
        engine.syncVolume(5);
        VolumeTriggerEngine.EvaluationResult r1 = engine.evaluateVolumeChange(
                5, 6, 0, 15, 1000L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertTrue(r1.isTriggered());
        assertEquals(TriggerEvent.EventType.VOLUME_UP, r1.getEventType());
        assertEquals(1, r1.getDelta());
        assertEquals(6, engine.getPreviousVolume());

        VolumeTriggerEngine.EvaluationResult r2 = engine.evaluateVolumeChange(
                6, 8, 0, 15, 1400L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertTrue(r2.isTriggered());
        assertEquals(TriggerEvent.EventType.VOLUME_UP, r2.getEventType());
        assertEquals(2, r2.getDelta());
        assertEquals(8, engine.getPreviousVolume());
    }

    // 4. Normal VOLUME_DOWN detection (-1, -3)
    @Test
    public void testEvaluateVolumeDownNegativeDeltas() {
        engine.syncVolume(10);
        VolumeTriggerEngine.EvaluationResult r1 = engine.evaluateVolumeChange(
                10, 9, 0, 15, 1000L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertTrue(r1.isTriggered());
        assertEquals(TriggerEvent.EventType.VOLUME_DOWN, r1.getEventType());
        assertEquals(-1, r1.getDelta());

        VolumeTriggerEngine.EvaluationResult r2 = engine.evaluateVolumeChange(
                9, 6, 0, 15, 1400L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertTrue(r2.isTriggered());
        assertEquals(TriggerEvent.EventType.VOLUME_DOWN, r2.getEventType());
        assertEquals(-3, r2.getDelta());
    }

    // 5. Same-direction debounce: <=300ms absorbed, 301ms accepted
    @Test
    public void testSameDirectionDebounce300msBoundary() {
        engine.syncVolume(5);
        assertTrue(engine.evaluateVolumeChange(5, 6, 0, 15, 1000L, TriggerEvent.SourceType.BROADCAST_RECEIVER).isTriggered());
        // Within 300ms (at 1300ms) -> absorbed
        assertFalse(engine.evaluateVolumeChange(6, 7, 0, 15, 1300L, TriggerEvent.SourceType.BROADCAST_RECEIVER).isTriggered());
        assertEquals(7, engine.getPreviousVolume());
        // At 1301ms (301ms after last accepted at 1000ms) -> accepted
        VolumeTriggerEngine.EvaluationResult r3 = engine.evaluateVolumeChange(
                7, 8, 0, 15, 1301L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertTrue(r3.isTriggered());
        assertEquals(TriggerEvent.EventType.VOLUME_UP, r3.getEventType());
    }

    // 6. Opposite-direction event (UP immediately followed by DOWN) is allowed outside echo-back grace
    @Test
    public void testOppositeDirectionAllowedImmediatelyOutsideEchoBack() {
        engine.syncVolume(7);
        VolumeTriggerEngine.EvaluationResult up = engine.evaluateVolumeChange(
                7, 8, 0, 15, 1000L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertTrue(up.isTriggered());
        assertEquals(TriggerEvent.EventType.VOLUME_UP, up.getEventType());

        VolumeTriggerEngine.EvaluationResult down = engine.evaluateVolumeChange(
                8, 7, 0, 15, 1050L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertTrue(down.isTriggered());
        assertEquals(TriggerEvent.EventType.VOLUME_DOWN, down.getEventType());
    }

    // 7. Volume changes during suppression window (now < suppressionUntilMs) are ignored and previousVolume tracks latest
    @Test
    public void testSuppressionWindowIgnoresChangesAndTracksVolume() {
        engine.syncVolume(8);
        engine.beginSuppression(1000L, 450L, 7);

        // Inside window (1200ms < 1450ms)
        VolumeTriggerEngine.EvaluationResult during = engine.evaluateVolumeChange(
                8, 7, 0, 15, 1200L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertFalse(during.isTriggered());
        assertEquals(7, engine.getPreviousVolume());

        // Still inside window (1449ms < 1450ms)
        VolumeTriggerEngine.EvaluationResult stillDuring = engine.evaluateVolumeChange(
                7, 9, 0, 15, 1449L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertFalse(stillDuring.isTriggered());
        assertEquals(9, engine.getPreviousVolume());
    }

    // 8. Bluetooth AVRCP delayed echo-back: 400ms after suppression ends, returning to expectedTargetVolume is discarded
    @Test
    public void testBluetoothAvrcpDelayedEchoBackDiscarded() {
        engine.syncVolume(8);
        // Restore to 7 starts at 1000ms for 450ms -> suppression ends at 1450ms, echo grace ends at 1900ms
        engine.beginSuppression(1000L, 450L, 7);

        // At 1850ms (400ms after suppression ended), delayed echo-back reports volume 7
        VolumeTriggerEngine.EvaluationResult echo = engine.evaluateVolumeChange(
                8, 7, 0, 15, 1850L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertFalse("Delayed AVRCP echo-back to expectedTargetVolume must be discarded", echo.isTriggered());
        assertEquals(7, engine.getPreviousVolume());

        // Genuine user action to a different volume (7 -> 8) at 1860ms should still trigger
        VolumeTriggerEngine.EvaluationResult realUp = engine.evaluateVolumeChange(
                7, 8, 0, 15, 1860L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertTrue(realUp.isTriggered());
        assertEquals(TriggerEvent.EventType.VOLUME_UP, realUp.getEventType());
    }

    // 9. Suppression extension safety: shorter suppression never shortens existing longer deadline
    @Test
    public void testSuppressionExtensionNeverShortensExistingDeadline() {
        engine.syncVolume(5);
        engine.beginSuppression(1000L, 1000L, 5); // until 2000ms
        engine.beginSuppression(1100L, 200L, 5);  // would be 1300ms (< 2000ms) -> must NOT shorten

        assertTrue(engine.isSuppressed(1500L));
        VolumeTriggerEngine.EvaluationResult res = engine.evaluateVolumeChange(
                5, 6, 0, 15, 1500L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertFalse("Must remain suppressed until original 2000ms deadline", res.isTriggered());
    }

    // 10. Device switch suppression (800ms): speaker->BT volume jump ignored and previousVolume synced
    @Test
    public void testDeviceSwitchSuppressionIgnoresVolumeJumpAndSyncs() {
        engine.syncVolume(12); // speaker volume
        engine.beginDeviceSwitchSuppression(1000L, 800L);

        // BT connects with volume 4 at 1200ms
        VolumeTriggerEngine.EvaluationResult jump = engine.evaluateVolumeChange(
                12, 4, 0, 15, 1200L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertFalse(jump.isTriggered());
        assertEquals(4, engine.getPreviousVolume());

        // After 800ms window (at 1850ms), user presses UP on BT (4 -> 5)
        VolumeTriggerEngine.EvaluationResult afterSwitch = engine.evaluateVolumeChange(
                4, 5, 0, 15, 1850L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertTrue(afterSwitch.isTriggered());
        assertEquals(TriggerEvent.EventType.VOLUME_UP, afterSwitch.getEventType());
    }

    // 11. Boundary fallback at maxVol (prev == cur == maxVol) triggers VOLUME_UP outside restore grace
    @Test
    public void testBoundaryFallbackAtMaxVolume() {
        engine.syncVolume(15);
        VolumeTriggerEngine.EvaluationResult res = engine.evaluateVolumeChange(
                15, 15, 0, 15, 2000L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertTrue(res.isTriggered());
        assertEquals(TriggerEvent.EventType.VOLUME_UP, res.getEventType());

        // Second boundary broadcast within 300ms must be debounced
        VolumeTriggerEngine.EvaluationResult dup = engine.evaluateVolumeChange(
                15, 15, 0, 15, 2100L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertFalse(dup.isTriggered());
    }

    // 12. Boundary fallback at minVol (prev == cur == minVol) triggers VOLUME_DOWN, excluded right after restore
    @Test
    public void testBoundaryFallbackAtMinVolumeAndExcludedInRestoreGrace() {
        engine.syncVolume(0);
        VolumeTriggerEngine.EvaluationResult res = engine.evaluateVolumeChange(
                0, 0, 0, 15, 2000L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertTrue(res.isTriggered());
        assertEquals(TriggerEvent.EventType.VOLUME_DOWN, res.getEventType());

        // Right after restore (inside grace window), boundary fallback must be excluded
        engine.beginSuppression(3000L, 450L, 1);
        engine.syncVolume(0);
        VolumeTriggerEngine.EvaluationResult duringGrace = engine.evaluateVolumeChange(
                0, 0, 0, 15, 3600L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertFalse("Boundary fallback must be excluded during post-restore grace", duringGrace.isTriggered());
    }

    // 13. Simultaneous BroadcastReceiver + ContentObserver arrival produces only 1 trigger event
    @Test
    public void testBroadcastAndContentObserverSimultaneousArrivalDeduplicated() {
        engine.syncVolume(7);
        // Broadcast arrives first
        VolumeTriggerEngine.EvaluationResult rBroadcast = engine.evaluateVolumeChange(
                7, 8, 0, 15, 5000L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        // ContentObserver arrives at the same timestamp with prevFromIntent = -1
        VolumeTriggerEngine.EvaluationResult rObserver = engine.evaluateVolumeChange(
                -1, 8, 0, 15, 5000L, TriggerEvent.SourceType.CONTENT_OBSERVER_VOLUME);

        assertTrue(rBroadcast.isTriggered());
        assertFalse(rObserver.isTriggered());

        // Reverse order: ContentObserver arrives first, then Broadcast 10ms later
        VolumeTriggerEngine.EvaluationResult rObserver2 = engine.evaluateVolumeChange(
                -1, 9, 0, 15, 5500L, TriggerEvent.SourceType.CONTENT_OBSERVER_VOLUME);
        VolumeTriggerEngine.EvaluationResult rBroadcast2 = engine.evaluateVolumeChange(
                8, 9, 0, 15, 5510L, TriggerEvent.SourceType.BROADCAST_RECEIVER);

        assertTrue(rObserver2.isTriggered());
        assertFalse(rBroadcast2.isTriggered());
    }

    // 14. KeyEvent repeatCount > 0 is ignored, repeatCount == 0 triggers
    @Test
    public void testKeyEventRepeatCountIgnored() {
        assertEquals(
                TriggerEvent.EventType.VOLUME_UP,
                engine.evaluateKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0, 1000L)
        );
        assertNull(
                "Repeated KeyEvent (long-press) must be ignored",
                engine.evaluateKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 1, 1500L)
        );
        assertNull(
                "ACTION_UP must not trigger event",
                engine.evaluateKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_DOWN, 0, 1600L)
        );
        assertEquals(
                TriggerEvent.EventType.VOLUME_DOWN,
                engine.evaluateKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN, 0, 1600L)
        );
    }

    // 15. Uninitialized previousVolume uses prevFromIntent when available
    @Test
    public void testUninitializedPreviousVolumeUsesIntentPrev() {
        VolumeTriggerEngine.EvaluationResult res = engine.evaluateVolumeChange(
                6, 7, 0, 15, 1000L, TriggerEvent.SourceType.BROADCAST_RECEIVER);
        assertTrue(res.isTriggered());
        assertEquals(TriggerEvent.EventType.VOLUME_UP, res.getEventType());
        assertEquals(7, engine.getPreviousVolume());
    }
}
