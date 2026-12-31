package com.lin.repopilot.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Creates the first ADMIN account from REPOPILOT_ADMIN_USERNAME / REPOPILOT_ADMIN_PASSWORD when
 * app_user is empty. Missing or weak values are logged (never the password) and never block
 * startup; existing accounts are never touched.
 */
@Component
public class AdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final AppUserService userService;
    private final String username;
    private final String password;

    public AdminBootstrap(AppUserService userService,
                          @Value("${REPOPILOT_ADMIN_USERNAME:}") String username,
                          @Value("${REPOPILOT_ADMIN_PASSWORD:}") String password) {
        this.userService = userService;
        this.username = username;
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            userService.bootstrapAdmin(username, password);
        } catch (RuntimeException e) {
            log.error("初始管理员引导失败: {}", e.getClass().getSimpleName());
        }
    }
}
