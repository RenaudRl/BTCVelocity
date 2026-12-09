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

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * How many network prefixes one account may have put in the {@link KnownSources} within the time to
 * live: a single account that logs in from thousands of networks cannot fill the set with them.
 *
 * <p>Memory is bounded by the caller's {@code maxAccounts} (the size of the set: every account
 * counted here holds a live prefix there). Not meant for the event-loop hot path: it is called once
 * per recorded login, takes a short lock, and does no I/O.
 */
final class AccountPrefixLimit {

  private final LongSupplier clockMillis;
  // Account to its prefixes and the time each was last recorded; guarded by "this".
  private final Map<UUID, Map<String, Long>> byAccount = new HashMap<>();

  AccountPrefixLimit(final LongSupplier clockMillis) {
    this.clockMillis = clockMillis;
  }

  /**
   * Whether this account may have this prefix recorded, and counts it if so.
   *
   * @param account the account that logged in
   * @param prefix the {@link KnownSources#prefixOf} of its address
   * @param maxPerAccount the most prefixes an account may hold
   * @param ttlMillis how long a prefix counts against the account
   * @param maxAccounts the most accounts tracked
   * @return {@code false} if the account already holds {@code maxPerAccount} other live prefixes
   */
  synchronized boolean allow(final UUID account, final String prefix, final int maxPerAccount,
      final long ttlMillis, final int maxAccounts) {
    final long now = this.clockMillis.getAsLong();
    final Map<String, Long> mine = this.byAccount.get(account);
    if (mine == null) {
      // shortcut: a full table is purged in O(n) at each new account; upgrade to a next-expiry
      // bound like KnownSources#dropExpired if a flood of new accounts ever shows it.
      if (this.byAccount.size() >= maxAccounts && !purge(now, ttlMillis, maxAccounts)) {
        return false;
      }
      this.byAccount.computeIfAbsent(account, key -> new HashMap<>()).put(prefix, now);
      return true;
    }
    mine.values().removeIf(last -> now - last >= ttlMillis);
    if (!mine.containsKey(prefix) && mine.size() >= maxPerAccount) {
      return false;
    }
    mine.put(prefix, now);
    return true;
  }

  private boolean purge(final long now, final long ttlMillis, final int maxAccounts) {
    this.byAccount.values().removeIf(prefixes -> {
      prefixes.values().removeIf(last -> now - last >= ttlMillis);
      return prefixes.isEmpty();
    });
    return this.byAccount.size() < maxAccounts;
  }
}
