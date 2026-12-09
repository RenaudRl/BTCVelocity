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

import com.btcvelocity.proxy.security.AdmissionStats.Result;
import java.net.InetAddress;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/**
 * The attack mode: switched on when enough distinct sources show signs of an attack, or by command,
 * back to normal on its own.
 */
class AttackModeTest {

  private static final int TRIGGER = 5;
  private static final long WINDOW = 10_000;
  private static final long DURATION = 60_000;

  private final AtomicLong now = new AtomicLong(1_000_000);
  private final AdmissionStats stats = new AdmissionStats();
  private final AttackMode attack = new AttackMode(now::get, stats);

  private AttackMode configured(final HandshakeHosts.Mode mode, final int trigger) {
    attack.configure(new AttackModeSettings(mode, trigger, WINDOW, DURATION, 0, 0, 0, false, 1, 1, 0, 1));
    stats.onRecord(attack::onEvent);
    return attack;
  }

  private int nextSource;

  /** The i-th client, each in a /24 of its own. */
  private static InetAddress source(final int i) {
    return InetAddress.ofLiteral("10." + (i >> 8 & 255) + "." + (i & 255) + ".7");
  }

  /** {@code times} events, each from a source of a network that has not been seen yet. */
  private void record(final Result result, final int times) {
    for (int i = 0; i < times; i++) {
      stats.record(result, source(nextSource++));
    }
  }

  @Test
  void aSingleSourceNeverSwitchesTheModeWhateverItDoes() {
    configured(HandshakeHosts.Mode.ENFORCE, TRIGGER);

    for (int i = 0; i < 1_000; i++) {
      stats.record(Result.RATE_LIMITED, source(0));
      stats.record(Result.HANDSHAKE_TIMEOUT, source(0));
      stats.record(Result.HOST_REFUSED, source(0));
    }

    assertFalse(attack.isActive());
    assertEquals(0, stats.count(Result.ATTACK_MODE_STARTED));
  }

  @Test
  void manyAddressesOfOneNetworkAreOneSource() {
    configured(HandshakeHosts.Mode.ENFORCE, TRIGGER);

    for (int i = 0; i < 250; i++) {
      stats.record(Result.RATE_LIMITED, InetAddress.ofLiteral("203.0.113." + i));
      // One /48 (an ISP hands out /64s): 250 subscribers' worth of addresses, still one source.
      stats.record(Result.RATE_LIMITED, InetAddress.ofLiteral("2001:db8:1:" + i + "::1"));
    }

    assertFalse(attack.isActive());
  }

  @Test
  void eventsWithoutASourceAreNotCounted() {
    configured(HandshakeHosts.Mode.ENFORCE, TRIGGER);

    for (int i = 0; i < 1_000; i++) {
      stats.record(Result.RATE_LIMITED);
    }

    assertFalse(attack.isActive());
  }

  @Test
  void aRefusedChannelIsNotASignOfAnAttack() {
    configured(HandshakeHosts.Mode.ENFORCE, TRIGGER);

    record(Result.CHANNEL_REFUSED, 100);

    assertFalse(attack.isActive(), "an authenticated player is cut off, not the network");
  }

  @Test
  void theSameSourceSeenTwiceInTheWindowCountsOnce() {
    configured(HandshakeHosts.Mode.ENFORCE, 3);

    stats.record(Result.RATE_LIMITED, source(1));
    stats.record(Result.HOST_REFUSED, source(1));
    stats.record(Result.RATE_LIMITED, source(2));
    assertFalse(attack.isActive());
    stats.record(Result.HANDSHAKE_TIMEOUT, source(3));

    assertTrue(attack.isActive());
  }

  @Test
  void eventsBelowTheThresholdLeaveTheModeOff() {
    configured(HandshakeHosts.Mode.ENFORCE, TRIGGER);

    record(Result.RATE_LIMITED, TRIGGER - 1);

    assertFalse(attack.isActive());
    assertEquals(0, stats.count(Result.ATTACK_MODE_STARTED));
  }

  @Test
  void reachingTheThresholdSwitchesTheModeOnAndCountsTheSwitchOnce() {
    configured(HandshakeHosts.Mode.ENFORCE, TRIGGER);

    record(Result.RATE_LIMITED, TRIGGER + 20);

    assertTrue(attack.isActive());
    assertTrue(attack.isTightening());
    assertEquals(1, stats.count(Result.ATTACK_MODE_STARTED));
  }

  @Test
  void eachOfTheThreeCountedEventsCountsTowardsTheThreshold() {
    configured(HandshakeHosts.Mode.ENFORCE, 3);

    stats.record(Result.RATE_LIMITED, source(1));
    stats.record(Result.HANDSHAKE_TIMEOUT, source(2));
    assertFalse(attack.isActive());
    stats.record(Result.HOST_REFUSED, source(3));

    assertTrue(attack.isActive());
  }

  @Test
  void outcomesThatAreNotAttackSignsAreNotCounted() {
    configured(HandshakeHosts.Mode.ENFORCE, 2);

    record(Result.HOST_OBSERVED, 10);
    record(Result.CHANNEL_OBSERVED, 10);
    record(Result.PACKET_LIMIT, 10);
    record(Result.DRAINING, 10);

    assertFalse(attack.isActive());
  }

  @Test
  void eventsSpreadOverMoreThanTheWindowDoNotAdd() {
    configured(HandshakeHosts.Mode.ENFORCE, TRIGGER);

    record(Result.RATE_LIMITED, TRIGGER - 1);
    now.addAndGet(WINDOW);
    record(Result.RATE_LIMITED, TRIGGER - 1);

    assertFalse(attack.isActive());
  }

  @Test
  void theModeReturnsToNormalOnItsOwnAfterTheDuration() {
    configured(HandshakeHosts.Mode.ENFORCE, TRIGGER);
    record(Result.RATE_LIMITED, TRIGGER);

    now.addAndGet(DURATION - 1);
    assertTrue(attack.isActive());
    now.addAndGet(1);

    assertFalse(attack.isActive());
    assertFalse(attack.isTightening());
    assertEquals(0, attack.status().remainingMillis());
  }

  @Test
  void anAttackThatContinuesKeepsTheModeOnWithoutCountingANewSwitch() {
    configured(HandshakeHosts.Mode.ENFORCE, TRIGGER);
    record(Result.RATE_LIMITED, TRIGGER);

    now.addAndGet(WINDOW);
    record(Result.RATE_LIMITED, TRIGGER);
    now.addAndGet(DURATION - 1);

    assertTrue(attack.isActive(), "the second wave renewed the duration");
    assertEquals(1, stats.count(Result.ATTACK_MODE_STARTED));
  }

  @Test
  void aThresholdOfZeroNeverSwitchesByItself() {
    configured(HandshakeHosts.Mode.ENFORCE, 0);

    record(Result.RATE_LIMITED, 10_000);

    assertFalse(attack.isActive());
  }

  @Test
  void theCommandSwitchesTheModeOnAndOffWhateverTheThreshold() {
    configured(HandshakeHosts.Mode.ENFORCE, 0);

    assertTrue(attack.start());
    assertTrue(attack.isActive());
    assertEquals(DURATION, attack.status().remainingMillis());
    assertEquals(1, stats.count(Result.ATTACK_MODE_STARTED));

    assertTrue(attack.stop());
    assertFalse(attack.isActive());
    assertFalse(attack.stop(), "nothing to stop");
  }

  @Test
  void observeModeSwitchesAndCountsButTightensNothing() {
    configured(HandshakeHosts.Mode.OBSERVE, TRIGGER);

    record(Result.RATE_LIMITED, TRIGGER);

    assertTrue(attack.isActive());
    assertFalse(attack.isTightening());
    assertEquals(1, stats.count(Result.ATTACK_MODE_STARTED));
    assertEquals(HandshakeHosts.Mode.OBSERVE, attack.status().mode());
  }

  @Test
  void aModeOffNeverSwitchesAndRefusesTheCommand() {
    configured(HandshakeHosts.Mode.OFF, TRIGGER);

    record(Result.RATE_LIMITED, 100);

    assertFalse(attack.isActive());
    assertFalse(attack.start());
    assertEquals(0, stats.count(Result.ATTACK_MODE_STARTED));
  }

  @Test
  void aReloadToOffEndsTheModeAtOnce() {
    configured(HandshakeHosts.Mode.ENFORCE, TRIGGER);
    attack.start();

    attack.configure(AttackModeSettings.OFF);

    assertFalse(attack.isActive());
  }
}
