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
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
}
