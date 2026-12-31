package com.lin.repopilot.model.dto;

import java.time.LocalDateTime;

/** Admin user view; never contains the password hash. */
public record UserView(
        Long id,
        String username,
        String role,
        boolean enabled,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
