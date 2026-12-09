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

import io.netty.channel.Channel;
import io.netty.util.concurrent.ScheduledFuture;
import java.net.InetAddress;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * The proxy's attack mode: a switch that the checks of the core read to tighten themselves while an
 * attack lasts, and that returns to normal on its own.
 *
 * <p>It switches on when the events {@link AdmissionStats} already counts as signs of an attack
 * ({@code rate_limited}, {@code handshake_timeout}, {@code host_refused}) come from
 * {@link AttackModeSettings#triggerCount()} distinct networks (the {@link KnownSources} prefix: /24
 * IPv4, /48 IPv6) within the window, or when an operator asks: a single client, however loud, never
 * switches it. It
 * switches off {@link AttackModeSettings#durationMillis()} after the last switch-on: a wave that
 * goes on renews it, the return needs a calm of that length. In {@code observe} mode the switch is
 * logged and counted but {@link #isTightening()} stays {@code false}.
 *
 * <p>Owned by the server, like the counters, so a configuration reload keeps the state. Lock-free
 * and thread-safe: it is fed from every Netty worker, and nothing here blocks.
 */
public final class AttackMode {

  private static final Logger LOGGER = LogManager.getLogger(AttackMode.class);

  private static final long NOT_ACTIVE = Long.MIN_VALUE;

  /**
   * What an operator or {@code /metrics} reads.
   *
   * @param mode the configured mode
   * @param active whether the mode is switched on now
   * @param remainingMillis time left before the automatic return, 0 when not active
   */
  public record Status(HandshakeHosts.Mode mode, boolean active, long remainingMillis) {
  }

  // Fixed window: a burst astride two windows counts at most twice the threshold apart. Upgrade to
  // buckets only if that proves too coarse; the threshold is a rough signal, not an exact limit.
  // The networks (KnownSources prefixes) that showed a sign in the window, and how many of them.
  private record Window(long startMillis, Set<String> sources, AtomicInteger count) {
  }

  private final LongSupplier clockMillis;
  private final AdmissionStats stats;
  private final AtomicLong activeUntilMillis = new AtomicLong(NOT_ACTIVE);
  private final AtomicReference<Window> window;
  private final KnownSources knownSources;
  private final AccountPrefixLimit accountLimit;
  private volatile AttackModeSettings settings = AttackModeSettings.OFF;

  /**
   * Creates an attack mode that does nothing until {@link #configure} gives it a mode.
   *
   * @param clockMillis the time source, in milliseconds; injected so that tests control it
   * @param stats where the switches are counted ({@link AdmissionStats.Result#ATTACK_MODE_STARTED});
   *              feed {@link #onEvent} from it with {@link AdmissionStats#onRecord}
   */
  public AttackMode(final LongSupplier clockMillis, final AdmissionStats stats) {
    this.clockMillis = clockMillis;
    this.stats = stats;
    this.window = new AtomicReference<>(
        new Window(clockMillis.getAsLong(), ConcurrentHashMap.newKeySet(), new AtomicInteger()));
    this.knownSources = new KnownSources(clockMillis);
    this.accountLimit = new AccountPrefixLimit(clockMillis);
  }

  /**
   * The network prefixes of recent successful logins, for loading and saving the snapshot.
   *
   * @return the set, owned by this attack mode
   */
  public KnownSources knownSources() {
    return this.knownSources;
  }

  /**
   * Remembers the network of a client that has just logged in, if the set is in use.
   *
   * @param account the account that logged in
   * @param source the client address, after PROXY protocol resolution when it is in use
   */
  public void recordLogin(final UUID account, final InetAddress source) {
    final AttackModeSettings current = this.settings;
    if (current.mode() != HandshakeHosts.Mode.OFF && current.knownSourcesOnly()) {
      // Frozen during an attack: a login may renew a known network, never add one.
      if (isActive()) {
        this.knownSources.renew(source);
      } else {
        this.accountLimit.tryRecord(account, KnownSources.prefixOf(source),
            current.knownSourcesMaxPerAccount(), current.knownSourcesTtlMillis(),
            current.knownSourcesMax(), () -> this.knownSources.record(source));
      }
    }
  }

  /**
   * Remembers the network of a client that has just logged in, once it has stayed connected for
   * {@link AttackModeSettings#knownSourcesMinPlayMillis()}: a login alone proves nothing, one
   * account can log in and out from any number of networks. Nothing is scheduled if the set is not
   * in use, or if the client leaves first.
   *
   * @param account the account that logged in
   * @param source the client address
   * @param channel the client's connection; the wait runs on its event loop and ends with it
   */
  public void recordLoginAfterPlay(final UUID account, final InetAddress source,
      final Channel channel) {
    final AttackModeSettings current = this.settings;
    if (current.mode() == HandshakeHosts.Mode.OFF || !current.knownSourcesOnly()) {
      return;
    }
    if (current.knownSourcesMinPlayMillis() <= 0) {
      recordLogin(account, source);
      return;
    }
    final ScheduledFuture<?> wait = channel.eventLoop().schedule(() -> {
      if (channel.isActive()) {
        recordLogin(account, source);
      }
    }, current.knownSourcesMinPlayMillis(), TimeUnit.MILLISECONDS);
    channel.closeFuture().addListener(closed -> wait.cancel(false));
  }

  /**
   * Judges the source of a new connection against the known networks.
   *
   * @param source the client address, after PROXY protocol resolution when it is in use
   * @return {@code ADMIT} unless the mode is on and {@code attack-known-sources-only} is set and
   *         the network has no recent login; then {@code REFUSE} in enforce mode, {@code OBSERVED}
   *         in observe mode
   */
  public HandshakeHosts.Verdict checkSource(final InetAddress source) {
    final AttackModeSettings current = this.settings;
    if (!current.knownSourcesOnly() || !isActive() || this.knownSources.contains(source)) {
      return HandshakeHosts.Verdict.ADMIT;
    }
    return current.mode() == HandshakeHosts.Mode.ENFORCE
        ? HandshakeHosts.Verdict.REFUSE : HandshakeHosts.Verdict.OBSERVED;
  }

  /**
   * Applies a configuration (at startup and on every reload). Switching the mode off ends an attack
   * in progress at once; any other change keeps it, with the new values from now on.
   *
   * @param newSettings the validated keys
   */
  public void configure(final AttackModeSettings newSettings) {
    this.settings = newSettings;
    this.knownSources.configure(newSettings.knownSourcesMax(), newSettings.knownSourcesTtlMillis());
    if (newSettings.mode() == HandshakeHosts.Mode.OFF) {
      this.activeUntilMillis.set(NOT_ACTIVE);
    }
  }

  /**
   * Counts one outcome of the admission checks towards the threshold.
   *
   * @param result what {@link AdmissionStats} just recorded; anything that is not a sign of an
   *               attack is ignored
   * @param source the client address behind it, or {@code null}
   */
  public void onEvent(final AdmissionStats.Result result, final @Nullable InetAddress source) {
    // No source, no count: one client must never be able to switch the mode on (see Window).
    if (source == null || !isAttackSign(result)) {
      return;
    }
    final AttackModeSettings current = this.settings;
    if (current.mode() == HandshakeHosts.Mode.OFF || current.triggerCount() <= 0) {
      return;
    }
    final long now = this.clockMillis.getAsLong();
    Window counting = this.window.get();
    if (now - counting.startMillis() >= current.triggerWindowMillis()) {
      final Window fresh = new Window(now, ConcurrentHashMap.newKeySet(), new AtomicInteger());
      counting = this.window.compareAndSet(counting, fresh) ? fresh : this.window.get();
    }
    // Once the threshold is reached nothing more is stored: the set never outgrows it by much,
    // however many networks a flood comes from.
    if (counting.count().get() >= current.triggerCount()) {
      return;
    }
    // Only the thread that adds a new network increments, so exactly one reaches the threshold:
    // one switch (or renewal) per window, not one per event of a flood.
    if (counting.sources().add(KnownSources.prefixOf(source))
        && counting.count().incrementAndGet() == current.triggerCount()) {
      switchOn(current, now, "%d distinct networks showed signs of an attack within %d s".formatted(
          current.triggerCount(), current.triggerWindowMillis() / 1000));
    }
  }

  /**
   * The signs of an attack. A refused plugin channel is not one: it comes from a client that has
   * already logged in, which is cut off on its own, and a single modded client would send it.
   */
  private static boolean isAttackSign(final AdmissionStats.Result result) {
    return switch (result) {
      case RATE_LIMITED, HANDSHAKE_TIMEOUT, HOST_REFUSED -> true;
      case HOST_OBSERVED, DRAINING, PACKET_LIMIT, CHANNEL_OBSERVED, CHANNEL_REFUSED,
          BACKEND_OBSERVED, BACKEND_REFUSED, ATTACK_MODE_STARTED, SOURCE_OBSERVED,
          SOURCE_REFUSED -> false;
    };
  }

  /**
   * Switches the mode on by command, or renews it. Lasts as long as an automatic switch.
   *
   * @return {@code false} if the configured mode is off, nothing changed
   */
  public boolean start() {
    final AttackModeSettings current = this.settings;
    if (current.mode() == HandshakeHosts.Mode.OFF) {
      return false;
    }
    switchOn(current, this.clockMillis.getAsLong(), "asked by command");
    return true;
  }

  private void switchOn(final AttackModeSettings current, final long now, final String cause) {
    final long previous = this.activeUntilMillis.getAndSet(now + current.durationMillis());
    if (previous != NOT_ACTIVE && now < previous) {
      return;
    }
    this.stats.record(AdmissionStats.Result.ATTACK_MODE_STARTED);
    if (current.mode() == HandshakeHosts.Mode.ENFORCE) {
      LOGGER.warn("Attack mode ON for {} s ({}): the attack-* limits are tightened",
          current.durationMillis() / 1000, cause);
    } else {
      LOGGER.warn("Attack mode ON for {} s ({}), observe mode: nothing is tightened, set "
          + "attack-mode to \"enforce\" to tighten", current.durationMillis() / 1000, cause);
    }
  }

  /**
   * Returns to normal by command.
   *
   * @return {@code false} if the mode was not on
   */
  public boolean stop() {
    final boolean wasActive = isActive();
    this.activeUntilMillis.set(NOT_ACTIVE);
    if (wasActive) {
      LOGGER.info("Attack mode OFF (asked by command)");
    }
    return wasActive;
  }

  /**
   * Whether the mode is on, enforced or only observed. A mode whose duration has run out is
   * switched off here, on the first reader to notice.
   *
   * @return {@code true} while an attack is declared
   */
  public boolean isActive() {
    final long until = this.activeUntilMillis.get();
    if (until == NOT_ACTIVE || this.settings.mode() == HandshakeHosts.Mode.OFF) {
      return false;
    }
    if (this.clockMillis.getAsLong() < until) {
      return true;
    }
    if (this.activeUntilMillis.compareAndSet(until, NOT_ACTIVE)) {
      LOGGER.info("Attack mode OFF: {} s without a renewal", this.settings.durationMillis() / 1000);
    }
    return false;
  }

  /**
   * Whether the checks must use their attack values: the mode is on and {@code enforce}.
   *
   * @return {@code false} in observe mode, which only logs and counts
   */
  public boolean isTightening() {
    return this.settings.mode() == HandshakeHosts.Mode.ENFORCE && isActive();
  }

  /**
   * The handshake deadline to apply to a new connection.
   *
   * @param normalMillis the usual deadline, 0 = none
   * @return the tighter of the usual and the attack one while tightening, else the usual one
   */
  public long handshakeTimeoutMillis(final long normalMillis) {
    return tighter(normalMillis, isTightening() ? this.settings.handshakeTimeoutMillis() : 0);
  }

  /**
   * The deadline to finish the login, for a connection that has just sent its handshake.
   *
   * @param normalMillis the usual deadline, 0 = none
   * @return the tighter of the usual and the attack one while tightening, else the usual one
   */
  public long loginTimeoutMillis(final long normalMillis) {
    return tighter(normalMillis, isTightening() ? this.settings.loginTimeoutMillis() : 0);
  }

  /** A deadline of 0 or less means none: the attack one fills the gap, never loosens a deadline. */
  private static long tighter(final long normalMillis, final long attackMillis) {
    if (attackMillis <= 0) {
      return normalMillis;
    }
    return normalMillis <= 0 ? attackMillis : Math.min(normalMillis, attackMillis);
  }

  /**
   * A reading for the command and {@code /metrics}.
   *
   * @return the state now
   */
  public Status status() {
    final boolean active = isActive();
    final long remaining = active
        ? Math.max(0, this.activeUntilMillis.get() - this.clockMillis.getAsLong()) : 0;
    return new Status(this.settings.mode(), active, remaining);
  }
}
