package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.model.dto.ParsedRepo;
import org.junit.jupiter.api.Test;

class UrlValidatorTest {

    private final UrlValidator validator = new UrlValidator();

    @Test
    void acceptsCanonicalGithubUrls() {
        ParsedRepo plain = validator.parse("https://github.com/spring-projects/spring-petclinic");
        assertEquals("spring-projects", plain.owner());
        assertEquals("spring-petclinic", plain.name());
        assertEquals("https://github.com/spring-projects/spring-petclinic.git", plain.cloneUrl());

        ParsedRepo withGit = validator.parse("https://github.com/spring-projects/spring-petclinic.git");
        assertEquals("spring-petclinic", withGit.name());

        ParsedRepo withSlash = validator.parse("https://github.com/spring-projects/spring-petclinic/");
        assertEquals("spring-petclinic", withSlash.name());

        ParsedRepo upperHost = validator.parse("https://GitHub.com/a/b");
        assertEquals("a", upperHost.owner());
        assertEquals("b", upperHost.name());
    }

    @Test
    void rejectsInvalidUrls() {
        String[] bad = {
                null,
                "",
                "http://github.com/a/b",
                "ftp://github.com/a/b",
                "git@github.com:a/b.git",
                "ssh://github.com/a/b",
                "https://gitlab.com/a/b",
                "https://www.github.com/a/b",
                "https://github.com.evil.com/a/b",
                "https://api.github.com/repos/a/b",
                "https://127.0.0.1/a/b",
                "https://localhost/a/b",
                "https://github.com:443/a/b",
                "https://user@github.com/a/b",
                "https://github.com/a/b?x=1",
                "https://github.com/a/b#frag",
                "https://github.com/a",
                "https://github.com/a/b/c",
                "https://github.com/a/b//",
                "https://github.com/-owner/repo",
                "https://github.com/owner-/repo",
                "https://github.com/own_er/repo",
                "https://github.com/owner/.",
                "https://github.com/owner/..",
                "https://github.com/owner/%2e%2e",
                "https://github.com/owner/.git",
                "https://github.com/owner/repo name",
                " https://github.com/owner/repo\n"
        };
        for (String url : bad) {
            BizException ex = assertThrows(BizException.class, () -> validator.parse(url), "url=" + url);
            assertEquals(ErrorCode.INVALID_URL, ex.errorCode(), "url=" + url);
        }
    }
}
