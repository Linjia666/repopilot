package com.lin.repopilot.model.entity;

import java.time.LocalDateTime;
import lombok.Data;
import lombok.ToString;

@Data
public class AppUser {
    private Long id;
    private String username;
    @ToString.Exclude
    private String passwordHash;
    private String role;
    private Boolean enabled;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
