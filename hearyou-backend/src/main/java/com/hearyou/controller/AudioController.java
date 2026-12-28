package com.hearyou.controller;

import com.hearyou.audio.WhisperAudioService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Map;

/**
 * Audio Speech-to-Text Endpoint (.mp3 upload -> Whisper HTTP API with graceful degradation).
 */
@RestController
@RequestMapping("/api/v1/audio")
@RequiredArgsConstructor
public class AudioController {

    private final WhisperAudioService whisperAudioService;

    @PostMapping("/transcribe")
    public ResponseEntity<Map<String, Object>> transcribe(@RequestParam("file") MultipartFile file) throws IOException {
        String text = whisperAudioService.transcribeMp3(file.getBytes(), file.getOriginalFilename());
        return ResponseEntity.ok(Map.of(
                "filename", file.getOriginalFilename() != null ? file.getOriginalFilename() : "audio.mp3",
                "text", text,
                "degraded", text.isBlank()
        ));
    }
}
