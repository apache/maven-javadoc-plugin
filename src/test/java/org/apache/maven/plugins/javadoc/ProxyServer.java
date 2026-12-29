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

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * An HTTP proxy that answers every request itself: any <code>package-list</code> exists, everything else is not found.
 *
 * @since 2.6
 */
class ProxyServer implements AutoCloseable {
    private final HttpServer server;

    private final String credentials;

    private final long delay;

    private final AtomicInteger requests = new AtomicInteger();

    /**
     * Starts a proxy without authentication.
     */
    ProxyServer() throws IOException {
        this(null, 0);
    }

    /**
     * Starts a proxy.
     *
     * @param credentials the required <code>user:password</code>, or null for no authentication
     * @param delay the time in milliseconds to wait before each answer
     */
    ProxyServer(String credentials, long delay) throws IOException {
        this.credentials = credentials;
        this.delay = delay;
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    String getHostName() {
        return server.getAddress().getHostString();
    }

    int getPort() {
        return server.getAddress().getPort();
    }

    /**
     * @return the number of requests received so far
     */
    int getRequestCount() {
        return requests.get();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        requests.incrementAndGet();
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        if (!isAuthorized(exchange)) {
            exchange.getResponseHeaders().add("Proxy-Authenticate", "Basic realm=\"Proxy\"");
            exchange.sendResponseHeaders(407, -1);
        } else if (exchange.getRequestURI().getPath().endsWith("/package-list")) {
            byte[] content = "org.example\n".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, content.length);
            exchange.getResponseBody().write(content);
        } else {
            exchange.sendResponseHeaders(404, -1);
        }
        // unlike exchange.close(), this keeps the connection open for the authenticated retry on Java 8 and 11
        exchange.getResponseBody().close();
    }

    private boolean isAuthorized(HttpExchange exchange) {
        if (credentials == null) {
            return true;
        }
        String expected = "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
        return expected.equals(exchange.getRequestHeaders().getFirst("Proxy-Authorization"));
    }
}
