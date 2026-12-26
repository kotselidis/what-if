package demo.whatif;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import javax.tools.DiagnosticCollector;
import javax.tools.Diagnostic;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

/** The house rules of the island, as somebody typed it: compiled by javac in memory, and then by TornadoVM for the GPU. */
final class Law {

    static final String FIRST = """
            // cookies to give away each day, in jars
            float give(float jars) {
                return 0;
            }
            // who gets them: a bigger number is a bigger share
            float get(float jars) {
                return 1;
            }
            """;

    /** What is wrong with the text, in words for the page. */
    static final class Broken extends Exception {
        Broken(String message) {
            super(message);
        }
    }

    static final int GROUP = 1024; // monsters whose gifts are added up by one thread
    static final int SOME = 128; // and then sums of so many of these groups

    // the kernels around the text
    private static final String BEFORE = """
            import uk.ac.manchester.tornado.api.KernelContext;
            import uk.ac.manchester.tornado.api.TaskGraph;
            import uk.ac.manchester.tornado.api.math.TornadoMath;
            import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
            import uk.ac.manchester.tornado.api.types.arrays.IntArray;

            public final class NAME {
                static float sqrt(float x) { return TornadoMath.sqrt(x); }
                static float exp(float x) { return TornadoMath.exp(x); }
                static float abs(float x) { return TornadoMath.abs(x); }
                static float pow(float x, float y) { return TornadoMath.pow(x, y); }
                static float min(float x, float y) { return TornadoMath.min(x, y); }
                static float max(float x, float y) { return TornadoMath.max(x, y); }

                /** For one game. Nobody gives more than there is, also when the rule gives no number. */
                static float gives(float jars) {
                    float t = give(jars) / 12f;
                    return t > 0f ? (t < jars ? t : jars) : 0f;
                }

                static float gets(float jars) {
                    float s = get(jars);
                    return s > 0f ? (s < 1.0e30f ? s : 1.0e30f) : 0f; // the sum for all monsters has to fit into a float
                }

                static void collect(KernelContext gpu, FloatArray jars, FloatArray sums, IntArray clock, int monsters) {
                    int id = gpu.globalIdx;
                    if (id < monsters / GROUP && clock.get(1) == 1) {
                        float given = 0f;
                        float shares = 0f;
                        for (int i = id * GROUP; i < (id + 1) * GROUP; i++) {
                            float w = jars.get(i);
                            given += gives(w);
                            shares += gets(w);
                        }
                        sums.set(2 * id, given);
                        sums.set(2 * id + 1, shares);
                    }
                }

                static void settle(KernelContext gpu, FloatArray jars, FloatArray all, IntArray clock, int monsters) {
                    int id = gpu.globalIdx;
                    if (id < monsters && clock.get(1) == 1) {
                        float shares = all.get(1);
                        if (shares > 0f) { // or the cookies would be gone, and so nobody gives
                            float w = jars.get(id);
                            jars.set(id, w - gives(w) + gets(w) / shares * all.get(0));
                        }
                    }
                }

                public static void collect(TaskGraph graph, String task, KernelContext gpu, FloatArray jars, FloatArray sums, IntArray clock, int monsters) {
                    graph.task(task, NAME::collect, gpu, jars, sums, clock, monsters);
                }

                public static void settle(TaskGraph graph, String task, KernelContext gpu, FloatArray jars, FloatArray all, IntArray clock, int monsters) {
                    graph.task(task, NAME::settle, gpu, jars, all, clock, monsters);
                }

            """.replace("GROUP", "" + GROUP);

    private static final Pattern PIECES = Pattern.compile("(?<gap>\\s+|//[^\\n]*|/\\*[\\s\\S]*?\\*/)|(?<number>(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?[fF]?)|(?<word>[A-Za-z_]\\w*)|(?<sign>[-+*/%=<>!&|?:;,(){}^])");
    /** One kernel is started for millions of monsters, and nobody could stop it. And this is no place for more than arithmetic. */
    private static final Set<String> NOT_HERE = Set.of("for", "while", "do", "new", "class", "interface", "enum", "record", "import", "package", "static", "try",
            "throw", "throws", "synchronized", "native", "assert", "this", "super", "switch");
    private static final Pattern METHOD = Pattern.compile("\\bfloat(?=\\s+\\w+\\s*\\()");
    private static int made;

    private final Class<?> type;

    /** Compiles the text. Nothing of it runs on the GPU yet. */
    Law(String text) throws Broken {
        String name;
        synchronized (Law.class) {
            name = "Law" + ++made;
        }
        type = compile(name, BEFORE.replace("NAME", name), METHOD.matcher(check(text)).replaceAll("static float"));
    }

    void collect(TaskGraph graph, String task, KernelContext gpu, FloatArray jars, FloatArray sums, IntArray clock, int monsters) throws ReflectiveOperationException {
        type.getMethod("collect", TaskGraph.class, String.class, KernelContext.class, FloatArray.class, FloatArray.class, IntArray.class, int.class).invoke(null, graph, task, gpu, jars, sums, clock, monsters);
    }

    void settle(TaskGraph graph, String task, KernelContext gpu, FloatArray jars, FloatArray all, IntArray clock, int monsters) throws ReflectiveOperationException {
        type.getMethod("settle", TaskGraph.class, String.class, KernelContext.class, FloatArray.class, FloatArray.class, IntArray.class, int.class).invoke(null, graph, task, gpu, jars, all, clock, monsters);
    }

    /** Only arithmetic gets through: no dots except in numbers, so no other class can be reached. @return the text, with an f after 0.5 */
    static String check(String text) throws Broken {
        if (text.length() > 4000) {
            throw new Broken("That is too long for a rule");
        }
        var out = new StringBuilder();
        var piece = PIECES.matcher(text);
        int at = 0;
        while (at < text.length()) {
            if (!piece.region(at, text.length()).lookingAt()) {
                throw new Broken("Line " + line(text, at) + ": only arithmetic works here, without '" + text.charAt(at) + "'");
            }
            String s = piece.group();
            if (s.contains("\\")) {
                throw new Broken("Line " + line(text, at) + ": only arithmetic works here, without '\\'");
            }
            if (piece.group("word") != null && NOT_HERE.contains(s)) {
                throw new Broken("Line " + line(text, at) + ": '" + s + "' does not work here, only arithmetic");
            }
            out.append(s);
            if (piece.group("number") != null && s.matches(".*[.eE].*") && !s.toLowerCase(Locale.ROOT).endsWith("f")) {
                out.append('f');
            }
            at = piece.end();
        }
        return out.toString();
    }

    private static int line(String text, int at) {
        return 1 + (int) text.substring(0, at).chars().filter(c -> c == '\n').count();
    }

    private static Class<?> compile(String name, String before, String text) throws Broken {
        var javac = ToolProvider.getSystemJavaCompiler();
        if (javac == null) {
            throw new Broken("This Java has no compiler. Start the demo with a JDK");
        }
        var source = new SimpleJavaFileObject(URI.create("mem:///" + name + ".java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignore) {
                return before + text + "\n}\n";
            }
        };
        var bytes = new ByteArrayOutputStream();
        var problems = new DiagnosticCollector<JavaFileObject>();
        var files = new ForwardingJavaFileManager<JavaFileManager>(javac.getStandardFileManager(problems, null, null)) {
            @Override
            public JavaFileObject getJavaFileForOutput(Location where, String type, JavaFileObject.Kind kind, FileObject from) {
                return new SimpleJavaFileObject(URI.create("mem:///" + type + ".class"), kind) {
                    @Override
                    public OutputStream openOutputStream() {
                        return bytes;
                    }
                };
            }
        };
        String api;
        try {
            api = Path.of(FloatArray.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        } catch (Exception e) {
            throw new Broken("TornadoVM's classes are not where javac can read them: " + e.getMessage());
        }
        boolean fine = javac.getTask(null, files, problems, List.of("-classpath", api, "-parameters", "-g", "-proc:none"), null, List.of(source)).call();
        if (!fine) {
            int first = line(before, before.length()) - 1;
            var error = problems.getDiagnostics().stream().filter(d -> d.getKind() == Diagnostic.Kind.ERROR).findFirst().orElseThrow();
            if (error.getLineNumber() <= first) { // the kernel did not find them
                throw new Broken("The rules need both methods: float give(float jars) and float get(float jars)");
            }
            long line = Math.clamp(error.getLineNumber() - first, 1, Math.max(1, text.stripTrailing().lines().count()));
            throw new Broken("Line " + line + ": " + error.getMessage(Locale.ENGLISH).lines().findFirst().orElse("does not compile"));
        }
        byte[] made = bytes.toByteArray();
        try {
            return new ClassLoader(Law.class.getClassLoader()) {
                @Override
                protected Class<?> findClass(String type) throws ClassNotFoundException {
                    if (!type.equals(name)) {
                        throw new ClassNotFoundException(type);
                    }
                    return defineClass(type, made, 0, made.length);
                }

                @Override
                public InputStream getResourceAsStream(String file) { // where TornadoVM reads the bytecode
                    return file.equals(name + ".class") ? new ByteArrayInputStream(made) : super.getResourceAsStream(file);
                }
            }.loadClass(name);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }
}
