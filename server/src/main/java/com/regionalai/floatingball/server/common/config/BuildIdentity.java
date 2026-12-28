package com.regionalai.floatingball.server.common.config;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;
import java.util.regex.Pattern;

/** Source metadata embedded at packaging time. No request or runtime configuration is read. */
public final class BuildIdentity {
    private static final Pattern COMMIT = Pattern.compile("[a-f0-9]{40}");
    private static final String SOURCE_COMMIT = readCommit();

    private BuildIdentity() {
    }

    public static String sourceCommit() {
        return SOURCE_COMMIT;
    }

    static String validCommit(String value) {
        return value != null && COMMIT.matcher(value).matches() ? value : null;
    }

    private static String readCommit() {
        try (InputStream stream = BuildIdentity.class.getResourceAsStream("/META-INF/build-info.properties")) {
            if (stream == null) {
                return null;
            }
            Properties build = new Properties();
            build.load(stream);
            return validCommit(build.getProperty("build.sourceCommit"));
        } catch (IOException | IllegalArgumentException ignored) {
            return null;
        }
    }
}
