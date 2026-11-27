package mcp;

import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.support.ui.WebDriverWait;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Child-process Selenium page inspector for self-healing broken locators.
 * Opens a URL in Chrome, extracts interactive/matching DOM elements with
 * candidate CSS & XPath selectors, and optionally saves a screenshot.
 */
public final class PageInspector {

    public static final String RESULT_MARKER = "__MCP_INSPECT_RESULT__";

    public static void main(String[] args) {
        String url = null;
        String query = "";
        String cssSelector = "";
        boolean headless = true;
        boolean screenshot = false;
        String screenshotDir = "target/mcp-screenshots";

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--url" -> { if (i + 1 < args.length) url = args[++i]; }
                case "--query" -> { if (i + 1 < args.length) query = args[++i]; }
                case "--css" -> { if (i + 1 < args.length) cssSelector = args[++i]; }
                case "--headless" -> { if (i + 1 < args.length) headless = Boolean.parseBoolean(args[++i]); }
                case "--screenshot" -> { if (i + 1 < args.length) screenshot = Boolean.parseBoolean(args[++i]); }
                case "--screenshot-dir" -> { if (i + 1 < args.length) screenshotDir = args[++i]; }
            }
        }

        if (url == null || url.isBlank()) {
            System.err.println("Missing --url argument");
            System.exit(2);
        }

        ChromeOptions options = new ChromeOptions();
        if (headless) {
            options.addArguments("--headless=new");
        }
        options.addArguments("--no-sandbox", "--disable-dev-shm-usage", "--window-size=1440,900");

        WebDriver driver = null;
        Map<String, Object> result = JsonUtil.obj();
        try {
            driver = new ChromeDriver(options);
            driver.manage().timeouts().pageLoadTimeout(Duration.ofSeconds(30));
            driver.get(url);

            new WebDriverWait(driver, Duration.ofSeconds(15)).until(d ->
                "complete".equals(((JavascriptExecutor) d).executeScript("return document.readyState"))
            );

            result.put("requestedUrl", url);
            result.put("currentUrl", driver.getCurrentUrl());
            result.put("title", driver.getTitle());

            String script = """
                const cssSel = arguments[0];
                const query = (arguments[1] || '').toLowerCase().trim();
                const selector = cssSel && cssSel.trim().length > 0
                  ? cssSel
                  : 'input, button, a, select, textarea, [role="button"], [role="searchbox"], [role="textbox"], [data-testid], h1, h2, h3';
                const nodes = Array.from(document.querySelectorAll(selector));
                function cssPath(el) {
                  if (el.id) return '#' + CSS.escape(el.id);
                  const parts = [];
                  let cur = el;
                  while (cur && cur.nodeType === 1 && cur !== document.body) {
                    let part = cur.tagName.toLowerCase();
                    if (cur.name) {
                      part += '[name="' + cur.name.replace(/"/g, '\\\\"') + '"]';
                      parts.unshift(part);
                      break;
                    }
                    const siblings = cur.parentElement ? Array.from(cur.parentElement.children).filter(c => c.tagName === cur.tagName) : [];
                    if (siblings.length > 1) {
                      part += ':nth-of-type(' + (siblings.indexOf(cur) + 1) + ')';
                    }
                    parts.unshift(part);
                    cur = cur.parentElement;
                  }
                  return parts.join(' > ');
                }
                function xpathOf(el) {
                  if (el.id) return '//*[@id="' + el.id + '"]';
                  const parts = [];
                  let cur = el;
                  while (cur && cur.nodeType === 1) {
                    const tag = cur.tagName.toLowerCase();
                    const siblings = cur.parentElement ? Array.from(cur.parentElement.children).filter(c => c.tagName === cur.tagName) : [];
                    const idx = siblings.length > 1 ? '[' + (siblings.indexOf(cur) + 1) + ']' : '';
                    parts.unshift(tag + idx);
                    cur = cur.parentElement;
                  }
                  return '/' + parts.join('/');
                }
                const out = [];
                for (const el of nodes) {
                  const rect = el.getBoundingClientRect();
                  const visible = rect.width > 0 && rect.height > 0 && getComputedStyle(el).visibility !== 'hidden';
                  const text = (el.innerText || el.textContent || '').trim().replace(/\\s+/g, ' ').slice(0, 120);
                  const attrs = {
                    tag: el.tagName.toLowerCase(),
                    id: el.id || '',
                    name: el.getAttribute('name') || '',
                    type: el.getAttribute('type') || '',
                    className: typeof el.className === 'string' ? el.className.trim().slice(0, 120) : '',
                    placeholder: el.getAttribute('placeholder') || '',
                    ariaLabel: el.getAttribute('aria-label') || '',
                    role: el.getAttribute('role') || '',
                    dataTestId: el.getAttribute('data-testid') || '',
                    href: el.getAttribute('href') || '',
                    text: text,
                    visible: visible,
                    cssSelector: cssPath(el),
                    xpath: xpathOf(el)
                  };
                  if (query) {
                    const hay = (attrs.id + ' ' + attrs.name + ' ' + attrs.className + ' ' + attrs.placeholder + ' ' + attrs.ariaLabel + ' ' + attrs.dataTestId + ' ' + attrs.text + ' ' + attrs.href).toLowerCase();
                    if (!hay.includes(query)) continue;
                  }
                  out.push(attrs);
                  if (out.length >= 40) break;
                }
                return out;
                """;

            Object elements = ((JavascriptExecutor) driver).executeScript(script, cssSelector, query);
            result.put("elements", elements instanceof List ? elements : List.of());

            if (screenshot) {
                Path dir = Path.of(screenshotDir);
                Files.createDirectories(dir);
                Path file = dir.resolve("inspect-" + System.currentTimeMillis() + ".png");
                byte[] png = ((TakesScreenshot) driver).getScreenshotAs(OutputType.BYTES);
                Files.write(file, png);
                result.put("screenshotPath", file.toAbsolutePath().toString());
            }
            result.put("success", true);
        } catch (Throwable t) {
            result.put("success", false);
            result.put("errorType", t.getClass().getName());
            result.put("errorMessage", t.getMessage());
        } finally {
            if (driver != null) {
                try {
                    driver.quit();
                } catch (Throwable ignored) {}
            }
        }

        System.out.println(RESULT_MARKER + JsonUtil.stringify(result));
        System.out.flush();
    }
}
