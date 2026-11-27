package mcp;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Resolves project compile/runtime classpath from target/ and ~/.m2/repository
 * without requiring Maven CLI on PATH.
 */
public final class ClasspathResolver {

    private ClasspathResolver() {}

    public static String buildClasspath(Path projectRoot, boolean includeTarget) throws IOException {
        List<String> entries = new ArrayList<>();

        if (includeTarget) {
            Path targetTestClasses = projectRoot.resolve("target/test-classes");
            Path targetClasses = projectRoot.resolve("target/classes");
            Path testResources = projectRoot.resolve("src/test/resources");
            if (Files.isDirectory(targetTestClasses)) entries.add(targetTestClasses.toAbsolutePath().toString());
            if (Files.isDirectory(targetClasses)) entries.add(targetClasses.toAbsolutePath().toString());
            if (Files.isDirectory(testResources)) entries.add(testResources.toAbsolutePath().toString());
        }

        Path mcpOut = projectRoot.resolve("mcp-server/out");
        if (Files.isDirectory(mcpOut)) {
            entries.add(mcpOut.toAbsolutePath().toString());
        }

        Path m2Repo = Path.of(System.getProperty("user.home"), ".m2", "repository");
        if (Files.isDirectory(m2Repo)) {
            Map<Path, Path> latestJarByArtifactDir = new LinkedHashMap<>();
            try (Stream<Path> walk = Files.walk(m2Repo)) {
                walk.filter(Files::isRegularFile)
                    .filter(p -> {
                        String name = p.getFileName().toString();
                        if (!name.endsWith(".jar")) return false;
                        if (name.endsWith("-sources.jar") || name.endsWith("-javadoc.jar") || name.endsWith("-tests.jar")) {
                            return false;
                        }
                        String norm = p.toString().replace('\\', '/');
                        // Exclude Maven build plugins to avoid classpath pollution
                        return !norm.contains("/org/apache/maven/");
                    })
                    .sorted(Comparator.comparing(Path::toString))
                    .forEach(p -> {
                        // parent is <version>, parent.parent is <artifactId>
                        Path versionDir = p.getParent();
                        Path artifactDir = versionDir != null ? versionDir.getParent() : null;
                        if (artifactDir != null) {
                            latestJarByArtifactDir.put(artifactDir, p);
                        }
                    });
            }
            for (Path jar : latestJarByArtifactDir.values()) {
                entries.add(jar.toAbsolutePath().toString());
            }
        }

        return String.join(File.pathSeparator, entries);
    }
}
