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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** What the attack mode changes in the connection checks, and only when it enforces. */
class ConnectionAdmissionAttackTest {

  private static final long DURATION = 60_000;
  private static final InetAddress CLIENT = InetAddress.ofLiteral("203.0.113.9");

  private final AtomicLong now = new AtomicLong(1_000_000);
  private final AdmissionStats stats = new AdmissionStats();
  private final AttackMode attack = new AttackMode(now::get, stats);

  private ConnectionAdmission admission(final HandshakeHosts.Mode mode, final int usualLimit,
      final long usualHandshakeMs, final long attackHandshakeMs, final long attackLoginMs,
      final int attackLimit) {
    attack.configure(new AttackModeSettings(mode, 0, 10_000, DURATION, attackHandshakeMs,
        attackLoginMs, attackLimit, false, 1, 1, 0, 1));
    return new ConnectionAdmission(HandshakeHosts.of(HandshakeHosts.Mode.OFF, List.of(), List.of()),
        PluginChannels.of(HandshakeHosts.Mode.OFF, List.of()),
        BackendAddresses.of(HandshakeHosts.Mode.OFF, List.of()),
        Ratelimiters.createWindowed(usualLimit, 600_000, 1000),
        Ratelimiters.createWindowed(attackLimit, 600_000, 1000),
        TrustedProxies.parse(List.of()), usualHandshakeMs, stats, attack);
  }

  @Test
  void theConnectionRateIsTightenedOnlyWhileTheModeEnforces() {
    final ConnectionAdmission admission =
        admission(HandshakeHosts.Mode.ENFORCE, 100, 0, 0, 0, 1);

    assertTrue(admission.admitConnection(CLIENT));
    assertTrue(admission.admitConnection(CLIENT), "normal times: the usual limit of 100");

    attack.start();
    assertTrue(admission.admitConnection(CLIENT), "first connection of the attack limiter");
    assertFalse(admission.admitConnection(CLIENT), "second one: over the attack limit of 1");
    assertEquals(1, stats.count(AdmissionStats.Result.RATE_LIMITED));
  }

  @Test
  void observeModeTightensNothing() {
    final ConnectionAdmission admission =
        admission(HandshakeHosts.Mode.OBSERVE, 100, 0, 2_000, 5_000, 1);
    attack.start();

    for (int i = 0; i < 10; i++) {
      assertTrue(admission.admitConnection(CLIENT));
    }
    assertEquals(0, admission.handshakeTimeoutMillis());
    assertEquals(30_000, admission.loginTimeoutMillis(30_000));
  }

  @Test
  void theUsualValuesComeBackWhenTheModeReturnsToNormal() {
    final ConnectionAdmission admission =
        admission(HandshakeHosts.Mode.ENFORCE, 100, 0, 2_000, 5_000, 1);
    attack.start();
    assertEquals(2_000, admission.handshakeTimeoutMillis());

    now.addAndGet(DURATION);

    assertEquals(0, admission.handshakeTimeoutMillis());
    assertEquals(30_000, admission.loginTimeoutMillis(30_000));
    assertTrue(admission.admitConnection(CLIENT));
    assertTrue(admission.admitConnection(CLIENT));
  }

  @Test
  void theHandshakeDeadlineIsTightenedButNeverLoosened() {
    ConnectionAdmission admission = admission(HandshakeHosts.Mode.ENFORCE, 0, 0, 2_000, 0, 0);
    assertEquals(0, admission.handshakeTimeoutMillis(), "normal times");
    attack.start();
    assertEquals(2_000, admission.handshakeTimeoutMillis(), "no usual deadline: the attack one");

    admission = admission(HandshakeHosts.Mode.ENFORCE, 0, 5_000, 2_000, 0, 0);
    assertEquals(2_000, admission.handshakeTimeoutMillis(), "tighter than the usual 5000");

    admission = admission(HandshakeHosts.Mode.ENFORCE, 0, 1_000, 2_000, 0, 0);
    assertEquals(1_000, admission.handshakeTimeoutMillis(), "the usual 1000 is already tighter");

    admission = admission(HandshakeHosts.Mode.ENFORCE, 0, 5_000, 0, 0, 0);
    assertEquals(5_000, admission.handshakeTimeoutMillis(), "0 = not tightened");
  }

  @Test
  void theLoginDeadlineIsTightenedButNeverLoosened() {
    final ConnectionAdmission admission =
        admission(HandshakeHosts.Mode.ENFORCE, 0, 0, 0, 10_000, 0);
    assertEquals(30_000, admission.loginTimeoutMillis(30_000), "normal times");
    attack.start();

    assertEquals(10_000, admission.loginTimeoutMillis(30_000));
    assertEquals(4_000, admission.loginTimeoutMillis(4_000), "already tighter");
    assertEquals(10_000, admission.loginTimeoutMillis(0), "no usual deadline: the attack one");
  }

  private ConnectionAdmission knownSourcesOnly(final HandshakeHosts.Mode mode,
      final String exempt) {
    attack.configure(new AttackModeSettings(mode, 0, 10_000, DURATION, 0, 0, 0, true, 100, DURATION, 0, 100));
    return new ConnectionAdmission(HandshakeHosts.of(HandshakeHosts.Mode.OFF, List.of(), List.of()),
        PluginChannels.of(HandshakeHosts.Mode.OFF, List.of()),
        BackendAddresses.of(HandshakeHosts.Mode.OFF, List.of()),
        Ratelimiters.createWindowed(0, 1, 1), Ratelimiters.createWindowed(0, 1, 1),
        TrustedProxies.parse(List.of(exempt)), 0, stats, attack);
  }

  @Test
  void anUnknownNetworkIsRefusedAndCountedWhileTheModeEnforcesKnownSourcesOnly() {
    final ConnectionAdmission admission =
        knownSourcesOnly(HandshakeHosts.Mode.ENFORCE, "192.0.2.0/24");
    attack.recordLogin(new UUID(0, 1), CLIENT);
    final InetAddress stranger = InetAddress.ofLiteral("198.51.100.7");

    assertTrue(admission.admitConnection(stranger), "normal times: everyone");
    attack.start();

    assertTrue(admission.admitConnection(InetAddress.ofLiteral("203.0.113.77")), "known network");
    assertFalse(admission.admitConnection(stranger));
    assertFalse(admission.admitConnection(stranger));
    assertEquals(2, stats.count(AdmissionStats.Result.SOURCE_REFUSED));
    assertEquals(0, stats.count(AdmissionStats.Result.RATE_LIMITED));
    assertTrue(admission.admitConnection(InetAddress.ofLiteral("192.0.2.5")), "exempt source");
  }

  @Test
  void observeModeAdmitsTheUnknownNetworkAndCountsIt() {
    final ConnectionAdmission admission =
        knownSourcesOnly(HandshakeHosts.Mode.OBSERVE, "192.0.2.0/24");
    attack.start();

    assertTrue(admission.admitConnection(InetAddress.ofLiteral("198.51.100.7")));
    assertEquals(1, stats.count(AdmissionStats.Result.SOURCE_OBSERVED));
    assertEquals(0, stats.count(AdmissionStats.Result.SOURCE_REFUSED));
  }
}
