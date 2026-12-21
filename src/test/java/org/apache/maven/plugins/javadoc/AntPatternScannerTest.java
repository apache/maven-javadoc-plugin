/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.maven.plugins.javadoc;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.PatternSyntaxException;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class AntPatternScannerTest {

    @TempDir
    Path basedir;

    @BeforeEach
    void createTree() throws IOException {
        for (String file : Arrays.asList(
                "Root.java",
                "a/A.java",
                "a/b/B.java",
                "a/b/notes.txt",
                "a/CVS/Entries",
                "c/C.java",
                "c/d/D.java",
                "x~/X.java")) {
            Path path = basedir.resolve(file);
            Files.createDirectories(path.getParent());
            Files.createFile(path);
        }
    }

    private List<String> files(List<String> includes, List<String> excludes) {
        return new AntPatternScanner(includes, excludes).scan(basedir).getIncludedFiles();
    }

    private static String path(String slashed) {
        return slashed.replace('/', File.separatorChar);
    }

    @Test
    void doubleStarMatchesZeroOrMoreSegments() {
        assertThat(files(Collections.singletonList("**/*.java"), null))
                .containsExactlyInAnyOrder(
                        "Root.java",
                        path("a/A.java"),
                        path("a/b/B.java"),
                        path("c/C.java"),
                        path("c/d/D.java"),
                        path("x~/X.java"));
        assertThat(files(Collections.singletonList("a/**/B.java"), null)).containsExactly(path("a/b/B.java"));
        assertThat(files(Collections.singletonList("*/?.java"), null))
                .containsExactlyInAnyOrder(path("a/A.java"), path("c/C.java"), path("x~/X.java"));
    }

    @Test
    void trailingSeparatorMeansEverythingBelow() {
        assertThat(files(Collections.singletonList("c/"), null))
                .containsExactlyInAnyOrder(path("c/C.java"), path("c/d/D.java"));
        assertThat(files(Collections.singletonList("c\\"), null))
                .containsExactlyInAnyOrder(path("c/C.java"), path("c/d/D.java"));
    }

    @Test
    void excludesWinOverIncludes() {
        assertThat(files(null, Arrays.asList("**/b/**", " **/*.txt ", "**/CVS/**", "**/*~/**")))
                .containsExactlyInAnyOrder("Root.java", path("a/A.java"), path("c/C.java"), path("c/d/D.java"));
    }

    @Test
    void excludedDirectoryStillHoldsFilesThatTheExcludesDoNotMatch() {
        assertThat(files(Collections.singletonList("**/*.java"), AntPatternScanner.DEFAULT_EXCLUDES))
                .contains(path("x~/X.java"));
    }

    @Test
    void leadingSeparatorDoesNotReachBelowDirectoriesOnUnix() {
        assertThat(files(Collections.singletonList("/c/**"), null))
                .containsExactlyInAnyOrder(path("c/C.java"), path("c/d/D.java"));
        List<String> found = files(Collections.singletonList("/c/*.java"), null);
        if (File.separatorChar == '/') {
            assertThat(found).isEmpty();
        } else {
            assertThat(found).containsExactly(path("c/C.java"));
        }
    }

    @Test
    void regexAndAntWrappers() {
        assertThat(files(Collections.singletonList("%regex[c.*D\\.java]"), null))
                .containsExactly(path("c/d/D.java"));
        assertThat(files(Collections.singletonList("%ant[c/*.java]"), null)).containsExactly(path("c/C.java"));
    }

    @Test
    void directoriesIncludeTheBasedirAsEmptyName() {
        List<String> directories =
                new AntPatternScanner(null, null).scan(basedir).getIncludedDirectories();
        assertThat(directories).containsExactlyInAnyOrder("", "a", path("a/b"), path("a/CVS"), "c", path("c/d"), "x~");
        assertThat(new AntPatternScanner(Collections.singletonList("**/d"), null)
                        .scan(basedir)
                        .getIncludedDirectories())
                .containsExactly(path("c/d"));
    }

    @Test
    void splitDropsEmptyEntries() {
        assertThat(AntPatternScanner.split("a,,b,")).containsExactly("a", "b");
        assertThat(AntPatternScanner.split(null)).isNull();
    }

    @Test
    void missingBasedirIsRejected() {
        Path missing = basedir.resolve("missing");
        assertThatThrownBy(() -> new AntPatternScanner(null, null).scan(missing))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not exist");
    }

    @Test
    void invalidRegexFailsOnlyWhenItIsEvaluated() {
        assertThat(files(Arrays.asList("**", "%regex[(]"), null)).hasSize(8);
        assertThat(files(Collections.singletonList("**/*.kt"), Collections.singletonList("%regex[(]")))
                .isEmpty();
        assertThatThrownBy(() -> files(Collections.singletonList("%regex[(]"), null))
                .isInstanceOf(PatternSyntaxException.class);
    }

    @Test
    void nullIncludesMeanEverythingAndNullElementsAreIgnored() {
        assertThat(files(null, null)).hasSize(8);
        assertThat(files(Collections.emptyList(), null)).isEmpty();
        assertThat(files(Arrays.asList(null, "c/*.java"), Arrays.asList(null, "a/**")))
                .containsExactly(path("c/C.java"));
    }

    @Test
    void questionMarkMatchesOneUtf16Char() throws IOException {
        Files.createFile(basedir.resolve("\uD83D\uDE00.java"));
        assertThat(files(Collections.singletonList("?.java"), null)).isEmpty();
        assertThat(files(Collections.singletonList("??.java"), null)).containsExactly("\uD83D\uDE00.java");
        assertThat(files(Collections.singletonList("*.java"), null))
                .containsExactlyInAnyOrder("Root.java", "\uD83D\uDE00.java");
    }

    @Test
    void consecutiveDoubleStarsMatchLikeOne() {
        assertThat(files(Collections.singletonList("**/**/B.java"), null)).containsExactly(path("a/b/B.java"));
        assertThat(files(Collections.singletonList("a/**/**/b/**"), null))
                .containsExactlyInAnyOrder(path("a/b/B.java"), path("a/b/notes.txt"));
    }

    @Test
    void manyDoubleStarsOnADeepTreeDoNotBacktrackExponentially() throws IOException {
        Path dir = basedir.resolve("deep");
        for (int i = 0; i < 30; i++) {
            dir = dir.resolve("a");
        }
        Files.createDirectories(dir);
        Files.createFile(dir.resolve("a"));
        StringBuilder pattern = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            pattern.append("**/a/");
        }
        String include = pattern.append("**/b").toString();
        assertTimeoutPreemptively(
                Duration.ofSeconds(10),
                () -> assertThat(files(Collections.singletonList(include), null))
                        .isEmpty());
    }

    @Test
    void symbolicLinksAreFollowedAndBrokenLinksSkipped() throws IOException {
        try {
            Files.createSymbolicLink(basedir.resolve("link"), basedir.resolve("c"));
            Files.createSymbolicLink(basedir.resolve("broken.java"), basedir.resolve("missing"));
        } catch (IOException | UnsupportedOperationException e) {
            Assumptions.abort("symbolic links are not supported here: " + e);
        }
        assertThat(files(Collections.singletonList("**/*.java"), null))
                .contains(path("link/C.java"), path("link/d/D.java"))
                .doesNotContain("broken.java");
    }

    @Test
    void defaultExcludesSkipScmAndEditorFiles() throws IOException {
        for (String file : Arrays.asList(".git/config", ".svn/entries", "a/.DS_Store", "a/A.java~", "a/#A.java#")) {
            Path path = basedir.resolve(file);
            Files.createDirectories(path.getParent());
            Files.createFile(path);
        }
        assertThat(AntPatternScanner.DEFAULT_EXCLUDES).hasSize(37).contains("**/.git/**", "**/*~", "**/.DS_Store");
        assertThat(files(null, AntPatternScanner.DEFAULT_EXCLUDES))
                .containsExactlyInAnyOrder(
                        "Root.java",
                        path("a/A.java"),
                        path("a/b/B.java"),
                        path("a/b/notes.txt"),
                        path("c/C.java"),
                        path("c/d/D.java"),
                        path("x~/X.java"));
    }
}
