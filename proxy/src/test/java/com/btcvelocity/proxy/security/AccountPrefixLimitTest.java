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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** The per-account cap on recorded networks: bounded, never a way to keep real players out. */
class AccountPrefixLimitTest {

  private static final long TTL = 3_600_000;
  private static final UUID ALICE = new UUID(0, 1);

  private final AtomicLong now = new AtomicLong(1_700_000_000_000L);
  private final AccountPrefixLimit limit = new AccountPrefixLimit(now::get);

  private boolean record(final UUID account, final String prefix, final int perAccount,
      final int maxPrefixes) {
    return limit.tryRecord(account, prefix, perAccount, TTL, maxPrefixes, () -> true);
  }

  @Test
  void anAccountHoldsAtMostTheConfiguredNumberOfPrefixes() {
    assertTrue(record(ALICE, "p1", 2, 100));
    assertTrue(record(ALICE, "p2", 2, 100));
    assertFalse(record(ALICE, "p3", 2, 100));
    assertTrue(record(ALICE, "p1", 2, 100), "a prefix it already holds is renewed, not counted twice");
    assertTrue(record(new UUID(0, 2), "p3", 2, 100), "another account is not affected");
  }

  @Test
  void aPrefixIsForgottenAfterTheTtl() {
    assertTrue(record(ALICE, "p1", 1, 100));
    assertFalse(record(ALICE, "p2", 1, 100));

    now.addAndGet(TTL);

    assertTrue(record(ALICE, "p2", 1, 100));
  }

  @Test
  void aPrefixTheSetRefusedIsNotChargedToTheAccount() {
    assertFalse(limit.tryRecord(ALICE, "p1", 1, TTL, 100, () -> false), "the set was full");

    assertTrue(record(ALICE, "p2", 1, 100), "nothing was stored, so nothing counts");
  }

  @Test
  void aFullTableForgetsTheLeastRecentAccountInsteadOfRefusingTheNewOne() {
    assertTrue(record(ALICE, "p1", 1, 1));
    UUID last = ALICE;
    for (int i = 1; i <= AccountPrefixLimit.ACCOUNTS_PER_PREFIX; i++) {
      last = new UUID(0, 100 + i);
      assertTrue(record(last, "p1", 1, 1), "account " + i + " is not refused, whatever the table holds");
    }

    assertFalse(record(last, "p2", 1, 1), "the most recent account is still capped");
    assertTrue(record(ALICE, "p2", 1, 1), "the oldest was forgotten to make room");
  }
}
