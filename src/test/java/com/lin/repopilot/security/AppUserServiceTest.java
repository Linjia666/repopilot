package com.lin.repopilot.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.mapper.AppUserMapper;
import com.lin.repopilot.model.dto.CreateUserRequest;
import com.lin.repopilot.model.dto.UpdateUserRequest;
import com.lin.repopilot.model.dto.UserView;
import com.lin.repopilot.model.entity.AppUser;
import com.lin.repopilot.service.AdminBootstrap;
import com.lin.repopilot.service.AppUserService;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

class AppUserServiceTest {

    private static final String STRONG_PASSWORD = "a-long-strong-password";
    private static final String NEW_PASSWORD = "another-strong-password";

    private AppUserMapper mapper;
    private PasswordEncoder encoder;
    private AppUserService service;

    @BeforeEach
    void setUp() {
        mapper = mock(AppUserMapper.class);
        encoder = new BCryptPasswordEncoder(4);
        service = new AppUserService(mapper, encoder);
    }

    @Test
    void emptyTableWithValidEnvCreatesBcryptAdmin() {
        when(mapper.countAll()).thenReturn(0L);
        service.bootstrapAdmin("admin", STRONG_PASSWORD);

        ArgumentCaptor<AppUser> captor = ArgumentCaptor.forClass(AppUser.class);
        verify(mapper).insert(captor.capture());
        AppUser inserted = captor.getValue();
        assertEquals("admin", inserted.getUsername());
        assertEquals("ADMIN", inserted.getRole());
        assertTrue(inserted.getEnabled());
        assertNotNull(inserted.getPasswordHash());
        assertTrue(inserted.getPasswordHash().startsWith("$2"));
        assertTrue(encoder.matches(STRONG_PASSWORD, inserted.getPasswordHash()));
    }

    @Test
    void missingEnvDoesNotCreateAccount() {
        when(mapper.countAll()).thenReturn(0L);
        service.bootstrapAdmin("", STRONG_PASSWORD);
        service.bootstrapAdmin("admin", "");
        service.bootstrapAdmin(null, null);
        verify(mapper, never()).insert(any());
    }

    @Test
    void weakPasswordIsRejectedWithoutCreatingAccount() {
        when(mapper.countAll()).thenReturn(0L);
        service.bootstrapAdmin("admin", "short");
        service.bootstrapAdmin("admin", "12345");
        verify(mapper, never()).insert(any());
    }

    @Test
    void sixCharacterPasswordIsAccepted() {
        when(mapper.countAll()).thenReturn(0L);
        service.bootstrapAdmin("admin", "abc123");
        ArgumentCaptor<AppUser> captor = ArgumentCaptor.forClass(AppUser.class);
        verify(mapper).insert(captor.capture());
        assertTrue(encoder.matches("abc123", captor.getValue().getPasswordHash()));

        when(mapper.findByUsername("alice")).thenReturn(null);
        doAnswer(invocation -> {
            AppUser inserted = invocation.getArgument(0);
            inserted.setId(11L);
            return 1;
        }).when(mapper).insert(any(AppUser.class));
        AppUser stored = new AppUser();
        stored.setId(11L);
        stored.setUsername("alice");
        stored.setRole("VIEWER");
        stored.setEnabled(true);
        when(mapper.findById(11L)).thenReturn(stored);

        UserView view = service.createUser(new CreateUserRequest("alice", "123456", "VIEWER", true));
        assertEquals("alice", view.username());
    }

    @Test
    void invalidUsernameIsRejectedWithoutCreatingAccount() {
        when(mapper.countAll()).thenReturn(0L);
        service.bootstrapAdmin("a b", STRONG_PASSWORD);
        service.bootstrapAdmin("ab", STRONG_PASSWORD);
        verify(mapper, never()).insert(any());
    }

    @Test
    void nonEmptyTableIgnoresEnv() {
        when(mapper.countAll()).thenReturn(1L);
        service.bootstrapAdmin("admin2", STRONG_PASSWORD);
        verify(mapper, never()).insert(any());
    }

    @Test
    void bootstrapFailureNeverPropagatesFromRunner() {
        when(mapper.countAll()).thenThrow(new IllegalStateException("db down"));
        AdminBootstrap bootstrap = new AdminBootstrap(service, "admin", STRONG_PASSWORD);
        bootstrap.run(null);
    }

    @Test
    void createUserValidatesInput() {
        assertThrows(BizException.class,
                () -> service.createUser(new CreateUserRequest("al", STRONG_PASSWORD, "VIEWER", true)));
        assertThrows(BizException.class,
                () -> service.createUser(new CreateUserRequest("alice", "short", "VIEWER", true)));
        assertThrows(BizException.class,
                () -> service.createUser(new CreateUserRequest("alice", STRONG_PASSWORD, "ROOT", true)));
        verify(mapper, never()).insert(any());
    }

    @Test
    void createUserHashesPasswordAndNeverReturnsHash() {
        when(mapper.findByUsername("alice")).thenReturn(null);
        doAnswer(invocation -> {
            AppUser inserted = invocation.getArgument(0);
            inserted.setId(10L);
            return 1;
        }).when(mapper).insert(any(AppUser.class));
        when(mapper.findById(10L)).thenAnswer(invocation -> {
            AppUser stored = new AppUser();
            stored.setId(10L);
            stored.setUsername("alice");
            stored.setRole("VIEWER");
            stored.setEnabled(true);
            stored.setPasswordHash("hash-placeholder");
            stored.setCreatedAt(LocalDateTime.now());
            stored.setUpdatedAt(LocalDateTime.now());
            return stored;
        });

        UserView view = service.createUser(new CreateUserRequest("alice", STRONG_PASSWORD, "viewer", true));

        ArgumentCaptor<AppUser> captor = ArgumentCaptor.forClass(AppUser.class);
        verify(mapper).insert(captor.capture());
        String hash = captor.getValue().getPasswordHash();
        assertTrue(hash.startsWith("$2"));
        assertTrue(encoder.matches(STRONG_PASSWORD, hash));
        assertEquals("VIEWER", captor.getValue().getRole());
        assertEquals("alice", view.username());
    }

    @Test
    void cannotDisableSelf() {
        AppUser admin = user(1L, "admin", "ADMIN", true);
        when(mapper.findById(1L)).thenReturn(admin);
        BizException e = assertThrows(BizException.class,
                () -> service.updateUser(1L, new UpdateUserRequest(null, false, null), "admin"));
        assertEquals(ErrorCode.USER_OPERATION_NOT_ALLOWED, e.errorCode());
    }

    @Test
    void cannotDemoteLastEnabledAdmin() {
        AppUser admin = user(1L, "admin", "ADMIN", true);
        when(mapper.findById(1L)).thenReturn(admin);
        when(mapper.countEnabledAdmins()).thenReturn(1L);
        BizException e = assertThrows(BizException.class,
                () -> service.updateUser(1L, new UpdateUserRequest("OPERATOR", true, null), "admin"));
        assertEquals(ErrorCode.USER_OPERATION_NOT_ALLOWED, e.errorCode());
    }

    @Test
    void canDemoteAdminWhenAnotherEnabledAdminExists() {
        AppUser admin = user(1L, "admin", "ADMIN", true);
        AppUser updated = user(1L, "admin", "OPERATOR", true);
        when(mapper.findById(1L)).thenReturn(admin, updated);
        when(mapper.countEnabledAdmins()).thenReturn(2L);
        assertEquals("OPERATOR", service.updateUser(1L, new UpdateUserRequest("OPERATOR", true, null), "admin").role());
        verify(mapper).updateRoleAndEnabled(1L, "OPERATOR", true);
    }

    @Test
    void updateWithNoFieldsIsNoOp() {
        AppUser viewer = user(2L, "viewer", "VIEWER", true);
        when(mapper.findById(2L)).thenReturn(viewer);
        assertEquals("VIEWER", service.updateUser(2L, new UpdateUserRequest(null, null, null), "admin").role());
        verify(mapper, never()).updateRoleAndEnabled(any(), anyString(), anyBoolean());
        verify(mapper, never()).updatePasswordHash(anyLong(), anyString());
    }

    @Test
    void passwordResetStoresNewHash() {
        AppUser viewer = user(2L, "viewer", "VIEWER", true);
        when(mapper.findById(2L)).thenReturn(viewer);
        service.updateUser(2L, new UpdateUserRequest(null, null, NEW_PASSWORD), "admin");
        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        verify(mapper).updatePasswordHash(eq(2L), hash.capture());
        assertTrue(encoder.matches(NEW_PASSWORD, hash.getValue()));
    }

    @Test
    void unknownUserIsNotFound() {
        when(mapper.findById(404L)).thenReturn(null);
        BizException e = assertThrows(BizException.class,
                () -> service.updateUser(404L, new UpdateUserRequest("VIEWER", true, null), "admin"));
        assertEquals(ErrorCode.USER_NOT_FOUND, e.errorCode());
    }

    @Test
    void usernameExistsIsRejected() {
        when(mapper.findByUsername("alice")).thenReturn(user(3L, "alice", "VIEWER", true));
        BizException e = assertThrows(BizException.class,
                () -> service.createUser(new CreateUserRequest("alice", STRONG_PASSWORD, "VIEWER", true)));
        assertEquals(ErrorCode.USERNAME_EXISTS, e.errorCode());
    }

    private static AppUser user(Long id, String username, String role, boolean enabled) {
        AppUser user = new AppUser();
        user.setId(id);
        user.setUsername(username);
        user.setPasswordHash("$2a$04$placeholder");
        user.setRole(role);
        user.setEnabled(enabled);
        return user;
    }
}
