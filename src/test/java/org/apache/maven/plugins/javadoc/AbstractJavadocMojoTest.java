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
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpServer;
import org.apache.maven.artifact.handler.ArtifactHandler;
import org.apache.maven.artifact.handler.manager.ArtifactHandlerManager;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.Dependency;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.plugins.javadoc.options.OfflineLink;
import org.apache.maven.project.MavenProject;
import org.apache.maven.reporting.MavenReportException;
import org.eclipse.aether.DefaultRepositorySystemSession;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.RepositorySystemSession;
import org.eclipse.aether.resolution.ArtifactRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.apache.maven.api.plugin.testing.MojoExtension.setVariableValueToObject;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AbstractJavadocMojoTest {
    AbstractJavadocMojo mojo;

    @BeforeEach
    void setUp() {
        mojo = new AbstractJavadocMojo(null, null, null, null, null, null, null) {
            @Override
            public void doExecute() {}
        };
    }

    @Test
    void detectedLinkIgnoresTheFragmentOfTheProjectUrl() {
        MavenProject project = new MavenProject();

        project.setUrl("https://assertj.github.io/doc/#assertj-core");
        assertThat(AbstractJavadocMojo.getJavadocLink(project)).isEqualTo("https://assertj.github.io/doc/apidocs");

        project.setUrl("https://example.org/project/");
        assertThat(AbstractJavadocMojo.getJavadocLink(project)).isEqualTo("https://example.org/project/apidocs");
    }

    @Test
    void testMJAVADOC432DetectLinksMessages() {
        Log log = mock(Log.class);
        when(log.isErrorEnabled()).thenReturn(true);
        mojo.setLog(log);
        mojo.outputDirectory = new File("target/test-classes");

        // first continues after warning, next exits with warning
        assertThat(mojo.isValidJavadocLink(new File("pom.xml").getPath(), true)).isFalse();
        assertThat(mojo.isValidJavadocLink("file://%%", true)).isFalse();
        assertThat(mojo.isValidJavadocLink(new File("pom.xml").toURI().toString(), true))
                .isFalse();
        verify(log, times(4)).warn(anyString());
        verify(log, never()).error(anyString());

        // first continues after error, next exits with error
        assertThat(mojo.isValidJavadocLink(new File("pom.xml").getPath(), false))
                .isFalse();
        assertThat(mojo.isValidJavadocLink("file://%%", false)).isFalse();
        assertThat(mojo.isValidJavadocLink(new File("pom.xml").toURI().toString(), false))
                .isFalse();
        verify(log, times(4)).error(anyString());
        verify(log, times(4)).warn(anyString()); // no extra warnings
    }

    @Test
    void testMJAVADOC527DetectLinksRecursion() {
        Log log = mock(Log.class);
        when(log.isErrorEnabled()).thenReturn(true);
        mojo.setLog(log);
        mojo.outputDirectory = new File("target/test-classes");
        mojo.destDir = "apidocs";

        assertThat(mojo.isValidJavadocLink("http://javamail.java.net/mailapi/apidocs", false))
                .isFalse();
        assertThat(mojo.isValidJavadocLink("http://commons.apache.org/proper/commons-lang/apidocs", false))
                .isTrue();
    }

    @Test
    void linksAreCheckedOncePerBuild() throws Exception {
        try (LinkServer server = new LinkServer()) {
            Log log = useSessionAndLog();

            server.status = 200;
            assertThat(mojo.isValidJavadocLink(server.url("/valid"), true)).isTrue();
            assertThat(mojo.isValidJavadocLink(server.url("/valid"), true)).isTrue();
            assertThat(server.requests).containsExactly("/valid/element-list");

            server.requests.clear();
            server.status = 404;
            assertThat(mojo.isValidJavadocLink(server.url("/missing"), true)).isFalse();
            assertThat(mojo.isValidJavadocLink(server.url("/missing"), true)).isFalse();
            assertThat(server.requests).containsExactly("/missing/element-list", "/missing/package-list");
            verify(log, times(2)).warn("Error fetching link: " + server.url("/missing") + ". Ignored it.");
        }
    }

    @Test
    void linksAreCheckedAgainAfterServerError() throws Exception {
        try (LinkServer server = new LinkServer()) {
            useSessionAndLog();

            server.status = 503;
            assertThat(mojo.isValidJavadocLink(server.url("/api"), true)).isFalse();
            server.status = 200;
            assertThat(mojo.isValidJavadocLink(server.url("/api"), true)).isTrue();
        }
    }

    private Log useSessionAndLog() throws Exception {
        DefaultRepositorySystemSession repoSession = new DefaultRepositorySystemSession();
        setVariableValueToObject(mojo, "repoSession", repoSession);
        Log log = mock(Log.class);
        when(log.isErrorEnabled()).thenReturn(true);
        mojo.setLog(log);
        return log;
    }

    private static class LinkServer implements AutoCloseable {
        private final List<String> requests = new CopyOnWriteArrayList<>();
        private final HttpServer server;
        private volatile int status;

        LinkServer() throws IOException {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", exchange -> {
                requests.add(exchange.getRequestURI().getPath());
                exchange.sendResponseHeaders(status, -1);
                exchange.close();
            });
            server.start();
        }

        String url(String path) {
            return "http://localhost:" + server.getAddress().getPort() + path;
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    @Test
    void toRelativeStripsTheBaseDirectory() {
        File basedir = new File("/home/project").getAbsoluteFile();

        assertThat(AbstractJavadocMojo.toRelative(basedir, basedir.getPath() + "/src/site"))
                .isEqualTo("src/site");
    }

    @Test
    void toRelativeAnswersDotForTheBaseDirectoryItself() {
        File basedir = new File("/home/project").getAbsoluteFile();

        assertThat(AbstractJavadocMojo.toRelative(basedir, basedir.getPath())).isEqualTo(".");
    }

    @Test
    void toRelativeLeavesAPathOutsideTheBaseDirectoryAlone() {
        File basedir = new File("/home/project").getAbsoluteFile();
        String elsewhere = new File("/elsewhere/docs").getAbsolutePath().replace('\\', '/');

        // deliberately not a chain of ".." segments, which is what Path.relativize would give
        assertThat(AbstractJavadocMojo.toRelative(basedir, elsewhere)).isEqualTo(elsewhere);
    }

    @Test
    void toRelativeNormalisesBackslashes() {
        File basedir = new File("/home/project").getAbsoluteFile();

        assertThat(AbstractJavadocMojo.toRelative(basedir, basedir.getPath() + "\\src\\site"))
                .isEqualTo("src/site");
    }

    @Test
    void emptyReleaseFallsBackToSourceForTheApiLink(@TempDir Path optionsDir) throws Exception {
        setVariableValueToObject(mojo, "detectJavaApiLink", true);
        setVariableValueToObject(mojo, "javadocOptionsDir", optionsDir.toFile());
        // what Maven injects for a declared but blank maven.compiler.release
        setVariableValueToObject(mojo, "release", "");
        setVariableValueToObject(mojo, "source", "11");

        OfflineLink link = mojo.getDefaultJavadocApiLink();

        assertThat(link).isNotNull();
        assertThat(link.getUrl()).isEqualTo("https://docs.oracle.com/en/java/javase/11/docs/api/");
    }

    @Test
    void releaseWinsOverSourceForTheApiLink(@TempDir Path optionsDir) throws Exception {
        setVariableValueToObject(mojo, "detectJavaApiLink", true);
        setVariableValueToObject(mojo, "javadocOptionsDir", optionsDir.toFile());
        setVariableValueToObject(mojo, "release", "11");
        setVariableValueToObject(mojo, "source", "17");

        OfflineLink link = mojo.getDefaultJavadocApiLink();

        assertThat(link).isNotNull();
        assertThat(link.getUrl()).isEqualTo("https://docs.oracle.com/en/java/javase/11/docs/api/");
    }

    @Test
    void resolveDependencyIncludesCoordinatesWhenResolverRejectsMissingVersion() throws Exception {
        RepositorySystem repositorySystem = mock(RepositorySystem.class);
        RepositorySystemSession repositorySession = mock(RepositorySystemSession.class);
        ArtifactHandlerManager artifactHandlerManager = mock(ArtifactHandlerManager.class);
        when(artifactHandlerManager.getArtifactHandler(anyString())).thenReturn(mock(ArtifactHandler.class));
        IllegalArgumentException cause = new IllegalArgumentException("version can neither be null, empty nor blank");
        when(repositorySystem.resolveArtifact(eq(repositorySession), any(ArtifactRequest.class)))
                .thenThrow(cause);
        AbstractJavadocMojo failingMojo =
                new AbstractJavadocMojo(null, null, null, repositorySystem, artifactHandlerManager, null, null) {
                    @Override
                    public void doExecute() {}
                };
        setVariableValueToObject(failingMojo, "repoSession", repositorySession);
        MavenProject project = mock(MavenProject.class);
        when(project.getRemoteProjectRepositories()).thenReturn(Collections.emptyList());
        failingMojo.project = project;

        Dependency dependency = new Dependency();
        dependency.setGroupId("org.example");
        dependency.setArtifactId("missing");
        // Maven leaves the version unset when its configuration property is undefined.
        dependency.setVersion(null);

        assertThatThrownBy(() -> failingMojo.resolveDependency(dependency))
                .isInstanceOf(MavenReportException.class)
                .hasMessageContaining("org.example:missing:null")
                .hasMessageContaining("version can neither be null, empty nor blank")
                .hasCause(cause);
    }

    /**
     * MJAVADOC-649: a command-line {@code -Dmaven.javadoc.skip=...} must override a reactor project's own
     * {@code maven.javadoc.skip} property the same way it overrides the current project's own mojo execution,
     * so {@code javadoc:aggregate} doesn't treat every module as skipped when the profile sets the property
     * but the command line turns it back off.
     */
    @Test
    void mjavadoc649CommandLineSkipOverrideWinsOverReactorProjectProperty() throws Exception {
        MavenProject reactorProject = new MavenProject();
        reactorProject.getProperties().setProperty("maven.javadoc.skip", "true");

        MavenSession session = mock(MavenSession.class);
        Properties userProperties = new Properties();
        userProperties.setProperty("maven.javadoc.skip", "false");
        when(session.getUserProperties()).thenReturn(userProperties);
        setVariableValueToObject(mojo, "session", session);

        assertThat(mojo.isSkippedJavadoc(reactorProject)).isFalse();
    }

    @Test
    void mjavadoc649ReactorProjectPropertyStillAppliesWithoutCommandLineOverride() throws Exception {
        MavenProject reactorProject = new MavenProject();
        reactorProject.getProperties().setProperty("maven.javadoc.skip", "true");

        MavenSession session = mock(MavenSession.class);
        when(session.getUserProperties()).thenReturn(new Properties());
        setVariableValueToObject(mojo, "session", session);

        assertThat(mojo.isSkippedJavadoc(reactorProject)).isTrue();
    }
}
