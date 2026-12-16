/*
 * Copyright (C) 2018-2026 Velocity Contributors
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

import com.google.common.base.Preconditions;
import com.google.common.collect.HashMultimap;
import com.google.common.collect.Multimap;
import com.google.common.util.concurrent.ThreadFactoryBuilder;
import com.velocitypowered.api.event.proxy.ListenerBoundEvent;
import com.velocitypowered.api.event.proxy.ListenerCloseEvent;
import com.velocitypowered.api.network.ListenerType;
import com.velocitypowered.natives.util.Natives;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.network.netty.SeparatePoolInetNameResolver;
import com.velocitypowered.proxy.protocol.netty.GameSpyQueryHandler;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.channel.unix.UnixChannelOption;
import io.netty.util.concurrent.GlobalEventExecutor;
import io.netty.util.concurrent.MultithreadEventExecutorGroup;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.message.ParameterizedMessageFactory;
import org.checkerframework.checker.nullness.qual.EnsuresNonNull;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Manages endpoints managed by Velocity, along with initializing the Netty event loop group.
 */
public final class ConnectionManager {

  private static final WriteBufferWaterMark SERVER_WRITE_MARK = new WriteBufferWaterMark(1 << 20, 1 << 21);

  private static final Logger LOGGER = LogManager.getLogger(ConnectionManager.class, new ParameterizedMessageFactory());

  private final Multimap<InetSocketAddress, Endpoint> endpoints = HashMultimap.create();

  private final TransportType transportType;

  private final EventLoopGroup bossGroup;

  private final EventLoopGroup workerGroup;

  private final VelocityServer server;

  public final ServerChannelInitializerHolder serverChannelInitializer;

  public final BackendChannelInitializerHolder backendChannelInitializer;

  private final SeparatePoolInetNameResolver resolver;

  // Sizing of the HTTP client pool (Mojang session server, plugins): internal tuning, not a
  // player-facing or gameplay value.
  private static final int MIN_HTTP_THREADS = 4;
  private static final long HTTP_THREAD_KEEP_ALIVE_SECONDS = 60L;
  private static final int HTTP_QUEUE_CAPACITY = 4096;
  private static final long HTTP_FALLBACK_CONNECT_TIMEOUT_MS = 3000L;

  /**
   * Threads of the shared {@link HttpClient}, kept off the Netty event loops.
   */
  private final ExecutorService httpExecutor;

  /**
   * Shared {@link HttpClient} for pooled http connections.
   */
  private volatile @MonotonicNonNull HttpClient sharedHttpClient;

  /**
   * Initializes the {@code ConnectionManager}.
   *
   * @param server a reference to the Velocity server
   */
  public ConnectionManager(final VelocityServer server) {
    this.server = server;
    this.transportType = TransportType.bestType();
    this.bossGroup = this.transportType.createEventLoopGroup(TransportType.Type.BOSS);
    this.workerGroup = this.transportType.createEventLoopGroup(TransportType.Type.WORKER);
    this.serverChannelInitializer = new ServerChannelInitializerHolder(
        new ServerChannelInitializer(this.server, this.server.getClientChannelHooks()));
    this.backendChannelInitializer = new BackendChannelInitializerHolder(new BackendChannelInitializer(this.server));
    this.resolver = new SeparatePoolInetNameResolver(GlobalEventExecutor.INSTANCE);

    final int httpThreads = Math.max(MIN_HTTP_THREADS, Runtime.getRuntime().availableProcessors());
    final ThreadPoolExecutor executor = new ThreadPoolExecutor(
        httpThreads, httpThreads,
        HTTP_THREAD_KEEP_ALIVE_SECONDS, TimeUnit.SECONDS,
        new LinkedBlockingQueue<>(HTTP_QUEUE_CAPACITY),
        new ThreadFactoryBuilder()
            .setNameFormat("Velocity HttpClient Worker - #%d")
            .setDaemon(true)
            .build(),
        new ThreadPoolExecutor.AbortPolicy());
    executor.allowCoreThreadTimeOut(true);
    this.httpExecutor = executor;
  }

  public void logChannelInformation() {
    LOGGER.info("Connections will use {} channels, {} compression, {} ciphers", this.transportType,
        Natives.compress.getLoadedVariant(), Natives.cipher.getLoadedVariant());
  }

  /**
   * Binds a Minecraft listener to the specified {@code address}.
   *
   * @param address the address to bind to
   */
  public void bind(final InetSocketAddress address) {
    bind(address, null);
  }

  /**
   * Binds a Minecraft listener to the specified {@code address}, under a name.
   *
   * <p>A named listener marks its channels ({@link Connections#LISTENER}), so that the pipeline and
   * the plugins know which listener accepted them. It always expects the PROXY protocol, see
   * {@link ServerChannelInitializer}.
   *
   * @param address the address to bind to
   * @param listener the name of the listener, or {@code null} for the main one
   */
  public void bind(final InetSocketAddress address, final @Nullable String listener) {
    final ServerBootstrap bootstrap = new ServerBootstrap()
        .channelFactory(this.transportType.serverSocketChannelFactory)
        .childOption(ChannelOption.WRITE_BUFFER_WATER_MARK, SERVER_WRITE_MARK)
        .childHandler(this.serverChannelInitializer.get())
        .childOption(ChannelOption.TCP_NODELAY, true)
        .childOption(ChannelOption.IP_TOS, 0x18)
        .localAddress(address);
    // Before Netty's acceptor: refuses a source that may not send a PROXY header, unregistered.
    bootstrap.handler(new ListenerSourceFilter(this.server, listener));
    if (listener != null) {
      bootstrap.childAttr(Connections.LISTENER, listener);
    }

    if (server.getConfiguration().useTcpFastOpen()) {
      bootstrap.option(ChannelOption.TCP_FASTOPEN, 3);
    }

    // A named listener is bound once, without SO_REUSEPORT: another process could otherwise bind
    // the same port and receive part of the connections.
    final boolean reusePort = listener == null && server.getConfiguration().isEnableReusePort();
    if (reusePort) {
      // We don't need a boss group, since each worker will bind to the socket
      bootstrap.option(UnixChannelOption.SO_REUSEPORT, true).group(this.workerGroup);
    } else {
      bootstrap.group(this.bossGroup, this.workerGroup);
    }

    final int binds = reusePort
        ? ((MultithreadEventExecutorGroup) this.workerGroup).executorCount() : 1;

    for (int bind = 0; bind < binds; bind++) {
      // Wait for each bind to open. If we encounter any errors, don't try to bind again.
      int finalBind = bind;
      ChannelFuture f = bootstrap.bind()
          .addListener((ChannelFutureListener) future -> {
            final Channel channel = future.channel();
            if (future.isSuccess()) {
              this.endpoints.put(address,
                  new Endpoint(channel, ListenerType.MINECRAFT, listener == null));

              LOGGER.info("Listening on {}", channel.localAddress());

              if (finalBind == 0) {
                // Warn people with console access that HAProxy is in use, see PR: #1436
                if (listener != null || this.server.getConfiguration().isProxyProtocol()) {
                  LOGGER.warn(
                      "Using HAProxy and listening on {}: only {} may send a PROXY header, other "
                          + "connections are closed ({}).",
                      channel.localAddress(),
                      ServerChannelInitializer.trustedSources(this.server.getConfiguration(), listener)
                          .describe(),
                      listener != null ? "geyser-listener-trusted-proxies"
                          : "haproxy-protocol-trusted-proxies");
                }

                // Fire the proxy bound event after the socket is bound. Not for a named listener:
                // Geyser-Velocity starts its Bedrock side on the bound event of a MINECRAFT
                // listener and must not take the Geyser listener (a loopback port) for the proxy's.
                if (listener == null) {
                  server.getEventManager().fireAndForget(
                      new ListenerBoundEvent(address, ListenerType.MINECRAFT));
                }
              }
            } else {
              LOGGER.error("Can't bind to {}", address, future.cause());
            }
          });

      f.syncUninterruptibly();

      if (!f.isSuccess()) {
        break;
      }
    }
  }

  /**
   * The address a bind really got, which differs from the requested one when the port was 0.
   *
   * @param requested the address given to {@code bind}
   * @return the local address of its first endpoint, or {@code null} if it is not bound
   */
  @Nullable InetSocketAddress localAddressOf(final InetSocketAddress requested) {
    return this.endpoints.get(requested).stream().findFirst()
        .map(endpoint -> (InetSocketAddress) endpoint.getChannel().localAddress()).orElse(null);
  }

  /**
   * Binds a GS4 listener to the specified {@code hostname} and {@code port}.
   *
   * @param hostname the hostname to bind to
   * @param port     the port to bind to
   */
  public void queryBind(final String hostname, final int port) {
    InetSocketAddress address = new InetSocketAddress(hostname, port);
    final Bootstrap bootstrap = new Bootstrap()
        .channelFactory(this.transportType.datagramChannelFactory)
        .group(this.workerGroup)
        .handler(new GameSpyQueryHandler(this.server))
        .localAddress(address);
    bootstrap.bind()
        .addListener((ChannelFutureListener) future -> {
          final Channel channel = future.channel();
          if (future.isSuccess()) {
            this.endpoints.put(address, new Endpoint(channel, ListenerType.QUERY));
            LOGGER.info("Listening for GS4 query on {}", channel.localAddress());

            // Fire the proxy bound event after the socket is bound
            server.getEventManager().fireAndForget(
                new ListenerBoundEvent(address, ListenerType.QUERY));
          } else {
            LOGGER.error("Can't bind to {}", bootstrap.config().localAddress(), future.cause());
          }
        });
  }

  /**
   * Creates a TCP {@link Bootstrap} using Velocity's event loops.
   *
   * @param group the event loop group to use. Use {@code null} for the default worker group.
   * @return a new {@link Bootstrap}
   */
  public Bootstrap createWorker(final @Nullable EventLoopGroup group) {
    Bootstrap bootstrap = new Bootstrap()
        .channelFactory(this.transportType.socketChannelFactory)
        .option(ChannelOption.TCP_NODELAY, true)
        .option(ChannelOption.CONNECT_TIMEOUT_MILLIS,
            this.server.getConfiguration().getConnectTimeout())
        .group(group == null ? this.workerGroup : group)
        .resolver(this.resolver.asGroup());
    if (server.getConfiguration().useTcpFastOpen()) {
      bootstrap.option(ChannelOption.TCP_FASTOPEN_CONNECT, true);
    }

    return bootstrap;
  }

  /**
   * Closes the specified {@code oldBind} endpoint.
   *
   * @param oldBind the endpoint to close
   */
  public void close(final InetSocketAddress oldBind) {
    Collection<Endpoint> endpoints = this.endpoints.removeAll(oldBind);
    Preconditions.checkState(!endpoints.isEmpty(), "Endpoint was not registered");

    final Endpoint first = endpoints.iterator().next();
    ListenerType type = first.getType();

    // Fire proxy close event to notify plugins of socket close. We block since plugins
    // should have a chance to be notified before the server stops accepting connections.
    if (first.isAnnounced()) {
      server.getEventManager().fire(new ListenerCloseEvent(oldBind, type)).join();
    }

    for (Endpoint endpoint : endpoints) {
      Channel serverChannel = endpoint.getChannel();
      LOGGER.info("Closing endpoint {}", serverChannel.localAddress());
      serverChannel.close().syncUninterruptibly();
    }
  }

  /**
   * Closes all the currently registered endpoints.
   *
   * @param interrupt should closing forward interruptions
   */
  public void closeEndpoints(final boolean interrupt) {
    for (final Map.Entry<InetSocketAddress, Collection<Endpoint>> entry : this.endpoints.asMap().entrySet()) {
      final InetSocketAddress address = entry.getKey();
      final Collection<Endpoint> endpoints = entry.getValue();
      final Endpoint first = endpoints.iterator().next();
      ListenerType type = first.getType();

      // Fire proxy close event to notify plugins of socket close. We block since plugins
      // should have a chance to be notified before the server stops accepting connections.
      if (first.isAnnounced()) {
        server.getEventManager().fire(new ListenerCloseEvent(address, type)).join();
      }

      for (Endpoint endpoint : endpoints) {
        LOGGER.info("Closing endpoint {}", address);
        if (interrupt) {
          try {
            endpoint.getChannel().close().sync();
          } catch (final InterruptedException e) {
            LOGGER.info("Interrupted whilst closing endpoint", e);
            Thread.currentThread().interrupt();
          }
        } else {
          endpoint.getChannel().close().syncUninterruptibly();
        }
      }
    }

    this.endpoints.clear();
  }

  /**
   * Closes all endpoints.
   */
  public void shutdown() {
    this.closeEndpoints(true);

    this.httpExecutor.shutdown();
    this.resolver.shutdown();
  }

  public EventLoopGroup getBossGroup() {
    return bossGroup;
  }

  public EventLoopGroup getWorkerGroup() {
    return workerGroup;
  }

  public ServerChannelInitializerHolder getServerChannelInitializer() {
    return this.serverChannelInitializer;
  }

  /**
   * Creates an HTTP client that runs on its own threads, never on the Netty event loops, and that
   * gives up connecting after the proxy's connect timeout.
   *
   * <p>Taken from Random-Beta-Testers/Velocity c13c75b84 (GPL-3.0).
   */
  public HttpClient createHttpClient() {
    final int timeoutMs = this.server.getConfiguration().getConnectTimeout();
    return HttpClient.newBuilder()
        .executor(this.httpExecutor)
        .connectTimeout(Duration.ofMillis(timeoutMs > 0 ? timeoutMs : HTTP_FALLBACK_CONNECT_TIMEOUT_MS))
        .build();
  }

  @EnsuresNonNull("sharedHttpClient")
  public HttpClient getSharedHttpClient() {
    if (sharedHttpClient == null) {
      synchronized (this) {
        if (sharedHttpClient == null) { // check again in lock
          sharedHttpClient = createHttpClient();
        }
      }
    }
    return sharedHttpClient;
  }

  public BackendChannelInitializerHolder getBackendChannelInitializer() {
    return this.backendChannelInitializer;
  }
}
