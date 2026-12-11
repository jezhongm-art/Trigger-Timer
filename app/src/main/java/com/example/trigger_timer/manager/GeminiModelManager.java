package com.example.trigger_timer.manager;

import android.util.Log;

import com.google.genai.errors.ApiException;
import com.google.genai.errors.ServerException;

import org.json.JSONException;

import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.net.ssl.SSLException;

/**
 * Manages Gemini AI model selection, 2-tier fallback hierarchy, temporary cooldown,
 * and error eligibility classification:
 * - Main Model: Gemini 3.5 Flash-Lite ("gemini-3.5-flash-lite")
 * - Advanced Model (manual switch): Gemini 4 Hydrogen ("gemini-4-hydrogen")
 * - Prioritizes user-selected model; falls back to the alternate model only on outage/429/404/timeout
 */
public class GeminiModelManager {

    private static final String TAG = "GeminiModelManager";

    // 2-tier Model Hierarchy identifiers
    public static final String MODEL_LITE = "gemini-3.5-flash-lite";
    public static final String MODEL_ADVANCED = "gemini-4-hydrogen";
    public static final String PRIMARY_MODEL = MODEL_LITE;

    // Immutable registered model list
    public static final List<String> MODEL_CHAIN = Collections.unmodifiableList(
            Arrays.asList(
                    MODEL_LITE,
                    MODEL_ADVANCED
            )
    );

    // Default cooldown duration for unavailable models (60 seconds)
    public static final long DEFAULT_MODEL_COOLDOWN_MS = 60_000L;

    private static GeminiModelManager instance;

    private volatile String selectedModel = MODEL_LITE;

    // Cooldown expiration timestamps (epoch ms)
    private final Map<String, Long> cooldownMap = new ConcurrentHashMap<>();
    private final Map<String, String> failureReasonMap = new ConcurrentHashMap<>();

    public GeminiModelManager() {
        // Public constructor for testing or dependency injection
    }

    public static synchronized GeminiModelManager getInstance() {
        if (instance == null) {
            instance = new GeminiModelManager();
        }
        return instance;
    }

    public String getSelectedModel() {
        return selectedModel;
    }

    public void setSelectedModel(String model) {
        if (MODEL_ADVANCED.equals(model)) {
            this.selectedModel = MODEL_ADVANCED;
        } else {
            this.selectedModel = MODEL_LITE;
        }
    }

    public boolean isAdvancedModelSelected() {
        return MODEL_ADVANCED.equals(selectedModel);
    }

    public static String getDisplayName(String model) {
        if (MODEL_ADVANCED.equals(model)) {
            return "Gemini 4 Hydrogen";
        }
        if (MODEL_LITE.equals(model)) {
            return "Gemini 3.5 Flash-Lite";
        }
        return model != null ? model : "Gemini";
    }

    /**
     * Only Gemini 4 Hydrogen accepts explicit thinkingLevel tuning;
     * Gemini 3.5 Flash-Lite defaults to minimal thinking and omits thinkingConfig.
     */
    public static boolean supportsThinkingLevel(String model) {
        return MODEL_ADVANCED.equals(model);
    }

    /**
     * Returns all registered models in default order (Lite -> Advanced).
     */
    public List<String> getAllRegisteredModels() {
        return MODEL_CHAIN;
    }

    private List<String> getOrderedModelsForSelection() {
        if (MODEL_ADVANCED.equals(selectedModel)) {
            return Arrays.asList(MODEL_ADVANCED, MODEL_LITE);
        }
        return Arrays.asList(MODEL_LITE, MODEL_ADVANCED);
    }

    /**
     * Returns candidate models for a new user request in priority order.
     * Models currently in cooldown are temporarily excluded from the returned candidates.
     */
    public synchronized List<String> getCandidateModels() {
        return filterByCooldown(getOrderedModelsForSelection());
    }

    /**
     * Returns candidate models for background tasks (e.g., conversation compression),
     * always prioritizing the fast/low-cost Lite model.
     */
    public synchronized List<String> getBackgroundCandidateModels() {
        return filterByCooldown(MODEL_CHAIN);
    }

    private List<String> filterByCooldown(List<String> orderedModels) {
        List<String> activeCandidates = new ArrayList<>();
        List<String> coolingDownCandidates = new ArrayList<>();

        for (String model : orderedModels) {
            if (isModelCoolingDown(model)) {
                coolingDownCandidates.add(model);
            } else {
                activeCandidates.add(model);
            }
        }

        if (!activeCandidates.isEmpty()) {
            return activeCandidates;
        }

        // If all models are cooling down, sort by remaining cooldown (lowest first)
        coolingDownCandidates.sort((m1, m2) ->
                Long.compare(getRemainingCooldownSec(m1), getRemainingCooldownSec(m2)));
        return coolingDownCandidates;
    }

    /**
     * Determines whether a model is currently in temporary cooldown.
     */
    public boolean isModelCoolingDown(String model) {
        if (model == null) return false;
        Long until = cooldownMap.get(model);
        if (until == null) return false;

        if (System.currentTimeMillis() >= until) {
            cooldownMap.remove(model);
            failureReasonMap.remove(model);
            logInfo("[GeminiModel] cooldown_expired: model=" + model + " restored to priority candidates.");
            return false;
        }
        return true;
    }

    /**
     * Returns remaining cooldown in seconds for diagnostic logs and status display.
     */
    public long getRemainingCooldownSec(String model) {
        if (model == null) return 0;
        Long until = cooldownMap.get(model);
        if (until == null) return 0;
        long remainingMs = until - System.currentTimeMillis();
        return Math.max(0, (remainingMs + 999) / 1000);
    }

    /**
     * Marks a model as temporarily unavailable and begins cooldown.
     */
    public void markModelUnavailable(String model, String reason) {
        markModelUnavailable(model, reason, DEFAULT_MODEL_COOLDOWN_MS);
    }

    /**
     * Marks a model as temporarily unavailable with a custom cooldown period.
     */
    public void markModelUnavailable(String model, String reason, long customCooldownMs) {
        if (model == null) return;
        long until = System.currentTimeMillis() + customCooldownMs;
        cooldownMap.put(model, until);
        if (reason != null) {
            failureReasonMap.put(model, reason);
        }
        logWarn(String.format("[GeminiModel] model_failure model=%s reason=%s (cooldown=%dms)",
                model, (reason != null ? reason : "unknown"), customCooldownMs));
    }

    /**
     * Called when a request successfully completes using a specific model.
     * Clears any active cooldown on that model.
     */
    public void onModelSuccess(String model) {
        if (model == null) return;
        cooldownMap.remove(model);
        failureReasonMap.remove(model);
        logInfo("[GeminiModel] success model=" + model);
    }

    /**
     * Resets all cooldown states (useful for tests or user reloads).
     */
    public synchronized void clearAllCooldowns() {
        cooldownMap.clear();
        failureReasonMap.clear();
    }

    /**
     * Selects the next eligible fallback model from MODEL_CHAIN that has not yet been attempted
     * during the current user request.
     */
    public synchronized String getNextFallbackModel(String currentModel, Set<String> triedModels) {
        List<String> ordered = getOrderedModelsForSelection();
        if (currentModel == null) {
            for (String model : ordered) {
                if (triedModels == null || !triedModels.contains(model)) {
                    return model;
                }
            }
            return null;
        }
        boolean foundCurrent = false;
        for (String model : ordered) {
            if (model.equals(currentModel)) {
                foundCurrent = true;
                continue;
            }
            if (foundCurrent && (triedModels == null || !triedModels.contains(model))) {
                return model;
            }
        }
        return null;
    }

    /**
     * Verifies if a given model supports Structured Output JSON mode.
     */
    public boolean supportsStructuredOutput(String model) {
        if (model == null) return false;
        return MODEL_CHAIN.contains(model);
    }

    /**
     * Accurately determines if an exception indicates an error suitable for falling back to a lower model:
     * - 404 Model Not Found / Model not supported
     * - 503 / 502 / 504 Model-specific server unavailability / overload (after transient retry)
     * - 429 Quota Exceeded / Rate Limit (when all available API keys have failed on this model)
     * - Timeout (SocketTimeoutException) on model generation
     */
    public static boolean isModelFallbackEligible(Throwable e) {
        if (e == null) return false;

        if (isApplicationBug(e)) {
            return false;
        }

        if (isNetworkDisconnected(e)) {
            return false;
        }

        int code = extractStatusCode(e);
        if (code == 404) return true;
        if (code == 503 || code == 502 || code == 504) return true;
        if (code == 429) return true;
        if (code == 408) return true;

        if (e instanceof ServerException) return true;

        Throwable root = getRootCause(e);
        if (root instanceof SocketTimeoutException
                || (root instanceof InterruptedIOException && root.getMessage() != null && root.getMessage().toLowerCase().contains("timeout"))) {
            return true;
        }

        String msg = (e.getMessage() != null) ? e.getMessage().toLowerCase() : "";
        if (msg.contains("model not found") || msg.contains("not supported")
                || msg.contains("does not exist") || msg.contains("capacity")
                || msg.contains("overloaded") || msg.contains("resource_exhausted")
                || msg.contains("quota exceeded") || msg.contains("rate limit")) {
            return true;
        }

        return false;
    }

    /**
     * Determines whether an exception is an application-level bug or bad input (NEVER fallback):
     * - NullPointerException, IllegalArgumentException, IllegalStateException, JSONException
     * - 400 Bad Request / INVALID_ARGUMENT (malformed parameters, bad schema, etc.)
     */
    public static boolean isApplicationBug(Throwable e) {
        if (e == null) return false;

        if (e instanceof NullPointerException
                || e instanceof IllegalArgumentException
                || e instanceof IllegalStateException
                || e instanceof IndexOutOfBoundsException
                || e instanceof ClassCastException
                || e instanceof JSONException) {
            return true;
        }

        Throwable root = getRootCause(e);
        if (root instanceof NullPointerException
                || root instanceof IllegalArgumentException
                || root instanceof IllegalStateException
                || root instanceof IndexOutOfBoundsException
                || root instanceof ClassCastException
                || root instanceof JSONException) {
            return true;
        }

        int code = extractStatusCode(e);
        if (code == 400) {
            String msg = (e.getMessage() != null) ? e.getMessage().toLowerCase() : "";
            // If 400 specifically mentions model unsupport/deprecated, it could be a model issue
            if (msg.contains("model") && (msg.contains("not supported") || msg.contains("deprecated") || msg.contains("disabled"))) {
                return false;
            }
            return true;
        }

        return false;
    }

    /**
     * Determines whether an exception indicates no network connection (NEVER fallback):
     * - UnknownHostException (offline)
     * - ConnectException
     * - SSLException
     */
    public static boolean isNetworkDisconnected(Throwable e) {
        if (e == null) return false;
        if (e instanceof UnknownHostException
                || e instanceof ConnectException
                || e instanceof SSLException) {
            return true;
        }
        Throwable root = getRootCause(e);
        return root instanceof UnknownHostException
                || root instanceof ConnectException
                || root instanceof SSLException;
    }

    public static Throwable getRootCause(Throwable t) {
        if (t == null) return new Exception("Unknown");
        Throwable cause = t;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause;
    }

    public static int extractStatusCode(Throwable e) {
        if (e == null) return 0;
        if (e instanceof ApiException) {
            return ((ApiException) e).code();
        }
        if (e instanceof SocketTimeoutException) return 408;

        String msg = e.getMessage();
        if (msg != null) {
            if (msg.contains("400")) return 400;
            if (msg.contains("401")) return 401;
            if (msg.contains("403")) return 403;
            if (msg.contains("404")) return 404;
            if (msg.contains("408")) return 408;
            if (msg.contains("429")) return 429;
            if (msg.contains("500")) return 500;
            if (msg.contains("502")) return 502;
            if (msg.contains("503")) return 503;
            if (msg.contains("504")) return 504;
        }
        if (e.getCause() != null && e.getCause() != e) {
            return extractStatusCode(e.getCause());
        }
        return 0;
    }

    private static void logInfo(String message) {
        try {
            Log.i(TAG, message);
        } catch (Throwable ignored) {
            System.out.println(TAG + ": " + message);
        }
    }

    private static void logWarn(String message) {
        try {
            Log.w(TAG, message);
        } catch (Throwable ignored) {
            System.err.println(TAG + " WARN: " + message);
        }
    }
}
