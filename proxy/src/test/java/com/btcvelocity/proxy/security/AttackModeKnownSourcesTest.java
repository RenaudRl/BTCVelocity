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

import com.btcvelocity.proxy.security.HandshakeHosts.Verdict;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The attack mode judging the source of a connection against the networks that logged in. */
class AttackModeKnownSourcesTest {

  private static final InetAddress KNOWN = InetAddress.ofLiteral("203.0.113.9");
  private static final InetAddress SAME_NETWORK = InetAddress.ofLiteral("203.0.113.200");
  private static final InetAddress STRANGER = InetAddress.ofLiteral("198.51.100.7");
  private static final UUID ALICE = new UUID(0, 1);
  private static final UUID BOB = new UUID(0, 2);
  private static final long TTL = 3_600_000;
  private static final long MIN_PLAY_MS = 50;

  private final AtomicLong now = new AtomicLong(1_700_000_000_000L);

  private AttackMode attack(final HandshakeHosts.Mode mode, final boolean only) {
    return attack(mode, only, 0, 100);
  }

  private AttackMode attack(final HandshakeHosts.Mode mode, final boolean only,
      final long minPlayMillis, final int maxPerAccount) {
    final AttackMode attack = new AttackMode(now::get, new AdmissionStats());
    attack.configure(new AttackModeSettings(mode, 0, 10_000, 60_000, 0, 0, 0, only, 100, TTL, minPlayMillis,
        maxPerAccount));
    return attack;
  }

  private static InetAddress network(final int i) {
    return InetAddress.ofLiteral("203.0." + i + ".9");
  }

  @Test
  void anAccountRegistersAtMostTheConfiguredNumberOfNetworks() {
    final AttackMode attack = attack(HandshakeHosts.Mode.ENFORCE, true, 0, 2);

    attack.recordLogin(ALICE, network(1));
    attack.recordLogin(ALICE, network(2));
    attack.recordLogin(ALICE, network(3));
    attack.recordLogin(BOB, network(4));

    assertEquals(3, attack.knownSources().size());
    assertFalse(attack.knownSources().contains(network(3)), "a third network for the same account");
    assertTrue(attack.knownSources().contains(network(4)), "another account is not affected");
  }

  @Test
  void aNetworkTheAccountAlreadyHoldsIsRenewedAndNeverCountedTwice() {
    final AttackMode attack = attack(HandshakeHosts.Mode.ENFORCE, true, 0, 1);

    attack.recordLogin(ALICE, network(1));
    attack.recordLogin(ALICE, InetAddress.ofLiteral("203.0.1.200"));
    attack.recordLogin(ALICE, network(2));

    assertEquals(1, attack.knownSources().size());
    assertTrue(attack.knownSources().contains(network(1)));
  }

  @Test
  void theCapOfAnAccountFreesOnceItsNetworksHaveExpired() {
    final AttackMode attack = attack(HandshakeHosts.Mode.ENFORCE, true, 0, 1);
    attack.recordLogin(ALICE, network(1));

    now.addAndGet(TTL);
    attack.recordLogin(ALICE, network(2));

    assertTrue(attack.knownSources().contains(network(2)));
  }

  @Test
  void aLoginIsRecordedOnlyOnceThePlayerHasStayedConnectedLongEnough() throws InterruptedException {
    final AttackMode attack = attack(HandshakeHosts.Mode.ENFORCE, true, MIN_PLAY_MS, 100);
    final EmbeddedChannel channel = new EmbeddedChannel();

    attack.recordLoginAfterPlay(ALICE, KNOWN, channel);
    channel.runScheduledPendingTasks();
    assertEquals(0, attack.knownSources().size(), "logged in, but has not played yet");

    Thread.sleep(MIN_PLAY_MS * 3);
    channel.runScheduledPendingTasks();

    assertEquals(1, attack.knownSources().size());
    assertEquals(Verdict.ADMIT, attack.checkSource(KNOWN));
  }

  @Test
  void aPlayerWhoLeavesBeforeTheMinimumLeavesNoTrace() throws InterruptedException {
    final AttackMode attack = attack(HandshakeHosts.Mode.ENFORCE, true, MIN_PLAY_MS, 100);
    final EmbeddedChannel channel = new EmbeddedChannel();

    attack.recordLoginAfterPlay(ALICE, KNOWN, channel);
    channel.close();
    Thread.sleep(MIN_PLAY_MS * 3);
    channel.runScheduledPendingTasks();

    assertEquals(0, attack.knownSources().size());
  }

  @Test
  void aMinimumOfZeroRecordsAtLogin() {
    final AttackMode attack = attack(HandshakeHosts.Mode.ENFORCE, true, 0, 100);

    attack.recordLoginAfterPlay(ALICE, KNOWN, new EmbeddedChannel());

    assertEquals(1, attack.knownSources().size());
  }

  @Test
  void nothingIsScheduledWhileKnownSourcesOnlyIsOff() throws InterruptedException {
    final AttackMode attack = attack(HandshakeHosts.Mode.ENFORCE, false, MIN_PLAY_MS, 100);
    final EmbeddedChannel channel = new EmbeddedChannel();

    attack.recordLoginAfterPlay(ALICE, KNOWN, channel);
    Thread.sleep(MIN_PLAY_MS * 3);
    channel.runScheduledPendingTasks();

    assertEquals(0, attack.knownSources().size());
  }

  @Test
  void nothingIsRefusedWhileTheModeIsNotOn() {
    final AttackMode attack = attack(HandshakeHosts.Mode.ENFORCE, true);
    attack.recordLogin(ALICE, KNOWN);

    assertEquals(Verdict.ADMIT, attack.checkSource(STRANGER));
  }

  @Test
  void anUnknownNetworkIsRefusedAndAKnownOneAdmittedWhileEnforcing() {
    final AttackMode attack = attack(HandshakeHosts.Mode.ENFORCE, true);
    attack.recordLogin(ALICE, KNOWN);
    attack.start();

    assertEquals(Verdict.ADMIT, attack.checkSource(KNOWN));
    assertEquals(Verdict.ADMIT, attack.checkSource(SAME_NETWORK));
    assertEquals(Verdict.REFUSE, attack.checkSource(STRANGER));
  }

  @Test
  void observeModeOnlyObservesTheUnknownNetwork() {
    final AttackMode attack = attack(HandshakeHosts.Mode.OBSERVE, true);
    attack.recordLogin(ALICE, KNOWN);
    attack.start();

    assertEquals(Verdict.ADMIT, attack.checkSource(KNOWN));
    assertEquals(Verdict.OBSERVED, attack.checkSource(STRANGER));
  }

  @Test
  void nothingIsRefusedWhenKnownSourcesOnlyIsOffAndNothingIsKept() {
    final AttackMode attack = attack(HandshakeHosts.Mode.ENFORCE, false);
    attack.recordLogin(ALICE, KNOWN);
    attack.start();

    assertEquals(Verdict.ADMIT, attack.checkSource(STRANGER));
    assertEquals(0, attack.knownSources().size());
  }

  @Test
  void theSetIsFrozenWhileTheAttackIsOnButAKnownNetworkIsStillRenewed() {
    final AttackMode attack = attack(HandshakeHosts.Mode.ENFORCE, true);
    attack.recordLogin(ALICE, KNOWN);
    attack.start();

    attack.recordLogin(ALICE, STRANGER);
    attack.recordLogin(ALICE, SAME_NETWORK);

    assertEquals(1, attack.knownSources().size(), "the stranger is not added");
    assertEquals(Verdict.REFUSE, attack.checkSource(STRANGER), "its network is still unknown");
    assertEquals(Verdict.ADMIT, attack.checkSource(KNOWN));

    now.addAndGet(60_000);
    attack.recordLogin(ALICE, STRANGER);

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
    before.recordLogin(ALICE, KNOWN);
    before.knownSources().saveIfChanged(file);

    final AttackMode after = attack(HandshakeHosts.Mode.ENFORCE, true);
    after.knownSources().load(file);
    after.start();

    assertEquals(Verdict.ADMIT, after.checkSource(SAME_NETWORK));
    assertEquals(Verdict.REFUSE, after.checkSource(STRANGER));
  }
}
