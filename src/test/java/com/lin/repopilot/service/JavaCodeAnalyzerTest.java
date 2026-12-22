package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JavaCodeAnalyzerTest {

    @TempDir
    Path tempDir;

    private static final String A_SOURCE = """
            package com.demo;

            public class A {
                private int field = helper();
                static {
                    helper();
                }
                public A() {
                    this(1);
                }
                public A(int x) {
                }
                public static A make() {
                    return new A();
                }
                public int helper() {
                    return B.twice(field);
                }
                public void methodRef() {
                    java.util.function.Supplier<Integer> s = this::helper;
                }
                public static class Nested {
                    private String name;
                    public String upper() {
                        return name.toUpperCase();
                    }
                }
            }
            """;

    private static final String B_SOURCE = """
            package com.demo;

            public class B {
                public static int twice(int x) {
                    return x + x;
                }
            }
            """;

    @Test
    void extractsSymbolsParentLinksAndCallEdges() {
        JavaCodeAnalyzer analyzer = new JavaCodeAnalyzer(ParserConfiguration.LanguageLevel.JAVA_21);
        JavaCodeAnalyzer.AnalysisResult result = analyzer.analyze(List.of(
                new JavaCodeAnalyzer.SourceInput("src/main/java/com/demo/A.java", A_SOURCE),
                new JavaCodeAnalyzer.SourceInput("src/main/java/com/demo/B.java", B_SOURCE)));

        assertTrue(result.outcomes().get("src/main/java/com/demo/A.java").parsed());
        assertTrue(result.outcomes().get("src/main/java/com/demo/B.java").parsed());

        List<JavaCodeAnalyzer.SymbolDraft> symbols = result.symbols();
        JavaCodeAnalyzer.SymbolDraft typeA = find(symbols, "com.demo.A", null);
        assertEquals("CLASS", typeA.kind());
        assertEquals("public", typeA.visibility());
        assertEquals(-1, typeA.parentIndex());

        JavaCodeAnalyzer.SymbolDraft nested = find(symbols, "com.demo.A.Nested", null);
        int nestedIndex = symbols.indexOf(nested);
        assertEquals("CLASS", nested.kind());
        assertEquals(symbols.indexOf(typeA), nested.parentIndex());
        assertEquals("public", nested.visibility());

        JavaCodeAnalyzer.SymbolDraft nestedField = find(symbols, "com.demo.A.Nested.name", null);
        assertEquals("FIELD", nestedField.kind());
        assertEquals(nestedIndex, nestedField.parentIndex());
        assertEquals("private", nestedField.visibility());

        JavaCodeAnalyzer.SymbolDraft nestedMethod = find(symbols, "com.demo.A.Nested.upper", null);
        assertEquals("METHOD", nestedMethod.kind());
        assertEquals(nestedIndex, nestedMethod.parentIndex());

        JavaCodeAnalyzer.SymbolDraft twice = find(symbols, "com.demo.B.twice", "com.demo.B.twice(int)");
        assertEquals("METHOD", twice.kind());
        assertEquals("com.demo.B.twice(int)", twice.qualifiedSignature());
        JavaCodeAnalyzer.SymbolDraft typeB = symbols.get(twice.parentIndex());
        assertEquals("com.demo.B", typeB.qualifiedName());
        assertEquals(-1, typeB.parentIndex());

        // 5 call sites are attributed: this(1), new A(), B.twice(...), this::helper, name.toUpperCase().
        // helper() in the field initializer and in the static initializer must not be attributed.
        assertEquals(5, result.calls().size());
        assertEquals(4, result.resolvedCount());
        assertEquals(1, result.unresolvedCount());

        Set<Integer> lines = result.calls().stream().map(JavaCodeAnalyzer.CallDraft::callLine)
                .collect(Collectors.toSet());
        assertEquals(Set.of(9, 14, 17, 20, 25), lines);

        JavaCodeAnalyzer.CallDraft twiceCall = result.calls().stream()
                .filter(c -> c.callLine() == 17).findFirst().orElseThrow();
        assertEquals(symbols.indexOf(twice), twiceCall.targetSymbolIndex());

        JavaCodeAnalyzer.CallDraft thisCall = result.calls().stream()
                .filter(c -> c.callLine() == 9).findFirst().orElseThrow();
        assertEquals("CONSTRUCTOR", symbols.get(thisCall.targetSymbolIndex()).kind());
        assertEquals("com.demo.A.A(int)", symbols.get(thisCall.targetSymbolIndex()).qualifiedSignature());

        JavaCodeAnalyzer.CallDraft newCall = result.calls().stream()
                .filter(c -> c.callLine() == 14).findFirst().orElseThrow();
        assertEquals("com.demo.A.A()", symbols.get(newCall.targetSymbolIndex()).qualifiedSignature());

        JavaCodeAnalyzer.CallDraft refCall = result.calls().stream()
                .filter(c -> c.callLine() == 20).findFirst().orElseThrow();
        assertEquals("helper", symbols.get(refCall.targetSymbolIndex()).name());

        JavaCodeAnalyzer.CallDraft jdkCall = result.calls().stream()
                .filter(c -> c.callLine() == 25).findFirst().orElseThrow();
        assertNull(jdkCall.targetSymbolIndex());
        assertEquals("toUpperCase", jdkCall.calleeName());
    }

    @Test
    void higherLanguageSyntaxIsReportedAsParseFailedAtLowerLevel() {
        String guardedSwitch = """
                package com.demo;
                public class Guarded {
                    public String test(Object o) {
                        return switch (o) {
                            case Integer i when i > 0 -> "pos";
                            default -> "other";
                        };
                    }
                }
                """;
        JavaCodeAnalyzer java17 = new JavaCodeAnalyzer(ParserConfiguration.LanguageLevel.JAVA_17);
        JavaCodeAnalyzer.AnalysisResult lower = java17.analyze(List.of(new JavaCodeAnalyzer.SourceInput("src/main/java/com/demo/Guarded.java", guardedSwitch)));
        JavaCodeAnalyzer.FileOutcome lowerOutcome = lower.outcomes().get("src/main/java/com/demo/Guarded.java");
        assertFalse(lowerOutcome.parsed());
        assertNotNull(lowerOutcome.parseError());
        assertTrue(lowerOutcome.parseError().contains("line"), "error should contain line:col details");
        assertTrue(lower.symbols().isEmpty());
        assertTrue(lower.calls().isEmpty());

        JavaCodeAnalyzer java21 = new JavaCodeAnalyzer(ParserConfiguration.LanguageLevel.JAVA_21);
        JavaCodeAnalyzer.AnalysisResult higher = java21.analyze(List.of(new JavaCodeAnalyzer.SourceInput("src/main/java/com/demo/Guarded.java", guardedSwitch)));
        assertTrue(higher.outcomes().get("src/main/java/com/demo/Guarded.java").parsed());
        assertEquals(1, higher.symbols().stream().filter(s -> s.name().equals("test")).count());
    }

    @Test
    void javaParserTypeSolverWithJava21AndJreReflectionResolvesRepoAndJdkCalls() throws Exception {
        Path root = tempDir.resolve("src/main/java");
        Files.createDirectories(root.resolve("com/demo"));
        Files.writeString(root.resolve("com/demo/B.java"), B_SOURCE);
        String caller = """
                package com.demo;
                public class Caller {
                    public int run(String s) {
                        B.twice(2);
                        return s.length();
                    }
                }
                """;
        ParserConfiguration config = new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
                .setAttributeComments(false);
        CombinedTypeSolver solver = new CombinedTypeSolver();
        solver.add(new JavaParserTypeSolver(root.toFile(), config));
        solver.add(new ReflectionTypeSolver(ReflectionTypeSolver.JRE_ONLY));
        config.setSymbolResolver(new JavaSymbolSolver(solver));

        ParseResult<CompilationUnit> parsed = new JavaParser(config).parse(caller);
        assertTrue(parsed.isSuccessful());
        List<MethodCallExpr> calls = parsed.getResult().orElseThrow().findAll(MethodCallExpr.class);
        assertEquals(2, calls.size());
        assertEquals("com.demo.B.twice(int)", calls.get(0).resolve().getQualifiedSignature());
        assertEquals("java.lang.String.length()", calls.get(1).resolve().getQualifiedSignature());
    }

    @Test
    void varArgsGenericAndImplicitDefaultConstructorAreClassified() {
        String plain = """
                package com.demo;
                public class Plain {
                    private java.util.List<String> empty = java.util.List.of();
                    private String value;
                    public Plain(String value) { this.value = value; }
                    public void call() {
                        Plain p = new Plain("a");
                        NoCtor n = new NoCtor();
                        n.varargs(1, 2);
                        n.varargs(3);
                        String s = n.gen("x");
                        String t = NoCtor.identity("y");
                    }
                }
                """;
        String noCtor = """
                package com.demo;
                public class NoCtor {
                    public void varargs(int... xs) {
                    }
                    public <T> T gen(T value) { return value; }
                    public static <T> T identity(T value) { return value; }
                }
                """;
        JavaCodeAnalyzer analyzer = new JavaCodeAnalyzer(ParserConfiguration.LanguageLevel.JAVA_21);
        JavaCodeAnalyzer.AnalysisResult result = analyzer.analyze(List.of(
                new JavaCodeAnalyzer.SourceInput("src/main/java/com/demo/Plain.java", plain),
                new JavaCodeAnalyzer.SourceInput("src/main/java/com/demo/NoCtor.java", noCtor)));

        List<JavaCodeAnalyzer.SymbolDraft> symbols = result.symbols();
        assertEquals(0, symbols.stream()
                .filter(s -> "CONSTRUCTOR".equals(s.kind()) && s.qualifiedName().startsWith("com.demo.NoCtor."))
                .count(), "implicit default constructor must not be indexed as a symbol");

        assertEquals(6, result.calls().size());
        assertEquals(5, result.resolvedCount());
        assertEquals(1, result.unresolvedCount());

        JavaCodeAnalyzer.CallDraft implicitCtor = callAt(result, "src/main/java/com/demo/Plain.java", 8);
        assertNull(implicitCtor.targetSymbolIndex());
        assertEquals("NoCtor", implicitCtor.calleeName());

        JavaCodeAnalyzer.CallDraft explicitCtor = callAt(result, "src/main/java/com/demo/Plain.java", 7);
        assertEquals("com.demo.Plain.Plain(java.lang.String)",
                symbols.get(explicitCtor.targetSymbolIndex()).qualifiedSignature());

        assertEquals("com.demo.NoCtor.varargs(int...)",
                symbols.get(callAt(result, "src/main/java/com/demo/Plain.java", 9).targetSymbolIndex())
                        .qualifiedSignature());
        assertEquals("com.demo.NoCtor.varargs(int...)",
                symbols.get(callAt(result, "src/main/java/com/demo/Plain.java", 10).targetSymbolIndex())
                        .qualifiedSignature());
        assertEquals("com.demo.NoCtor.gen(T)",
                symbols.get(callAt(result, "src/main/java/com/demo/Plain.java", 11).targetSymbolIndex())
                        .qualifiedSignature());
        assertEquals("com.demo.NoCtor.identity(T)",
                symbols.get(callAt(result, "src/main/java/com/demo/Plain.java", 12).targetSymbolIndex())
                        .qualifiedSignature());
        assertTrue(result.calls().stream().noneMatch(c -> c.callLine() == 3),
                "field initializer call must not be attributed");
    }

    @Test
    void recordComponentsAndCompactConstructorCallsAreIndexed() {
        String point = """
                package com.demo;
                public record Point(int x, String label) {
                    public Point {
                        helper();
                    }
                    private static void helper() {
                    }
                    public int doubled() {
                        return x * 2;
                    }
                }
                """;
        String use = """
                package com.demo;
                public class Use {
                    public void go() {
                        Point p = new Point(1, "a");
                    }
                    public int read(Point p) {
                        return p.x();
                    }
                }
                """;
        JavaCodeAnalyzer analyzer = new JavaCodeAnalyzer(ParserConfiguration.LanguageLevel.JAVA_21);
        JavaCodeAnalyzer.AnalysisResult result = analyzer.analyze(List.of(
                new JavaCodeAnalyzer.SourceInput("src/main/java/com/demo/Point.java", point),
                new JavaCodeAnalyzer.SourceInput("src/main/java/com/demo/Use.java", use)));

        List<JavaCodeAnalyzer.SymbolDraft> symbols = result.symbols();
        JavaCodeAnalyzer.SymbolDraft record = find(symbols, "com.demo.Point", null);
        int recordIndex = symbols.indexOf(record);
        assertEquals("RECORD", record.kind());

        JavaCodeAnalyzer.SymbolDraft componentX = find(symbols, "com.demo.Point.x", null);
        assertEquals("FIELD", componentX.kind());
        assertEquals("private", componentX.visibility());
        assertEquals(recordIndex, componentX.parentIndex());
        JavaCodeAnalyzer.SymbolDraft componentLabel = find(symbols, "com.demo.Point.label", null);
        assertEquals("FIELD", componentLabel.kind());
        assertEquals("private", componentLabel.visibility());

        JavaCodeAnalyzer.SymbolDraft accessorX = symbols.stream()
                .filter(s -> "METHOD".equals(s.kind()) && "com.demo.Point.x".equals(s.qualifiedName()))
                .findFirst().orElseThrow(() -> new AssertionError("record accessor symbol not found"));
        assertEquals("x()", accessorX.signature());
        assertEquals("com.demo.Point.x()", accessorX.qualifiedSignature());
        assertEquals("public", accessorX.visibility());
        assertEquals(recordIndex, accessorX.parentIndex());

        JavaCodeAnalyzer.SymbolDraft compactCtor = find(symbols, "com.demo.Point.Point", null);
        int compactIndex = symbols.indexOf(compactCtor);
        assertEquals("CONSTRUCTOR", compactCtor.kind());
        assertEquals("Point(int, String)", compactCtor.signature());
        assertEquals("com.demo.Point.Point(int, java.lang.String)", compactCtor.qualifiedSignature());
        assertEquals("public", compactCtor.visibility());
        assertEquals(recordIndex, compactCtor.parentIndex());

        // helper() inside the compact constructor belongs to the constructor; x * 2 is not a call.
        JavaCodeAnalyzer.CallDraft helperCall = callAt(result, "src/main/java/com/demo/Point.java", 4);
        assertEquals(compactIndex, helperCall.callerSymbolIndex());
        assertEquals("com.demo.Point.helper()", symbols.get(helperCall.targetSymbolIndex()).qualifiedSignature());

        JavaCodeAnalyzer.CallDraft newPoint = callAt(result, "src/main/java/com/demo/Use.java", 4);
        assertEquals(compactIndex, newPoint.targetSymbolIndex());

        JavaCodeAnalyzer.CallDraft accessorCall = callAt(result, "src/main/java/com/demo/Use.java", 7);
        assertEquals(symbols.indexOf(accessorX), accessorCall.targetSymbolIndex());
    }

    @Test
    void derivesSourceRootFromPackageAndPath() {
        assertEquals("src/main/java", JavaCodeAnalyzer.sourceRoot(
                "src/main/java/com/acme/Foo.java", "com.acme"));
        assertEquals("", JavaCodeAnalyzer.sourceRoot("com/acme/Foo.java", "com.acme"));
        assertEquals("src/main/java", JavaCodeAnalyzer.sourceRoot(
                "src/main/java/Foo.java", ""));
        assertEquals("src", JavaCodeAnalyzer.sourceRoot("src/Foo.java", "com.acme"));
    }

    private static JavaCodeAnalyzer.CallDraft callAt(JavaCodeAnalyzer.AnalysisResult result, String filePath,
                                                     int callLine) {
        return result.calls().stream()
                .filter(c -> filePath.equals(c.filePath()) && c.callLine() == callLine)
                .findFirst()
                .orElseThrow(() -> new AssertionError("call not found: " + filePath + ":" + callLine));
    }

    private static JavaCodeAnalyzer.SymbolDraft find(List<JavaCodeAnalyzer.SymbolDraft> symbols,
                                                     String qualifiedName, String qualifiedSignature) {
        return symbols.stream()
                .filter(s -> qualifiedName.equals(s.qualifiedName())
                        && (qualifiedSignature == null || qualifiedSignature.equals(s.qualifiedSignature())))
                .findFirst()
                .orElseThrow(() -> new AssertionError("symbol not found: " + qualifiedName));
    }
}
