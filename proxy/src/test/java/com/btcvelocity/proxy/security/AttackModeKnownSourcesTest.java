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

import com.btcvelocity.proxy.security.HandshakeHosts.Verdict;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The attack mode judging the source of a connection against the networks that logged in. */
class AttackModeKnownSourcesTest {

  private static final InetAddress KNOWN = InetAddress.ofLiteral("203.0.113.9");
  private static final InetAddress SAME_NETWORK = InetAddress.ofLiteral("203.0.113.200");
  private static final InetAddress STRANGER = InetAddress.ofLiteral("198.51.100.7");

  private final AtomicLong now = new AtomicLong(1_700_000_000_000L);

  private AttackMode attack(final HandshakeHosts.Mode mode, final boolean only) {
    final AttackMode attack = new AttackMode(now::get, new AdmissionStats());
    attack.configure(new AttackModeSettings(mode, 0, 10_000, 60_000, 0, 0, 0, only, 100, 3_600_000));
    return attack;
  }

  @Test
  void nothingIsRefusedWhileTheModeIsNotOn() {
    final AttackMode attack = attack(HandshakeHosts.Mode.ENFORCE, true);
    attack.recordLogin(KNOWN);

    assertEquals(Verdict.ADMIT, attack.checkSource(STRANGER));
  }

  @Test
  void anUnknownNetworkIsRefusedAndAKnownOneAdmittedWhileEnforcing() {
    final AttackMode attack = attack(HandshakeHosts.Mode.ENFORCE, true);
    attack.recordLogin(KNOWN);
    attack.start();

    assertEquals(Verdict.ADMIT, attack.checkSource(KNOWN));
    assertEquals(Verdict.ADMIT, attack.checkSource(SAME_NETWORK));
    assertEquals(Verdict.REFUSE, attack.checkSource(STRANGER));
  }

  @Test
  void observeModeOnlyObservesTheUnknownNetwork() {
    final AttackMode attack = attack(HandshakeHosts.Mode.OBSERVE, true);
    attack.recordLogin(KNOWN);
    attack.start();

    assertEquals(Verdict.ADMIT, attack.checkSource(KNOWN));
    assertEquals(Verdict.OBSERVED, attack.checkSource(STRANGER));
  }

  @Test
  void nothingIsRefusedWhenKnownSourcesOnlyIsOffAndNothingIsKept() {
    final AttackMode attack = attack(HandshakeHosts.Mode.ENFORCE, false);
    attack.recordLogin(KNOWN);
    attack.start();

    assertEquals(Verdict.ADMIT, attack.checkSource(STRANGER));
    assertEquals(0, attack.knownSources().size());
  }

  @Test
  void theSetIsFrozenWhileTheAttackIsOnButAKnownNetworkIsStillRenewed() {
    final AttackMode attack = attack(HandshakeHosts.Mode.ENFORCE, true);
    attack.recordLogin(KNOWN);
    attack.start();

    attack.recordLogin(STRANGER);
    attack.recordLogin(SAME_NETWORK);

    assertEquals(1, attack.knownSources().size(), "the stranger is not added");
    assertEquals(Verdict.REFUSE, attack.checkSource(STRANGER), "its network is still unknown");
    assertEquals(Verdict.ADMIT, attack.checkSource(KNOWN));

    now.addAndGet(60_000);
    attack.recordLogin(STRANGER);

    assertEquals(2, attack.knownSources().size(), "added again once the attack is over");
  }

  @Test
  void theModeReturningToNormalLetsEveryoneInAgain() {
    final AttackMode attack = attack(HandshakeHosts.Mode.ENFORCE, true);
    attack.start();
    assertEquals(Verdict.REFUSE, attack.checkSource(STRANGER));

    now.addAndGet(60_000);

    assertEquals(Verdict.ADMIT, attack.checkSource(STRANGER));
  }

  @Test
  void aRestartDuringAnAttackKeepsTheNetworksThatLoggedInBefore(@TempDir final Path dir)
      throws IOException {
    final Path file = dir.resolve("known-sources.txt");
    final AttackMode before = attack(HandshakeHosts.Mode.ENFORCE, true);
    before.recordLogin(KNOWN);
    before.knownSources().saveIfChanged(file);

    final AttackMode after = attack(HandshakeHosts.Mode.ENFORCE, true);
    after.knownSources().load(file);
    after.start();

    assertEquals(Verdict.ADMIT, after.checkSource(SAME_NETWORK));
    assertEquals(Verdict.REFUSE, after.checkSource(STRANGER));
  }
}
