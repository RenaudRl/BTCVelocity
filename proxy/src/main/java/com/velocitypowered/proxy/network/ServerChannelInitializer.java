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

import static com.velocitypowered.proxy.network.Connections.FRAME_DECODER;
import static com.velocitypowered.proxy.network.Connections.FRAME_ENCODER;
import static com.velocitypowered.proxy.network.Connections.LEGACY_PING_DECODER;
import static com.velocitypowered.proxy.network.Connections.LEGACY_PING_ENCODER;
import static com.velocitypowered.proxy.network.Connections.MINECRAFT_DECODER;
import static com.velocitypowered.proxy.network.Connections.MINECRAFT_ENCODER;
import static com.velocitypowered.proxy.network.Connections.READ_TIMEOUT;

import com.btcvelocity.api.connection.ListenerOrigin;
import com.btcvelocity.proxy.network.ClientChannelHooks;
import com.btcvelocity.proxy.security.ConnectionAdmission;
import com.btcvelocity.proxy.security.TrustedProxies;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.config.VelocityConfiguration;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.client.HandshakeSessionHandler;
import com.velocitypowered.proxy.network.limiter.SimpleBytesPerSecondLimiter;
import com.velocitypowered.proxy.protocol.ProtocolUtils;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.netty.LegacyPingDecoder;
import com.velocitypowered.proxy.protocol.netty.LegacyPingEncoder;
import com.velocitypowered.proxy.protocol.netty.MinecraftDecoder;
import com.velocitypowered.proxy.protocol.netty.MinecraftEncoder;
import com.velocitypowered.proxy.protocol.netty.MinecraftVarintFrameDecoder;
import com.velocitypowered.proxy.protocol.netty.MinecraftVarintLengthEncoder;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.handler.codec.haproxy.HAProxyMessageDecoder;
import io.netty.handler.timeout.ReadTimeoutHandler;
import io.netty.util.concurrent.ScheduledFuture;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Server channel initializer.
 */
public class ServerChannelInitializer extends ChannelInitializer<Channel> {

  private final VelocityServer server;
  private final ClientChannelHooks clientChannelHooks;

  public ServerChannelInitializer(final VelocityServer server,
      final ClientChannelHooks clientChannelHooks) {
    this.server = server;
    this.clientChannelHooks = clientChannelHooks;
  }

  /**
   * Whether a channel must speak the PROXY protocol: the Geyser listener always does (Geyser sends
   * it with {@code advanced.java.use-haproxy-protocol}), the main one follows {@code haproxy-protocol}.
   *
   * @param listener the name of the listener that accepted the channel, {@code null} for the main one
   * @param mainListenerFlag the {@code haproxy-protocol} setting
   * @return {@code true} if a PROXY header is expected
   */
  static boolean expectsProxyProtocol(final @Nullable String listener, final boolean mainListenerFlag) {
    return ListenerOrigin.GEYSER.equals(listener) || mainListenerFlag;
  }

  /**
   * The sources allowed to send a PROXY header on a listener: the Geyser listener has a list of its
   * own (loopback by default), so that a backend in a private range cannot claim the Geyser origin.
   *
   * @param configuration the current configuration
   * @param listener the name of the listener that accepted the channel, {@code null} for the main one
   * @return the trusted sources of that listener
   */
  static TrustedProxies trustedSources(final VelocityConfiguration configuration,
      final @Nullable String listener) {
    return ListenerOrigin.GEYSER.equals(listener)
        ? configuration.getGeyserListenerTrustedProxies()
        : configuration.getProxyProtocolTrustedProxies();
  }

  /**
   * Closes the channel if its handshake has not arrived within the configured deadline (slow-loris
   * guard, well before the read timeout). Does nothing when the deadline is off.
   *
   * @param ch the new channel
   * @param admission the checks of the current configuration
   * @param handshakeReceived whether the client has sent its handshake yet
   */
  static void scheduleHandshakeDeadline(final Channel ch, final ConnectionAdmission admission,
      final BooleanSupplier handshakeReceived) {
    final long timeout = admission.handshakeTimeoutMillis();
    if (timeout <= 0) {
      return;
    }
    final ScheduledFuture<?> deadline = ch.eventLoop().schedule(() -> {
      if (ch.isActive() && !handshakeReceived.getAsBoolean()) {
        // The connection knows the address after the PROXY header; the channel only the direct peer.
        final MinecraftConnection connection = ch.pipeline().get(MinecraftConnection.class);
        final SocketAddress remote =
            connection != null ? connection.getRemoteAddress() : ch.remoteAddress();
        admission.recordHandshakeTimeout(
            remote instanceof InetSocketAddress socket ? socket.getAddress() : null);
        ch.close();
      }
    }, timeout, TimeUnit.MILLISECONDS);
    ch.closeFuture().addListener(closed -> deadline.cancel(false));
  }

  @Override
  protected void initChannel(final Channel ch) {
    // A source that may not send a PROXY header never gets here: ListenerSourceFilter closes it
    // on the server channel, before this initializer (or any plugin wrapping it) is called.
    // The filter's decision, not the configuration (it may have been reloaded since). A channel the
    // filter never saw has no decision: no PROXY decoder for a source nobody verified.
    final boolean proxyProtocol = Boolean.TRUE.equals(ch.attr(Connections.PROXY_PROTOCOL).get());

    // The connection limit is applied earlier, by ListenerSourceFilter (direct peer) or when the
    // PROXY header arrives (MinecraftConnection): refusing here would hand a plugin that wraps this
    // initializer (Floodgate) a channel without a pipeline.
    final ConnectionAdmission admission = this.server.getConnectionAdmission();

    ch.pipeline()
        .addLast(LEGACY_PING_DECODER, new LegacyPingDecoder())
        .addLast(FRAME_DECODER, new MinecraftVarintFrameDecoder(ProtocolUtils.Direction.SERVERBOUND))
        .addLast(READ_TIMEOUT, new ReadTimeoutHandler(this.server.getConfiguration().getReadTimeout(), TimeUnit.MILLISECONDS))
        .addLast(LEGACY_PING_ENCODER, LegacyPingEncoder.INSTANCE)
        .addLast(FRAME_ENCODER, MinecraftVarintLengthEncoder.INSTANCE)
        .addLast(MINECRAFT_DECODER, new MinecraftDecoder(ProtocolUtils.Direction.SERVERBOUND))
        .addLast(MINECRAFT_ENCODER, new MinecraftEncoder(ProtocolUtils.Direction.CLIENTBOUND));

    final MinecraftConnection connection = new MinecraftConnection(ch, this.server, UUID.randomUUID());
    final HandshakeSessionHandler handshakeHandler = new HandshakeSessionHandler(connection, this.server);
    connection.setActiveSessionHandler(StateRegistry.HANDSHAKE, handshakeHandler);
    ch.pipeline().addLast(Connections.HANDLER, connection);
    scheduleHandshakeDeadline(ch, admission, handshakeHandler::isHandshakeReceived);

    VelocityConfiguration.PacketLimiterConfig packetLimiterConfig =
        server.getConfiguration().getPacketLimiterConfig();
    int configuredInterval = packetLimiterConfig.interval();
    int configuredPacketsPerSecond = packetLimiterConfig.pps();
    int configuredBytes = packetLimiterConfig.bytes();

    if (configuredInterval > 0 && (configuredBytes > 0 || configuredPacketsPerSecond > 0)) {
      ch.pipeline().get(MinecraftVarintFrameDecoder.class).setPacketLimiter(
          new SimpleBytesPerSecondLimiter(configuredPacketsPerSecond, configuredBytes, configuredInterval)
      );
    }
    if (proxyProtocol) {
      ch.pipeline().addFirst(new HAProxyMessageDecoder());
    }

    // Last, so that a hook sees the proxy's whole pipeline; no byte is read before initChannel
    // returns. A plugin that wraps this initializer (Floodgate) adds its handlers after the hooks.
    this.clientChannelHooks.run(ch);
  }
}
