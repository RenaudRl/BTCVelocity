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

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;

/**
 * The networks a backend registered at run time (through {@code ProxyServer#registerServer}, as
 * btc-cloudnet-registry does) may live in. A service address published by CloudNet is taken as it
 * comes: a compromised node channel or a mis-published service could otherwise point players, and
 * the forwarding secret, at any host.
 *
 * <p>An empty list means every address is accepted, whatever the mode (the behaviour before this
 * list existed). The address must be a literal: an unresolved one is never looked up (no DNS on the
 * registering thread) and counts as outside the list. Servers written in {@code velocity.toml} are
 * not judged.
 *
 * <p>Same modes as {@link HandshakeHosts}; {@link HandshakeHosts.Verdict#REFUSE} here means the
 * registration is refused.
 *
 * <p>Immutable and thread-safe.
 */
public final class BackendAddresses {

  private final HandshakeHosts.Mode mode;
  private final TrustedProxies networks;
  private final boolean unrestricted;

  private BackendAddresses(final HandshakeHosts.Mode mode, final TrustedProxies networks,
      final boolean unrestricted) {
    this.mode = mode;
    this.networks = networks;
    this.unrestricted = unrestricted;
  }

  /**
   * Builds the policy.
   *
   * @param mode what to do with an address outside the list
   * @param allowed the networks as written in the configuration (address or CIDR)
   * @return the policy
   */
  public static BackendAddresses of(final HandshakeHosts.Mode mode, final List<String> allowed) {
    return new BackendAddresses(mode, TrustedProxies.parse(allowed), allowed.isEmpty());
  }

  public HandshakeHosts.Mode mode() {
    return this.mode;
  }

  /**
   * Whether no network is listed, which admits every address.
   *
   * @return {@code true} if the list is empty
   */
  public boolean isUnrestricted() {
    return this.unrestricted;
  }

  /**
   * Judges the address of a backend being registered.
   *
   * @param address the address of the server
   * @return what to do with the registration
   */
  public HandshakeHosts.Verdict check(final InetSocketAddress address) {
    if (this.mode == HandshakeHosts.Mode.OFF || this.unrestricted) {
      return HandshakeHosts.Verdict.ADMIT;
    }
    final InetAddress literal = address.getAddress();
    if (literal != null && this.networks.contains(literal)) {
      return HandshakeHosts.Verdict.ADMIT;
    }
    return this.mode == HandshakeHosts.Mode.ENFORCE
        ? HandshakeHosts.Verdict.REFUSE : HandshakeHosts.Verdict.OBSERVED;
  }

  /**
   * The entries that were not understood, for the configuration check to report.
   *
   * @return the rejected entries, as written
   */
  public List<String> invalidEntries() {
    return this.networks.invalidEntries();
  }
}
