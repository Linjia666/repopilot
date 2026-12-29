package com.lin.repopilot.service;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import com.lin.repopilot.mapper.CallEdgeMapper;
import com.lin.repopilot.mapper.CodeSymbolMapper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Conservative symbol-existence check for newly introduced calls in a proposed edit. Only calls
 * that appear in the edited file after the edit but not before it are checked. A call is accepted
 * when it is declared in the edited compilation unit, exists in the task's index by name, can be
 * resolved against the JRE by JavaParser's reflection solver, or already appeared in the baseline
 * call graph. Anything else is rejected before the sandbox is invoked. Name-level matching is
 * intentionally conservative: third-party methods never seen in the baseline may be rejected.
 */
@Component
public class PatchSymbolValidator {

    static final int MAX_NEW_CALLS_PER_EDIT = 30;

    private final CodeSymbolMapper codeSymbolMapper;
    private final CallEdgeMapper callEdgeMapper;
    private final JavaParser parser;
    private final JavaParser jreParser;

    public PatchSymbolValidator(CodeSymbolMapper codeSymbolMapper, CallEdgeMapper callEdgeMapper,
                                JavaParserSettings parserSettings) {
        this.codeSymbolMapper = codeSymbolMapper;
        this.callEdgeMapper = callEdgeMapper;
        ParserConfiguration.LanguageLevel level = parserSettings.languageLevel();
        this.parser = new JavaParser(new ParserConfiguration().setLanguageLevel(level));
        ParserConfiguration jreConfig = new ParserConfiguration().setLanguageLevel(level);
        jreConfig.setSymbolResolver(new JavaSymbolSolver(new ReflectionTypeSolver(true)));
        this.jreParser = new JavaParser(jreConfig);
    }

    public List<String> validate(String currentContent, String modifiedContent, Long indexJobId) {
        if (currentContent == null || modifiedContent == null || currentContent.equals(modifiedContent)) {
            return List.of();
        }
        ParseResult<CompilationUnit> before = parser.parse(currentContent);
        ParseResult<CompilationUnit> after = parser.parse(modifiedContent);
        if (!before.isSuccessful() || before.getResult().isEmpty()
                || !after.isSuccessful() || after.getResult().isEmpty()) {
            // Parse failures are already rejected by PatchEditValidator before this check runs.
            return List.of();
        }
        CompilationUnit beforeCu = before.getResult().get();
        CompilationUnit afterCu = after.getResult().get();
        // Occurrence-level diff: a call whose name already existed in the file is still checked
        // when the edit adds another occurrence (for example a different receiver).
        List<MethodCallExpr> newCalls = newCalls(afterCu, beforeCu);
        List<ObjectCreationExpr> newCreations = newCreations(afterCu, beforeCu);
        if (newCalls.size() + newCreations.size() > MAX_NEW_CALLS_PER_EDIT) {
            return List.of("应用编辑后新增调用超过 " + MAX_NEW_CALLS_PER_EDIT + " 个上限，拒绝该编辑");
        }
        if (newCalls.isEmpty() && newCreations.isEmpty()) {
            return List.of();
        }
        Set<String> declaredMethods = declaredMethodNames(afterCu);
        Set<String> declaredTypes = declaredTypeNames(afterCu);
        ParseResult<CompilationUnit> jreCuResult = jreParser.parse(modifiedContent);
        CompilationUnit jreCu = jreCuResult.isSuccessful() && jreCuResult.getResult().isPresent()
                ? jreCuResult.getResult().get() : null;
        List<String> reasons = new ArrayList<>();
        for (MethodCallExpr call : newCalls) {
            if (!methodExists(call, declaredMethods, indexJobId, jreCu)) {
                reasons.add("应用编辑后调用了索引中不存在的方法：" + call.getNameAsString());
            }
        }
        for (ObjectCreationExpr creation : newCreations) {
            String name = creation.getType().getNameAsString();
            if (!typeExists(name, declaredTypes, indexJobId, jreCu)) {
                reasons.add("应用编辑后引用了索引中不存在的类型/构造器：" + name);
            }
        }
        return reasons;
    }

    private boolean methodExists(MethodCallExpr call, Set<String> declaredMethods, Long indexJobId,
                                 CompilationUnit jreCu) {
        String name = call.getNameAsString();
        if (declaredMethods.contains(name)) {
            return true;
        }
        if (indexJobId != null && codeSymbolMapper.countCallableByName(indexJobId, name) > 0) {
            return true;
        }
        if (jreResolvesCall(jreCu, call)) {
            return true;
        }
        if (indexJobId != null && callEdgeMapper.countByJobAndCalleeName(indexJobId, name) > 0) {
            return true;
        }
        // Unqualified calls have no receiver text to match in the reflection parse; keep the
        // name-level JRE fallback only for them.
        return call.getScope().isEmpty() && jreResolvesMethodByName(jreCu, name);
    }

    private boolean typeExists(String name, Set<String> declaredTypes, Long indexJobId,
                               CompilationUnit jreCu) {
        if (declaredTypes.contains(name)) {
            return true;
        }
        if (indexJobId != null && codeSymbolMapper.countTypeByName(indexJobId, name) > 0) {
            return true;
        }
        if (jreResolvesType(jreCu, name)) {
            return true;
        }
        if (indexJobId != null && callEdgeMapper.countByJobAndCalleeName(indexJobId, name) > 0) {
            return true;
        }
        if (!name.matches("[A-Z][A-Za-z0-9_$]*")) {
            return false;
        }
        try {
            // initialize=false: never trigger static initializers of loaded classes.
            Class.forName("java.lang." + name, false, PatchSymbolValidator.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }

    /**
     * Resolves the specific new call against the JRE: name, receiver text and argument count must
     * match a candidate call in the reflection-parsed copy, and that candidate must resolve.
     */
    private static boolean jreResolvesCall(CompilationUnit jreCu, MethodCallExpr call) {
        if (jreCu == null) {
            return false;
        }
        String name = call.getNameAsString();
        String scope = scopeText(call);
        int args = call.getArguments().size();
        try {
            for (MethodCallExpr candidate : jreCu.findAll(MethodCallExpr.class)) {
                if (!name.equals(candidate.getNameAsString()) || candidate.getArguments().size() != args
                        || !scope.equals(scopeText(candidate))) {
                    continue;
                }
                try {
                    if (candidate.resolve() != null) {
                        return true;
                    }
                } catch (RuntimeException | StackOverflowError | LinkageError ignored) {
                    // unresolved call is expected for project methods; keep checking
                }
            }
        } catch (RuntimeException | StackOverflowError | LinkageError ignored) {
            return false;
        }
        return false;
    }

    private static String scopeText(MethodCallExpr call) {
        return call.getScope().map(Object::toString).orElse("");
    }

    private static boolean jreResolvesMethodByName(CompilationUnit jreCu, String name) {
        if (jreCu == null) {
            return false;
        }
        try {
            for (MethodCallExpr call : jreCu.findAll(MethodCallExpr.class)) {
                if (name.equals(call.getNameAsString())) {
                    try {
                        if (call.resolve() != null) {
                            return true;
                        }
                    } catch (RuntimeException | StackOverflowError | LinkageError ignored) {
                        // unresolved call is expected for project methods; keep checking
                    }
                }
            }
        } catch (RuntimeException | StackOverflowError | LinkageError ignored) {
            return false;
        }
        return false;
    }

    private static boolean jreResolvesType(CompilationUnit jreCu, String name) {
        if (jreCu == null) {
            return false;
        }
        try {
            for (ObjectCreationExpr creation : jreCu.findAll(ObjectCreationExpr.class)) {
                if (name.equals(creation.getType().getNameAsString())) {
                    try {
                        if (creation.resolve() != null) {
                            return true;
                        }
                    } catch (RuntimeException | StackOverflowError | LinkageError ignored) {
                        // keep checking
                    }
                }
            }
        } catch (RuntimeException | StackOverflowError | LinkageError ignored) {
            return false;
        }
        return false;
    }

    private static List<MethodCallExpr> newCalls(CompilationUnit afterCu, CompilationUnit beforeCu) {
        Map<String, Integer> remaining = new HashMap<>();
        for (MethodCallExpr call : beforeCu.findAll(MethodCallExpr.class)) {
            remaining.merge(callKey(call), 1, Integer::sum);
        }
        List<MethodCallExpr> added = new ArrayList<>();
        for (MethodCallExpr call : afterCu.findAll(MethodCallExpr.class)) {
            String key = callKey(call);
            Integer count = remaining.get(key);
            if (count != null && count > 0) {
                remaining.put(key, count - 1);
            } else {
                added.add(call);
            }
        }
        return added;
    }

    private static String callKey(MethodCallExpr call) {
        return call.getNameAsString() + '|' + scopeText(call) + '|' + call.getArguments().size();
    }

    private static List<ObjectCreationExpr> newCreations(CompilationUnit afterCu, CompilationUnit beforeCu) {
        Map<String, Integer> remaining = new HashMap<>();
        for (ObjectCreationExpr creation : beforeCu.findAll(ObjectCreationExpr.class)) {
            remaining.merge(creationKey(creation), 1, Integer::sum);
        }
        List<ObjectCreationExpr> added = new ArrayList<>();
        for (ObjectCreationExpr creation : afterCu.findAll(ObjectCreationExpr.class)) {
            String key = creationKey(creation);
            Integer count = remaining.get(key);
            if (count != null && count > 0) {
                remaining.put(key, count - 1);
            } else {
                added.add(creation);
            }
        }
        return added;
    }

    private static String creationKey(ObjectCreationExpr creation) {
        String scope = creation.getType().getScope().map(Object::toString).orElse("");
        return creation.getType().getNameAsString() + '|' + scope;
    }

    private static Set<String> declaredMethodNames(CompilationUnit cu) {
        Set<String> names = new LinkedHashSet<>();
        for (MethodDeclaration method : cu.findAll(MethodDeclaration.class)) {
            names.add(method.getNameAsString());
        }
        for (ConstructorDeclaration constructor : cu.findAll(ConstructorDeclaration.class)) {
            names.add(constructor.getNameAsString());
        }
        return names;
    }

    private static Set<String> declaredTypeNames(CompilationUnit cu) {
        Set<String> names = new LinkedHashSet<>();
        for (TypeDeclaration<?> type : cu.findAll(TypeDeclaration.class)) {
            names.add(type.getNameAsString());
        }
        return names;
    }
}
