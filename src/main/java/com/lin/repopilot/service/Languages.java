package com.lin.repopilot.service;

import java.util.Locale;

/**
 * Metadata-only language guess based on the path. Never opens the file.
 */
public final class Languages {

    public static final String JAVA = "JAVA";
    public static final String OTHER = "OTHER";

    private Languages() {
    }

    public static boolean isJava(String path) {
        return JAVA.equals(detect(path));
    }

    public static String detect(String path) {
        if (path == null) {
            return OTHER;
        }
        String lower = path.toLowerCase(Locale.ROOT);
        int slash = lower.lastIndexOf('/');
        String name = slash >= 0 ? lower.substring(slash + 1) : lower;
        if (name.equals("dockerfile") || name.startsWith("dockerfile.")) {
            return "DOCKERFILE";
        }
        if (name.equals("makefile") || name.equals("gnumakefile")) {
            return "MAKEFILE";
        }
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot == name.length() - 1) {
            return OTHER;
        }
        String ext = name.substring(dot + 1);
        return switch (ext) {
            case "java" -> JAVA;
            case "kt", "kts" -> "KOTLIN";
            case "xml" -> "XML";
            case "yml", "yaml" -> "YAML";
            case "properties" -> "PROPERTIES";
            case "json" -> "JSON";
            case "md", "markdown" -> "MARKDOWN";
            case "html", "htm" -> "HTML";
            case "css" -> "CSS";
            case "js", "mjs", "cjs" -> "JAVASCRIPT";
            case "ts", "tsx" -> "TYPESCRIPT";
            case "jsx" -> "JSX";
            case "vue" -> "VUE";
            case "sql" -> "SQL";
            case "sh", "bash" -> "SHELL";
            case "py" -> "PYTHON";
            case "go" -> "GO";
            case "rs" -> "RUST";
            case "gradle" -> "GRADLE";
            case "txt" -> "TEXT";
            case "toml" -> "TOML";
            case "ini", "cfg" -> "INI";
            default -> ext.length() <= 24 && ext.chars().allMatch(Character::isLetterOrDigit)
                    ? ext.toUpperCase(Locale.ROOT)
                    : OTHER;
        };
    }
}
