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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.btcvelocity.proxy.security.AdmissionStats;
import com.btcvelocity.proxy.security.BackendAddresses;
import com.btcvelocity.proxy.security.ConnectionAdmission;
import com.btcvelocity.proxy.security.HandshakeHosts;
import com.btcvelocity.proxy.security.PluginChannels;
import com.btcvelocity.proxy.security.TrustedProxies;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.backend.BackendConnectionPhases;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.PluginMessagePacket;
import com.velocitypowered.proxy.util.VelocityChannelRegistrar;
import com.velocitypowered.proxy.util.ratelimit.Ratelimiters;
import io.netty.buffer.Unpooled;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The client plugin channel allow list at the two places where it acts: a channel no proxy plugin
 * registered is relayed to the backend only if the policy lets it through.
 */
class ClientPluginChannelFilterTest {

  private final AdmissionStats stats = new AdmissionStats();
  private final VelocityServer server = mock(VelocityServer.class);
  private final ConnectedPlayer player = mock(ConnectedPlayer.class);
  private final VelocityServerConnection serverConn = mock(VelocityServerConnection.class);
  private final MinecraftConnection backend = mock(MinecraftConnection.class);

  ClientPluginChannelFilterTest() {
    when(server.getChannelRegistrar()).thenReturn(new VelocityChannelRegistrar());
    when(player.getProtocolVersion()).thenReturn(ProtocolVersion.MAXIMUM_VERSION);
    when(serverConn.getConnection()).thenReturn(backend);
    when(serverConn.ensureConnected()).thenReturn(backend);
    when(serverConn.getPhase()).thenReturn(BackendConnectionPhases.VANILLA);
    when(backend.getState()).thenReturn(StateRegistry.PLAY);
    when(player.getPhase()).thenReturn(ClientConnectionPhases.VANILLA);
    when(player.getConnectedServer()).thenReturn(serverConn);
    when(player.getConnectionInFlight()).thenReturn(serverConn);
  }

  private void policy(final HandshakeHosts.Mode mode) {
    when(server.getConnectionAdmission()).thenReturn(new ConnectionAdmission(
        HandshakeHosts.of(HandshakeHosts.Mode.OFF, List.of(), List.of()),
        PluginChannels.of(mode, PluginChannels.DEFAULT_ALLOWED),
        BackendAddresses.of(HandshakeHosts.Mode.OFF, List.of()), Ratelimiters.createWindowed(0, 0, 0),
        TrustedProxies.parse(List.of()), 0, stats));
  }

  private static PluginMessagePacket message(final String channel) {
    return new PluginMessagePacket(channel, Unpooled.wrappedBuffer(new byte[] {1, 2, 3}));
  }

  @Test
  void playEnforceDropsAnUnknownChannelAndRelaysAnAllowedOne() {
    policy(HandshakeHosts.Mode.ENFORCE);
    final ClientPlaySessionHandler handler = new ClientPlaySessionHandler(server, player);

    assertTrue(handler.handle(message("evilmod:exploit")));
    verify(backend, never()).write(any());
    assertEquals(1, stats.count(AdmissionStats.Result.CHANNEL_REFUSED));

    assertTrue(handler.handle(message("floodgate:skin")));
    verify(backend).write(any());
    assertEquals(1, stats.count(AdmissionStats.Result.CHANNEL_REFUSED));
  }

  @Test
  void playObserveRelaysAnUnknownChannelAndOnlyCountsIt() {
    policy(HandshakeHosts.Mode.OBSERVE);

    assertTrue(new ClientPlaySessionHandler(server, player).handle(message("evilmod:exploit")));

    verify(backend).write(any());
    assertEquals(1, stats.count(AdmissionStats.Result.CHANNEL_OBSERVED));
    assertEquals(0, stats.count(AdmissionStats.Result.CHANNEL_REFUSED));
  }

  @Test
  void configEnforceDropsAnUnknownChannelAndRelaysAnAllowedOne() {
    policy(HandshakeHosts.Mode.ENFORCE);
    final ClientConfigSessionHandler handler = new ClientConfigSessionHandler(server, player);

    assertTrue(handler.handle(message("evilmod:exploit")));
    verify(backend, never()).write(any());
    assertEquals(1, stats.count(AdmissionStats.Result.CHANNEL_REFUSED));

    assertTrue(handler.handle(message("geyser:anything")));
    verify(backend).write(any());
  }

  @Test
  void configObserveRelaysAnUnknownChannelAndOnlyCountsIt() {
    policy(HandshakeHosts.Mode.OBSERVE);

    assertTrue(new ClientConfigSessionHandler(server, player).handle(message("evilmod:exploit")));

    verify(backend).write(any());
    assertEquals(1, stats.count(AdmissionStats.Result.CHANNEL_OBSERVED));
  }
}
