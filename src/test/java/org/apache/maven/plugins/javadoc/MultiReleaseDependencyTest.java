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

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import org.apache.maven.api.plugin.testing.Basedir;
import org.apache.maven.api.plugin.testing.InjectMojo;
import org.apache.maven.api.plugin.testing.MojoTest;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DefaultArtifact;
import org.apache.maven.artifact.handler.DefaultArtifactHandler;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.languages.java.version.JavaVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.apache.maven.api.plugin.testing.MojoExtension.getBasedir;
import static org.apache.maven.api.plugin.testing.MojoExtension.getVariableValueFromObject;
import static org.apache.maven.api.plugin.testing.MojoExtension.setVariableValueToObject;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@MojoTest
class MultiReleaseDependencyTest {

    @TempDir
    private Path temp;

    @InjectMojo(goal = "javadoc", pom = "multirelease-dependency-plugin-config.xml")
    @Basedir("/unit/multirelease-dependency")
    @Test
    void descriptorNewerThanReleaseIsIgnored(JavadocReport mojo) throws Exception {
        int runtime = JavaVersion.JAVA_SPECIFICATION_VERSION.getMajorVersion();
        assumeTrue(runtime >= 17, "needs a descriptor newer than release 11 that the running JDK can read");

        DefaultArtifactHandler handler = new DefaultArtifactHandler("jar");
        handler.setAddedToClasspath(true);
        Artifact dependency = new DefaultArtifact("test", "dep", "1.0", "compile", "jar", null, handler);
        dependency.setFile(createJar(runtime).toFile());

        MavenProject project = (MavenProject) getVariableValueFromObject(mojo, "project");
        project.setArtifact(new DefaultArtifact("test", "app", "1.0", null, "jar", null, handler));
        project.setArtifacts(Collections.singleton(dependency));
        project.setDependencyArtifacts(Collections.singleton(dependency));
        setVariableValueToObject(mojo, "reactorProjects", Collections.singletonList(project));

        mojo.execute();

        assertThat(new File(getBasedir(), "target/site/apidocs/app/app/App.html"))
                .exists();
    }

    @InjectMojo(goal = "javadoc", pom = "multirelease-dependency-plugin-config.xml")
    @Basedir("/unit/multirelease-dependency")
    @Test
    void targetReleaseIsReadableWhenTheJdkOfANewerJavadocIsUnknown(JavadocReport mojo) throws Exception {
        setVariableValueToObject(mojo, "release", null);
        setVariableValueToObject(mojo, "source", null);
        setVariableValueToObject(mojo, "javadocRuntimeVersion", JavaVersion.parse("99"));
        setVariableValueToObject(
                mojo, "javadocToolExecutable", temp.resolve("scripts/javadoc").toFile());

        Method getTargetRelease = AbstractJavadocMojo.class.getDeclaredMethod("getTargetRelease");
        getTargetRelease.setAccessible(true);

        assertEquals(
                JavaVersion.JAVA_SPECIFICATION_VERSION.getMajorVersion(),
                ((JavaVersion) getTargetRelease.invoke(mojo)).getMajorVersion());
    }

    /** A multi-release {@code dep.jar} with its only module descriptor under {@code META-INF/versions/<version>}. */
    private Path createJar(int version) throws IOException {
        Path dep = write("src/dep/Dep.java", "package dep; public class Dep {}");
        Path moduleInfo = write("src/module-info.java", "module real.name { exports dep; }");
        Path classes = temp.resolve("classes");
        compile("-d", classes.toString(), "--release", "8", dep.toString());
        Path descriptor = temp.resolve("descriptor");
        compile(
                "-d",
                descriptor.toString(),
                "--release",
                String.valueOf(version),
                "--patch-module",
                "real.name=" + classes,
                moduleInfo.toString());

        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("Multi-Release", "true");
        Path jar = temp.resolve("dep.jar");
        try (OutputStream out = Files.newOutputStream(jar);
                JarOutputStream jarOut = new JarOutputStream(out, manifest)) {
            jarOut.putNextEntry(new JarEntry("dep/Dep.class"));
            Files.copy(classes.resolve("dep/Dep.class"), jarOut);
            jarOut.putNextEntry(new JarEntry("META-INF/versions/" + version + "/module-info.class"));
            Files.copy(descriptor.resolve("module-info.class"), jarOut);
        }
        return jar;
    }

    private Path write(String name, String content) throws IOException {
        Path file = temp.resolve(name);
        Files.createDirectories(file.getParent());
        return Files.write(file, content.getBytes(StandardCharsets.UTF_8));
    }

    private static void compile(String... args) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertEquals(0, compiler.run(null, null, null, args));
    }
}
