package JavaDocs_Coverage.Action_interactions;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.Keys;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.interactions.Action;
import org.openqa.selenium.interactions.Actions;

public class Actions_Keydown_KeysControl_Test {
    WebDriver driver;


    @Test
    public void verify_keysControl_test() throws InterruptedException {
        //System.setProperty("webdriver.chrome.driver", "C:\\qa\\projectShare\\resource\\chromedriver\\chromedriver.exe");
        driver = new ChromeDriver();
        driver.get("https://google.com");
        driver.findElement(By.xpath("//*[@id=\"L2AGLb\"]")).click();

        WebElement search_element = driver.findElement(By.name("q"));

        // Observe no senKeys, so the search isn't submitted.
        search_element.sendKeys("bread");

        // Windows Keyboard shortcut 'Ctrl a' highlights all text
        Actions actionProvider = new Actions(driver);
        Action keydown = actionProvider.keyDown(Keys.CONTROL).sendKeys("a").keyUp(Keys.CONTROL).build();
        keydown.perform();

        //Asserted via JavascriptExecutor that the highlighted selection equals "bread"
        String selectedText = (String) ((JavascriptExecutor) driver).executeScript(
                "return arguments[0].value.substring(arguments[0].selectionStart, arguments[0].selectionEnd);",
                search_element);
        System.out.println("Selected text: " + selectedText);
        Assertions.assertEquals("bread", selectedText);

        Thread.sleep(5000);
        driver.quit();
    }
}
