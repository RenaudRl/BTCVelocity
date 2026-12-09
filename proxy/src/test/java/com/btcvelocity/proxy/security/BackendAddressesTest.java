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

package com.btcvelocity.proxy.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.velocitypowered.proxy.util.ratelimit.Ratelimiters;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The networks a backend registered at run time may live in. */
class BackendAddressesTest {

  private static final List<String> PRIVATE = List.of("10.20.0.0/16", "fd00:1::/32");

  private static InetSocketAddress at(final String literal) {
    return new InetSocketAddress(InetAddress.ofLiteral(literal), 25565);
  }

  private static ConnectionAdmission admission(final HandshakeHosts.Mode mode,
      final List<String> networks, final AdmissionStats stats) {
    return new ConnectionAdmission(HandshakeHosts.of(HandshakeHosts.Mode.OFF, List.of(), List.of()),
        PluginChannels.of(HandshakeHosts.Mode.OFF, List.of()), BackendAddresses.of(mode, networks),
        Ratelimiters.createWindowed(0, 0, 0), TrustedProxies.parse(List.of()), 0, stats);
  }

  @Test
  void enforceRefusesABackendOutsideTheNetworksAndCountsIt() {
    final AdmissionStats stats = new AdmissionStats();
    final ConnectionAdmission admission = admission(HandshakeHosts.Mode.ENFORCE, PRIVATE, stats);

    assertEquals(HandshakeHosts.Verdict.REFUSE, admission.checkBackend("evil", at("203.0.113.9")));
    assertEquals(HandshakeHosts.Verdict.REFUSE, admission.checkBackend("evil6", at("2001:db8::1")));

    assertEquals(2, stats.count(AdmissionStats.Result.BACKEND_REFUSED));
    assertEquals(0, stats.count(AdmissionStats.Result.BACKEND_OBSERVED));
  }

  @Test
  void enforceAdmitsABackendInsideTheNetworks() {
    final AdmissionStats stats = new AdmissionStats();
    final ConnectionAdmission admission = admission(HandshakeHosts.Mode.ENFORCE, PRIVATE, stats);

    assertEquals(HandshakeHosts.Verdict.ADMIT, admission.checkBackend("lobby", at("10.20.3.4")));
    assertEquals(HandshakeHosts.Verdict.ADMIT, admission.checkBackend("lobby6", at("fd00:1::7")));

    assertEquals(0, stats.count(AdmissionStats.Result.BACKEND_REFUSED));
  }

  @Test
  void observeCountsAnOutsideBackendAndNeverRefuses() {
    final AdmissionStats stats = new AdmissionStats();
    final ConnectionAdmission admission = admission(HandshakeHosts.Mode.OBSERVE, PRIVATE, stats);

    assertEquals(HandshakeHosts.Verdict.OBSERVED, admission.checkBackend("evil", at("203.0.113.9")));
    assertEquals(HandshakeHosts.Verdict.ADMIT, admission.checkBackend("lobby", at("10.20.3.4")));

    assertEquals(1, stats.count(AdmissionStats.Result.BACKEND_OBSERVED));
    assertEquals(0, stats.count(AdmissionStats.Result.BACKEND_REFUSED));
  }

  @Test
  void anEmptyListAdmitsEverythingWhateverTheMode() {
    final AdmissionStats stats = new AdmissionStats();
    final ConnectionAdmission admission = admission(HandshakeHosts.Mode.ENFORCE, List.of(), stats);

    assertEquals(HandshakeHosts.Verdict.ADMIT, admission.checkBackend("any", at("203.0.113.9")));

    assertEquals(0, stats.count(AdmissionStats.Result.BACKEND_REFUSED));
    assertTrue(BackendAddresses.of(HandshakeHosts.Mode.ENFORCE, List.of()).isUnrestricted());
    assertFalse(BackendAddresses.of(HandshakeHosts.Mode.ENFORCE, PRIVATE).isUnrestricted());
  }

  @Test
  void offJudgesNothing() {
    final AdmissionStats stats = new AdmissionStats();

    assertEquals(HandshakeHosts.Verdict.ADMIT,
        admission(HandshakeHosts.Mode.OFF, PRIVATE, stats).checkBackend("x", at("203.0.113.9")));

    assertEquals(0, stats.count(AdmissionStats.Result.BACKEND_OBSERVED));
  }

  @Test
  void anUnresolvedAddressIsOutsideTheNetworksAndIsNotLookedUp() {
    final AdmissionStats stats = new AdmissionStats();
    final ConnectionAdmission admission = admission(HandshakeHosts.Mode.ENFORCE, PRIVATE, stats);

    assertEquals(HandshakeHosts.Verdict.REFUSE, admission.checkBackend("named",
        InetSocketAddress.createUnresolved("backend.invalid", 25565)));
  }
}
