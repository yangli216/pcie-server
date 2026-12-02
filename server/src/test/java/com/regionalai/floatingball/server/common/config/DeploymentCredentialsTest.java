package com.regionalai.floatingball.server.common.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import static org.assertj.core.api.Assertions.assertThat;

class DeploymentCredentialsTest {
    @Test
    void everyShippedProfileUsesExternalDatabaseCredentialsAndEncryptionKey() throws IOException {
        Map<String, String> required = Map.of(
            "spring.datasource.url", "${FB_DB_URL}",
            "spring.datasource.username", "${FB_DB_USERNAME}",
            "spring.datasource.password", "${FB_DB_PASSWORD}",
            "floating-ball.aes-key", "${FB_AES_KEY}");
        Properties base = load(new ClassPathResource("application.yml"));
        assertThat(base).containsAllEntriesOf(required);
        for (Resource profile : new PathMatchingResourcePatternResolver().getResources("classpath:application-*.yml")) {
            Properties effective = new Properties(base);
            effective.putAll(load(profile));
            required.forEach((key, value) ->
                assertThat(effective.getProperty(key)).as("%s / %s", profile.getFilename(), key).isEqualTo(value));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"oracle", "gaussdb", "gbase-postgresql"})
    void seededAdministratorRequiresProvisioning(String dialect) throws IOException {
        String sql = new ClassPathResource("sql/" + dialect + "/init.sql").getContentAsString(StandardCharsets.UTF_8);
        Matcher admin = Pattern.compile("VALUES \\(\\s*'USER001',\\s*'admin',\\s*'[^']*',\\s*'([^']+)'").matcher(sql);
        assertThat(admin.find()).as("administrator seed in %s", dialect).isTrue();
        assertThat(admin.group(1)).isEqualTo("!UNINITIALIZED!");
    }

    private Properties load(Resource resource) {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(resource);
        return yaml.getObject();
    }
}
