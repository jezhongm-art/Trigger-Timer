package com.example.trigger_timer.ai.api;

import com.example.trigger_timer.ai.dto.GeminiApiRequest;
import com.example.trigger_timer.ai.dto.GeminiApiResponse;

import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.POST;
import retrofit2.http.Query;

/**
 * Retrofit interface for Gemini API generateContent endpoint.
 * Targeted to `gemini-3.7-flash`.
 */
public interface GeminiApiService {

    @POST("v1beta/models/gemini-3.7-flash:generateContent")
    Call<GeminiApiResponse> generateContent(
            @Query("key") String apiKey,
            @Body GeminiApiRequest request
    );
}
