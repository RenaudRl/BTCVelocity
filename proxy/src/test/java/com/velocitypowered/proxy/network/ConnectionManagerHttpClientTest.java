/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.velocitypowered.proxy.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.config.VelocityConfiguration;
import io.netty.util.concurrent.EventExecutor;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The proxy-wide {@link HttpClient} (Mojang session server, plugins) must not run its work on the
 * Netty event loops that carry the game traffic (Random-Beta-Testers/Velocity c13c75b84).
 */
class ConnectionManagerHttpClientTest {

  private static final int CONNECT_TIMEOUT_MS = 4321;

  private VelocityConfiguration configuration;
  private ConnectionManager manager;
  private HttpServer http;

  @BeforeEach
  void start() throws IOException {
    final VelocityServer server = mock(VelocityServer.class);
    this.configuration = mock(VelocityConfiguration.class);
    when(server.getConfiguration()).thenReturn(this.configuration);
    when(this.configuration.getConnectTimeout()).thenReturn(CONNECT_TIMEOUT_MS);
    this.manager = new ConnectionManager(server);

    this.http = HttpServer.create(new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 0), 0);
    this.http.createContext("/", exchange -> {
      final byte[] body = "ok".getBytes();
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    this.http.start();
  }

  @AfterEach
  void stop() {
    this.http.stop(0);
    this.manager.shutdown();
    this.manager.getBossGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS);
    this.manager.getWorkerGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS);
  }

  private boolean isNettyEventLoopThread(final Thread thread) {
    for (final EventExecutor executor : this.manager.getWorkerGroup()) {
      if (executor.inEventLoop(thread)) {
        return true;
      }
    }
    for (final EventExecutor executor : this.manager.getBossGroup()) {
      if (executor.inEventLoop(thread)) {
        return true;
      }
    }
    return false;
  }

  @Test
  void httpClientExecutorTasksDoNotRunOnAnEventLoopThread() throws Exception {
    final HttpClient client = this.manager.getSharedHttpClient();

    final CompletableFuture<Thread> ranOn = new CompletableFuture<>();
    client.executor().orElseThrow().execute(() -> ranOn.complete(Thread.currentThread()));

    assertFalse(isNettyEventLoopThread(ranOn.get(5, TimeUnit.SECONDS)),
        "the HTTP client executor ran a task on a Netty event loop thread");
  }

  @Test
  void httpRequestCompletesAndItsCallbackDoesNotRunOnAnEventLoopThread() throws Exception {
    final HttpClient client = this.manager.getSharedHttpClient();
    final HttpRequest request = HttpRequest.newBuilder()
        .uri(URI.create("http://127.0.0.1:" + this.http.getAddress().getPort() + "/"))
        .build();

    final CompletableFuture<Thread> completedOn = new CompletableFuture<>();
    final HttpResponse<String> response = client
        .sendAsync(request, HttpResponse.BodyHandlers.ofString())
        .whenCompleteAsync((r, t) -> completedOn.complete(Thread.currentThread()),
            client.executor().orElseThrow())
        .get(5, TimeUnit.SECONDS);

    assertEquals(200, response.statusCode());
    assertEquals("ok", response.body());
    assertFalse(isNettyEventLoopThread(completedOn.get(5, TimeUnit.SECONDS)),
        "the HTTP callback ran on a Netty event loop thread");
  }

  @Test
  void httpClientHasTheConfiguredConnectTimeout() {
    final HttpClient client = this.manager.getSharedHttpClient();

    assertEquals(Duration.ofMillis(CONNECT_TIMEOUT_MS), client.connectTimeout().orElseThrow());
  }

  @Test
  void httpClientExecutorStopsWithTheConnectionManager() {
    final ExecutorService executor = assertInstanceOf(ExecutorService.class,
        this.manager.getSharedHttpClient().executor().orElseThrow());
    assertFalse(executor.isShutdown());

    this.manager.shutdown();

    assertTrue(executor.isShutdown());
  }
}
