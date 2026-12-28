package com.hearyou.security;

import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import static org.junit.jupiter.api.Assertions.*;

class OwnershipGuardTest {

    private final OwnershipGuard guard = new OwnershipGuard();

    @Test
    void studentShouldBeBlockedFromAccessingOtherUsersSession() {
        assertThrows(AccessDeniedException.class,
                () -> guard.assertResourceOwner(1001L, 1002L, "USER"));
    }

    @Test
    void studentOwnResourceAndCounselorAccessShouldPass() {
        assertDoesNotThrow(() -> guard.assertResourceOwner(1001L, 1001L, "USER"));
        assertDoesNotThrow(() -> guard.assertResourceOwner(1001L, 9999L, "COUNSELOR"));
        assertDoesNotThrow(() -> guard.assertResourceOwner(1001L, 8888L, "ADMIN"));
    }
}
