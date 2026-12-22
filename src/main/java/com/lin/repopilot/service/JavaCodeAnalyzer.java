package com.lin.repopilot.service;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Problem;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Modifier;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.AnnotationDeclaration;
import com.github.javaparser.ast.body.AnnotationMemberDeclaration;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.CompactConstructorDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt;
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Two-pass Java analysis over source text that has already been read from Git objects:
 * pass 1 parses every file to derive source roots from package declarations, pass 2 re-parses
 * with a symbol solver and extracts symbols and call edges. No file is read from the work tree.
 */
@Component
public class JavaCodeAnalyzer {

    private static final int MAX_NAME_LENGTH = 255;
    private static final int MAX_TEXT_LENGTH = 1024;
    private static final int MAX_ERROR_LENGTH = 500;

    private final ParserConfiguration.LanguageLevel languageLevel;

    @Autowired
    public JavaCodeAnalyzer(JavaParserSettings settings) {
        this(settings.languageLevel());
    }

    public JavaCodeAnalyzer(ParserConfiguration.LanguageLevel languageLevel) {
        this.languageLevel = languageLevel;
    }

    public ParserConfiguration.LanguageLevel languageLevel() {
        return languageLevel;
    }

    public record SourceInput(String path, String content) {
    }

    public record FileOutcome(boolean parsed, String parseError) {
    }

    public record SymbolDraft(
            int parentIndex,
            String filePath,
            String kind,
            String name,
            String qualifiedName,
            String signature,
            String qualifiedSignature,
            String visibility,
            int startLine,
            int endLine) {
    }

    public record CallDraft(
            String filePath,
            int callerSymbolIndex,
            String calleeName,
            int callLine,
            Integer targetSymbolIndex) {
    }

    public record AnalysisResult(
            Map<String, FileOutcome> outcomes,
            List<SymbolDraft> symbols,
            List<CallDraft> calls,
            int resolvedCount,
            int unresolvedCount) {
    }

    public AnalysisResult analyze(List<SourceInput> inputs) {
        Map<String, FileOutcome> outcomes = new LinkedHashMap<>();
        ParserConfiguration plainConfig = baseConfiguration();
        JavaParser plainParser = new JavaParser(plainConfig);

        List<Pass1> pass1Files = new ArrayList<>();
        for (SourceInput input : inputs) {
            ParseResult<CompilationUnit> result = plainParser.parse(input.content());
            if (!result.isSuccessful() || result.getResult().isEmpty()) {
                outcomes.put(input.path(), new FileOutcome(false, formatProblems(result.getProblems())));
                continue;
            }
            CompilationUnit cu = result.getResult().get();
            String packageName = cu.getPackageDeclaration()
                    .map(pd -> pd.getNameAsString())
                    .orElse("");
            pass1Files.add(new Pass1(input, packageName));
        }

        Set<String> roots = new TreeSet<>();
        for (Pass1 pass1 : pass1Files) {
            roots.add(sourceRoot(pass1.input().path(), pass1.packageName()));
        }

        Path typeSolverRoot = null;
        try {
            typeSolverRoot = materializeForTypeSolver(pass1Files);
            ParserConfiguration solverConfig = baseConfiguration();
            CombinedTypeSolver typeSolver = new CombinedTypeSolver();
            for (String relativeRoot : roots) {
                Path root = relativeRoot.isEmpty() ? typeSolverRoot : typeSolverRoot.resolve(relativeRoot).normalize();
                typeSolver.add(new JavaParserTypeSolver(root.toFile(), solverConfig));
            }
            typeSolver.add(new ReflectionTypeSolver(ReflectionTypeSolver.JRE_ONLY));
            solverConfig.setSymbolResolver(new JavaSymbolSolver(typeSolver));
            JavaParser solverParser = new JavaParser(solverConfig);

            List<SymbolDraft> symbols = new ArrayList<>();
            List<RawCall> rawCalls = new ArrayList<>();

            for (Pass1 pass1 : pass1Files) {
                SourceInput input = pass1.input();
                ParseResult<CompilationUnit> result = solverParser.parse(input.content());
                if (!result.isSuccessful() || result.getResult().isEmpty()) {
                    outcomes.put(input.path(), new FileOutcome(false, formatProblems(result.getProblems())));
                    continue;
                }
                CompilationUnit cu = result.getResult().get();
                outcomes.put(input.path(), new FileOutcome(true, null));

                Map<Node, Integer> callableSymbolIndices = new IdentityHashMap<>();
                for (TypeDeclaration<?> type : cu.getTypes()) {
                    collectType(type, -1, pass1.packageName(), null, true, input.path(), symbols,
                            callableSymbolIndices);
                }
                collectCalls(cu, input.path(), callableSymbolIndices, rawCalls);
            }

            Map<String, List<Integer>> symbolsByQualifiedSignature = new HashMap<>();
            for (int i = 0; i < symbols.size(); i++) {
                SymbolDraft symbol = symbols.get(i);
                if (symbol.qualifiedSignature() != null
                        && ("METHOD".equals(symbol.kind()) || "CONSTRUCTOR".equals(symbol.kind()))) {
                    symbolsByQualifiedSignature.computeIfAbsent(symbol.qualifiedSignature(), k -> new ArrayList<>()).add(i);
                }
            }

            List<CallDraft> calls = new ArrayList<>(rawCalls.size());
            int resolved = 0;
            int unresolved = 0;
            for (RawCall raw : rawCalls) {
                Integer target = null;
                if (raw.resolvedQualifiedSignature() != null) {
                    List<Integer> candidates = symbolsByQualifiedSignature.get(raw.resolvedQualifiedSignature());
                    if (candidates != null && candidates.size() == 1) {
                        target = candidates.get(0);
                    }
                }
                calls.add(new CallDraft(raw.filePath(), raw.callerSymbolIndex(), raw.calleeName(),
                        raw.callLine(), target));
                if (target != null) {
                    resolved++;
                } else {
                    unresolved++;
                }
            }
            return new AnalysisResult(outcomes, symbols, calls, resolved, unresolved);
        } finally {
            deleteTempTree(typeSolverRoot);
        }
    }

    /**
     * JavaParserTypeSolver reads source files from disk. The files it sees are a temporary mirror
     * of the Java sources already read from Git blobs (never the snapshot work tree), removed after analysis.
     */
    private Path materializeForTypeSolver(List<Pass1> pass1Files) {
        try {
            Path tempRoot = Files.createTempDirectory("repopilot-java-index-");
            for (Pass1 pass1 : pass1Files) {
                Path target = tempRoot.resolve(pass1.input().path()).normalize();
                if (!target.startsWith(tempRoot) || target.equals(tempRoot)) {
                    throw new IllegalStateException("源码路径不合法：" + pass1.input().path());
                }
                Files.createDirectories(target.getParent());
                Files.writeString(target, pass1.input().content(), StandardCharsets.UTF_8);
            }
            return tempRoot;
        } catch (IOException e) {
            throw new IllegalStateException("创建索引解析临时目录失败", e);
        }
    }

    private static void deleteTempTree(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // best-effort cleanup of a temporary directory
                }
            });
        } catch (IOException ignored) {
            // best-effort cleanup of a temporary directory
        }
    }

    private ParserConfiguration baseConfiguration() {
        return new ParserConfiguration()
                .setLanguageLevel(languageLevel)
                .setAttributeComments(false);
    }

    /**
     * Derives the source root from the file path and its declared package, e.g.
     * {@code src/main/java/com/acme/Foo.java} + {@code com.acme} -> {@code src/main/java}.
     */
    static String sourceRoot(String filePath, String packageName) {
        int slash = filePath.lastIndexOf('/');
        String parent = slash < 0 ? "" : filePath.substring(0, slash);
        if (packageName == null || packageName.isEmpty()) {
            return parent;
        }
        String[] packageSegments = packageName.split("\\.");
        String[] parentSegments = parent.isEmpty() ? new String[0] : parent.split("/");
        if (parentSegments.length < packageSegments.length) {
            return parent;
        }
        int offset = parentSegments.length - packageSegments.length;
        for (int i = 0; i < packageSegments.length; i++) {
            if (!parentSegments[offset + i].equals(packageSegments[i])) {
                return parent;
            }
        }
        return offset == 0 ? "" : String.join("/", List.of(parentSegments).subList(0, offset));
    }

    private void collectType(TypeDeclaration<?> type, int parentIndex, String enclosingQualifiedName,
                             String enclosingKind, boolean topLevel, String filePath,
                             List<SymbolDraft> symbols, Map<Node, Integer> callableSymbolIndices) {
        String kind;
        String keyword;
        if (type instanceof ClassOrInterfaceDeclaration cid) {
            if (cid.isInterface()) {
                kind = "INTERFACE";
                keyword = "interface";
            } else {
                kind = "CLASS";
                keyword = "class";
            }
        } else if (type instanceof EnumDeclaration) {
            kind = "ENUM";
            keyword = "enum";
        } else if (type instanceof RecordDeclaration) {
            kind = "RECORD";
            keyword = "record";
        } else if (type instanceof AnnotationDeclaration) {
            kind = "ANNOTATION";
            keyword = "@interface";
        } else {
            return;
        }

        String name = type.getNameAsString();
        String qualifiedName = enclosingQualifiedName == null || enclosingQualifiedName.isEmpty()
                ? name
                : enclosingQualifiedName + "." + name;
        String implicitVisibility = !topLevel && ("INTERFACE".equals(enclosingKind) || "ANNOTATION".equals(enclosingKind))
                ? "public" : null;
        String signature = keyword + " " + name;
        String typeVisibility = visibility(type.getModifiers(), implicitVisibility);
        int typeIndex = addSymbol(symbols, new SymbolDraft(
                parentIndex, filePath, kind, clip(name, MAX_NAME_LENGTH),
                clip(qualifiedName, MAX_TEXT_LENGTH), clip(signature, MAX_TEXT_LENGTH), null,
                typeVisibility,
                beginLine(type), endLine(type)));

        if (type instanceof RecordDeclaration record) {
            // Record components are private final fields with implicit public accessors; the accessor
            // symbol mirrors what JavaParser resolves a component call (p.x()) to.
            for (Parameter component : record.getParameters()) {
                String componentName = component.getNameAsString();
                String componentSignature = component.getType().asString() + " " + componentName;
                String componentQualifiedName = qualifiedName + "." + componentName;
                addSymbol(symbols, new SymbolDraft(
                        typeIndex, filePath, "FIELD", clip(componentName, MAX_NAME_LENGTH),
                        clip(componentQualifiedName, MAX_TEXT_LENGTH),
                        clip(componentSignature, MAX_TEXT_LENGTH), null, "private",
                        beginLine(component), endLine(component)));
                String accessorSignature = componentName + "()";
                addSymbol(symbols, new SymbolDraft(
                        typeIndex, filePath, "METHOD", clip(componentName, MAX_NAME_LENGTH),
                        clip(componentQualifiedName, MAX_TEXT_LENGTH),
                        clip(accessorSignature, MAX_TEXT_LENGTH),
                        clip(componentQualifiedName + "()", MAX_TEXT_LENGTH), "public",
                        beginLine(component), endLine(component)));
            }
        }

        for (BodyDeclaration<?> member : type.getMembers()) {
            if (member instanceof FieldDeclaration field) {
                String fieldVisibility = visibility(field.getModifiers(), memberImplicitVisibility(kind, "FIELD"));
                for (VariableDeclarator variable : field.getVariables()) {
                    String varName = variable.getNameAsString();
                    String fieldSignature = variable.getType().asString() + " " + varName;
                    addSymbol(symbols, new SymbolDraft(
                            typeIndex, filePath, "FIELD", clip(varName, MAX_NAME_LENGTH),
                            clip(qualifiedName + "." + varName, MAX_TEXT_LENGTH),
                            clip(fieldSignature, MAX_TEXT_LENGTH), null, fieldVisibility,
                            beginLine(variable), endLine(variable)));
                }
            } else if (member instanceof MethodDeclaration method) {
                String methodName = method.getNameAsString();
                String methodSignature = methodName + "(" + parameterTypes(method.getParameters()) + ")";
                String resolvedSignature = resolveQualifiedSignature(
                        () -> method.resolve().getQualifiedSignature());
                int methodIndex = addSymbol(symbols, new SymbolDraft(
                        typeIndex, filePath, "METHOD", clip(methodName, MAX_NAME_LENGTH),
                        clip(qualifiedName + "." + methodName, MAX_TEXT_LENGTH),
                        clip(methodSignature, MAX_TEXT_LENGTH), clip(resolvedSignature, MAX_TEXT_LENGTH),
                        visibility(method.getModifiers(), memberImplicitVisibility(kind, "METHOD")),
                        beginLine(method), endLine(method)));
                callableSymbolIndices.put(method, methodIndex);
            } else if (member instanceof ConstructorDeclaration constructor) {
                String constructorName = constructor.getNameAsString();
                String constructorSignature = constructorName + "(" + parameterTypes(constructor.getParameters()) + ")";
                String resolvedSignature = resolveQualifiedSignature(
                        () -> constructor.resolve().getQualifiedSignature());
                String implicit = "ENUM".equals(kind) ? "private" : null;
                int constructorIndex = addSymbol(symbols, new SymbolDraft(
                        typeIndex, filePath, "CONSTRUCTOR", clip(constructorName, MAX_NAME_LENGTH),
                        clip(qualifiedName + "." + constructorName, MAX_TEXT_LENGTH),
                        clip(constructorSignature, MAX_TEXT_LENGTH), clip(resolvedSignature, MAX_TEXT_LENGTH),
                        visibility(constructor.getModifiers(), implicit),
                        beginLine(constructor), endLine(constructor)));
                callableSymbolIndices.put(constructor, constructorIndex);
            } else if (member instanceof CompactConstructorDeclaration compact) {
                String compactName = compact.getNameAsString();
                NodeList<Parameter> compactParameters = type instanceof RecordDeclaration record
                        ? record.getParameters() : new NodeList<>();
                String compactSignature = compactName + "(" + parameterTypes(compactParameters) + ")";
                // JavaParser cannot resolve CompactConstructorDeclaration itself; derive its canonical
                // signature from the record components so calls like new Point(1, "a") can still match.
                String resolvedSignature = clip(compactConstructorQualifiedSignature(
                        qualifiedName, compactName, compactParameters), MAX_TEXT_LENGTH);
                int compactIndex = addSymbol(symbols, new SymbolDraft(
                        typeIndex, filePath, "CONSTRUCTOR", clip(compactName, MAX_NAME_LENGTH),
                        clip(qualifiedName + "." + compactName, MAX_TEXT_LENGTH),
                        clip(compactSignature, MAX_TEXT_LENGTH), clip(resolvedSignature, MAX_TEXT_LENGTH),
                        visibility(compact.getModifiers(), typeVisibility),
                        beginLine(compact), endLine(compact)));
                callableSymbolIndices.put(compact, compactIndex);
            } else if (member instanceof AnnotationMemberDeclaration annotationMember) {
                String memberName = annotationMember.getNameAsString();
                String memberSignature = memberName + "()";
                addSymbol(symbols, new SymbolDraft(
                        typeIndex, filePath, "METHOD", clip(memberName, MAX_NAME_LENGTH),
                        clip(qualifiedName + "." + memberName, MAX_TEXT_LENGTH),
                        clip(memberSignature, MAX_TEXT_LENGTH), clip(qualifiedName + "." + memberSignature, MAX_TEXT_LENGTH),
                        visibility(annotationMember.getModifiers(), "public"),
                        beginLine(annotationMember), endLine(annotationMember)));
            } else if (member instanceof TypeDeclaration<?> nestedType) {
                collectType(nestedType, typeIndex, qualifiedName, kind, false, filePath, symbols,
                        callableSymbolIndices);
            }
        }
    }

    private static String memberImplicitVisibility(String enclosingKind, String memberKind) {
        if (("INTERFACE".equals(enclosingKind) || "ANNOTATION".equals(enclosingKind))
                && ("METHOD".equals(memberKind) || "FIELD".equals(memberKind))) {
            return "public";
        }
        return null;
    }

    private void collectCalls(CompilationUnit cu, String filePath, Map<Node, Integer> callableSymbolIndices,
                              List<RawCall> rawCalls) {
        for (Node node : cu.findAll(Node.class)) {
            boolean isCall = node instanceof MethodCallExpr
                    || node instanceof ObjectCreationExpr
                    || node instanceof ExplicitConstructorInvocationStmt
                    || node instanceof MethodReferenceExpr;
            if (!isCall) {
                continue;
            }
            Integer callerIndex = nearestCallerIndex(node, callableSymbolIndices);
            if (callerIndex == null) {
                continue;
            }
            String calleeName;
            String resolvedSignature;
            if (node instanceof MethodCallExpr call) {
                calleeName = call.getNameAsString();
                resolvedSignature = resolveQualifiedSignature(() -> call.resolve().getQualifiedSignature());
            } else if (node instanceof ObjectCreationExpr creation) {
                calleeName = creation.getType().getNameAsString();
                resolvedSignature = resolveQualifiedSignature(() -> creation.resolve().getQualifiedSignature());
            } else if (node instanceof ExplicitConstructorInvocationStmt explicit) {
                calleeName = explicit.isThis() ? "this" : "super";
                resolvedSignature = resolveQualifiedSignature(() -> explicit.resolve().getQualifiedSignature());
            } else {
                MethodReferenceExpr reference = (MethodReferenceExpr) node;
                calleeName = reference.getIdentifier();
                if ("new".equals(calleeName)) {
                    resolvedSignature = resolveQualifiedSignature(
                            () -> reference.resolveInvokedConstructor().getQualifiedSignature());
                } else {
                    resolvedSignature = resolveQualifiedSignature(() -> reference.resolve().getQualifiedSignature());
                }
            }
            rawCalls.add(new RawCall(filePath, callerIndex, clip(calleeName, MAX_NAME_LENGTH),
                    beginLine(node), resolvedSignature));
        }
    }

    private static Integer nearestCallerIndex(Node node, Map<Node, Integer> callableSymbolIndices) {
        Node current = node.getParentNode().orElse(null);
        while (current != null) {
            if (current instanceof MethodDeclaration || current instanceof ConstructorDeclaration
                    || current instanceof CompactConstructorDeclaration) {
                return callableSymbolIndices.get(current);
            }
            current = current.getParentNode().orElse(null);
        }
        return null;
    }

    private static String resolveQualifiedSignature(Supplier<String> resolver) {
        try {
            String signature = resolver.get();
            return signature == null || signature.isBlank() ? null : clip(signature, MAX_TEXT_LENGTH);
        } catch (RuntimeException | StackOverflowError | LinkageError e) {
            return null;
        }
    }

    private static String compactConstructorQualifiedSignature(String qualifiedName, String constructorName,
                                                                NodeList<Parameter> parameters) {
        List<String> parameterTypes = new ArrayList<>(parameters.size());
        for (Parameter parameter : parameters) {
            String resolvedType = null;
            try {
                resolvedType = parameter.getType().resolve().describe();
            } catch (RuntimeException | StackOverflowError | LinkageError ignored) {
                // fall back to the declared source type; calls will stay UNRESOLVED if it cannot match
            }
            parameterTypes.add(resolvedType == null || resolvedType.isBlank()
                    ? parameter.getType().asString() : resolvedType);
        }
        return qualifiedName + "." + constructorName + "(" + String.join(", ", parameterTypes) + ")";
    }

    private static int addSymbol(List<SymbolDraft> symbols, SymbolDraft draft) {
        symbols.add(draft);
        return symbols.size() - 1;
    }

    private static String parameterTypes(List<Parameter> parameters) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < parameters.size(); i++) {
            if (i > 0) {
                builder.append(", ");
            }
            Parameter parameter = parameters.get(i);
            builder.append(parameter.getType().asString());
            if (parameter.isVarArgs()) {
                builder.append("...");
            }
        }
        return builder.toString();
    }

    private static String visibility(NodeList<Modifier> modifiers, String implicit) {
        if (hasKeyword(modifiers, Modifier.Keyword.PUBLIC)) {
            return "public";
        }
        if (hasKeyword(modifiers, Modifier.Keyword.PROTECTED)) {
            return "protected";
        }
        if (hasKeyword(modifiers, Modifier.Keyword.PRIVATE)) {
            return "private";
        }
        return implicit == null ? "package" : implicit;
    }

    private static boolean hasKeyword(NodeList<Modifier> modifiers, Modifier.Keyword keyword) {
        for (Modifier modifier : modifiers) {
            if (modifier.getKeyword() == keyword) {
                return true;
            }
        }
        return false;
    }

    private static int beginLine(Node node) {
        return node.getBegin().map(position -> position.line).orElse(1);
    }

    private static int endLine(Node node) {
        return node.getEnd().map(position -> position.line).orElse(beginLine(node));
    }

    private static String formatProblems(List<Problem> problems) {
        if (problems == null || problems.isEmpty()) {
            return "解析失败（无详细信息）";
        }
        String message = problems.get(0).getVerboseMessage()
                .replaceAll("[\\r\\n\\t]+", " ")
                .trim();
        if (problems.size() > 1) {
            message = message + "（共 " + problems.size() + " 个问题）";
        }
        return clip(message, MAX_ERROR_LENGTH);
    }

    private static String clip(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private record Pass1(SourceInput input, String packageName) {
    }

    private record RawCall(String filePath, int callerSymbolIndex, String calleeName, int callLine,
                           String resolvedQualifiedSignature) {
    }
}
