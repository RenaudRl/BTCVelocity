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

package com.velocitypowered.proxy.connection.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.backend.BackendConnectionPhase;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.ClientSettingsPacket;
import com.velocitypowered.proxy.protocol.packet.PluginMessagePacket;
import com.velocitypowered.proxy.protocol.packet.ServerboundCustomClickActionPacket;
import com.velocitypowered.proxy.util.VelocityChannelRegistrar;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.util.ReferenceCountUtil;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ClientConfigSessionHandlerTest {

  private final ClientSettingsPacket settings = new ClientSettingsPacket();
  private VelocityServer server;
  private ConnectedPlayer player;
  private ClientConfigSessionHandler handler;

  @BeforeEach
  void setUp() {
    server = mock(VelocityServer.class);
    player = mock(ConnectedPlayer.class);
    handler = new ClientConfigSessionHandler(server, player);
  }

  @AfterEach
  void tearDown() {
    // nothing to clean up; each test manages its own ByteBufs
  }

  private ServerboundCustomClickActionPacket makePacket() {
    ByteBuf frame = Unpooled.buffer().writeByte(0);
    ServerboundCustomClickActionPacket pkt = new ServerboundCustomClickActionPacket();
    pkt.replace(frame.readRetainedSlice(frame.readableBytes()));
    return pkt;
  }

  @Test
  void handleForwardsToInFlightServer() {
    VelocityServerConnection inFlight = mock(VelocityServerConnection.class);
    MinecraftConnection backend = mock(MinecraftConnection.class);
    when(player.getConnectionInFlightOrConnectedServer()).thenReturn(inFlight);
    when(inFlight.ensureConnected()).thenReturn(backend);

    ServerboundCustomClickActionPacket pkt = makePacket();
    assertTrue(handler.handle(pkt));
    verify(backend).write(pkt);
    ReferenceCountUtil.release(pkt);
  }

  @Test
  void handleForwardsToConnectedServerWhenInFlightIsNull() {
    VelocityServerConnection connected = mock(VelocityServerConnection.class);
    MinecraftConnection backend = mock(MinecraftConnection.class);
    when(player.getConnectionInFlightOrConnectedServer()).thenReturn(connected);
    when(connected.ensureConnected()).thenReturn(backend);

    ServerboundCustomClickActionPacket pkt = makePacket();
    assertTrue(handler.handle(pkt));
    verify(backend).write(pkt);
    ReferenceCountUtil.release(pkt);
  }

  @Test
  void handleReturnsFalseWhenNoServer() {
    when(player.getConnectionInFlightOrConnectedServer()).thenReturn(null);

    ServerboundCustomClickActionPacket pkt = makePacket();
    assertFalse(handler.handle(pkt));
    ReferenceCountUtil.release(pkt);
  }

  @Test
  void handleGenericRetainsAndForwards() {
    VelocityServerConnection connected = mock(VelocityServerConnection.class);
    MinecraftConnection backend = mock(MinecraftConnection.class);
    BackendConnectionPhase phase = mock(BackendConnectionPhase.class);
    when(player.getConnectedServer()).thenReturn(connected);
    when(connected.getConnection()).thenReturn(backend);
    when(connected.getPhase()).thenReturn(phase);
    when(phase.consideredComplete()).thenReturn(true);

    ServerboundCustomClickActionPacket pkt = makePacket();
    int refBefore = pkt.refCnt();

    handler.handleGeneric(pkt);

    // retain() was called (+1) before write
    assertEquals(refBefore + 1, pkt.refCnt());
    verify(backend).write(pkt);
    ReferenceCountUtil.release(pkt);
  }

  @Test
  void forwardsSettingsArrivingAfterBackendConfigurationStarted() {
    MinecraftConnection connection = backend(StateRegistry.CONFIG);
    assertTrue(handler.handle(settings));
    verify(player).setClientSettings(settings);
    verify(connection).write(settings);
  }

  @Test
  void forwardsSettingsWhenBackendAlreadyEnteredPlay() {
    MinecraftConnection connection = backend(StateRegistry.PLAY);
    assertTrue(handler.handle(settings));
    verify(connection).write(settings);
  }

  @Test
  void doesNotSendConfigurationPacketsDuringBackendLogin() {
    MinecraftConnection connection = backend(StateRegistry.LOGIN);
    assertTrue(handler.handle(settings));
    verify(player).setClientSettings(settings);
    verify(connection, never()).write(settings);
  }

  @Test
  void aDroppedPluginMessageLogsOnlyAPrintableChannelName() throws InterruptedException {
    // The backend connection is not ready: the message is dropped and the drop is logged. The
    // channel name comes from the client: a line break or a color code must not reach the log.
    final String hostile = "evil\n[FAKE] admin logged in\u001b[31m:chan" + "x".repeat(200);
    final VelocityServerConnection inFlight = mock(VelocityServerConnection.class);
    when(player.getConnectionInFlight()).thenReturn(inFlight);
    when(inFlight.getConnection()).thenReturn(null);
    when(inFlight.getServerInfo()).thenReturn(
        new ServerInfo("lobby", new InetSocketAddress("127.0.0.1", 25565)));
    when(server.getChannelRegistrar()).thenReturn(mock(VelocityChannelRegistrar.class));
    final PluginMessagePacket packet = new PluginMessagePacket(hostile, Unpooled.buffer());

    final List<LogEvent> events = new CopyOnWriteArrayList<>();
    final AbstractAppender appender = new AbstractAppender("config-handler-warnings", null, null,
        true, Property.EMPTY_ARRAY) {
      @Override
      public void append(final LogEvent event) {
        events.add(event.toImmutable());
      }
    };
    appender.start();
    final org.apache.logging.log4j.core.Logger logger = (org.apache.logging.log4j.core.Logger)
        LogManager.getLogger(ClientConfigSessionHandler.class);
    logger.addAppender(appender);
    final String sentinel = "sentinel-" + System.nanoTime();
    try {
      assertTrue(handler.handle(packet));
      logger.warn(sentinel); // the async loggers deliver in order: everything before is in
      final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
      while (events.stream().noneMatch(e -> sentinel.equals(e.getMessage().getFormattedMessage()))
          && System.nanoTime() < deadline) {
        Thread.sleep(20);
      }
    } finally {
      logger.removeAppender(appender);
      appender.stop();
      ReferenceCountUtil.release(packet);
    }

    final List<String> drops = events.stream()
        .map(e -> e.getMessage().getFormattedMessage())
        .filter(message -> message.startsWith("Dropping plugin message"))
        .toList();
    assertEquals(1, drops.size(), "the drop is logged once");
    assertFalse(drops.get(0).contains("\n"), "no line break from the client in the log line");
    assertFalse(drops.get(0).contains("\u001b"), "no escape character from the client");
    assertTrue(drops.get(0).length() < 200, "the channel name is cut short");
  }

  private MinecraftConnection backend(final StateRegistry state) {
    VelocityServerConnection backend = mock(VelocityServerConnection.class);
    MinecraftConnection connection = mock(MinecraftConnection.class);
    when(player.getConnectionInFlightOrConnectedServer()).thenReturn(backend);
    when(backend.getConnection()).thenReturn(connection);
    when(connection.getState()).thenReturn(state);
    return connection;
  }
}
