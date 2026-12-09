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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * How many network prefixes one account may have put in the {@link KnownSources} within the time to
 * live: a single account that logs in from thousands of networks cannot fill the set with them.
 *
 * <p>Not meant for the event-loop hot path: it is called once per recorded login, takes a short
 * lock, and does no I/O.
 */
final class AccountPrefixLimit {

  /** The table holds this many accounts per prefix the set can hold. */
  static final int ACCOUNTS_PER_PREFIX = 4;

  private final LongSupplier clockMillis;
  // Account to its prefixes and the time each was last recorded; guarded by "this".
  private final Map<UUID, Map<String, Long>> byAccount = new LinkedHashMap<>();

  AccountPrefixLimit(final LongSupplier clockMillis) {
    this.clockMillis = clockMillis;
  }

  /**
   * Records a prefix for an account if the account is within its cap, by calling {@code store}.
   * The account is charged only if {@code store} held the prefix, and the check and the charge are
   * one step, so concurrent logins of the same account cannot both pass the cap.
   *
   * @param account the account that logged in
   * @param prefix the {@link KnownSources#prefixOf} of its address
   * @param maxPerAccount the most prefixes an account may hold
   * @param ttlMillis how long a prefix counts against the account
   * @param maxPrefixes the size of the known-sources set, from which the size of this table follows
   * @param store puts the prefix in the set; {@code false} if the set refused it
   * @return {@code true} if the prefix was stored
   */
  synchronized boolean tryRecord(final UUID account, final String prefix, final int maxPerAccount,
      final long ttlMillis, final int maxPrefixes, final BooleanSupplier store) {
    final long now = this.clockMillis.getAsLong();
    // Removed and put back below: the map keeps the least recently recorded account first.
    final Map<String, Long> mine = this.byAccount.remove(account);
    if (mine != null) {
      mine.values().removeIf(last -> now - last >= ttlMillis);
      if (!mine.containsKey(prefix) && mine.size() >= maxPerAccount) {
        this.byAccount.put(account, mine);
        return false;
      }
    }
    final boolean stored = store.getAsBoolean();
    if (stored || mine != null) {
      final Map<String, Long> charged = mine != null ? mine : new HashMap<>();
      if (stored) {
        charged.put(prefix, now);
      }
      this.byAccount.put(account, charged);
    }
    // A full table forgets its least recently recorded account rather than refusing a new one: a
    // flood of throwaway accounts only frees the cap of the oldest, it never keeps a player out.
    final long maxAccounts = (long) maxPrefixes * ACCOUNTS_PER_PREFIX;
    while (this.byAccount.size() > maxAccounts) {
      final var oldest = this.byAccount.keySet().iterator();
      oldest.next();
      oldest.remove();
    }
    return stored;
  }
}
