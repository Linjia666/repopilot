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
import java.util.LinkedHashSet;
import java.util.List;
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
        Set<String> newMethods = new LinkedHashSet<>(methodCallNames(afterCu));
        newMethods.removeAll(methodCallNames(beforeCu));
        Set<String> newTypes = new LinkedHashSet<>(objectCreationNames(afterCu));
        newTypes.removeAll(objectCreationNames(beforeCu));
        if (newMethods.size() + newTypes.size() > MAX_NEW_CALLS_PER_EDIT) {
            return List.of("应用编辑后新增调用超过 " + MAX_NEW_CALLS_PER_EDIT + " 个上限，拒绝该编辑");
        }
        if (newMethods.isEmpty() && newTypes.isEmpty()) {
            return List.of();
        }
        Set<String> declaredMethods = declaredMethodNames(afterCu);
        Set<String> declaredTypes = declaredTypeNames(afterCu);
        ParseResult<CompilationUnit> jreCuResult = jreParser.parse(modifiedContent);
        CompilationUnit jreCu = jreCuResult.isSuccessful() && jreCuResult.getResult().isPresent()
                ? jreCuResult.getResult().get() : null;
        List<String> reasons = new ArrayList<>();
        for (String name : newMethods) {
            if (!methodExists(name, declaredMethods, indexJobId, jreCu)) {
                reasons.add("应用编辑后调用了索引中不存在的方法：" + name);
            }
        }
        for (String name : newTypes) {
            if (!typeExists(name, declaredTypes, indexJobId, jreCu)) {
                reasons.add("应用编辑后引用了索引中不存在的类型/构造器：" + name);
            }
        }
        return reasons;
    }

    private boolean methodExists(String name, Set<String> declaredMethods, Long indexJobId,
                                 CompilationUnit jreCu) {
        if (declaredMethods.contains(name)) {
            return true;
        }
        if (indexJobId != null && codeSymbolMapper.countCallableByName(indexJobId, name) > 0) {
            return true;
        }
        if (jreResolvesMethod(jreCu, name)) {
            return true;
        }
        return indexJobId != null && callEdgeMapper.countByJobAndCalleeName(indexJobId, name) > 0;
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
        try {
            Class.forName("java.lang." + name);
            return true;
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }

    private static boolean jreResolvesMethod(CompilationUnit jreCu, String name) {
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

    private static Set<String> methodCallNames(CompilationUnit cu) {
        Set<String> names = new LinkedHashSet<>();
        for (MethodCallExpr call : cu.findAll(MethodCallExpr.class)) {
            names.add(call.getNameAsString());
        }
        return names;
    }

    private static Set<String> objectCreationNames(CompilationUnit cu) {
        Set<String> names = new LinkedHashSet<>();
        for (ObjectCreationExpr creation : cu.findAll(ObjectCreationExpr.class)) {
            names.add(creation.getType().getNameAsString());
        }
        return names;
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
