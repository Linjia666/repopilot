package com.lin.repopilot.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic keyword extraction and similarity scoring for knowledge reference search. No model
 * or external service is involved: fingerprint equality is always the strongest signal, keywords
 * only add bounded evidence, and an entry with neither is never returned.
 */
public final class KnowledgeKeywordExtractor {

    public static final int MAX_KEYWORDS = 8;
    public static final int MAX_KEYWORD_CHARS = 64;
    public static final int TITLE_HIT_WEIGHT = 3;
    public static final int BODY_HIT_WEIGHT = 1;

    public static final String MATCH_FINGERPRINT = "FINGERPRINT";
    public static final String MATCH_KEYWORD = "KEYWORD";
    public static final String MATCH_BOTH = "FINGERPRINT_AND_KEYWORD";
    public static final String MATCH_NONE = "NONE";

    private static final String TOKEN_SPLIT =
            "[\\s,，。.;；:：、/|()（）\\[\\]【】\"“”'‘’<>《》!?！？]+";
    private static final String SUB_TOKEN_SPLIT = "(?<=[a-z0-9])(?=[A-Z])|[_\\-.]+";

    private static final Set<String> STOP_WORDS = Set.of(
            "the", "and", "for", "with", "this", "that", "from", "into", "when", "then", "than",
            "have", "has", "was", "were", "are", "not", "null", "true", "false", "error", "errors",
            "exception", "bug", "issue", "test", "code", "fix", "fixed", "service", "class", "method",
            "return", "void", "public", "private", "static", "final", "new", "case", "default",
            "string", "long", "int", "boolean", "phase",
            "的", "了", "和", "是", "在", "与", "及", "或", "以及", "导致", "问题", "异常", "缺陷",
            "修复", "需要", "进行", "方法", "一个", "这个", "我们", "可以", "不能", "请", "如下",
            "其中", "并且", "但是", "因为", "所以", "如果", "那么", "已经", "没有", "通过", "使用",
            "出现", "产生", "造成");

    private KnowledgeKeywordExtractor() {
    }

    /**
     * Extracts at most {@link #MAX_KEYWORDS} deduplicated keywords from text: whitespace /
     * punctuation tokens plus camelCase / underscore / dot / hyphen sub-tokens. Pure digits shorter
     * than 3 chars and stop words are dropped; each keyword is capped at 64 chars.
     */
    public static List<String> extract(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        Map<String, String> unique = new LinkedHashMap<>();
        for (String raw : text.split(TOKEN_SPLIT)) {
            if (unique.size() >= MAX_KEYWORDS) {
                break;
            }
            String token = raw == null ? "" : raw.trim();
            if (!token.isEmpty()) {
                addToken(unique, token);
            }
            if (unique.size() >= MAX_KEYWORDS) {
                break;
            }
            if (containsAsciiLetter(token)) {
                for (String sub : token.split(SUB_TOKEN_SPLIT)) {
                    if (unique.size() >= MAX_KEYWORDS) {
                        break;
                    }
                    addToken(unique, sub);
                }
            }
        }
        return List.copyOf(unique.values());
    }

    private static void addToken(Map<String, String> unique, String rawToken) {
        if (rawToken == null) {
            return;
        }
        String token = rawToken.trim();
        if (token.length() > MAX_KEYWORD_CHARS) {
            token = token.substring(0, MAX_KEYWORD_CHARS).trim();
        }
        if (token.length() < 2 || unique.size() >= MAX_KEYWORDS) {
            return;
        }
        if (isPureDigits(token) && token.length() < 3) {
            return;
        }
        String lower = token.toLowerCase(Locale.ROOT);
        if (STOP_WORDS.contains(lower) || unique.containsKey(lower)) {
            return;
        }
        unique.put(lower, token);
    }

    private static boolean containsAsciiLetter(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPureDigits(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return !value.isEmpty();
    }

    /** Match result for one knowledge entry; eligible() is false when nothing matched. */
    public record MatchScore(boolean fingerprintMatched, int keywordHitCount, int keywordScore,
                             List<String> matchedKeywords, String matchType) {

        public boolean eligible() {
            return fingerprintMatched || keywordHitCount > 0;
        }
    }

    /**
     * Scores one entry against the query fingerprint and keywords. A keyword found in the title
     * scores 3 points; found only in root cause / fix summary / verification summary scores 1 point.
     * Each keyword is counted at most once per entry. Entries with neither fingerprint match nor
     * any keyword hit get matchType NONE and are excluded by callers (never padded in).
     */
    public static MatchScore score(String queryFingerprint, List<String> keywords,
                                   String entryFingerprint, String title,
                                   String rootCause, String fixSummary, String verificationSummary) {
        String queryFp = queryFingerprint == null ? null : queryFingerprint.trim().toLowerCase(Locale.ROOT);
        String entryFp = entryFingerprint == null ? null : entryFingerprint.trim().toLowerCase(Locale.ROOT);
        boolean fpMatched = queryFp != null && !queryFp.isEmpty() && queryFp.equals(entryFp);
        String titleLower = lower(title);
        String bodyLower = lower(rootCause) + "\n" + lower(fixSummary) + "\n" + lower(verificationSummary);
        List<String> matched = new ArrayList<>();
        int hitCount = 0;
        int score = 0;
        if (keywords != null) {
            for (String keyword : keywords) {
                if (keyword == null || keyword.isBlank()) {
                    continue;
                }
                String kwLower = keyword.toLowerCase(Locale.ROOT);
                if (titleLower.contains(kwLower)) {
                    hitCount++;
                    score += TITLE_HIT_WEIGHT;
                    matched.add(keyword);
                } else if (bodyLower.contains(kwLower)) {
                    hitCount++;
                    score += BODY_HIT_WEIGHT;
                    matched.add(keyword);
                }
            }
        }
        String matchType;
        if (fpMatched && hitCount > 0) {
            matchType = MATCH_BOTH;
        } else if (fpMatched) {
            matchType = MATCH_FINGERPRINT;
        } else if (hitCount > 0) {
            matchType = MATCH_KEYWORD;
        } else {
            matchType = MATCH_NONE;
        }
        return new MatchScore(fpMatched, hitCount, score, List.copyOf(matched), matchType);
    }

    private static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }
}
