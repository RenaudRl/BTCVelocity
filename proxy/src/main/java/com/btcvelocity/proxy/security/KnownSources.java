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

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * The network prefixes ({@code /24} for IPv4, {@code /48} for IPv6) of the clients that finished a
 * login recently: who may still connect while the attack mode keeps only known sources.
 *
 * <p>Bounded in size and in time, and it never keeps an exact address: the prefix is cut before it
 * is stored, in memory and in the snapshot. {@link #contains} is lock-free (it runs on the Netty
 * event loops); {@link #record} only takes a lock to make room for a new prefix; the snapshot is
 * written by {@link #saveIfChanged}, which does file I/O and must be called off the event loops.
 */
public final class KnownSources {

  private static final Logger LOGGER = LogManager.getLogger(KnownSources.class);

  private static final int IPV4_PREFIX_BITS = 24;
  private static final int IPV6_PREFIX_BITS = 48;
  private static final int IPV4_LENGTH = 4;
  private static final char SEPARATOR = '\t';
  private static final Set<PosixFilePermission> OWNER_ONLY = PosixFilePermissions.fromString("rw-------");

  private final LongSupplier clockMillis;
  // Prefix text, e.g. "203.0.113.0/24", to the time of its last successful login.
  private final Map<String, Long> lastLogin = new ConcurrentHashMap<>();
  private final AtomicBoolean changed = new AtomicBoolean();
  private final Object makeRoom = new Object();
  private volatile int maxEntries = 1;
  private volatile long ttlMillis = 1;
  // Lower bound of the time the first prefix can expire; 0 = unknown, scan at the next need.
  private volatile long nextExpiryMillis;

  /**
   * Creates an empty set.
   *
   * @param clockMillis the time source, in milliseconds; injected so that tests control it
   */
  public KnownSources(final LongSupplier clockMillis) {
    this.clockMillis = clockMillis;
  }

  /**
   * Applies the bounds (at startup and on every reload). A smaller maximum is applied as logins
   * come in, not by cutting the set at once.
   *
   * @param newMaxEntries the most prefixes held
   * @param newTtlMillis how long a prefix stays known after its last login
   */
  public void configure(final int newMaxEntries, final long newTtlMillis) {
    this.maxEntries = newMaxEntries;
    this.ttlMillis = newTtlMillis;
    this.nextExpiryMillis = 0;
  }

  /**
   * Remembers the network of a client that has just finished a login, or renews it.
   *
   * @param source the client address
   * @return {@code true} if the prefix is now held (added or renewed), {@code false} if the set is
   *         full of live prefixes and refused it
   */
  public boolean record(final InetAddress source) {
    final String prefix = prefixOf(source);
    final long now = this.clockMillis.getAsLong();
    if (renew(prefix, now)) {
      return true;
    }
    synchronized (this.makeRoom) {
      // A full set only makes room from expired prefixes, never from live ones: otherwise logins
      // from many networks would push the real players out just before an attack.
      if (this.lastLogin.size() >= this.maxEntries && !dropExpired(now)) {
        return false;
      }
      this.lastLogin.put(prefix, now);
      this.changed.set(true);
      return true;
    }
  }

  /**
   * Renews the time of a network that is already known; a new network is not added. Used while an
   * attack is on, so that the set cannot be filled with the networks of the attacker.
   *
   * @param source the client address
   */
  public void renew(final InetAddress source) {
    renew(prefixOf(source), this.clockMillis.getAsLong());
  }

  private boolean renew(final String prefix, final long now) {
    if (this.lastLogin.replace(prefix, now) == null) {
      return false;
    }
    this.changed.set(true);
    return true;
  }

  /**
   * Whether a client of this network finished a login within the time to live.
   *
   * @param source the client address
   * @return {@code true} if its prefix is known
   */
  public boolean contains(final InetAddress source) {
    final Long last = this.lastLogin.get(prefixOf(source));
    return last != null && this.clockMillis.getAsLong() - last < this.ttlMillis;
  }

  /**
   * How many prefixes are held, expired ones not yet dropped included.
   *
   * @return the count
   */
  public int size() {
    return this.lastLogin.size();
  }

  /**
   * Drops the expired prefixes of a full set, and tells whether a slot is free now. The scan is
   * O(n), so it runs only once the oldest live prefix could have expired: renewals only push a time
   * later, so until {@code nextExpiryMillis} nothing can be dropped and a flood of new prefixes
   * costs a comparison each. Call with {@code makeRoom} held.
   */
  private boolean dropExpired(final long now) {
    if (now < this.nextExpiryMillis) {
      return false;
    }
    long oldestLive = Long.MAX_VALUE;
    for (final Map.Entry<String, Long> entry : this.lastLogin.entrySet()) {
      if (now - entry.getValue() >= this.ttlMillis) {
        this.lastLogin.remove(entry.getKey(), entry.getValue());
      } else {
        oldestLive = Math.min(oldestLive, entry.getValue());
      }
    }
    this.nextExpiryMillis = oldestLive == Long.MAX_VALUE ? 0 : oldestLive + this.ttlMillis;
    final boolean freed = this.lastLogin.size() < this.maxEntries;
    if (!freed) {
      LOGGER.debug("Known sources full of live prefixes ({}): new ones are refused until one expires",
          this.lastLogin.size());
    }
    return freed;
  }

  /**
   * Writes the snapshot if a login was recorded since the last one. Blocking file I/O: never call
   * it from an event loop.
   *
   * @param file where to write it; replaced atomically, so a crash never leaves half a file
   * @return {@code true} if a file was written
   * @throws IOException if it could not be written (the next call tries again)
   */
  public boolean saveIfChanged(final Path file) throws IOException {
    if (!this.changed.getAndSet(false)) {
      return false;
    }
    final List<String> lines = new ArrayList<>(this.lastLogin.size());
    this.lastLogin.forEach((prefix, last) -> lines.add(prefix + SEPARATOR + last));
    try {
      final Path parent = file.toAbsolutePath().getParent();
      if (parent != null) {
        Files.createDirectories(parent);
      }
      final Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
      writeOwnerOnly(temporary, lines);
      Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (final IOException failure) {
      this.changed.set(true);
      throw failure;
    }
    return true;
  }

  /**
   * Writes the lines to a new file only the owner can read (a network prefix and a login time are
   * personal data). Where the file system has no POSIX permissions (Windows) the default applies.
   */
  private static void writeOwnerOnly(final Path file, final List<String> lines) throws IOException {
    if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
      // Created with 600, not changed afterwards: no moment when the umask leaves it readable.
      // A leftover of a crash may have looser rights: it is replaced, not reused.
      Files.deleteIfExists(file);
      Files.createFile(file, PosixFilePermissions.asFileAttribute(OWNER_ONLY));
    }
    Files.write(file, lines, StandardCharsets.UTF_8);
  }

  /**
   * Reads a snapshot into the set, at startup. Lines that are not a prefix of the right length, or
   * that are older than the time to live, are skipped; if more remain than the maximum, the most
   * recent ones are kept.
   *
   * @param file the snapshot; a missing file loads nothing
   * @return how many prefixes the set holds from it
   * @throws IOException if the file exists and could not be read
   */
  public int load(final Path file) throws IOException {
    final List<String> lines;
    try {
      lines = Files.readAllLines(file, StandardCharsets.UTF_8);
    } catch (final NoSuchFileException absent) {
      return 0;
    }
    final long now = this.clockMillis.getAsLong();
    final Map<String, Long> read = new ConcurrentHashMap<>();
    int skipped = 0;
    for (final String line : lines) {
      final String[] parts = line.split(String.valueOf(SEPARATOR));
      final String prefix = parts.length == 2 ? normalize(parts[0]) : null;
      final Long last = parts.length == 2 ? parseTime(parts[1]) : null;
      if (prefix == null || last == null) {
        skipped += line.isBlank() ? 0 : 1;
      } else if (now - last < this.ttlMillis) {
        read.merge(prefix, last, Math::max);
      }
    }
    if (skipped > 0) {
      LOGGER.warn("Skipped {} unreadable line(s) of the known sources in {}", skipped, file);
    }
    synchronized (this.makeRoom) {
      read.entrySet().stream()
          .sorted(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder()))
          .limit(Math.max(0, this.maxEntries - this.lastLogin.size()))
          .forEach(entry -> this.lastLogin.merge(entry.getKey(), entry.getValue(), Math::max));
      this.nextExpiryMillis = 0;
    }
    return Math.min(read.size(), this.maxEntries);
  }

  private static Long parseTime(final String text) {
    try {
      return Long.parseLong(text.trim());
    } catch (final NumberFormatException notNumeric) {
      return null;
    }
  }

  /** The prefix of a snapshot line, only if it is a /24 IPv4 or a /48 IPv6 one; else null. */
  private static String normalize(final String text) {
    final int slash = text.indexOf('/');
    if (slash < 1) {
      return null;
    }
    try {
      final InetAddress address = InetAddress.ofLiteral(text.substring(0, slash).trim());
      final int bits = address.getAddress().length == IPV4_LENGTH ? IPV4_PREFIX_BITS : IPV6_PREFIX_BITS;
      return Integer.toString(bits).equals(text.substring(slash + 1).trim()) ? prefixOf(address) : null;
    } catch (final IllegalArgumentException notAnAddress) {
      return null;
    }
  }

  /** What a client is known as: its IPv4 /24, or the /48 of an IPv6 address (never the address). */
  static String prefixOf(final InetAddress source) {
    final byte[] bytes = source.getAddress();
    final int bits = bytes.length == IPV4_LENGTH ? IPV4_PREFIX_BITS : IPV6_PREFIX_BITS;
    final byte[] masked = new byte[bytes.length];
    System.arraycopy(bytes, 0, masked, 0, bits / Byte.SIZE);
    try {
      return InetAddress.getByAddress(masked).getHostAddress() + "/" + bits;
    } catch (final UnknownHostException impossible) {
      throw new IllegalStateException("an address of " + masked.length + " bytes", impossible);
    }
  }
}
