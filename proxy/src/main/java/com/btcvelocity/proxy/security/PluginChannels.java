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

import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * The plugin-message channels a client may use towards the backends, and what to do with the
 * others. Same modes as {@link HandshakeHosts} (off, observe, enforce).
 *
 * <p>An entry is a full channel ({@code floodgate:skin}) or a namespace followed by a star
 * ({@code floodgate:*}): the star is only accepted at the end and matches any channel that starts
 * with what comes before it. Channels are compared in lower case.
 *
 * <p>Only a channel that no proxy plugin registered is judged: a registered one goes through
 * {@code PluginMessageEvent}, where its plugin decides. {@link HandshakeHosts.Verdict#REFUSE} here
 * means the packet is dropped, not the connection closed.
 *
 * <p>Immutable and thread-safe.
 */
public final class PluginChannels {

  /**
   * Vanilla, Floodgate and Geyser: what a client and a Bedrock player send. No {@code btc:} channel:
   * they only flow between the backends and the proxy, a client writing on one could be taken for
   * the proxy.
   */
  public static final List<String> DEFAULT_ALLOWED =
      List.of("minecraft:*", "floodgate:*", "geyser:*");

  /** What the shipped file listed before {@code btc:*} was dropped; see the migration. */
  public static final List<String> FORMER_DEFAULT_ALLOWED =
      List.of("minecraft:*", "floodgate:*", "geyser:*", "btc:*");

  private static final char WILDCARD = '*';

  private final HandshakeHosts.Mode mode;
  private final List<String> exact;
  private final List<String> prefixes;

  private PluginChannels(final HandshakeHosts.Mode mode, final List<String> exact,
      final List<String> prefixes) {
    this.mode = mode;
    this.exact = exact;
    this.prefixes = prefixes;
  }

  /**
   * Builds the policy.
   *
   * @param mode what to do with an unlisted channel
   * @param allowed the entries written in the configuration, each valid per {@link #isValidEntry}
   * @return the policy
   */
  public static PluginChannels of(final HandshakeHosts.Mode mode, final Collection<String> allowed) {
    final List<String> exact = allowed.stream().filter(e -> !isWildcard(e))
        .map(PluginChannels::normalize).toList();
    final List<String> prefixes = allowed.stream().filter(PluginChannels::isWildcard)
        .map(e -> normalize(e.substring(0, e.length() - 1))).toList();
    return new PluginChannels(mode, exact, prefixes);
  }

  /**
   * Whether a configuration entry can ever match: not blank, and a star only as the last character.
   *
   * @param entry the entry as written
   * @return {@code true} if it is usable
   */
  public static boolean isValidEntry(final String entry) {
    final String trimmed = entry.strip();
    if (trimmed.isEmpty()) {
      return false;
    }
    final int star = trimmed.indexOf(WILDCARD);
    return star < 0 || star == trimmed.length() - 1;
  }

  private static boolean isWildcard(final String entry) {
    return entry.strip().endsWith(String.valueOf(WILDCARD));
  }

  private static String normalize(final String channel) {
    return channel.strip().toLowerCase(Locale.ROOT);
  }

  public HandshakeHosts.Mode mode() {
    return this.mode;
  }

  /**
   * Whether the list holds an entry. With {@link HandshakeHosts.Mode#ENFORCE} an empty list would
   * drop every channel: the configuration is refused instead.
   *
   * @return {@code true} if no channel is allowed at all
   */
  public boolean isEmpty() {
    return this.exact.isEmpty() && this.prefixes.isEmpty();
  }

  /**
   * Judges a channel a client sent.
   *
   * @param channel the channel id of the plugin message
   * @return what to do with the packet
   */
  public HandshakeHosts.Verdict check(final String channel) {
    if (this.mode == HandshakeHosts.Mode.OFF) {
      return HandshakeHosts.Verdict.ADMIT;
    }
    final String id = normalize(channel);
    if (this.exact.contains(id) || this.prefixes.stream().anyMatch(id::startsWith)) {
      return HandshakeHosts.Verdict.ADMIT;
    }
    return this.mode == HandshakeHosts.Mode.ENFORCE
        ? HandshakeHosts.Verdict.REFUSE : HandshakeHosts.Verdict.OBSERVED;
  }
}
