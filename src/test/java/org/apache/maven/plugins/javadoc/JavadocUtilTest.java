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

import javax.net.ssl.SSLException;
import javax.tools.ToolProvider;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.testing.stubs.MavenProjectStub;
import org.apache.maven.settings.Proxy;
import org.apache.maven.settings.Settings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledForJreRange;
import org.junit.jupiter.api.condition.JRE;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.TestExecutionExceptionHandler;
import org.junit.jupiter.api.io.TempDir;

import static org.apache.maven.api.plugin.testing.MojoExtension.getBasedir;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.abort;

/**
 * @author <a href="mailto:vincent.siveton@gmail.com">Vincent Siveton</a>
 */
class JavadocUtilTest {
    /** Only reachable through a proxy, the .invalid domain never resolves. */
    private static final URL PACKAGE_LIST = url("http://javadoc.invalid/apidocs/package-list");

    private static final URL NO_PACKAGE_LIST = url("http://javadoc.invalid/apidocs/package-list2");

    @Test
    void copyResourceReadsRewrittenJar(@TempDir Path tempDir) throws Exception {
        Path jar = tempDir.resolve("resources.jar");
        File target = tempDir.resolve("stylesheet.css").toFile();
        URL url = new URL("jar:" + jar.toUri() + "!/stylesheet.css");

        writeJar(jar, "first");
        JavadocUtil.copyResource(url, target);
        assertEquals("first", new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8));

        // Rewritten in place, as a resources module rebuilt in the reactor is.
        writeJar(jar, "second, and longer than the first");
        JavadocUtil.copyResource(url, target);
        assertEquals(
                "second, and longer than the first",
                new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8));

        // Nothing keeps the jar open, so it can be deleted (fails on Windows while it is open).
        Files.delete(jar);
    }

    private static URL url(String url) {
        try {
            return new URL(url);
        } catch (MalformedURLException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static void writeJar(Path jar, String content) throws IOException {
        try (OutputStream out = Files.newOutputStream(jar);
                JarOutputStream jarOut = new JarOutputStream(out)) {
            jarOut.putNextEntry(new ZipEntry("stylesheet.css"));
            jarOut.write(content.getBytes(StandardCharsets.UTF_8));
            jarOut.closeEntry();
        }
    }

    @Test
    void testParseJavadocVersionNull() {
        try {
            JavadocUtil.extractJavadocVersion(null);
            fail("Not catch null");
        } catch (NullPointerException ex) {
            assertNotNull(ex.getMessage());
        }
    }

    @Test
    void testParseJavadocVersionEmptyString() {
        try {
            JavadocUtil.extractJavadocVersion("");
            fail("Not catch empty version");
        } catch (IllegalArgumentException ex) {
            assertNotNull(ex.getMessage());
        }
    }

    /**
     * Test the javadoc version parsing.
     */
    @Test
    void testParseJavadocVersion() {
        // Sun JDK 1.4
        String version = "java full version \"1.4.2_12-b03\"";
        assertEquals("1.4.2", JavadocUtil.extractJavadocVersion(version));

        // Sun JDK 1.5
        version = "java full version \"1.5.0_07-164\"";
        assertEquals("1.5.0", JavadocUtil.extractJavadocVersion(version));

        // IBM JDK 1.4
        version = "java full version \"J2RE 1.4.2 IBM Windows 32 build cn1420-20040626\"";
        assertEquals("1.4.2", JavadocUtil.extractJavadocVersion(version));

        // IBM JDK 1.5
        version = "javadoc version complète de \"J2RE 1.5.0 IBM Windows 32 build pwi32pdev-20070426a\"";
        assertEquals("1.5.0", JavadocUtil.extractJavadocVersion(version));

        // IBM JDK 1.5
        version =
                "J2RE 1.5.0 IBM Windows 32 build pwi32devifx-20070323 (ifix 117674: SR4 + 116644 + 114941 + 116110 + 114881)";
        assertEquals("1.5.0", JavadocUtil.extractJavadocVersion(version));

        // FreeBSD
        version = "java full version \"diablo-1.5.0-b01\"";
        assertEquals("1.5.0", JavadocUtil.extractJavadocVersion(version));

        // BEA
        version = "java full version \"1.5.0_11-b03\"";
        assertEquals("1.5.0", JavadocUtil.extractJavadocVersion(version));

        // Other tests
        version = "java full version \"1.5.0_07-164\"" + System.lineSeparator();
        assertEquals("1.5.0", JavadocUtil.extractJavadocVersion(version));

        version = System.lineSeparator() + "java full version \"1.5.0_07-164\"";
        assertEquals("1.5.0", JavadocUtil.extractJavadocVersion(version));

        version = System.lineSeparator() + "java full version \"1.5.0_07-164\"" + System.lineSeparator();
        assertEquals("1.5.0", JavadocUtil.extractJavadocVersion(version));

        version = "java full" + System.lineSeparator() + " version \"1.5.0_07-164\"";
        assertEquals("1.5.0", JavadocUtil.extractJavadocVersion(version));

        version = "java full version \"1.99.123-b01\"";
        assertEquals("1.99.123", JavadocUtil.extractJavadocVersion(version));

        version = "java full version \"1.5.0.07-164\"";
        assertEquals("1.5.0", JavadocUtil.extractJavadocVersion(version));

        version = "java full version \"1.4\"";
        assertEquals("1.4", JavadocUtil.extractJavadocVersion(version));

        version = "SCO-UNIX-J2SE-1.5.0_09*FCS-UW714-OSR6*_20061114";
        assertEquals("1.5.0", JavadocUtil.extractJavadocVersion(version));

        // Java 9 EA
        version = "java full version \"9-ea+113\"";
        assertEquals("9", JavadocUtil.extractJavadocVersion(version));

        // Java 9 EA Jigsaw
        version = "java full version \"9-ea+113-2016-04-14-161743.javare.4852.nc\"";
        assertEquals("9", JavadocUtil.extractJavadocVersion(version));

        version = "java version \"9-ea\"";
        assertEquals("9", JavadocUtil.extractJavadocVersion(version));

        // JEP 223 example for future versions
        version = "java full version \"9+100\"";
        assertEquals("9", JavadocUtil.extractJavadocVersion(version));

        version = "java full version \"9.0.1+20\"";
        assertEquals("9.0.1", JavadocUtil.extractJavadocVersion(version));

        version = "java full version \"10+100\"";
        assertEquals("10", JavadocUtil.extractJavadocVersion(version));

        version = "java full version \"10.0.1+20\"";
        assertEquals("10.0.1", JavadocUtil.extractJavadocVersion(version));
    }

    @Test
    void testParseJavadocMemoryNull() {
        try {
            JavadocUtil.parseJavadocMemory(null);
            fail("Not catch null");
        } catch (NullPointerException ex) {
            assertNotNull(ex.getMessage());
        }
    }

    @Test
    void testParseJavadocMemoryEmpty() {
        try {
            JavadocUtil.parseJavadocMemory("");
            fail("Not catch null");
        } catch (IllegalArgumentException ex) {
            assertNotNull(ex.getMessage());
        }
    }

    /**
     * Method to test the javadoc memory parsing.
     */
    @Test
    void testParseJavadocMemory() {
        String memory = "128";
        assertEquals("128m", JavadocUtil.parseJavadocMemory(memory));

        memory = "128k";
        assertEquals("128k", JavadocUtil.parseJavadocMemory(memory));
        memory = "128kb";
        assertEquals("128k", JavadocUtil.parseJavadocMemory(memory));

        memory = "128m";
        assertEquals("128m", JavadocUtil.parseJavadocMemory(memory));
        memory = "128mb";
        assertEquals("128m", JavadocUtil.parseJavadocMemory(memory));

        memory = "1g";
        assertEquals("1024m", JavadocUtil.parseJavadocMemory(memory));
        memory = "1gb";
        assertEquals("1024m", JavadocUtil.parseJavadocMemory(memory));

        memory = "1t";
        assertEquals("1048576m", JavadocUtil.parseJavadocMemory(memory));
        memory = "1tb";
        assertEquals("1048576m", JavadocUtil.parseJavadocMemory(memory));

        memory = System.lineSeparator() + "128m";
        assertEquals("128m", JavadocUtil.parseJavadocMemory(memory));
        memory = System.lineSeparator() + "128m" + System.lineSeparator();
        assertEquals("128m", JavadocUtil.parseJavadocMemory(memory));

        memory = "     128m";
        assertEquals("128m", JavadocUtil.parseJavadocMemory(memory));
        memory = "     128m     ";
        assertEquals("128m", JavadocUtil.parseJavadocMemory(memory));

        memory = "1m28m";
        try {
            JavadocUtil.parseJavadocMemory(memory);
            fail("Not catch wrong pattern");
        } catch (IllegalArgumentException e) {
            assertNotNull(e.getMessage());
        }
        memory = "ABC128m";
        try {
            JavadocUtil.parseJavadocMemory(memory);
            fail("Not catch wrong pattern");
        } catch (IllegalArgumentException e) {
            assertNotNull(e.getMessage());
        }
    }

    /**
     * Method to test the validate encoding parsing.
     */
    @Test
    void testValidateEncoding() {
        assertFalse(JavadocUtil.validateEncoding(null), "Not catch null");
        assertTrue(JavadocUtil.validateEncoding("UTF-8"), "UTF-8 not supported on this platform");
        assertTrue(JavadocUtil.validateEncoding("ISO-8859-1"), "ISO-8859-1 not supported on this platform");
        assertFalse(JavadocUtil.validateEncoding("latin"), "latin is supported on this platform???");
        assertFalse(JavadocUtil.validateEncoding("WRONG"), "WRONG is supported on this platform???");
    }

    /**
     * Method to test isValidPackageList()
     *
     * @throws Exception if any
     */
    @Test
    @ExtendWith(AbortWhenRemoteUnreachable.class)
    void testIsValidPackageList() throws Exception {
        Settings settings = null;

        URL url = null;
        URL wrongUrl;
        try {
            JavadocUtil.isValidPackageList(url, settings, false);
            fail();
        } catch (IllegalArgumentException e) {
            assertNotNull(e.getMessage());
        }

        url = new File(getBasedir(), "/pom.xml").toURI().toURL();
        assertTrue(JavadocUtil.isValidPackageList(url, settings, false));

        try {
            assertFalse(JavadocUtil.isValidPackageList(url, settings, true));
        } catch (IOException e) {
            assertNotNull(e.getMessage());
        }

        url = this.getClass()
                .getResource("/JavadocUtilTest-package-list.txt")
                .toURI()
                .toURL();
        assertTrue(JavadocUtil.isValidPackageList(url, settings, true));
        assertTrue(JavadocUtil.isValidPackageList(url, settings, true, 0));

        try {
            JavadocUtil.isValidPackageList(url, settings, true, -1);
            fail();
        } catch (IllegalArgumentException e) {
            assertNotNull(e.getMessage());
        }

        url = new URL("http://maven.apache.org/plugins-archives/maven-javadoc-plugin-3.5.0/apidocs/package-list");
        assertTrue(JavadocUtil.isValidPackageList(url, settings, true));

        wrongUrl = new URL("http://maven.apache.org/plugins/maven-javadoc-plugin/apidocs/package-list2");
        try {
            JavadocUtil.isValidPackageList(wrongUrl, settings, false);
            fail();
        } catch (IOException e) {
            assertNotNull(e.getMessage());
        }
    }

    @Test
    void isValidPackageListUsesProxy() throws Exception {
        try (ProxyServer proxyServer = new ProxyServer()) {
            Settings settings = settingsFor(proxyServer);

            assertTrue(JavadocUtil.isValidPackageList(PACKAGE_LIST, settings, true));
            assertThrows(
                    FileNotFoundException.class,
                    () -> JavadocUtil.isValidPackageList(NO_PACKAGE_LIST, settings, false));
            assertEquals(2, proxyServer.getRequestCount());
        }
    }

    @Test
    void isValidPackageListFailsWithoutProxyCredentials() throws Exception {
        try (ProxyServer proxyServer = new ProxyServer("foo:bar", 0)) {
            Settings settings = settingsFor(proxyServer);

            assertThatThrownBy(() -> JavadocUtil.isValidPackageList(PACKAGE_LIST, settings, false))
                    .isInstanceOf(FileNotFoundException.class)
                    .hasMessageContaining("407");
        }
    }

    @Test
    void isValidPackageListAuthenticatesToProxy() throws Exception {
        try (ProxyServer proxyServer = new ProxyServer("foo:bar", 0)) {
            Settings settings = settingsFor(proxyServer);
            settings.getProxies().get(0).setUsername("foo");
            settings.getProxies().get(0).setPassword("bar");

            assertTrue(JavadocUtil.isValidPackageList(PACKAGE_LIST, settings, true));
            assertThrows(
                    FileNotFoundException.class,
                    () -> JavadocUtil.isValidPackageList(NO_PACKAGE_LIST, settings, false));
        }
    }

    @Test
    void isValidPackageListTimesOut() throws Exception {
        try (ProxyServer proxyServer = new ProxyServer(null, 3000)) { // more than JavadocUtil.DEFAULT_TIMEOUT
            Settings settings = settingsFor(proxyServer);

            assertThrows(
                    SocketTimeoutException.class, () -> JavadocUtil.isValidPackageList(PACKAGE_LIST, settings, true));
        }
    }

    @Test
    void isValidPackageListHonorsNonProxyHosts() throws Exception {
        HttpServer server = startServer(exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        try (ProxyServer proxyServer = new ProxyServer()) {
            Settings settings = settingsFor(proxyServer);
            settings.getProxies().get(0).setNonProxyHosts("localhost");

            assertTrue(JavadocUtil.isValidPackageList(new URL(urlOf(server), "/package-list"), settings, false));
            assertEquals(0, proxyServer.getRequestCount());
        } finally {
            server.stop(0);
        }
    }

    private static Settings settingsFor(ProxyServer proxyServer) {
        Proxy proxy = new Proxy();
        proxy.setActive(true);
        proxy.setHost(proxyServer.getHostName());
        proxy.setPort(proxyServer.getPort());
        proxy.setProtocol("http");
        Settings settings = new Settings();
        settings.addProxy(proxy);
        return settings;
    }

    private static HttpServer startServer(HttpHandler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", handler);
        server.start();
        return server;
    }

    private static URL urlOf(HttpServer server) throws IOException {
        return new URL("http", "localhost", server.getAddress().getPort(), "");
    }

    @Test
    void testIsValidPackageListRetriesAfterSocketTimeout() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        CountDownLatch firstTwoRequestsStarted = new CountDownLatch(2);
        CountDownLatch releaseFirstTwoRequests = new CountDownLatch(1);
        ExecutorService validationExecutor = Executors.newSingleThreadExecutor();
        ExecutorService serverExecutor = Executors.newFixedThreadPool(3);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(serverExecutor);
        server.createContext("/package-list", exchange -> {
            if (requests.incrementAndGet() <= 2) {
                firstTwoRequestsStarted.countDown();
                try {
                    releaseFirstTwoRequests.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    exchange.close();
                }
                return;
            }

            byte[] content = "org.example\n".getBytes(StandardCharsets.US_ASCII);
            exchange.getResponseHeaders().set("Content-Type", "text/plain");
            exchange.sendResponseHeaders(200, content.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(content);
            }
        });
        server.start();
        URL url = new URL(urlOf(server), "/package-list");
        try {
            Future<Boolean> validation =
                    validationExecutor.submit(() -> JavadocUtil.isValidPackageList(url, null, true, 2));

            assertTrue(
                    firstTwoRequestsStarted.await(5, TimeUnit.SECONDS), "timed-out requests did not reach the server");
            boolean valid;
            try {
                valid = validation.get(10, TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                throw new AssertionError(
                        "package-list validation did not recover after two socket timeouts: " + e.getCause());
            }
            assertTrue(valid);
            assertEquals(3, requests.get(), "two retries should follow the first socket timeout");
        } finally {
            releaseFirstTwoRequests.countDown();
            server.stop(0);
            serverExecutor.shutdownNow();
            validationExecutor.shutdownNow();
        }
    }

    @Test
    void testGetRedirectUrlNotHttp() throws Exception {
        URL url = new URI("ftp://some.where").toURL();
        assertEquals(
                url.toString(), JavadocUtil.getRedirectUrl(url, new Settings()).toString());

        url = new URI("file://some/where").toURL();
        assertEquals(
                url.toString(), JavadocUtil.getRedirectUrl(url, new Settings()).toString());
    }

    /**
     * Tests a redirect from localhost:port1 to localhost:port2
     */
    @Test
    void testGetRedirectUrl() throws Exception {
        HttpServer target = startServer(JavadocUtilTest::sendHelloWorld);
        HttpServer server = startServer(exchange -> {
            exchange.getResponseHeaders().add("Location", urlOf(target) + "/");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        try {
            URL redirectUrl = JavadocUtil.getRedirectUrl(urlOf(server), new Settings());

            assertThat(redirectUrl.toString()).startsWith(urlOf(target).toString());
        } finally {
            server.stop(0);
            target.stop(0);
        }
    }

    /**
     * Tests that getRedirectUrl returns the same URL when there are no redirects.
     */
    @Test
    void testGetRedirectUrlWithNoRedirects() throws Exception {
        HttpServer server = startServer(JavadocUtilTest::sendHelloWorld);
        try {
            URL url = urlOf(server);

            assertEquals(
                    url.toURI(), JavadocUtil.getRedirectUrl(url, new Settings()).toURI());
        } finally {
            server.stop(0);
        }
    }

    /**
     * Tests that getRedirectUrl adds an Accept header in HTTP requests. Necessary because some sites like Cloudflare
     * reject requests without an Accept header.
     */
    @Test
    void testGetRedirectUrlVerifyHeaders() throws Exception {
        HttpServer server = startServer(exchange -> {
            exchange.sendResponseHeaders(exchange.getRequestHeaders().containsKey("Accept") ? 200 : 403, -1);
            exchange.close();
        });
        try {
            JavadocUtil.getRedirectUrl(urlOf(server), new Settings());
        } finally {
            server.stop(0);
        }
    }

    private static void sendHelloWorld(HttpExchange exchange) throws IOException {
        byte[] content = "<html>Hello world</html>".getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, content.length);
        exchange.getResponseBody().write(content);
        exchange.close();
    }

    /**
     * Method to test copyJavadocResources()
     *
     * @throws Exception if any
     */
    @Test
    void testCopyJavadocResources() throws Exception {
        File input = new File(getBasedir(), "src/test/resources/unit/docfiles-test/docfiles/");
        assertThat(input).exists();

        File output = new File(getBasedir(), "target/test/unit/docfiles-test/target/output");
        if (output.exists()) {
            deleteRecursively(output);
        }
        assertTrue(output.mkdirs());

        JavadocUtil.copyJavadocResources(output, input, null);

        assertThat(filesUnder(output))
                .containsExactlyInAnyOrder(
                        Paths.get("test", "doc-files", "excluded-dir1", "sample-excluded1.gif")
                                .toFile(),
                        Paths.get("test", "doc-files", "excluded-dir2", "sample-excluded2.gif")
                                .toFile(),
                        Paths.get("test", "doc-files", "included-dir1", "sample-included1.gif")
                                .toFile(),
                        Paths.get("test", "doc-files", "included-dir2", "sample-included2.gif")
                                .toFile());

        assertThat(directoriesUnder(new File(output, "test/doc-files")))
                .containsExactlyInAnyOrder("", "excluded-dir1", "excluded-dir2", "included-dir1", "included-dir2");

        input = new File(getBasedir(), "src/test/resources/unit/docfiles-test/docfiles/");
        assertTrue(input.exists());

        output = new File(getBasedir(), "target/test/unit/docfiles-test/target/output");
        if (output.exists()) {
            deleteRecursively(output);
        }
        assertTrue(output.mkdirs());

        JavadocUtil.copyJavadocResources(output, input, "excluded-dir1:excluded-dir2");

        assertThat(filesUnder(output))
                .containsExactlyInAnyOrder(
                        Paths.get("test", "doc-files", "included-dir1", "sample-included1.gif")
                                .toFile(),
                        Paths.get("test", "doc-files", "included-dir2", "sample-included2.gif")
                                .toFile());

        assertThat(directoriesUnder(new File(output, "test/doc-files")))
                .containsExactlyInAnyOrder("", "included-dir1", "included-dir2");
    }

    @Test
    void copyJavadocResourcesSkipsVcsIgnoreFiles(@TempDir Path tempDir) throws Exception {
        Path input = tempDir.resolve("input");
        Path docFiles = Files.createDirectories(input.resolve("test/doc-files"));
        Files.write(docFiles.resolve("sample.gif"), new byte[] {1});
        Files.write(docFiles.resolve(".gitignore"), new byte[] {1});
        Files.write(docFiles.resolve(".cvsignore"), new byte[] {1});
        Path output = Files.createDirectories(tempDir.resolve("output"));

        JavadocUtil.copyJavadocResources(output.toFile(), input.toFile(), null);

        assertThat(output.resolve("test/doc-files/sample.gif")).exists();
        assertThat(output.resolve("test/doc-files/.gitignore")).doesNotExist();
        assertThat(output.resolve("test/doc-files/.cvsignore")).doesNotExist();
    }

    /**
     * Excluded doc-files subdirectories must be skipped while copying, not deleted from the output afterwards:
     * the output may already hold generated javadoc whose path matches the exclude pattern.
     *
     * @throws Exception if any
     */
    @Test
    void testCopyJavadocResourcesKeepsExistingOutput() throws Exception {
        File input = new File(getBasedir(), "src/test/resources/unit/resources-with-excludes-test/src/main/javadoc");
        assertThat(input).exists();

        File output = new File(getBasedir(), "target/test/unit/resources-with-excludes-test/target/output");
        if (output.exists()) {
            deleteRecursively(output);
        }
        // javadoc output of a previous run for the package resources.test
        File generated = new File(output, "resources/test/App.html");
        assertTrue(generated.getParentFile().mkdirs());
        assertTrue(generated.createNewFile());

        JavadocUtil.copyJavadocResources(output, input, "test");

        assertThat(generated).exists();
        assertThat(filesUnder(output))
                .containsExactlyInAnyOrder(
                        Paths.get("resources", "test", "App.html").toFile(),
                        Paths.get("resources", "test2", "doc-files", "maven-feather.png")
                                .toFile());
    }

    private static List<File> filesUnder(File dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir.toPath())) {
            return walk.filter(Files::isRegularFile)
                    .map(path -> dir.toPath().relativize(path).toFile())
                    .collect(Collectors.toList());
        }
    }

    private static List<String> directoriesUnder(File dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir.toPath())) {
            return walk.filter(Files::isDirectory)
                    .map(path -> dir.toPath().relativize(path).toString())
                    .collect(Collectors.toList());
        }
    }

    private static void deleteRecursively(File dir) throws IOException {
        List<Path> paths;
        try (Stream<Path> walk = Files.walk(dir.toPath())) {
            paths = walk.sorted(Comparator.reverseOrder()).collect(Collectors.toList());
        }
        for (Path path : paths) {
            Files.delete(path);
        }
    }

    /**
     * Method to test pruneDirs()
     */
    @Test
    void testPruneDirs() {
        List<String> list = new ArrayList<>();
        String classesDir = getBasedir() + "/target/classes";
        list.add(classesDir);
        list.add(classesDir);
        list.add(classesDir);

        Set<Path> expected = Collections.singleton(Paths.get(classesDir));

        MavenProjectStub project = new MavenProjectStub();
        project.setFile(new File(getBasedir(), "pom.xml"));

        assertEquals(expected, JavadocUtil.pruneDirs(project, list));
    }

    /**
     * Method to test prunePaths()
     *
     */
    @Test
    void testPrunePaths() {
        List<String> list = new ArrayList<>();
        String classesDir = getBasedir() + "/target/classes";
        String tagletJar = getBasedir()
                + "/target/test-classes/unit/taglet-test/artifact-taglet/org/tullmann/taglets/1.0/taglets-1.0.jar";
        list.add(classesDir);
        list.add(classesDir);
        list.add(classesDir);
        list.add(tagletJar);
        list.add(tagletJar);
        list.add(tagletJar);

        Set<Path> expectedNoJar = Collections.singleton(Paths.get(classesDir));
        Set<Path> expectedWithJar = new HashSet<>(Arrays.asList(Paths.get(classesDir), Paths.get(tagletJar)));

        MavenProjectStub project = new MavenProjectStub();
        project.setFile(new File(getBasedir(), "pom.xml"));

        assertEquals(expectedNoJar, JavadocUtil.prunePaths(project, list, false));
        assertEquals(expectedWithJar, JavadocUtil.prunePaths(project, list, true));
    }

    @Test
    void testPrunePathsResolvesRelativePaths() {
        // Regression test for MJAVADOC-812:
        // docletPath with a relative path (e.g. "target/classes") was written verbatim to the
        // javadoc options file. The javadoc tool runs from target/reports/testapidocs, so the
        // relative path resolved to the wrong location, causing the wrong class to be loaded
        // and triggering: AssertionError: ignored flag: -Xlint:-options on Java 25.
        MavenProjectStub project = new MavenProjectStub();
        project.setFile(new File(getBasedir(), "pom.xml"));

        Collection<Path> result = JavadocUtil.prunePaths(project, Collections.singletonList("target/classes"), false);

        assertFalse(result.isEmpty(), "relative docletPath should resolve to an existing directory");
        result.forEach(p -> assertTrue(p.isAbsolute(), "resolved path must be absolute, was: " + p));
    }

    /**
     * Method to test unifyPathSeparator()
     */
    @Test
    void testUnifyPathSeparator() {
        assertNull(JavadocUtil.unifyPathSeparator(null));

        final String ps = File.pathSeparator;

        // Windows
        String path1 = "C:\\maven-javadoc-plugin\\src\\main\\java";
        String path2 = "C:\\maven-javadoc-plugin\\src\\main\\javadoc";
        assertEquals(path1 + ps + path2, JavadocUtil.unifyPathSeparator(path1 + ";" + path2));
        assertEquals(path1 + ps + path2, JavadocUtil.unifyPathSeparator(path1 + ":" + path2));

        path1 = "C:/maven-javadoc-plugin/src/main/java";
        path2 = "C:/maven-javadoc-plugin/src/main/javadoc";
        assertEquals(path1 + ps + path2, JavadocUtil.unifyPathSeparator(path1 + ";" + path2));
        assertEquals(path1 + ps + path2, JavadocUtil.unifyPathSeparator(path1 + ":" + path2));
        assertEquals(
                path1 + ps + path2 + ps + path1 + ps + path2,
                JavadocUtil.unifyPathSeparator(path1 + ";" + path2 + ";" + path1 + ":" + path2));

        // Unix
        path1 = "/tmp/maven-javadoc-plugin/src/main/java";
        path2 = "/tmp/maven-javadoc-plugin/src/main/javadoc";
        assertEquals(path1 + ps + path2, JavadocUtil.unifyPathSeparator(path1 + ";" + path2));
        assertEquals(path1 + ps + path2, JavadocUtil.unifyPathSeparator(path1 + ":" + path2));
        assertEquals(
                path1 + ps + path2 + ps + path1 + ps + path2,
                JavadocUtil.unifyPathSeparator(path1 + ";" + path2 + ":" + path1 + ":" + path2));

        path1 = "/tmp/maven-javadoc-plugin/src/main/java;\n" + "/tmp/maven-javadoc-plugin/src/main/javadoc\n";
        assertEquals(
                "/tmp/maven-javadoc-plugin/src/main/java" + ps + "/tmp/maven-javadoc-plugin/src/main/javadoc",
                JavadocUtil.unifyPathSeparator(path1));
    }

    @Test
    void testGetIncludedFiles() {
        File sourceDirectory = new File("target/it").getAbsoluteFile();
        String[] fileList = new String[] {"Main.java"};
        Collection<String> excludePackages = Collections.singleton("*.it");

        List<String> includedFiles = JavadocUtil.getIncludedFiles(sourceDirectory, fileList, excludePackages);

        assertThat(includedFiles.toArray(new String[0])).isEqualTo(fileList);
    }

    @Test
    void testQuotedArgument() {

        String value = "      org.apache.uima.analysis_component:\n      org.apache.uima.analysis_engine\n";

        String arg = JavadocUtil.quotedArgument(value);
        assertEquals("'org.apache.uima.analysis_component:org.apache.uima.analysis_engine'", arg);

        value = "org.apache.uima.analysis_component:org.apache.uima.analysis_engine";

        arg = JavadocUtil.quotedArgument(value);
        assertEquals("'org.apache.uima.analysis_component:org.apache.uima.analysis_engine'", arg);
    }

    @Test
    void quotedArgumentEscapesBackslashesBeforeQuotes() {
        assertEquals("'It\\'s'", JavadocUtil.quotedArgument("It's"));
        assertEquals("'It\\\\\\'s'", JavadocUtil.quotedArgument("It\\'s"));
        assertEquals("'C:\\docs\\\\'", JavadocUtil.quotedArgument("C:\\docs\\"));
        assertEquals("'C:\\\\docs\\\\'", JavadocUtil.quotedArgument("C:\\\\docs\\\\"));
        assertEquals("'a\\\\\\'b'", JavadocUtil.quotedArgument("a\\\\'b"));
        assertEquals("'ab'", JavadocUtil.quotedArgument("a\rb"));
    }

    @Test
    void quotedPathArgumentEscapesLineBreaks() {
        assertEquals("'a\\nb\\rc'", JavadocUtil.quotedPathArgument("a\nb\rc"));
        assertEquals("'it\\'s\\nb'", JavadocUtil.quotedPathArgument("it's\nb"));
    }

    @Test
    void escapeDoubleQuotedKeepsEscapedCharacters() {
        assertEquals("a \\\"b\\\" c", JavadocUtil.escapeDoubleQuoted("a \"b\" c"));
        assertEquals("a \\\"b\\\" c", JavadocUtil.escapeDoubleQuoted("a \\\"b\\\" c"));
        assertEquals("a\\\\", JavadocUtil.escapeDoubleQuoted("a\\"));
        assertEquals("a\nb", JavadocUtil.escapeDoubleQuoted("a\nb"));
    }

    @Test
    void testToList() {
        String value = "     *.internal:org.acme.exclude1.*:\n       org.acme.exclude2\n       ";
        List<String> values = JavadocUtil.toList(value);
        assertThat(values).containsExactly("*.internal", "org.acme.exclude1.*", "org.acme.exclude2");
    }

    /**
     * MJAVADOC-624: a Java 9+ module jar used as a taglet artifact carries a module-info.class entry.
     * Loading it as a class throws NoClassDefFoundError ("module-info is not a class because access_flag
     * ACC_MODULE is set"), which must not abort taglet auto-detection for the jar's real classes.
     */
    @Test
    void getTagletClassNamesSkipsModuleInfo(@TempDir Path tempDir) throws Exception {
        Path jar = tempDir.resolve("taglet-module.jar");
        try (OutputStream out = Files.newOutputStream(jar);
                JarOutputStream jarOut = new JarOutputStream(out)) {
            jarOut.putNextEntry(new ZipEntry("module-info.class"));
            jarOut.closeEntry();
        }

        List<String> tagletClasses = JavadocUtil.getTagletClassNames(jar.toFile());

        assertTrue(tagletClasses.isEmpty());
    }

    @Test
    @EnabledForJreRange(min = JRE.JAVA_10, disabledReason = "older JDKs have com.sun.tools.doclets.Taglet")
    void getTagletClassNamesFindsTagletsWithBaseClassInAnotherJar(@TempDir Path tempDir) throws Exception {
        Path base = compileToJar(
                tempDir,
                "BaseTaglet",
                "public abstract class BaseTaglet implements jdk.javadoc.doclet.Taglet {"
                        + " public java.util.Set<Location> getAllowedLocations() { return null; }"
                        + " public boolean isInlineTag() { return false; }"
                        + " public String toString(java.util.List<? extends com.sun.source.doctree.DocTree> tags,"
                        + " javax.lang.model.element.Element element) { return null; } }");
        Path taglet = compileToJar(
                tempDir,
                "MyTaglet",
                "public class MyTaglet extends BaseTaglet { public String getName() { return \"my\"; } }");

        assertThat(JavadocUtil.getTagletClassNames(taglet.toFile(), base.toString()))
                .containsExactly("MyTaglet");
    }

    private static Path compileToJar(Path dir, String className, String source) throws IOException {
        Path sourceFile = dir.resolve(className + ".java");
        Files.write(sourceFile, source.getBytes(StandardCharsets.UTF_8));
        int exitCode = ToolProvider.getSystemJavaCompiler()
                .run(null, null, null, "-cp", dir.toString(), "-d", dir.toString(), sourceFile.toString());
        assertEquals(0, exitCode);

        Path jar = dir.resolve(className + ".jar");
        try (JarOutputStream jarOut = new JarOutputStream(Files.newOutputStream(jar))) {
            jarOut.putNextEntry(new ZipEntry(className + ".class"));
            Files.copy(dir.resolve(className + ".class"), jarOut);
            jarOut.closeEntry();
        }
        return jar;
    }

    /**
     * Turns a failure to reach maven.apache.org into a skipped test, so that a slow or blocked network
     * does not make the build red. Deliberately narrow: a refused connection is not handled, because
     * the proxy cases in this class talk to a locally started server and must keep failing loudly.
     */
    static final class AbortWhenRemoteUnreachable implements TestExecutionExceptionHandler {
        @Override
        public void handleTestExecutionException(ExtensionContext context, Throwable throwable) throws Throwable {
            for (Throwable cause = throwable; cause != null; cause = cause.getCause()) {
                if (cause instanceof SocketTimeoutException
                        || cause instanceof UnknownHostException
                        || cause instanceof SSLException) {
                    abort("Remote package-list is unreachable: " + cause);
                }
            }
            throw throwable;
        }
    }

    @Test
    void toReleaseArgumentMapsTheLegacySpelling() {
        assertEquals("8", JavadocUtil.toReleaseArgument("1.8"));
        assertEquals("5", JavadocUtil.toReleaseArgument("1.5"));
        assertEquals("8", JavadocUtil.toReleaseArgument("8"));
        assertEquals("17", JavadocUtil.toReleaseArgument("17"));
        assertEquals("1.10", JavadocUtil.toReleaseArgument("1.10"));
    }

    @Test
    void toCommandLineStringQuotesArgumentsAShellWouldSplit() {
        assertEquals("javadoc @options", JavadocUtil.toCommandLineString(Arrays.asList("javadoc", "@options")));
        assertEquals(
                "\"C:\\Program Files\\jdk\\bin\\javadoc.exe\" -J-Xmx1g",
                JavadocUtil.toCommandLineString(Arrays.asList("C:\\Program Files\\jdk\\bin\\javadoc.exe", "-J-Xmx1g")));
        assertEquals("\"a\\\"b\"", JavadocUtil.toCommandLineString(Collections.singletonList("a\"b")));
        assertEquals("\"a b\"", JavadocUtil.toCommandLineString(Collections.singletonList("\"a b\"")));
        assertEquals("it's \"'x y'\"", JavadocUtil.toCommandLineString(Arrays.asList("it's", "'x y'")));
        assertEquals(" a", JavadocUtil.toCommandLineString(Arrays.asList("", "a")));
        assertEquals(
                "\"-J-Dhttp.nonProxyHosts=a.example.com|*.example.com\"",
                JavadocUtil.toCommandLineString(
                        Collections.singletonList("-J-Dhttp.nonProxyHosts=a.example.com|*.example.com")));
    }

    @Test
    void executeReturnsExitCodeAndOutput(@TempDir Path workingDirectory) throws IOException {
        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();

        JavadocUtil.ProcessResult version = JavadocUtil.execute(Arrays.asList(java, "-version"), workingDirectory);
        assertEquals(0, version.getExitCode());
        assertThat(version.getErr()).contains("version").endsWith(System.lineSeparator());
        assertThat(version.getOut()).isEmpty();

        JavadocUtil.ProcessResult missingClass = JavadocUtil.execute(
                Arrays.asList(java, "-cp", workingDirectory.toString(), "NoSuchMainClass"), workingDirectory);
        assertEquals(1, missingClass.getExitCode());
        assertThat(missingClass.getErr()).contains("NoSuchMainClass");
    }

    @Test
    void invokeMavenRunsFailedBuildOnce(@TempDir Path tempDir) throws Exception {
        MojoExecutionException e = invokeFailingMaven(tempDir, "Scanning for projects...");

        assertThat(e).hasMessageContaining("consult the invoker log file");
        assertThat(tempDir.resolve("runs.txt")).hasContent("run");
    }

    @Test
    void invokeMavenRetriesWhenJvmDoesNotStart(@TempDir Path tempDir) throws Exception {
        MojoExecutionException e = invokeFailingMaven(tempDir, "Could not create the Java Virtual Machine.");

        assertThat(e).hasMessage(JavadocUtil.ERROR_INIT_VM);
        assertThat(tempDir.resolve("runs.txt")).hasContent("run\nrun");
    }

    /**
     * Invokes a Maven that adds a line to {@code runs.txt} in the project directory, prints the message and fails.
     */
    private static MojoExecutionException invokeFailingMaven(Path tempDir, String message) throws IOException {
        Path bin = Files.createDirectories(tempDir.resolve("maven/bin"));
        Path mvn = bin.resolve("mvn");
        Files.write(mvn, Arrays.asList("#!/bin/sh", "echo run >> runs.txt", "echo '" + message + "'", "exit 1"));
        assertTrue(mvn.toFile().setExecutable(true));
        Files.write(
                bin.resolve("mvn.cmd"),
                Arrays.asList("@echo off", "echo run>> runs.txt", "echo " + message, "exit /b 1"));
        Path pom = Files.createFile(tempDir.resolve("pom.xml"));

        String mavenHome = System.getProperty("maven.home");
        System.setProperty("maven.home", tempDir.resolve("maven").toString());
        try {
            return assertThrows(
                    MojoExecutionException.class,
                    () -> JavadocUtil.invokeMaven(
                            null,
                            tempDir.toFile(),
                            pom.toFile(),
                            Collections.singletonList("javadoc:javadoc"),
                            null,
                            tempDir.resolve("invoker.txt").toFile(),
                            null,
                            null,
                            null,
                            null));
        } finally {
            if (mavenHome == null) {
                System.clearProperty("maven.home");
            } else {
                System.setProperty("maven.home", mavenHome);
            }
        }
    }

    @Test
    void isValidPackageListClosesConnectionOnHttpError() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            CompletableFuture<Boolean> closedByClient = CompletableFuture.supplyAsync(() -> {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(5000);
                    BufferedReader request = new BufferedReader(
                            new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                    while (!request.readLine().isEmpty()) {
                        // skip the request headers
                    }
                    socket.getOutputStream()
                            .write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n"
                                    .getBytes(StandardCharsets.US_ASCII));
                    // the connection is kept alive until the client closes it
                    return request.read() == -1;
                } catch (SocketTimeoutException e) {
                    return false;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });

            URL url = new URL("http", server.getInetAddress().getHostAddress(), server.getLocalPort(), "/package-list");
            assertThrows(FileNotFoundException.class, () -> JavadocUtil.isValidPackageList(url, null, false));

            assertTrue(closedByClient.get(10, TimeUnit.SECONDS));
        }
    }
}
