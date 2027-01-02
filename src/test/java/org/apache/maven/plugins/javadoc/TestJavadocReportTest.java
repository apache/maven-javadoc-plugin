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
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.jar.JarOutputStream;

import org.apache.maven.api.plugin.testing.Basedir;
import org.apache.maven.api.plugin.testing.InjectMojo;
import org.apache.maven.api.plugin.testing.MojoTest;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DefaultArtifact;
import org.apache.maven.artifact.handler.DefaultArtifactHandler;
import org.apache.maven.model.Dependency;
import org.apache.maven.model.Model;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.languages.java.version.JavaVersion;
import org.junit.jupiter.api.Test;

import static org.apache.maven.api.plugin.testing.MojoExtension.getBasedir;
import static org.apache.maven.api.plugin.testing.MojoExtension.setVariableValueToObject;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * @author <a href="mailto:vincent.siveton@gmail.com">Vincent Siveton</a>
 */
@MojoTest
public class TestJavadocReportTest {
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
    void testDetectedOfflineLinksKeepMainJavadocLink(TestJavadocReport mojo) throws Exception {
        Path moduleDir = Files.createDirectories(new File(getBasedir(), "dependency").toPath());
        Path mainDocs = Files.createDirectories(moduleDir.resolve("apidocs"));
        Path testDocs = Files.createDirectories(moduleDir.resolve("target/site/testapidocs"));
        Files.write(
                mainDocs.resolve("package-list"), Collections.singletonList("example.main"), StandardCharsets.UTF_8);
        Files.write(
                testDocs.resolve("package-list"), Collections.singletonList("example.tests"), StandardCharsets.UTF_8);

        Path jar = moduleDir.resolve("dependency.jar");
        try (JarOutputStream ignored = new JarOutputStream(Files.newOutputStream(jar))) {
            // A dependency file must exist for detectLinks.
        }
        Artifact artifact = new DefaultArtifact(
                "example", "dependency", "1", "compile", "jar", null, new DefaultArtifactHandler("jar"));
        artifact.setFile(jar.toFile());

        Model model = new Model();
        model.setGroupId(artifact.getGroupId());
        model.setArtifactId(artifact.getArtifactId());
        model.setVersion(artifact.getVersion());
        model.setUrl(moduleDir.toUri().toString());
        MavenProject module = new MavenProject(model);
        module.setFile(moduleDir.resolve("pom.xml").toFile());
        module.setArtifact(artifact);
        mojo.reactorProjects = Collections.singletonList(module);
        mojo.getProject().setArtifacts(Collections.singleton(artifact));
        Dependency dependency = new Dependency();
        dependency.setGroupId(artifact.getGroupId());
        dependency.setArtifactId(artifact.getArtifactId());
        dependency.setVersion(artifact.getVersion());
        dependency.setType(artifact.getType());
        dependency.setScope(artifact.getScope());
        mojo.getProject().getModel().addDependency(dependency);

        String mainUrl = moduleDir.toUri().toString() + "apidocs";
        DependencyLink mainLink = new DependencyLink();
        mainLink.setGroupId(artifact.getGroupId());
        mainLink.setArtifactId(artifact.getArtifactId());
        mainLink.setUrl(mainUrl);
        setVariableValueToObject(mojo, "dependencyLinks", Collections.singletonList(mainLink));
        setVariableValueToObject(mojo, "detectLinks", true);
        setVariableValueToObject(mojo, "detectOfflineLinks", true);

        mojo.execute();

        String onlineUrl = JavaVersion.JAVA_VERSION.isBefore("12") ? new URL(mainUrl).toString() : mainUrl;
        Path options = new File(getBasedir(), "target/site/testapidocs/options").toPath();
        String content = new String(Files.readAllBytes(options), StandardCharsets.UTF_8);
        assertThat(content)
                .contains("-link" + System.lineSeparator() + JavadocUtil.quotedPathArgument(onlineUrl))
                .contains("-linkoffline" + System.lineSeparator() + JavadocUtil.quotedPathArgument(mainUrl) + " "
                        + JavadocUtil.quotedPathArgument(
                                testDocs.toAbsolutePath().toString()));
    }
}
