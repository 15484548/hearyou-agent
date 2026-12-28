package com.hearyou.controller;

import com.hearyou.security.JwtTokenService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Authentication endpoint issuing server-signed HS256 JWT tokens.
 */
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    public record TokenRequest(Long userId, String role) {}

    private final JwtTokenService jwtTokenService;

    @PostMapping("/token")
    public ResponseEntity<Map<String, Object>> issueToken(@RequestBody TokenRequest request) {
        Long uid = request.userId() != null ? request.userId() : 1001L;
        // Public self-service token issuance is strictly capped to USER role
        String safeRole = "USER";
        String token = jwtTokenService.generateToken(uid, safeRole, 86_400L);
        return ResponseEntity.ok(Map.of(
                "userId", uid,
                "role", safeRole,
                "token", token
        ));
    }
}
