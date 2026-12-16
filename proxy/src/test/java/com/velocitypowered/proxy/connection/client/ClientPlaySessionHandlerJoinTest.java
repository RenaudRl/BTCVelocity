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

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.btcvelocity.proxy.security.ConnectionAdmission;
import com.btcvelocity.proxy.security.HandshakeHosts;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.backend.BackendConnectionPhase;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.PluginMessagePacket;
import com.velocitypowered.proxy.util.VelocityChannelRegistrar;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

/**
 * Plugin messages sent by the client while the join is still in flight (no connected server yet),
 * e.g. Floodgate's skin upload, must reach the in-flight backend (upstream PR #1907).
 */
class ClientPlaySessionHandlerJoinTest {

  private ConnectedPlayer player;
  private ClientPlaySessionHandler handler;
  private VelocityServerConnection inFlight;
  private MinecraftConnection backend;

  @BeforeEach
  void setUp() {
    VelocityServer server = mock(VelocityServer.class);
    when(server.getChannelRegistrar()).thenReturn(mock(VelocityChannelRegistrar.class));
    // plugin-channel-filter (f016e7a04) asks the admission about unknown channels: let them pass.
    ConnectionAdmission admission = mock(ConnectionAdmission.class);
    when(admission.checkChannel(ArgumentMatchers.anyString())).thenReturn(HandshakeHosts.Verdict.ADMIT);
    when(server.getConnectionAdmission()).thenReturn(admission);
    player = mock(ConnectedPlayer.class);
    when(player.getProtocolVersion()).thenReturn(ProtocolVersion.MAXIMUM_VERSION);
    ClientConnectionPhase clientPhase = mock(ClientConnectionPhase.class);
    when(clientPhase.consideredComplete()).thenReturn(true);
    when(player.getPhase()).thenReturn(clientPhase);

    inFlight = mock(VelocityServerConnection.class);
    backend = mock(MinecraftConnection.class);
    BackendConnectionPhase backendPhase = mock(BackendConnectionPhase.class);
    when(backendPhase.consideredComplete()).thenReturn(true);
    when(inFlight.getPhase()).thenReturn(backendPhase);
    when(inFlight.getConnection()).thenReturn(backend);
    when(backend.getState()).thenReturn(StateRegistry.PLAY);
    handler = new ClientPlaySessionHandler(server, player);
  }

  @Test
  void pluginMessageDuringJoinReachesInFlightBackend() {
    when(player.getConnectedServer()).thenReturn(null);
    when(player.getConnectionInFlight()).thenReturn(inFlight);

    PluginMessagePacket packet =
        new PluginMessagePacket("floodgate:skin", Unpooled.wrappedBuffer(new byte[] {1, 2, 3}));
    try {
      assertTrue(handler.handle(packet));
      verify(backend).write(ArgumentMatchers.any(PluginMessagePacket.class));
    } finally {
      packet.release();
    }
  }

  @Test
  void pluginMessagePrefersConnectedServerOverInFlight() {
    VelocityServerConnection connected = mock(VelocityServerConnection.class);
    MinecraftConnection connectedBackend = mock(MinecraftConnection.class);
    BackendConnectionPhase phase = mock(BackendConnectionPhase.class);
    when(phase.consideredComplete()).thenReturn(true);
    when(connected.getPhase()).thenReturn(phase);
    when(connected.getConnection()).thenReturn(connectedBackend);
    when(connectedBackend.getState()).thenReturn(StateRegistry.PLAY);
    when(player.getConnectedServer()).thenReturn(connected);
    when(player.getConnectionInFlight()).thenReturn(inFlight);

    PluginMessagePacket packet =
        new PluginMessagePacket("floodgate:skin", Unpooled.wrappedBuffer(new byte[] {1}));
    try {
      assertTrue(handler.handle(packet));
      verify(connectedBackend).write(ArgumentMatchers.any(PluginMessagePacket.class));
      verify(backend, never()).write(ArgumentMatchers.any(PluginMessagePacket.class));
    } finally {
      packet.release();
    }
  }
}
