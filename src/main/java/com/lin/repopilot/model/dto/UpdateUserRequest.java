package com.lin.repopilot.model.dto;

/** Partial update for an existing user: any null field is left unchanged. */
public record UpdateUserRequest(String role, Boolean enabled, String password) {
}
