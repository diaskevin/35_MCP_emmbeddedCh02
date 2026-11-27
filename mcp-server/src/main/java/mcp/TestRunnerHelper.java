package mcp;

import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Child-process JUnit 5/4 test runner that captures stdout/stderr and emits
 * structured JSON results prefixed with __MCP_TEST_RESULT__.
 */
public final class TestRunnerHelper {

    public static final String RESULT_MARKER = "__MCP_TEST_RESULT__";

    public static void main(String[] args) {
        String className = null;
        String methodName = null;
        for (int i = 0; i < args.length; i++) {
            if ("--class".equals(args[i]) && i + 1 < args.length) {
                className = args[++i];
            } else if ("--method".equals(args[i]) && i + 1 < args.length) {
                methodName = args[++i];
            }
        }

        if (className == null || className.isBlank()) {
            System.err.println("Missing --class argument");
            System.exit(2);
        }

        PrintStream origOut = System.out;
        PrintStream origErr = System.err;
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        PrintStream capOut = new PrintStream(outBuf, true, StandardCharsets.UTF_8);
        PrintStream capErr = new PrintStream(errBuf, true, StandardCharsets.UTF_8);

        long startMs = System.currentTimeMillis();
        List<Map<String, Object>> testCases = new ArrayList<>();
        Map<String, Long> startTimes = new LinkedHashMap<>();
        int[] counts = new int[4]; // passed, failed, aborted, skipped

        try {
            System.setOut(capOut);
            System.setErr(capErr);

            LauncherDiscoveryRequestBuilder reqBuilder = LauncherDiscoveryRequestBuilder.request();
            if (methodName != null && !methodName.isBlank()) {
                reqBuilder.selectors(DiscoverySelectors.selectMethod(className, methodName));
            } else {
                reqBuilder.selectors(DiscoverySelectors.selectClass(className));
            }
            LauncherDiscoveryRequest request = reqBuilder.build();
            Launcher launcher = LauncherFactory.create();

            launcher.registerTestExecutionListeners(new TestExecutionListener() {
                @Override
                public void executionStarted(TestIdentifier id) {
                    if (id.isTest()) {
                        startTimes.put(id.getUniqueId(), System.currentTimeMillis());
                    }
                }

                @Override
                public void executionSkipped(TestIdentifier id, String reason) {
                    if (id.isTest()) {
                        counts[3]++;
                        Map<String, Object> tc = JsonUtil.obj();
                        tc.put("name", id.getDisplayName());
                        tc.put("status", "SKIPPED");
                        tc.put("reason", reason);
                        tc.put("durationMs", 0);
                        testCases.add(tc);
                    }
                }

                @Override
                public void executionFinished(TestIdentifier id, TestExecutionResult result) {
                    if (!id.isTest()) return;
                    long started = startTimes.getOrDefault(id.getUniqueId(), System.currentTimeMillis());
                    long dur = System.currentTimeMillis() - started;

                    Map<String, Object> tc = JsonUtil.obj();
                    tc.put("name", id.getDisplayName());
                    tc.put("status", result.getStatus().name());
                    tc.put("durationMs", dur);

                    switch (result.getStatus()) {
                        case SUCCESSFUL -> counts[0]++;
                        case FAILED -> counts[1]++;
                        case ABORTED -> counts[2]++;
                    }

                    result.getThrowable().ifPresent(t -> {
                        tc.put("errorType", t.getClass().getName());
                        tc.put("errorMessage", t.getMessage());
                        StringWriter sw = new StringWriter();
                        t.printStackTrace(new PrintWriter(sw));
                        tc.put("stackTrace", sw.toString());
                    });
                    testCases.add(tc);
                }
            });

            launcher.execute(request);
        } catch (Throwable t) {
            counts[1]++;
            Map<String, Object> tc = JsonUtil.obj();
            tc.put("name", className + (methodName != null ? "#" + methodName : ""));
            tc.put("status", "FAILED");
            tc.put("errorType", t.getClass().getName());
            tc.put("errorMessage", t.getMessage());
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            tc.put("stackTrace", sw.toString());
            testCases.add(tc);
        } finally {
            System.setOut(origOut);
            System.setErr(origErr);
        }

        long totalMs = System.currentTimeMillis() - startMs;
        Map<String, Object> summary = JsonUtil.obj();
        summary.put("className", className);
        if (methodName != null) summary.put("methodName", methodName);
        summary.put("passed", counts[0]);
        summary.put("failed", counts[1]);
        summary.put("aborted", counts[2]);
        summary.put("skipped", counts[3]);
        summary.put("total", testCases.size());
        summary.put("success", counts[1] == 0 && counts[0] > 0);
        summary.put("durationMs", totalMs);
        summary.put("tests", testCases);
        summary.put("stdout", outBuf.toString(StandardCharsets.UTF_8));
        summary.put("stderr", errBuf.toString(StandardCharsets.UTF_8));

        origOut.println(RESULT_MARKER + JsonUtil.stringify(summary));
        origOut.flush();
    }
}
