package mcp;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Stdio MCP Server for running and self-healing Selenium 4 Java tests.
 */
public final class SeleniumMcpServer {

    private static final String PROTOCOL_VERSION = "2024-11-05";
    private static final Pattern PACKAGE_PATTERN = Pattern.compile("^\\s*package\\s+([a-zA-Z0-9_.]+)\\s*;", Pattern.MULTILINE);
    private static final Pattern TEST_METHOD_PATTERN = Pattern.compile("@Test\\b[^;{]*?\\bvoid\\s+([a-zA-Z0-9_]+)\\s*\\(", Pattern.DOTALL);

    private final Path projectRoot;
    private final PrintWriter out;

    public SeleniumMcpServer(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
        this.out = new PrintWriter(System.out, true, StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of("").toAbsolutePath().normalize();
        for (int i = 0; i < args.length; i++) {
            if ("--project".equals(args[i]) && i + 1 < args.length) {
                root = Path.of(args[++i]);
            }
        }
        String envRoot = System.getenv("SELENIUM_PROJECT_ROOT");
        if (envRoot != null && !envRoot.isBlank()) {
            root = Path.of(envRoot);
        }

        SeleniumMcpServer server = new SeleniumMcpServer(root);
        server.run();
    }

    public void run() throws IOException {
        System.err.println("[selenium-mcp] Started for project: " + projectRoot);
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) continue;

            Object id = null;
            try {
                Map<String, Object> req = JsonUtil.asMap(JsonUtil.parse(line));
                if (req == null) continue;
                id = req.get("id");
                String method = JsonUtil.asString(req.get("method"));
                Map<String, Object> params = JsonUtil.asMap(req.get("params"));

                if (id == null) {
                    // JSON-RPC notification; no response expected
                    continue;
                }

                Object result = handleMethod(method, params);
                sendResult(id, result);
            } catch (Exception e) {
                System.err.println("[selenium-mcp] Error: " + e.getMessage());
                if (id != null) {
                    sendError(id, -32603, e.getMessage() != null ? e.getMessage() : e.getClass().getName());
                }
            }
        }
    }

    private Object handleMethod(String method, Map<String, Object> params) throws Exception {
        if (method == null) throw new IllegalArgumentException("Missing method");
        return switch (method) {
            case "initialize" -> handleInitialize();
            case "ping" -> JsonUtil.obj();
            case "tools/list" -> handleToolsList();
            case "tools/call" -> handleToolsCall(params);
            default -> throw new IllegalArgumentException("Unsupported method: " + method);
        };
    }

    private Map<String, Object> handleInitialize() {
        Map<String, Object> res = JsonUtil.obj();
        res.put("protocolVersion", PROTOCOL_VERSION);

        Map<String, Object> caps = JsonUtil.obj();
        caps.put("tools", JsonUtil.obj());
        res.put("capabilities", caps);

        Map<String, Object> info = JsonUtil.obj();
        info.put("name", "selenium-self-healing-mcp");
        info.put("version", "1.0.0");
        res.put("serverInfo", info);
        return res;
    }

    private Map<String, Object> handleToolsList() {
        List<Object> tools = JsonUtil.arr();

        tools.add(toolDef(
            "list_tests",
            "List JUnit Selenium test classes and @Test methods in src/test/java.",
            prop("filter", "string", "Optional case-insensitive substring filter on class name, package, or path.")
        ));

        tools.add(toolDef(
            "compile_project",
            "Compile src/main/java and src/test/java (or a single test file) using javac and the project's Maven cache.",
            prop("file", "string", "Optional relative path to a specific .java file to compile (e.g. src/test/java/.../By_Id_Test.java).")
        ));

        tools.add(toolDef(
            "run_test",
            "Compile (optional, default true) and execute a JUnit Selenium test class or method, returning pass/fail, stdout/stderr, and failure stack traces for self-healing.",
            prop("test", "string", "Test class simple name (e.g. By_Id_Test), FQCN, or relative file path."),
            prop("method", "string", "Optional @Test method name to run."),
            prop("compile", "boolean", "Whether to compile before running (default: true)."),
            prop("timeoutSeconds", "integer", "Timeout in seconds (default: 120).")
        ));

        tools.add(toolDef(
            "inspect_page",
            "Open a URL in Chrome (headless by default) and extract interactive/matching DOM elements with candidate CSS & XPath locators for self-healing broken Selenium selectors.",
            prop("url", "string", "Target URL to inspect."),
            prop("query", "string", "Optional keyword filter matching element id, name, text, placeholder, aria-label, class, or href."),
            prop("cssSelector", "string", "Optional custom CSS selector to query elements."),
            prop("headless", "boolean", "Run Chrome in headless mode (default: true)."),
            prop("screenshot", "boolean", "Save a PNG screenshot under target/mcp-screenshots/ (default: false).")
        ));

        Map<String, Object> res = JsonUtil.obj();
        res.put("tools", tools);
        return res;
    }

    private Map<String, Object> handleToolsCall(Map<String, Object> params) throws Exception {
        if (params == null) throw new IllegalArgumentException("Missing params");
        String name = JsonUtil.asString(params.get("name"));
        Map<String, Object> args = JsonUtil.asMap(params.get("arguments"));
        if (args == null) args = JsonUtil.obj();

        Map<String, Object> payload;
        boolean isError = false;
        switch (name) {
            case "list_tests" -> payload = toolListTests(JsonUtil.asString(args.get("filter")));
            case "compile_project" -> {
                payload = toolCompileProject(JsonUtil.asString(args.get("file")));
                isError = !Boolean.TRUE.equals(payload.get("success"));
            }
            case "run_test" -> {
                String test = JsonUtil.asString(args.get("test"));
                String method = JsonUtil.asString(args.get("method"));
                boolean compile = JsonUtil.asBoolean(args.get("compile"), true);
                int timeout = args.get("timeoutSeconds") instanceof Number n ? n.intValue() : 120;
                payload = toolRunTest(test, method, compile, timeout);
                if (payload.containsKey("runnerError")) isError = true;
            }
            case "inspect_page" -> {
                String url = JsonUtil.asString(args.get("url"));
                String query = JsonUtil.asString(args.get("query"));
                String css = JsonUtil.asString(args.get("cssSelector"));
                boolean headless = JsonUtil.asBoolean(args.get("headless"), true);
                boolean screenshot = JsonUtil.asBoolean(args.get("screenshot"), false);
                payload = toolInspectPage(url, query, css, headless, screenshot);
                isError = !Boolean.TRUE.equals(payload.get("success"));
            }
            default -> throw new IllegalArgumentException("Unknown tool: " + name);
        }

        Map<String, Object> contentItem = JsonUtil.obj();
        contentItem.put("type", "text");
        contentItem.put("text", JsonUtil.stringify(payload));

        Map<String, Object> res = JsonUtil.obj();
        res.put("content", List.of(contentItem));
        res.put("isError", isError);
        return res;
    }

    private Map<String, Object> toolListTests(String filter) throws IOException {
        List<TestInfo> tests = discoverTests();
        String q = filter != null ? filter.trim().toLowerCase() : "";
        List<Object> items = JsonUtil.arr();
        for (TestInfo t : tests) {
            if (!q.isEmpty() && !t.fqcn.toLowerCase().contains(q) && !t.relativePath.toLowerCase().contains(q)) {
                continue;
            }
            Map<String, Object> m = JsonUtil.obj();
            m.put("className", t.simpleName);
            m.put("fqcn", t.fqcn);
            m.put("path", t.relativePath);
            m.put("methods", t.methods);
            items.add(m);
        }
        Map<String, Object> res = JsonUtil.obj();
        res.put("count", items.size());
        res.put("tests", items);
        return res;
    }

    private Map<String, Object> toolCompileProject(String singleFile) throws Exception {
        Path mainSrc = projectRoot.resolve("src/main/java");
        Path testSrc = projectRoot.resolve("src/test/java");
        Path targetClasses = projectRoot.resolve("target/classes");
        Path targetTestClasses = projectRoot.resolve("target/test-classes");
        Files.createDirectories(targetClasses);
        Files.createDirectories(targetTestClasses);

        String cp = ClasspathResolver.buildClasspath(projectRoot, true);
        StringBuilder output = new StringBuilder();

        // 1. Compile src/main/java only on full project compile
        if (singleFile == null || singleFile.isBlank()) {
            List<Path> mainFiles = collectJavaFiles(mainSrc);
            if (!mainFiles.isEmpty()) {
                ExecResult mainRes = runJavac(cp, targetClasses, mainSrc.toString(), mainFiles);
                if (!mainRes.output.isBlank()) output.append(mainRes.output).append("\n");
                if (mainRes.exitCode != 0) {
                    Map<String, Object> res = JsonUtil.obj();
                    res.put("success", false);
                    res.put("exitCode", mainRes.exitCode);
                    res.put("output", output.toString().trim());
                    return res;
                }
            }
        }

        // 2. Compile test file(s)
        List<Path> testFiles;
        if (singleFile != null && !singleFile.isBlank()) {
            Path p = projectRoot.resolve(singleFile).normalize();
            if (!Files.isRegularFile(p)) {
                Map<String, Object> res = JsonUtil.obj();
                res.put("success", false);
                res.put("exitCode", 1);
                res.put("output", "File not found: " + singleFile);
                return res;
            }
            testFiles = List.of(p);
        } else {
            testFiles = collectJavaFiles(testSrc);
        }

        String testCp = targetClasses.toAbsolutePath() + File.pathSeparator + cp;
        String sourcePath = testSrc.toAbsolutePath() + File.pathSeparator + mainSrc.toAbsolutePath();
        ExecResult testRes = runJavac(testCp, targetTestClasses, sourcePath, testFiles);
        if (!testRes.output.isBlank()) output.append(testRes.output).append("\n");

        Map<String, Object> res = JsonUtil.obj();
        res.put("success", testRes.exitCode == 0);
        res.put("exitCode", testRes.exitCode);
        res.put("compiledFiles", testFiles.size());
        res.put("output", output.toString().trim());
        return res;
    }

    private Map<String, Object> toolRunTest(String testArg, String method, boolean compile, int timeoutSeconds) throws Exception {
        if (testArg == null || testArg.isBlank()) {
            Map<String, Object> err = JsonUtil.obj();
            err.put("runnerError", "Missing required parameter 'test'");
            return err;
        }

        TestInfo resolved = resolveTest(testArg.trim());
        String fqcn = resolved != null ? resolved.fqcn : testArg.trim();

        if (compile) {
            Map<String, Object> comp = toolCompileProject(resolved != null ? resolved.relativePath : null);
            if (!Boolean.TRUE.equals(comp.get("success"))) {
                comp.put("runnerError", "Compilation failed");
                return comp;
            }
        }

        String cp = ClasspathResolver.buildClasspath(projectRoot, true);
        List<String> cmd = new ArrayList<>();
        cmd.add("java");
        cmd.add("-Dfile.encoding=UTF-8");
        cmd.add("-cp");
        cmd.add(cp);
        cmd.add("mcp.TestRunnerHelper");
        cmd.add("--class");
        cmd.add(fqcn);
        if (method != null && !method.isBlank()) {
            cmd.add("--method");
            cmd.add(method.trim());
        }

        ExecResult exec = runProcess(cmd, timeoutSeconds);
        String markerLine = extractMarkerLine(exec.output, TestRunnerHelper.RESULT_MARKER);
        if (markerLine != null) {
            Map<String, Object> parsed = JsonUtil.asMap(JsonUtil.parse(markerLine));
            if (parsed != null) {
                if (resolved != null) parsed.put("sourcePath", resolved.relativePath);
                return parsed;
            }
        }

        Map<String, Object> err = JsonUtil.obj();
        err.put("runnerError", "Test runner did not produce structured output");
        err.put("exitCode", exec.exitCode);
        err.put("output", exec.output);
        return err;
    }

    private Map<String, Object> toolInspectPage(String url, String query, String cssSelector, boolean headless, boolean screenshot) throws Exception {
        if (url == null || url.isBlank()) {
            Map<String, Object> err = JsonUtil.obj();
            err.put("success", false);
            err.put("errorMessage", "Missing required parameter 'url'");
            return err;
        }

        String cp = ClasspathResolver.buildClasspath(projectRoot, true);
        List<String> cmd = new ArrayList<>();
        cmd.add("java");
        cmd.add("-Dfile.encoding=UTF-8");
        cmd.add("-cp");
        cmd.add(cp);
        cmd.add("mcp.PageInspector");
        cmd.add("--url");
        cmd.add(url.trim());
        if (query != null && !query.isBlank()) {
            cmd.add("--query");
            cmd.add(query);
        }
        if (cssSelector != null && !cssSelector.isBlank()) {
            cmd.add("--css");
            cmd.add(cssSelector);
        }
        cmd.add("--headless");
        cmd.add(String.valueOf(headless));
        cmd.add("--screenshot");
        cmd.add(String.valueOf(screenshot));
        cmd.add("--screenshot-dir");
        cmd.add(projectRoot.resolve("target/mcp-screenshots").toAbsolutePath().toString());

        ExecResult exec = runProcess(cmd, 60);
        String markerLine = extractMarkerLine(exec.output, PageInspector.RESULT_MARKER);
        if (markerLine != null) {
            Map<String, Object> parsed = JsonUtil.asMap(JsonUtil.parse(markerLine));
            if (parsed != null) return parsed;
        }

        Map<String, Object> err = JsonUtil.obj();
        err.put("success", false);
        err.put("exitCode", exec.exitCode);
        err.put("errorMessage", "PageInspector failed: " + exec.output);
        return err;
    }

    private ExecResult runJavac(String classpath, Path outDir, String sourcePath, List<Path> files) throws Exception {
        Path argFile = Files.createTempFile("javac-args-", ".txt");
        try {
            List<String> lines = new ArrayList<>();
            lines.add("-encoding");
            lines.add("UTF-8");
            lines.add("-cp");
            lines.add(quoteArgFile(classpath));
            lines.add("-sourcepath");
            lines.add(quoteArgFile(sourcePath));
            lines.add("-d");
            lines.add(quoteArgFile(outDir.toAbsolutePath().toString()));
            for (Path f : files) {
                lines.add(quoteArgFile(f.toAbsolutePath().toString()));
            }
            Files.write(argFile, lines, StandardCharsets.UTF_8);

            List<String> cmd = List.of("javac", "@" + argFile.toAbsolutePath());
            return runProcess(cmd, 120);
        } finally {
            Files.deleteIfExists(argFile);
        }
    }

    private static String quoteArgFile(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private ExecResult runProcess(List<String> cmd, int timeoutSeconds) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(projectRoot.toFile());
        pb.redirectErrorStream(true);
        Process p = pb.start();

        StringBuilder outBuf = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String l;
            while ((l = br.readLine()) != null) {
                outBuf.append(l).append('\n');
            }
        }
        boolean finished = p.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        if (!finished) {
            p.destroyForcibly();
            return new ExecResult(-1, outBuf + "\n[Timed out after " + timeoutSeconds + "s]");
        }
        return new ExecResult(p.exitValue(), outBuf.toString());
    }

    private static String extractMarkerLine(String output, String marker) {
        if (output == null) return null;
        for (String line : output.split("\\R")) {
            int idx = line.indexOf(marker);
            if (idx >= 0) {
                return line.substring(idx + marker.length()).trim();
            }
        }
        return null;
    }

    private List<Path> collectJavaFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile)
                .filter(p -> p.getFileName().toString().endsWith(".java"))
                .sorted(Comparator.comparing(Path::toString))
                .toList();
        }
    }

    private List<TestInfo> discoverTests() throws IOException {
        Path testSrc = projectRoot.resolve("src/test/java");
        if (!Files.isDirectory(testSrc)) return List.of();
        List<TestInfo> list = new ArrayList<>();
        for (Path p : collectJavaFiles(testSrc)) {
            String content = Files.readString(p, StandardCharsets.UTF_8);
            if (!content.contains("@Test")) continue;

            String pkg = "";
            Matcher pm = PACKAGE_PATTERN.matcher(content);
            if (pm.find()) pkg = pm.group(1);

            String fileName = p.getFileName().toString();
            String simpleName = fileName.substring(0, fileName.length() - 5);
            String fqcn = pkg.isEmpty() ? simpleName : pkg + "." + simpleName;
            String relPath = projectRoot.relativize(p).toString().replace('\\', '/');

            List<String> methods = new ArrayList<>();
            Matcher mm = TEST_METHOD_PATTERN.matcher(content);
            while (mm.find()) {
                methods.add(mm.group(1));
            }
            list.add(new TestInfo(simpleName, fqcn, relPath, methods));
        }
        return list;
    }

    private TestInfo resolveTest(String query) throws IOException {
        String normQuery = query.replace('\\', '/');
        List<TestInfo> all = discoverTests();
        for (TestInfo t : all) {
            if (t.fqcn.equals(query) || t.simpleName.equals(query) || t.relativePath.equals(normQuery)
                || t.relativePath.endsWith("/" + normQuery)) {
                return t;
            }
        }
        for (TestInfo t : all) {
            if (t.simpleName.equalsIgnoreCase(query) || t.fqcn.equalsIgnoreCase(query)) {
                return t;
            }
        }
        return null;
    }

    private void sendResult(Object id, Object result) {
        Map<String, Object> msg = JsonUtil.obj();
        msg.put("jsonrpc", "2.0");
        msg.put("id", id);
        msg.put("result", result);
        out.println(JsonUtil.stringify(msg));
        out.flush();
    }

    private void sendError(Object id, int code, String message) {
        Map<String, Object> err = JsonUtil.obj();
        err.put("code", code);
        err.put("message", message);
        Map<String, Object> msg = JsonUtil.obj();
        msg.put("jsonrpc", "2.0");
        msg.put("id", id);
        msg.put("error", err);
        out.println(JsonUtil.stringify(msg));
        out.flush();
    }

    private static Map<String, Object> toolDef(String name, String description, PropDef... props) {
        Map<String, Object> properties = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        for (PropDef p : props) {
            Map<String, Object> schema = JsonUtil.obj();
            schema.put("type", p.type);
            schema.put("description", p.description);
            properties.put(p.name, schema);
            if ("test".equals(p.name) || "url".equals(p.name)) {
                required.add(p.name);
            }
        }
        Map<String, Object> inputSchema = JsonUtil.obj();
        inputSchema.put("type", "object");
        inputSchema.put("properties", properties);
        if (!required.isEmpty()) inputSchema.put("required", required);

        Map<String, Object> tool = JsonUtil.obj();
        tool.put("name", name);
        tool.put("description", description);
        tool.put("inputSchema", inputSchema);
        return tool;
    }

    private static PropDef prop(String name, String type, String description) {
        return new PropDef(name, type, description);
    }

    private record PropDef(String name, String type, String description) {}
    private record ExecResult(int exitCode, String output) {}
    private record TestInfo(String simpleName, String fqcn, String relativePath, List<String> methods) {}
}
