# Selenium Self-Healing MCP Server

A zero-external-runtime Java 17 stdio MCP server (`selenium-self-healing-mcp`) for compiling, running, and self-healing Selenium 4 JUnit tests in this project.

## Exposed MCP Tools

- **`list_tests(filter?)`**: Lists JUnit test classes and `@Test` methods under `src/test/java`.
- **`compile_project(file?)`**: Compiles `src/main/java` and `src/test/java` (or a single `.java` file) using `javac` and the cached jars in `~/.m2/repository`.
- **`run_test(test, method?, compile?, timeoutSeconds?)`**: Compiles (default `true`) and runs a JUnit test class (simple name, FQCN, or relative path) or `method`, returning pass/fail counts, duration, stdout/stderr, and full failure stack traces.
- **`inspect_page(url, query?, cssSelector?, headless?, screenshot?)`**: Opens a URL in Chrome (headless by default) and returns interactive/matching DOM elements with candidate CSS & XPath locators (and optional PNG screenshot under `target/mcp-screenshots/`) so broken locators can be healed.

## Build

```powershell
powershell -ExecutionPolicy Bypass -File .\mcp-server\build.ps1
```

## Antigravity Configuration

Registered in `~/.gemini/config/mcp_config.json` as `selenium-runner`.
