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
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;

import org.apache.maven.api.plugin.testing.Basedir;
import org.apache.maven.api.plugin.testing.InjectMojo;
import org.apache.maven.api.plugin.testing.MojoTest;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DefaultArtifact;
import org.apache.maven.artifact.handler.DefaultArtifactHandler;
import org.apache.maven.plugins.javadoc.options.OfflineLink;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.apache.maven.api.plugin.testing.MojoExtension.getBasedir;
import static org.apache.maven.api.plugin.testing.MojoExtension.setVariableValueToObject;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * @author <a href="mailto:vincent.siveton@gmail.com">Vincent Siveton</a>
 */
@MojoTest
public class TestJavadocReportTest {
    @TempDir
    private Path reports;

    /**
     * Test the test-javadoc configuration for the plugin
     *
     * @throws Exception if any
     */
    @Test
    @InjectMojo(goal = "test-javadoc", pom = "test-javadoc-test-plugin-config.xml")
    @Basedir("/unit/test-javadoc-test")
    public void testTestJavadoc(TestJavadocReport mojo) throws Exception {

        Artifact testArtifact = new DefaultArtifact(
                "groupId", "artifactId", "1.2.3", "test", "jar", null, new DefaultArtifactHandler("jar"));
        testArtifact.setFile(new File("test/test-dependency-1.2.3.jar"));

        mojo.getProject().setArtifacts(Collections.singleton(testArtifact));

        mojo.execute();

        Path generatedFile = Paths.get(getBasedir()).resolve("target/site/testapidocs/maven/AppTest.html");
        assertThat(generatedFile).exists();

        // -classpath
        // '/Users/slawomir.jaranowski/repos/apache/maven-javadoc-plugin/target/test/unit/test-javadoc-test/target/classes:/Users/slawomir.jaranowski/repos/apache/maven-javadoc-plugin/target/test/unit/test-javadoc-test/target/test-classes:/Users/slawomir.jaranowski/repos/apache/maven-javadoc-plugin/src/test/resources/unit/test-javadoc-test/junit/junit/3.8.1/junit-3.8.1.jar'

        Path options = Paths.get(getBasedir()).resolve("target/site/testapidocs/options");
        assertThat(options).content().contains("test-dependency-1.2.3.jar");
    }

    @Test
    @InjectMojo(goal = "test-javadoc", pom = "test-javadoc-test-plugin-config.xml")
    @Basedir("/unit/test-javadoc-test")
    void offlineLinkToMainJavadocReplacesAutomaticLink(TestJavadocReport mojo) throws Exception {
        Path apidocs = createJavadoc("apidocs", "main");

        executeWithOfflineLink(mojo, apidocs.toString());

        assertThat(mojo.links).isEmpty();
        assertThat(options()).content().contains("-linkoffline", "'https://example.org/main'");
    }

    @Test
    @InjectMojo(goal = "test-javadoc", pom = "test-javadoc-test-plugin-config.xml")
    @Basedir("/unit/test-javadoc-test")
    void relativeOfflineLinkToMainJavadocReplacesAutomaticLink(TestJavadocReport mojo) throws Exception {
        createJavadoc("apidocs", "main");

        executeWithOfflineLink(mojo, "../apidocs");

        assertThat(mojo.links).isEmpty();
        assertThat(options()).content().contains("-linkoffline", "'https://example.org/main'");
    }

    @Test
    @InjectMojo(goal = "test-javadoc", pom = "test-javadoc-test-plugin-config.xml")
    @Basedir("/unit/test-javadoc-test")
    void fileUrlOfflineLinkToMainJavadocReplacesAutomaticLink(TestJavadocReport mojo) throws Exception {
        reports = Files.createDirectory(reports.resolve("with space"));
        String location = createJavadoc("apidocs", "main").toUri().toString();
        assertThat(location).startsWith("file:").contains("with%20space");

        executeWithOfflineLink(mojo, location);

        assertThat(mojo.links).isEmpty();
        assertThat(options()).content().contains("-linkoffline", "'https://example.org/main'");
    }

    @Test
    @InjectMojo(goal = "test-javadoc", pom = "test-javadoc-test-plugin-config.xml")
    @Basedir("/unit/test-javadoc-test")
    void fileUrlOfflineLinkWithRelativeUrlKeepsAutomaticLink(TestJavadocReport mojo) throws Exception {
        String location = createJavadoc("apidocs", "main").toUri().toString();

        executeWithOfflineLink(mojo, "../apidocs", location);

        assertThat(mojo.links).containsExactly("../apidocs");
    }

    @Test
    @InjectMojo(goal = "test-javadoc", pom = "test-javadoc-test-plugin-config.xml")
    @Basedir("/unit/test-javadoc-test")
    void malformedFileUrlOfflineLinkKeepsAutomaticLink(TestJavadocReport mojo) throws Exception {
        createJavadoc("apidocs", "main");

        executeWithOfflineLink(mojo, "file:///%zz/apidocs");

        assertThat(mojo.links).containsExactly("../apidocs");
        assertThat(options()).content().doesNotContain("https://example.org/main");
    }

    @Test
    @InjectMojo(goal = "test-javadoc", pom = "test-javadoc-test-plugin-config.xml")
    @Basedir("/unit/test-javadoc-test")
    void offlineLinkToOtherJavadocKeepsAutomaticLink(TestJavadocReport mojo) throws Exception {
        createJavadoc("apidocs", "main");
        Path other = createJavadoc("other", "main");

        executeWithOfflineLink(mojo, other.toString());

        assertThat(mojo.links).containsExactly("../apidocs");
        assertThat(options()).content().contains("-linkoffline", "'https://example.org/main'");
    }

    @Test
    @InjectMojo(goal = "test-javadoc", pom = "test-javadoc-test-plugin-config.xml")
    @Basedir("/unit/test-javadoc-test")
    void invalidOfflineLinkKeepsAutomaticLink(TestJavadocReport mojo) throws Exception {
        Path apidocs = createJavadoc("apidocs", "not a package");
        setVariableValueToObject(mojo, "validateLinks", true);

        executeWithOfflineLink(mojo, apidocs.toString());

        assertThat(mojo.links).containsExactly("../apidocs");
        assertThat(options()).content().doesNotContain("https://example.org/main");
    }

    @Test
    @InjectMojo(goal = "test-javadoc", pom = "test-javadoc-test-plugin-config.xml")
    @Basedir("/unit/test-javadoc-test")
    void configuredLinkToMainJavadocIsKept(TestJavadocReport mojo) throws Exception {
        Path apidocs = createJavadoc("apidocs", "main");
        mojo.links = new ArrayList<>(Collections.singletonList("../apidocs"));

        executeWithOfflineLink(mojo, apidocs.toString());

        assertThat(mojo.links).containsExactly("../apidocs");
    }

    private Path createJavadoc(String directory, String elementList) throws Exception {
        Path javadoc = Files.createDirectory(reports.resolve(directory));
        Files.write(javadoc.resolve("element-list"), Collections.singletonList(elementList));
        Files.write(javadoc.resolve("package-list"), Collections.singletonList(elementList));
        return javadoc;
    }

    private void executeWithOfflineLink(TestJavadocReport mojo, String location) throws Exception {
        executeWithOfflineLink(mojo, "https://example.org/main", location);
    }

    private void executeWithOfflineLink(TestJavadocReport mojo, String url, String location) throws Exception {
        OfflineLink offlineLink = new OfflineLink();
        offlineLink.setUrl(url);
        offlineLink.setLocation(location);
        setVariableValueToObject(mojo, "offlineLinks", new OfflineLink[] {offlineLink});
        mojo.setReportOutputDirectory(reports.toFile());

        mojo.execute();
    }

    private Path options() {
        return reports.resolve("testapidocs/options");
    }
}
