package com.lin.repopilot.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.repopilot.model.dto.CreateUserRequest;
import com.lin.repopilot.service.AppUserService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(properties = {
        "REPOPILOT_ADMIN_USERNAME=",
        "REPOPILOT_ADMIN_PASSWORD=",
        "REPOPILOT_INGEST_TOKEN="
})
@AutoConfigureMockMvc
class AuthIntegrationTest {

    private static final String PASSWORD = "it-strong-password-1";
    private static final String NEW_PASSWORD = "it-strong-password-2";
    private static final long IT_REPOSITORY_ID = 9001L;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private AppUserService userService;
    @Autowired
    private ObjectMapper objectMapper;
    @Value("${spring.datasource.url}")
    private String datasourceUrl;

    private record Csrf(Cookie cookie, String token) {
    }

    private record Auth(MockHttpSession session, Csrf csrf) {
    }

    @BeforeEach
    void setUp() {
        assertTrue(datasourceUrl.contains("/repopilot_flyway_"),
                "auth integration tests must target a throwaway repopilot_flyway_ schema");
        jdbcTemplate.update("DELETE FROM app_user");
        jdbcTemplate.update("INSERT IGNORE INTO repository "
                + "(id, owner, name, full_name, html_url, default_branch, size_kb) "
                + "VALUES (?, 'it-owner', 'it-repo', 'it-owner/it-repo', "
                + "'https://example.invalid/it-owner/it-repo', 'main', 0)", IT_REPOSITORY_ID);
        userService.createUser(new CreateUserRequest("it_admin", PASSWORD, "ADMIN", true));
        userService.createUser(new CreateUserRequest("it_operator", PASSWORD, "OPERATOR", true));
        userService.createUser(new CreateUserRequest("it_reviewer", PASSWORD, "REVIEWER", true));
        userService.createUser(new CreateUserRequest("it_viewer", PASSWORD, "VIEWER", true));
    }

    @Test
    void healthIsPublicAndMinimal() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.status").value("UP"))
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void unauthenticatedRequestsGet401Envelope() throws Exception {
        mockMvc.perform(get("/api/tickets"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        mockMvc.perform(get("/api/users"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
    }

    @Test
    void machineIngestPathKeepsOwnTokenCheck() throws Exception {
        mockMvc.perform(post("/api/events")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("INGEST_NOT_CONFIGURED"));
        mockMvc.perform(post("/api/runtime/logs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("INGEST_NOT_CONFIGURED"));
    }

    @Test
    void loginRequiresCsrfAndRejectsBadCredentials() throws Exception {
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody("it_operator", PASSWORD)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        Csrf csrf = fetchCsrf();
        mockMvc.perform(post("/api/auth/login")
                        .cookie(csrf.cookie())
                        .header("X-XSRF-TOKEN", csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody("it_operator", "wrong-password-123")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        mockMvc.perform(post("/api/auth/login")
                        .cookie(csrf.cookie())
                        .header("X-XSRF-TOKEN", csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody("no_such_user", PASSWORD)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void loginMeLogoutFlow() throws Exception {
        Auth auth = login("it_operator");
        mockMvc.perform(get("/api/auth/me").session(auth.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.username").value("it_operator"))
                .andExpect(jsonPath("$.data.role").value("OPERATOR"));

        mockMvc.perform(post("/api/auth/logout")
                        .session(auth.session())
                        .cookie(auth.csrf().cookie())
                        .header("X-XSRF-TOKEN", auth.csrf().token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"));

        assertTrue(auth.session().isInvalid(), "logout must invalidate the server-side session");
        mockMvc.perform(get("/api/auth/me").session(auth.session()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
    }

    @Test
    void viewerCannotWrite() throws Exception {
        Auth viewer = login("it_viewer");
        mockMvc.perform(withCsrf(post("/api/tickets"), viewer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ticketBody("forged-reporter")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(get("/api/users").session(viewer.session()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void authenticatedWriteRequiresCsrfToken() throws Exception {
        Auth operator = login("it_operator");
        mockMvc.perform(post("/api/tickets")
                        .session(operator.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ticketBody("forged-reporter")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void operatorCreateTicketUsesSessionPrincipal() throws Exception {
        Auth operator = login("it_operator");
        MvcResult result = mockMvc.perform(withCsrf(post("/api/tickets"), operator)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ticketBody("forged-admin")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.reporter").value("it_operator"))
                .andReturn();
        JsonNode data = objectMapper.readTree(result.getResponse().getContentAsString()).get("data");
        long ticketId = data.get("id").asLong();
        assertEquals("it_operator",
                jdbcTemplate.queryForObject("SELECT reporter FROM bug_ticket WHERE id = ?", String.class, ticketId));
        assertNotEquals("forged-admin", data.get("reporter").asText());
    }

    @Test
    void operatorIsForbiddenFromGateActions() throws Exception {
        Auth operator = login("it_operator");
        mockMvc.perform(withCsrf(post("/api/tickets/999999/patch-review"), operator)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\",\"reviewer\":\"forged\",\"reason\":\"\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(withCsrf(post("/api/tickets/999999/pull-request"), operator)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestedBy\":\"forged\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(withCsrf(post("/api/tickets/999999/confirm-root-cause"), operator)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reviewer\":\"forged\",\"comment\":\"\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void reviewerGateActionsAreNotBlockedByRoleCheck() throws Exception {
        Auth reviewer = login("it_reviewer");
        mockMvc.perform(withCsrf(post("/api/tickets/999999/patch-review"), reviewer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\",\"reviewer\":\"forged\",\"reason\":\"\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TICKET_NOT_FOUND"));
        mockMvc.perform(withCsrf(post("/api/tickets/999999/pull-request"), reviewer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestedBy\":\"forged\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TICKET_NOT_FOUND"));
        mockMvc.perform(withCsrf(post("/api/tickets/999999/confirm-root-cause"), reviewer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reviewer\":\"forged\",\"comment\":\"\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TICKET_NOT_FOUND"));
    }

    @Test
    void adminUserApiHidesHashesAndEnforcesRules() throws Exception {
        Auth admin = login("it_admin");
        MvcResult listResult = mockMvc.perform(get("/api/users").session(admin.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andReturn();
        String listBody = listResult.getResponse().getContentAsString();
        assertTrue(listBody.contains("it_admin"));
        assertFalse(listBody.contains("password"), "user list must never expose password hashes");
        assertFalse(listBody.contains("$2"), "user list must never expose BCrypt hashes");

        MvcResult created = mockMvc.perform(withCsrf(post("/api/users"), admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"it_new\",\"password\":\"" + PASSWORD
                                + "\",\"role\":\"VIEWER\",\"enabled\":true}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("OK"))
                .andReturn();
        String createdBody = created.getResponse().getContentAsString();
        assertFalse(createdBody.contains("password"));
        assertFalse(createdBody.contains("$2"));
        long newUserId = objectMapper.readTree(createdBody).get("data").get("id").asLong();

        mockMvc.perform(withCsrf(post("/api/users"), admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"it_weak\",\"password\":\"short\",\"role\":\"VIEWER\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));

        long adminId = jdbcTemplate.queryForObject(
                "SELECT id FROM app_user WHERE username = 'it_admin'", Long.class);
        mockMvc.perform(withCsrf(put("/api/users/" + adminId), admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USER_OPERATION_NOT_ALLOWED"));
        mockMvc.perform(withCsrf(put("/api/users/" + adminId), admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"OPERATOR\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USER_OPERATION_NOT_ALLOWED"));

        // Disabling another user works and blocks login; password reset invalidates old password.
        mockMvc.perform(withCsrf(put("/api/users/" + newUserId), admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"" + NEW_PASSWORD + "\"}"))
                .andExpect(status().isOk());
        Csrf csrf = fetchCsrf();
        mockMvc.perform(post("/api/auth/login")
                        .cookie(csrf.cookie())
                        .header("X-XSRF-TOKEN", csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody("it_new", PASSWORD)))
                .andExpect(status().isUnauthorized());
        login("it_new", NEW_PASSWORD);

        mockMvc.perform(withCsrf(put("/api/users/" + newUserId), admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false));
        mockMvc.perform(post("/api/auth/login")
                        .cookie(csrf.cookie())
                        .header("X-XSRF-TOKEN", csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody("it_new", NEW_PASSWORD)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void sixCharacterPasswordIsAccepted() throws Exception {
        Auth admin = login("it_admin");
        mockMvc.perform(withCsrf(post("/api/users"), admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"it_five\",\"password\":\"12345\",\"role\":\"VIEWER\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        mockMvc.perform(withCsrf(post("/api/users"), admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"it_six\",\"password\":\"abc123\",\"role\":\"VIEWER\",\"enabled\":true}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("OK"));
        login("it_six", "abc123");
    }

    private Auth login(String username) throws Exception {
        return login(username, PASSWORD);
    }

    private Auth login(String username, String password) throws Exception {
        Csrf csrf = fetchCsrf();
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .cookie(csrf.cookie())
                        .header("X-XSRF-TOKEN", csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(username, password)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andReturn();
        MockHttpSession session = (MockHttpSession) result.getRequest().getSession(false);
        assertNotNull(session, "login must create an HTTP session");
        return new Auth(session, csrf);
    }

    private Csrf fetchCsrf() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/auth/csrf"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andReturn();
        Cookie cookie = result.getResponse().getCookie("XSRF-TOKEN");
        assertNotNull(cookie, "csrf endpoint must set the XSRF-TOKEN cookie");
        String token = objectMapper.readTree(result.getResponse().getContentAsString())
                .get("data").get("token").asText();
        assertFalse(token.isBlank());
        assertEquals(token, cookie.getValue(), "response token must match cookie value");
        return new Csrf(cookie, token);
    }

    private static MockHttpServletRequestBuilder withCsrf(MockHttpServletRequestBuilder builder, Auth auth) {
        return builder.session(auth.session())
                .cookie(auth.csrf().cookie())
                .header("X-XSRF-TOKEN", auth.csrf().token());
    }

    private static String loginBody(String username, String password) {
        return "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}";
    }

    private static String ticketBody(String reporter) {
        return "{\"repositoryId\":" + IT_REPOSITORY_ID
                + ",\"title\":\"auth integration ticket\",\"description\":\"created by integration test\","
                + "\"priority\":\"P1\",\"bugType\":\"FUNCTIONAL\",\"reporter\":\"" + reporter + "\"}";
    }
}
