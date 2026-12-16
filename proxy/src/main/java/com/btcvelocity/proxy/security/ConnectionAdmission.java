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

import com.velocitypowered.proxy.util.ratelimit.Ratelimiter;
import com.velocitypowered.proxy.util.ratelimit.Ratelimiters;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * The checks made on a connection before the proxy spends an event on it.
 *
 * <p>One instance per configuration (rebuilt on reload); the counters live in {@link AdmissionStats}
 * and survive it. Thread-safe: called from every Netty worker.
 */
public final class ConnectionAdmission {

  private static final Logger LOGGER = LogManager.getLogger(ConnectionAdmission.class);

  // Bounds the log, not the behaviour: a scanner can send a new host (or channel) every time.
  private static final int MAX_LOGGED_HOSTS = 50;
  private static final int MAX_LOGGED_HOST_LENGTH = 64;

  /**
   * IPv6 bits that identify one subscriber: a /64 is what an ISP hands out to a single line.
   *
   * <p>Deliberately finer than the /48 of {@link KnownSources}: a /48 is a whole site, and a mobile
   * carrier or a hosting provider puts thousands of unrelated players in one, so a /48 budget would
   * lock them out together. The gap lets one client of a known /48 rotate its /64 to dodge this
   * limit; that is only reachable over IPv6, which the proxy does not listen on in production
   * (IPv4 bind). Revisit with a second limit at the /48 if the proxy ever listens on IPv6.
   */
  private static final int IPV6_LIMIT_PREFIX_BYTES = 8;

  private final HandshakeHosts hosts;
  private final PluginChannels channels;
  private final BackendAddresses backends;
  private final Ratelimiter<InetAddress> connectionLimiter;
  private final Ratelimiter<InetAddress> attackConnectionLimiter;
  private final TrustedProxies connectionExempt;
  private final long handshakeTimeoutMillis;
  private final AdmissionStats stats;
  private final AttackMode attackMode;
  private final Set<String> loggedHosts = ConcurrentHashMap.newKeySet();
  private final Set<String> loggedChannels = ConcurrentHashMap.newKeySet();
  private final Set<String> loggedBackends = ConcurrentHashMap.newKeySet();
  private final AtomicBoolean channelRefusalWarned = new AtomicBoolean();
  private final AtomicBoolean channelCapWarned = new AtomicBoolean();
  private final AtomicBoolean refusalWarned = new AtomicBoolean();
  private final AtomicBoolean observeCapWarned = new AtomicBoolean();
  private final AtomicBoolean rateWarned = new AtomicBoolean();
  private final AtomicBoolean sourceWarned = new AtomicBoolean();
  private final AtomicBoolean timeoutWarned = new AtomicBoolean();
  private final AtomicBoolean packetLimitWarned = new AtomicBoolean();

  /**
   * Creates the checks of one configuration.
   *
   * @param hosts the handshake host policy
   * @param connectionLimiter how many connections a source may open per window (keyed by
   *                          {@link #limitKey}); a no-op limiter turns the limit off
   * @param connectionExempt sources never limited
   * @param handshakeTimeoutMillis how long a connection may take to send its handshake; 0 = no
   *                               deadline
   * @param stats the counters to feed
   */
  public ConnectionAdmission(final HandshakeHosts hosts,
      final Ratelimiter<InetAddress> connectionLimiter, final TrustedProxies connectionExempt,
      final long handshakeTimeoutMillis, final AdmissionStats stats) {
    this(hosts, PluginChannels.of(HandshakeHosts.Mode.OFF, List.of()),
        BackendAddresses.of(HandshakeHosts.Mode.OFF, List.of()), connectionLimiter,
        connectionExempt, handshakeTimeoutMillis, stats);
  }

  /**
   * Creates the checks of one configuration, with every policy.
   *
   * @param hosts the handshake host policy
   * @param channels the plugin channels a client may use
   * @param backends the networks a backend registered at run time may live in
   * @param connectionLimiter see the shorter constructor
   * @param connectionExempt see the shorter constructor
   * @param handshakeTimeoutMillis see the shorter constructor
   * @param stats the counters to feed
   */
  public ConnectionAdmission(final HandshakeHosts hosts, final PluginChannels channels,
      final BackendAddresses backends, final Ratelimiter<InetAddress> connectionLimiter,
      final TrustedProxies connectionExempt, final long handshakeTimeoutMillis,
      final AdmissionStats stats) {
    this(hosts, channels, backends, connectionLimiter, connectionLimiter, connectionExempt,
        handshakeTimeoutMillis, stats, new AttackMode(System::currentTimeMillis, stats));
  }

  /**
   * Creates the checks of one configuration, with every policy and the attack mode they obey.
   *
   * @param hosts the handshake host policy
   * @param channels the plugin channels a client may use
   * @param backends the networks a backend registered at run time may live in
   * @param connectionLimiter see the shorter constructor
   * @param attackConnectionLimiter the limiter used instead of {@code connectionLimiter} while the
   *                                attack mode tightens (the same instance to keep the usual one)
   * @param connectionExempt see the shorter constructor
   * @param handshakeTimeoutMillis see the shorter constructor
   * @param stats the counters to feed
   * @param attackMode the proxy's attack mode, owned by the server
   */
  public ConnectionAdmission(final HandshakeHosts hosts, final PluginChannels channels,
      final BackendAddresses backends, final Ratelimiter<InetAddress> connectionLimiter,
      final Ratelimiter<InetAddress> attackConnectionLimiter, final TrustedProxies connectionExempt,
      final long handshakeTimeoutMillis, final AdmissionStats stats, final AttackMode attackMode) {
    this.hosts = hosts;
    this.channels = channels;
    this.backends = backends;
    this.connectionLimiter = connectionLimiter;
    this.attackConnectionLimiter = attackConnectionLimiter;
    this.connectionExempt = connectionExempt;
    this.handshakeTimeoutMillis = handshakeTimeoutMillis;
    this.stats = stats;
    this.attackMode = attackMode;
  }

  /**
   * Host policy only: no connection limit, no handshake deadline.
   *
   * @param hosts the handshake host policy
   * @param stats the counters to feed
   */
  public ConnectionAdmission(final HandshakeHosts hosts, final AdmissionStats stats) {
    this(hosts, Ratelimiters.createWindowed(0, 0, 0), TrustedProxies.parse(List.of()), 0, stats);
  }

  public AdmissionStats stats() {
    return this.stats;
  }

  /**
   * How long a connection may take to send its handshake: the configured deadline, tightened while
   * the attack mode tightens.
   *
   * @return milliseconds, 0 when there is no deadline
   */
  public long handshakeTimeoutMillis() {
    return this.attackMode.handshakeTimeoutMillis(this.handshakeTimeoutMillis);
  }

  /**
   * How long a connection that has sent its handshake may take to finish the login.
   *
   * @param normalMillis the usual deadline, 0 = none
   * @return milliseconds, 0 when there is no deadline
   */
  public long loginTimeoutMillis(final long normalMillis) {
    return this.attackMode.loginTimeoutMillis(normalMillis);
  }

  /**
   * Counts a new connection of a source against its window. Every connection counts, a status ping
   * as much as a login: the point is the volume, not what is asked.
   *
   * @param source the client address, after PROXY protocol resolution when it is in use
   * @return {@code false} if the source opened too many connections: close this one
   */
  public boolean admitConnection(final InetAddress source) {
    if (this.connectionExempt.contains(source)) {
      return true;
    }
    if (!admitKnownSource(source)) {
      return false;
    }
    final Ratelimiter<InetAddress> limiter =
        this.attackMode.isTightening() ? this.attackConnectionLimiter : this.connectionLimiter;
    if (limiter.attempt(limitKey(source))) {
      return true;
    }
    this.stats.record(AdmissionStats.Result.RATE_LIMITED, source);
    if (this.rateWarned.compareAndSet(false, true)) {
      LOGGER.warn("Connection rate limit reached by {}: closing its connections until the window "
          + "ends (connection-rate-limit, or attack-connection-rate-limit during an attack; further "
          + "ones are logged at debug)", LogAddress.mask(source));
    } else if (LOGGER.isDebugEnabled()) {
      LOGGER.debug("Connection rate limit reached by {}", LogAddress.mask(source));
    }
    return false;
  }

  // Not counted towards the attack threshold (see AttackMode#isAttackSign): refusing the strangers
  // of an attack must not keep the attack going on its own.
  private boolean admitKnownSource(final InetAddress source) {
    final HandshakeHosts.Verdict verdict = this.attackMode.checkSource(source);
    switch (verdict) {
      case OBSERVED -> this.stats.record(AdmissionStats.Result.SOURCE_OBSERVED);
      case REFUSE -> this.stats.record(AdmissionStats.Result.SOURCE_REFUSED);
      default -> { }
    }
    if (verdict != HandshakeHosts.Verdict.ADMIT && this.sourceWarned.compareAndSet(false, true)) {
      LOGGER.warn("Attack mode: {} has no recent login from its network (attack-known-sources-only; "
          + "{}; further ones are only counted, see btc_proxy_admission_total)",
          LogAddress.mask(source), verdict == HandshakeHosts.Verdict.REFUSE
              ? "connection closed" : "observe mode, connection admitted");
    }
    return verdict != HandshakeHosts.Verdict.REFUSE;
  }

  /**
   * Counts a connection closed for being late with its handshake.
   *
   * @param source the client address, or {@code null} if it is not an IP address
   */
  public void recordHandshakeTimeout(final @Nullable InetAddress source) {
    this.stats.record(AdmissionStats.Result.HANDSHAKE_TIMEOUT, source);
    if (this.timeoutWarned.compareAndSet(false, true)) {
      LOGGER.warn("Closing a connection that did not send its handshake within {} ms "
          + "(handshake-timeout-ms; further ones are not logged, see btc_proxy_admission_total)",
          this.handshakeTimeoutMillis);
    }
  }

  /**
   * Counts and logs a connection closed by the packet limiter: a warning the first time (so a limit
   * set too low is noticed), debug after that, since a flood would fill the log.
   *
   * @param remote the client address (masked in the log)
   * @param player the player's name once the connection has one, otherwise {@code null}
   */
  public void recordPacketLimit(final SocketAddress remote, final @Nullable String player) {
    this.stats.record(AdmissionStats.Result.PACKET_LIMIT);
    final String who = player == null ? "an unidentified connection" : "player " + printable(player);
    if (this.packetLimitWarned.compareAndSet(false, true)) {
      LOGGER.warn("Packet limit reached by {} from {}: closing the connection ([packet-limiter] "
          + "packets-per-second, bytes-per-second; further ones are logged at debug)",
          who, LogAddress.of(remote));
    } else if (LOGGER.isDebugEnabled()) {
      LOGGER.debug("Packet limit reached by {} from {}", who, LogAddress.of(remote));
    }
  }

  /**
   * What a source is counted as: its IPv4 address, or the /64 of an IPv6 one (a single line owns
   * 2^64 addresses, counting them one by one would limit nothing).
   *
   * @param source the client address
   * @return the address to count
   */
  static InetAddress limitKey(final InetAddress source) {
    final byte[] bytes = source.getAddress();
    if (bytes.length != 16) {
      return source;
    }
    final byte[] masked = new byte[16];
    System.arraycopy(bytes, 0, masked, 0, IPV6_LIMIT_PREFIX_BYTES);
    try {
      return InetAddress.getByAddress(masked);
    } catch (final UnknownHostException impossible) {
      throw new IllegalStateException("an address of 16 bytes", impossible);
    }
  }

  /**
   * Judges the host of a handshake, counts and logs what is outside the list.
   *
   * @param serverAddress the host as it came in the handshake packet
   * @param exempt whether this connection is not judged (the Geyser listener: Geyser sends the
   *               address it was configured with, not a public name)
   * @param source the client address, or {@code null} if it is not an IP address
   * @return {@link HandshakeHosts.Verdict#REFUSE} if the connection must be closed
   */
  public HandshakeHosts.Verdict checkHost(final String serverAddress, final boolean exempt,
      final @Nullable InetAddress source) {
    if (exempt) {
      return HandshakeHosts.Verdict.ADMIT;
    }
    final HandshakeHosts.Verdict verdict = this.hosts.check(serverAddress);
    switch (verdict) {
      case OBSERVED -> {
        this.stats.record(AdmissionStats.Result.HOST_OBSERVED);
        logObserved(serverAddress);
      }
      case REFUSE -> {
        this.stats.record(AdmissionStats.Result.HOST_REFUSED, source);
        logRefused(serverAddress);
      }
      default -> { }
    }
    return verdict;
  }

  /**
   * Judges the channel of a client plugin message that no proxy plugin registered, counts and logs
   * what is outside the list.
   *
   * @param channel the channel id of the packet
   * @return {@link HandshakeHosts.Verdict#REFUSE} if the packet must be dropped
   */
  public HandshakeHosts.Verdict checkChannel(final String channel) {
    final HandshakeHosts.Verdict verdict = this.channels.check(channel);
    switch (verdict) {
      case OBSERVED -> {
        this.stats.record(AdmissionStats.Result.CHANNEL_OBSERVED);
        logObservedChannel(channel);
      }
      case REFUSE -> {
        this.stats.record(AdmissionStats.Result.CHANNEL_REFUSED);
        logRefusedChannel(channel);
      }
      default -> { }
    }
    return verdict;
  }

  /**
   * Judges the address of a backend being registered at run time, counts and logs what is outside
   * the list.
   *
   * @param name the server name, for the log
   * @param address the address of the server
   * @return {@link HandshakeHosts.Verdict#REFUSE} if the registration must be refused
   */
  public HandshakeHosts.Verdict checkBackend(final String name, final InetSocketAddress address) {
    final HandshakeHosts.Verdict verdict = this.backends.check(address);
    switch (verdict) {
      case OBSERVED -> {
        this.stats.record(AdmissionStats.Result.BACKEND_OBSERVED);
        logBackend(name, address, "observe mode, registered anyway");
      }
      case REFUSE -> {
        this.stats.record(AdmissionStats.Result.BACKEND_REFUSED);
        logBackend(name, address, "registration refused");
      }
      default -> { }
    }
    return verdict;
  }

  // A plugin re-registers on every update (CloudNet publishes one every few seconds): once per
  // server name, bounded, so that a persistent misconfiguration does not fill the log.
  private void logBackend(final String name, final InetSocketAddress address, final String outcome) {
    if (this.loggedBackends.size() < MAX_LOGGED_HOSTS && this.loggedBackends.add(printable(name))) {
      LOGGER.warn("Backend '{}' registered at {} is outside backend-allowed-networks ({})",
          printable(name), address, outcome);
    }
  }

  private void logObservedChannel(final String channel) {
    final String id = printable(channel);
    if (this.loggedChannels.size() < MAX_LOGGED_HOSTS) {
      if (this.loggedChannels.add(id)) {
        LOGGER.info("Plugin channel '{}' is not in plugin-channel-allowed (observe mode, message "
            + "relayed; each channel is logged once)", id);
      }
    } else if (this.channelCapWarned.compareAndSet(false, true)) {
      LOGGER.info("More than {} different unlisted plugin channels seen: further ones are only "
          + "counted (btc_proxy_admission_total)", MAX_LOGGED_HOSTS);
    }
  }

  private void logRefusedChannel(final String channel) {
    // Same reasoning as for hosts: the first refusal at warn, then debug, a client can send a new
    // channel with every packet.
    if (this.channelRefusalWarned.compareAndSet(false, true)) {
      LOGGER.warn("Dropping a client message on plugin channel '{}': not in plugin-channel-allowed "
          + "(further drops are logged at debug)", printable(channel));
    } else if (LOGGER.isDebugEnabled()) {
      LOGGER.debug("Dropping a client message on plugin channel '{}'", printable(channel));
    }
  }

  private void logObserved(final String serverAddress) {
    // Compared form, so "Play.Example.com" and "play.example.com." are one line.
    final String host = printable(HandshakeHosts.normalize(serverAddress));
    if (this.loggedHosts.size() < MAX_LOGGED_HOSTS) {
      if (this.loggedHosts.add(host)) {
        LOGGER.info("Handshake host '{}' is not in handshake-allowed-hosts or forced-hosts "
            + "(observe mode, connection admitted; each host is logged once)", host);
      }
    } else if (this.observeCapWarned.compareAndSet(false, true)) {
      LOGGER.info("More than {} different unlisted handshake hosts seen: further ones are only "
          + "counted (btc_proxy_admission_total)", MAX_LOGGED_HOSTS);
    }
  }

  private void logRefused(final String serverAddress) {
    final String host = printable(serverAddress);
    // First refusal at warn so a wrong list is visible; later ones at debug, since anyone can
    // open connections and fill the log.
    if (this.refusalWarned.compareAndSet(false, true)) {
      LOGGER.warn("Refusing handshake host '{}': not in handshake-allowed-hosts or forced-hosts "
          + "(further refusals are logged at debug)", host);
    } else {
      LOGGER.debug("Refusing handshake host '{}'", host);
    }
  }

  /**
   * A name from the network (host, plugin channel), safe for the log: cut at NUL, short, printable
   * ASCII only.
   *
   * @param serverAddress the name as the client sent it
   * @return the name, safe to log
   */
  public static String printable(final String serverAddress) {
    final int nul = serverAddress.indexOf('\0');
    final String host = nul > -1 ? serverAddress.substring(0, nul) : serverAddress;
    final StringBuilder out = new StringBuilder(Math.min(host.length(), MAX_LOGGED_HOST_LENGTH));
    for (int i = 0; i < host.length() && i < MAX_LOGGED_HOST_LENGTH; i++) {
      final char c = host.charAt(i);
      out.append(c >= 0x20 && c < 0x7f ? c : '?');
    }
    return out.toString();
  }
}
