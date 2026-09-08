package com.example.trigger_timer;

import com.example.trigger_timer.ai.GeminiClient;
import com.example.trigger_timer.manager.GeminiKeyManager;
import com.example.trigger_timer.model.ApiKeyEntry;

import org.junit.Test;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying:
 * 1. ApiKeyEntry masking and runtime cooldown behavior.
 * 2. GeminiKeyManager retry-after duration parsing.
 * 3. GeminiClient rate-limit detection precision (429 only, excluding 400/401/403/404/network).
 */
public class ApiKeyRotationUnitTest {

    @Test
    public void testApiKeyMasking() {
        assertEquals("••••••••", ApiKeyEntry.getMaskedKey(null));
        assertEquals("••••••••", ApiKeyEntry.getMaskedKey(""));
        assertEquals("••••••••", ApiKeyEntry.getMaskedKey("   "));
        assertEquals("••••••••", ApiKeyEntry.getMaskedKey("12345678"));
        assertEquals("••••••••x70c", ApiKeyEntry.getMaskedKey("AIzaSyExampleKeyx70c"));
        assertEquals("••••••••1234", ApiKeyEntry.getMaskedKey("abcdef1234"));
    }

    @Test
    public void testApiKeyCooldownState() {
        ApiKeyEntry entry = new ApiKeyEntry("Test Key", "enc", "iv", true, 0);
        assertFalse(entry.isCoolingDown());
        assertEquals(0, entry.getRemainingCooldownSec());

        // Set cooldown 5 seconds into future
        entry.setCooldown(5000);
        assertTrue(entry.isCoolingDown());
        assertTrue(entry.getRemainingCooldownSec() > 0);

        // Clear cooldown
        entry.clearCooldown();
        assertFalse(entry.isCoolingDown());
        assertEquals(0, entry.getRemainingCooldownSec());
    }

    @Test
    public void testParseRetryAfterMs() {
        // Standard formats
        assertEquals(59_000L, GeminiKeyManager.parseRetryAfterMs("You exceeded your current quota. Please retry in 59.81s."));
        assertEquals(30_000L, GeminiKeyManager.parseRetryAfterMs("rate limit: retry after 30 seconds"));
        assertEquals(120_000L, GeminiKeyManager.parseRetryAfterMs("Retry-After: 120"));

        // Default fallback (60 seconds)
        assertEquals(GeminiKeyManager.DEFAULT_COOLDOWN_MS, GeminiKeyManager.parseRetryAfterMs(null));
        assertEquals(GeminiKeyManager.DEFAULT_COOLDOWN_MS, GeminiKeyManager.parseRetryAfterMs("Some unrelated error occurred"));

        // Clamping bounds: min 10s, max 300s
        assertEquals(10_000L, GeminiKeyManager.parseRetryAfterMs("retry in 2s"));
        assertEquals(300_000L, GeminiKeyManager.parseRetryAfterMs("retry after 600s"));
    }

    @Test
    public void testRateLimitDetectionPrecision() {
        // True cases: 429, RESOURCE_EXHAUSTED, Quota Exceeded
        assertTrue(GeminiClient.isRateLimitOrQuotaExhausted(
                new RuntimeException("429 RESOURCE_EXHAUSTED: Quota exceeded for metric")));
        assertTrue(GeminiClient.isRateLimitOrQuotaExhausted(
                new RuntimeException("Rate limit exceeded for your project. Please retry later.")));
        assertTrue(GeminiClient.isRateLimitOrQuotaExhausted(
                new IOException("Too many requests (status 429)")));

        // False cases: Non-429 client / auth / network errors must NEVER trigger key rotation
        assertFalse(GeminiClient.isRateLimitOrQuotaExhausted(
                new RuntimeException("400 INVALID_ARGUMENT: API key not valid. Please pass a valid API key.")));
        assertFalse(GeminiClient.isRateLimitOrQuotaExhausted(
                new RuntimeException("401 UNAUTHENTICATED: Invalid credentials")));
        assertFalse(GeminiClient.isRateLimitOrQuotaExhausted(
                new RuntimeException("403 PERMISSION_DENIED: The caller does not have permission")));
        assertFalse(GeminiClient.isRateLimitOrQuotaExhausted(
                new RuntimeException("404 NOT_FOUND: Model not found")));
        assertFalse(GeminiClient.isRateLimitOrQuotaExhausted(
                new UnknownHostException("Unable to resolve host generativelanguage.googleapis.com")));
        assertFalse(GeminiClient.isRateLimitOrQuotaExhausted(
                new SocketTimeoutException("timeout")));
        assertFalse(GeminiClient.isRateLimitOrQuotaExhausted(null));
    }
}
