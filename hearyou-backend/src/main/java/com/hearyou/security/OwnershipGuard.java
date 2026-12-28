package com.hearyou.security;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

/**
 * Prevents horizontal privilege escalation (IDOR):
 * Ensures a student (USER) can only read/write their own sessions and dialogue records.
 */
@Component
public class OwnershipGuard {

    public void assertResourceOwner(Long resourceOwnerId, Long currentUserId, String currentRole) {
        if ("ADMIN".equalsIgnoreCase(currentRole) || "COUNSELOR".equalsIgnoreCase(currentRole)) {
            return;
        }
        if (resourceOwnerId == null || !resourceOwnerId.equals(currentUserId)) {
            throw new AccessDeniedException("Horizontal privilege escalation blocked: resource does not belong to current user");
        }
    }
}
