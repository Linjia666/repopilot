package com.lin.repopilot.model.dto;

public record CreateUserRequest(String username, String password, String role, Boolean enabled) {
}
