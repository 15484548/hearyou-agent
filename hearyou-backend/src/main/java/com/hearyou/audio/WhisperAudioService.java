package com.hearyou.audio;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.util.Map;

/**
 * OpenAI Whisper HTTP API speech-to-text service (handles .mp3 uploads per MindBridge baseline).
 * Implements graceful degradation: returns empty optional/message if Whisper API times out or fails.
 */
@Slf4j
@Service
public class WhisperAudioService {

    private final WebClient webClient;
    private final String apiKey;

    public WhisperAudioService(
            @Value("${spring.ai.openai.base-url:https://api.openai.com}") String baseUrl,
            @Value("${spring.ai.openai.api-key:}") String apiKey) {
        this.webClient = WebClient.builder().baseUrl(baseUrl).build();
        this.apiKey = apiKey;
    }

    public String transcribeMp3(byte[] mp3Bytes, String filename) {
        if (mp3Bytes == null || mp3Bytes.length == 0) {
            return "";
        }
        if (apiKey == null || apiKey.isBlank() || apiKey.startsWith("sk-placeholder")) {
            log.warn("[Whisper] API key not configured, degrading audio transcription gracefully.");
            return "";
        }
        try {
            MultipartBodyBuilder builder = new MultipartBodyBuilder();
            builder.part("file", new ByteArrayResource(mp3Bytes) {
                @Override
                public String getFilename() {
                    return filename != null ? filename : "audio.mp3";
                }
            }).contentType(MediaType.parseMediaType("audio/mpeg"));
            builder.part("model", "whisper-1");

            Map<?, ?> response = webClient.post()
                    .uri("/v1/audio/transcriptions")
                    .header("Authorization", "Bearer " + apiKey)
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(BodyInserters.fromMultipartData(builder.build()))
                    .retrieve()
                    .bodyToMono(Map.class)
                    .timeout(Duration.ofSeconds(5))
                    .block();

            return response != null && response.get("text") != null ? response.get("text").toString() : "";
        } catch (Exception e) {
            log.warn("[Whisper] Transcription failed, degrading to text-only: {}", e.getMessage());
            return "";
        }
    }
}
