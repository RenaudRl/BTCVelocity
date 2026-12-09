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

package com.velocitypowered.proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

import com.btcvelocity.proxy.security.AdmissionStats;
import com.btcvelocity.proxy.security.BackendAddresses;
import com.btcvelocity.proxy.security.ConnectionAdmission;
import com.btcvelocity.proxy.security.HandshakeHosts;
import com.btcvelocity.proxy.security.PluginChannels;
import com.btcvelocity.proxy.security.TrustedProxies;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.proxy.server.ServerMap;
import com.velocitypowered.proxy.util.ratelimit.Ratelimiters;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@code ProxyServer#registerServer}, the way a plugin such as btc-cloudnet-registry registers a
 * backend at run time, is judged against {@code backend-allowed-networks}.
 */
class BackendRegistrationAdmissionTest {

  private final AdmissionStats stats = new AdmissionStats();

  private VelocityServer server(final HandshakeHosts.Mode mode) throws ReflectiveOperationException {
    final VelocityServer server = mock(VelocityServer.class, CALLS_REAL_METHODS);
    final Field servers = VelocityServer.class.getDeclaredField("servers");
    servers.setAccessible(true);
    servers.set(server, new ServerMap(null));
    doReturn(new ConnectionAdmission(HandshakeHosts.of(HandshakeHosts.Mode.OFF, List.of(), List.of()),
        PluginChannels.of(HandshakeHosts.Mode.OFF, List.of()),
        BackendAddresses.of(mode, List.of("10.20.0.0/16")), Ratelimiters.createWindowed(0, 0, 0),
        TrustedProxies.parse(List.of()), 0, stats)).when(server).getConnectionAdmission();
    return server;
  }

  private static ServerInfo info(final String name, final String literal) {
    return new ServerInfo(name, new InetSocketAddress(InetAddress.ofLiteral(literal), 25565));
  }

  @Test
  void enforceRefusesABackendOutsideTheNetworksAndDoesNotRegisterIt() throws Exception {
    final VelocityServer server = server(HandshakeHosts.Mode.ENFORCE);

    assertThrows(IllegalArgumentException.class,
        () -> server.registerServer(info("evil", "203.0.113.9")));

    assertTrue(server.getServer("evil").isEmpty());
    assertEquals(1, stats.count(AdmissionStats.Result.BACKEND_REFUSED));
  }

  @Test
  void enforceRegistersABackendInsideTheNetworks() throws Exception {
    final VelocityServer server = server(HandshakeHosts.Mode.ENFORCE);

    server.registerServer(info("lobby", "10.20.3.4"));

    assertTrue(server.getServer("lobby").isPresent());
    assertEquals(0, stats.count(AdmissionStats.Result.BACKEND_REFUSED));
  }

  @Test
  void observeRegistersAnOutsideBackendAndOnlyCountsIt() throws Exception {
    final VelocityServer server = server(HandshakeHosts.Mode.OBSERVE);

    server.registerServer(info("evil", "203.0.113.9"));

    assertTrue(server.getServer("evil").isPresent());
    assertEquals(1, stats.count(AdmissionStats.Result.BACKEND_OBSERVED));
  }
}
