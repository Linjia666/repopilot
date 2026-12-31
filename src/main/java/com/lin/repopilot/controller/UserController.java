package com.lin.repopilot.controller;

import com.lin.repopilot.common.ApiResponse;
import com.lin.repopilot.model.dto.CreateUserRequest;
import com.lin.repopilot.model.dto.UpdateUserRequest;
import com.lin.repopilot.model.dto.UserView;
import com.lin.repopilot.service.AppUserService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Minimal ADMIN-only user management API. Responses never include password hashes. */
@RestController
@RequestMapping("/api/users")
public class UserController {

    private final AppUserService userService;

    public UserController(AppUserService userService) {
        this.userService = userService;
    }

    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<List<UserView>> list() {
        return ApiResponse.ok(userService.listUsers());
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<UserView>> create(@RequestBody(required = false) CreateUserRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(userService.createUser(request)));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<UserView> update(@PathVariable Long id,
                                        @RequestBody(required = false) UpdateUserRequest request,
                                        Authentication authentication) {
        String currentUsername = authentication == null ? null : authentication.getName();
        return ApiResponse.ok(userService.updateUser(id, request, currentUsername));
    }
}
