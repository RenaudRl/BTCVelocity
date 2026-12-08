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

package com.velocitypowered.proxy.connection.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.client.ClientPlaySessionHandler;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.event.VelocityEventManager;
import com.velocitypowered.proxy.protocol.packet.TransferPacket;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * A transfer requested by a backend must reach the client with the host as given. An IP literal
 * must not go through a reverse DNS lookup: it blocks the event loop and turns 127.0.0.1 into
 * "localhost" (upstream Velocity 189dc7280).
 */
class BackendTransferHostTest {

  private static final String LITERAL = "127.0.0.1";

  private final EmbeddedChannel loop = new EmbeddedChannel();
  private VelocityServer server;
  private VelocityServerConnection serverConn;
  private MinecraftConnection playerConnection;

  @BeforeEach
  void setUp() {
    VelocityEventManager events = mock(VelocityEventManager.class);
    when(events.fire(any())).thenAnswer(inv -> CompletableFuture.completedFuture(inv.getArgument(0)));
    server = mock(VelocityServer.class);
    when(server.getEventManager()).thenReturn(events);

    playerConnection = mock(MinecraftConnection.class);
    when(playerConnection.eventLoop()).thenReturn(loop.eventLoop());
    when(playerConnection.getActiveSessionHandler()).thenReturn(mock(ClientPlaySessionHandler.class));
    ConnectedPlayer player = mock(ConnectedPlayer.class);
    when(player.getConnection()).thenReturn(playerConnection);

    MinecraftConnection backend = mock(MinecraftConnection.class);
    when(backend.eventLoop()).thenReturn(loop.eventLoop());
    serverConn = mock(VelocityServerConnection.class);
    when(serverConn.getPlayer()).thenReturn(player);
    when(serverConn.ensureConnected()).thenReturn(backend);
  }

  @AfterEach
  void tearDown() {
    loop.finishAndReleaseAll();
  }

  private String forwardedHost() {
    loop.runPendingTasks();
    ArgumentCaptor<TransferPacket> sent = ArgumentCaptor.forClass(TransferPacket.class);
    verify(playerConnection).write(sent.capture());
    return sent.getValue().address().getHostString();
  }

  @Test
  void playStateTransferKeepsTheIpLiteral() {
    new BackendPlaySessionHandler(server, serverConn).handle(new TransferPacket(LITERAL, 25565));
    assertEquals(LITERAL, forwardedHost());
  }

  @Test
  void configStateTransferKeepsTheIpLiteral() {
    new ConfigSessionHandler(server, serverConn, new CompletableFuture<>())
        .handle(new TransferPacket(LITERAL, 25565));
    assertEquals(LITERAL, forwardedHost());
  }
}
