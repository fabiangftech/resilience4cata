package dev.resilience4cata.site;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.processor.ResilienceProcessor;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Scriptable;

/**
 * The landing page's breaker board shows the class the processor writes for the switched-on policies. It does not run
 * the processor: {@code COMPOSE} in {@code docs/_media/r4c.js} assembles it from templates. This test compiles what the
 * "You write" pane shows, for every combination of the seven synchronous policies, with the real processor, and checks
 * that {@code COMPOSE} writes the same class, line for line (with fully qualified names, as the processor does).
 */
class ComposeTest {

    private static final Path DOCS = Path.of(System.getProperty("docs.dir"));
    private static final Pattern BLOCK = Pattern.compile("// <compose>.*?// </compose>", Pattern.DOTALL);

    private static Context js;
    private static Scriptable scope;
    private static List<String> order;

    @TempDir
    static Path work;

    @BeforeAll
    static void loadCompose() throws IOException {
        Matcher m = BLOCK.matcher(Files.readString(DOCS.resolve("_media/r4c.js")));
        assertThat(m.find()).as("the // <compose> block in docs/_media/r4c.js").isTrue();
        js = Context.enter();
        js.setLanguageVersion(Context.VERSION_ES6);
        scope = js.initStandardObjects();
        js.evaluateString(scope, m.group(), "r4c.js", 1, null);
        order = List.of(eval("COMPOSE.ORDER.join(',')").split(","));
        assertThat(order).hasSize(7);
    }

    @AfterAll
    static void close() {
        Context.exit();
    }

    @Test
    void theBoardWritesWhatTheProcessorWritesForEveryCombination() throws IOException {
        Path src = Files.createDirectories(work.resolve("src"));
        Path shop = Files.createDirectories(src.resolve("shop"));
        Files.writeString(shop.resolve("Order.java"), "package shop;\n\npublic record Order() {}\n");
        Files.writeString(shop.resolve("Receipt.java"), """
                package shop;

                public record Receipt() {
                    public static Receipt pending(Order order) {
                        return new Receipt();
                    }
                }
                """);
        int combinations = 1 << order.size();
        for (int mask = 0; mask < combinations; mask++) {
            Path pkg = Files.createDirectories(src.resolve("c" + mask));
            Files.writeString(pkg.resolve("PaymentClient.java"), "package c" + mask + ";\n\n"
                    + "import dev.resilience4cata.annotation.*;\nimport shop.Order;\nimport shop.Receipt;\n\n"
                    + youWrite(layers(mask)) + "\n");
        }
        Path generated = compile(src);

        for (int mask = 0; mask < combinations; mask++) {
            List<String> layers = layers(mask);
            Path file = generated.resolve("c" + mask + "/PaymentClient$Resilient.java");
            if (layers.isEmpty()) {
                assertThat(file).doesNotExist();
                assertThat(eval("COMPOSE.generatedHtml([])")).isEmpty();
                continue;
            }
            List<String> real = Files.readAllLines(file);
            String fields = real.stream().filter(l -> l.startsWith("    private final ")).collect(Collectors.joining("\n"));
            int start = real.indexOf("    @Override");
            int end = real.lastIndexOf("}");
            String expected = fields + "\n\n" + String.join("\n", real.subList(start, end)).stripTrailing();
            String types = "{R: 'shop.Receipt', O: 'shop.Order', T: 'java.lang.Throwable', E: 'java.lang.Exception', "
                    + "P: 'dev.resilience4cata.generated.', I: 'c" + mask + ".PaymentClient'}";
            assertThat(members(layers, types)).as("COMPOSE for %s", layers).isEqualTo(expected);

            // The pane's HTML is that text with short names and the constructor left out: the highlighting adds no text.
            String header = shown(eval("COMPOSE.generatedHtml(" + array(layers) + ")"));
            assertThat(real.get(0)).isEqualTo(header.lines().findFirst().orElseThrow());
            assertThat(header).isEqualTo(String.join("\n", header.lines().limit(3).toList()) + "\n"
                    + withConstructorNote(members(layers, "{R: 'Receipt', O: 'Order', T: 'Throwable', E: 'Exception', "
                            + "P: '', I: 'PaymentClient'}")) + "\n}");
        }
    }

    /** The static copy in each landing page (for readers without JavaScript and for crawlers) is COMPOSE's output. */
    @Test
    void theLandingPagesStartWithWhatComposeWrites() throws IOException {
        Pattern on = Pattern.compile("class=\"r4c-compile\"[^>]*data-on=\"([^\"]*)\"");
        Pattern src = Pattern.compile("<div class=\"r4c-pane r4c-pane-src\">.*?<pre>(.*?)</pre>", Pattern.DOTALL);
        Pattern gen = Pattern.compile("<div class=\"r4c-pane r4c-pane-gen\">.*?<pre[^>]*>(.*?)</pre>", Pattern.DOTALL);
        Pattern checked = Pattern.compile("role=\"switch\" aria-checked=\"true\" data-layer=\"(\\w+)\"");
        for (String language : SiteGenerator.LANGUAGES) {
            String page = Files.readString(DOCS.resolve(language + "/README.md"));
            List<String> layers = List.of(find(on, page, language).split(" "));
            assertThat(checked.matcher(page).results().map(r -> r.group(1)).toList()).as(language).isEqualTo(layers);
            assertThat(unfill(find(src, page, language))).as(language).isEqualTo(eval("COMPOSE.sourceHtml(" + array(layers) + ")"));
            assertThat(unfill(find(gen, page, language))).as(language).isEqualTo(eval("COMPOSE.generatedHtml(" + array(layers) + ")"));
        }
    }

    private static Path compile(Path src) throws IOException {
        Path out = Files.createDirectories(work.resolve("out"));
        Path generated = Files.createDirectories(work.resolve("generated"));
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager files = javac.getStandardFileManager(diagnostics, Locale.ROOT, null);
                Stream<Path> walk = Files.walk(src)) {
            List<Path> sources = walk.filter(p -> p.toString().endsWith(".java")).toList();
            JavaCompiler.CompilationTask task = javac.getTask(new StringWriter(), files, diagnostics,
                    List.of("--release", "21", "-classpath", System.getProperty("java.class.path"),
                            "-d", out.toString(), "-s", generated.toString()),
                    null, files.getJavaFileObjectsFromPaths(sources));
            task.setProcessors(List.of(new ResilienceProcessor()));
            assertThat(task.call()).as(diagnostics.getDiagnostics().toString()).isTrue();
        }
        return generated;
    }

    private List<String> layers(int mask) {
        List<String> layers = new ArrayList<>();
        for (int i = 0; i < order.size(); i++) {
            if ((mask & 1 << i) != 0) {
                layers.add(order.get(i));
            }
        }
        return layers;
    }

    /** The interface of the "You write" pane, up to the startup lines under it. */
    private static String youWrite(List<String> layers) {
        String text = plain(eval("COMPOSE.sourceHtml(" + array(layers) + ")"));
        return text.substring(0, text.indexOf("\n\n// once, at startup"));
    }

    private static String members(List<String> layers, String types) {
        return eval("COMPOSE.members(" + array(layers) + ", " + types + ").map(function (b) {"
                + " return COMPOSE.indent(b.lines, 4).join('\\n'); }).join('\\n\\n')");
    }

    /** The members as the pane shows them: the constructor's note after the fields. */
    private static String withConstructorNote(String members) {
        int fields = members.indexOf("\n\n");
        return members.substring(0, fields) + "\n    // … constructor: each policy resolved once from the registry"
                + members.substring(fields);
    }

    private static String array(List<String> layers) {
        return layers.stream().map(l -> "'" + l + "'").collect(Collectors.joining(", ", "[", "]"));
    }

    private static String eval(String expression) {
        return Context.toString(js.evaluateString(scope, expression, "test", 1, null));
    }

    /**
     * The text a reader sees in the generated pane. Each method is a {@code display: block} span whose content ends with
     * a line feed: that line feed ends its last line, and the closing tag adds no line.
     */
    private static String shown(String html) {
        return plain(html.replace("\n</span>", "\n"));
    }

    private static String plain(String html) {
        return html.replaceAll("<[^>]+>", "").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    /** Markdown ends an HTML block at an empty line, so the pages write empty lines in a {@code <pre>} as {@code <span></span>}. */
    private static String unfill(String pre) {
        return pre.replace("\n<span></span>\n", "\n\n").replace("\n<span></span>\n", "\n\n");
    }

    private static String find(Pattern pattern, String page, String language) {
        Matcher m = pattern.matcher(page);
        assertThat(m.find()).as(language + ": " + pattern).isTrue();
        return m.group(1);
    }
}
