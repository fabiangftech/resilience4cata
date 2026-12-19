package dev.resilience4cata.loadtest.spring.r4j;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.loadtest.r4j.R4jProperties;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** The Resilience4j instance in {@code application.properties} has the settings of every variant. */
class SettingsTest {

    @Test
    void propertiesMatchTheSharedSettings() throws IOException {
        Properties file = new Properties();
        try (InputStream in = SettingsTest.class.getResourceAsStream("/application.properties")) {
            file.load(in);
        }
        Map<String, String> resilience4j = new TreeMap<>();
        file.stringPropertyNames().stream()
                .filter(key -> key.startsWith("resilience4j."))
                .forEach(key -> resilience4j.put(key, file.getProperty(key)));
        assertThat(resilience4j).isEqualTo(R4jProperties.expected());
    }
}
