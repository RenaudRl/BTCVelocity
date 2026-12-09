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

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The bounded set of network prefixes that logged in recently, and its snapshot. */
class KnownSourcesTest {

  private static final long TTL = 3_600_000;

  private final AtomicLong now = new AtomicLong(1_700_000_000_000L);
  private final KnownSources sources = new KnownSources(now::get);

  private static InetAddress ip(final String literal) {
    return InetAddress.ofLiteral(literal);
  }

  private KnownSources configured(final int max) {
    sources.configure(max, TTL);
    return sources;
  }

  @Test
  void aSourceIsKnownByItsIpv4Slash24NotByItsAddress() {
    configured(10).record(ip("203.0.113.9"));

    assertTrue(sources.contains(ip("203.0.113.200")), "same /24");
    assertFalse(sources.contains(ip("203.0.114.9")), "next /24");
    assertFalse(sources.contains(ip("198.51.100.9")));
  }

  @Test
  void aSourceIsKnownByItsIpv6Slash48() {
    configured(10).record(ip("2001:db8:1:2::1"));

    assertTrue(sources.contains(ip("2001:db8:1:ffff:aaaa::5")), "same /48");
    assertFalse(sources.contains(ip("2001:db8:2::1")), "next /48");
    assertFalse(sources.contains(ip("203.0.113.9")), "another family");
  }

  @Test
  void anIpv4MappedAddressIsTheIpv4Address() {
    configured(10).record(ip("::ffff:203.0.113.9"));

    assertTrue(sources.contains(ip("203.0.113.77")));
  }

  @Test
  void aPrefixIsForgottenAfterTheTtlAndARecentLoginRenewsIt() {
    configured(10).record(ip("203.0.113.9"));
    now.addAndGet(TTL - 1);
    assertTrue(sources.contains(ip("203.0.113.9")));

    sources.record(ip("203.0.113.30"));
    now.addAndGet(TTL - 1);
    assertTrue(sources.contains(ip("203.0.113.9")), "renewed by the later login");

    now.addAndGet(1);
    assertFalse(sources.contains(ip("203.0.113.9")), "a full TTL since the last login");
  }

  @Test
  void aFullSetOfLivePrefixesEvictsNothingAndRefusesTheNewOne() {
    configured(3);
    for (int i = 1; i <= 5; i++) {
      sources.record(ip("203.0." + i + ".1"));
      now.addAndGet(1_000);
    }

    assertEquals(3, sources.size());
    assertTrue(sources.contains(ip("203.0.1.1")), "the oldest live prefix is not evicted");
    assertTrue(sources.contains(ip("203.0.2.1")));
    assertTrue(sources.contains(ip("203.0.3.1")));
    assertFalse(sources.contains(ip("203.0.4.1")), "refused: the set is full of live prefixes");
    assertFalse(sources.contains(ip("203.0.5.1")));
  }

  @Test
  void aRefusedPrefixFindsRoomOnceAnotherHasExpiredEvenIfOthersAreRenewed() {
    configured(2);
    sources.record(ip("203.0.1.1"));
    now.addAndGet(10);
    sources.record(ip("203.0.2.1"));
    now.addAndGet(10);
    sources.record(ip("203.0.3.1"));
    assertFalse(sources.contains(ip("203.0.3.1")), "refused while both are alive");

    now.addAndGet(TTL - 15);
    sources.record(ip("203.0.1.200"));
    sources.record(ip("203.0.4.1"));
    assertFalse(sources.contains(ip("203.0.4.1")), "the renewed one is alive: still refused");

    now.addAndGet(20);
    sources.record(ip("203.0.3.1"));

    assertFalse(sources.contains(ip("203.0.2.1")), "expired");
    assertTrue(sources.contains(ip("203.0.1.1")));
    assertTrue(sources.contains(ip("203.0.3.1")), "took the room of the expired one");
    assertEquals(2, sources.size());
  }

  @Test
  void renewingOnlyRefreshesAKnownPrefixAndNeverAddsOne() {
    configured(10).record(ip("203.0.113.9"));
    now.addAndGet(TTL - 1);

    sources.renew(ip("203.0.113.30"));
    sources.renew(ip("198.51.100.1"));
    now.addAndGet(TTL - 1);

    assertTrue(sources.contains(ip("203.0.113.9")), "renewed");
    assertFalse(sources.contains(ip("198.51.100.1")), "unknown: not added");
    assertEquals(1, sources.size());
  }

  @Test
  void expiredPrefixesAreDroppedBeforeALiveOneIsEvicted() {
    configured(2);
    sources.record(ip("203.0.1.1"));
    now.addAndGet(TTL - 10);
    sources.record(ip("203.0.2.1"));
    now.addAndGet(20);

    sources.record(ip("203.0.3.1"));

    assertFalse(sources.contains(ip("203.0.1.1")), "expired");
    assertTrue(sources.contains(ip("203.0.2.1")), "still alive: not evicted");
    assertTrue(sources.contains(ip("203.0.3.1")));
  }

  @Test
  void aKnownPrefixThatLogsInAgainDoesNotTakeAnotherSlot() {
    configured(2);
    sources.record(ip("203.0.1.1"));
    sources.record(ip("203.0.2.1"));

    sources.record(ip("203.0.1.50"));

    assertEquals(2, sources.size());
    assertTrue(sources.contains(ip("203.0.2.1")));
  }

  @Test
  void theSnapshotIsReadBackByANewInstanceAndKeepsNoExactAddress(@TempDir final Path dir)
      throws IOException {
    final Path file = dir.resolve("known-sources.txt");
    configured(10).record(ip("203.0.113.9"));
    sources.record(ip("2001:db8:1:2::1"));

    assertTrue(sources.saveIfChanged(file));

    final String text = Files.readString(file, StandardCharsets.UTF_8);
    assertFalse(text.contains("203.0.113.9"), text);
    assertFalse(text.contains("2001:db8:1:2:0:0:0:1"), text);
    assertTrue(text.contains("203.0.113.0/24"), text);

    final KnownSources restarted = new KnownSources(now::get);
    restarted.configure(10, TTL);
    assertEquals(2, restarted.load(file));
    assertTrue(restarted.contains(ip("203.0.113.77")));
    assertTrue(restarted.contains(ip("2001:db8:1:ffff::9")));
    assertFalse(restarted.contains(ip("203.0.114.1")));
  }

  @Test
  void theSnapshotIsReadableByItsOwnerOnlyWhereTheFileSystemHasPosixRights(@TempDir final Path dir)
      throws IOException {
    Assumptions.assumeTrue(dir.getFileSystem().supportedFileAttributeViews().contains("posix"),
        "no POSIX permissions on this file system (Windows): nothing to check");
    final Path file = dir.resolve("known-sources.txt");
    // A leftover of a crash, or of an older version, with the default (loose) rights.
    final Path leftover = dir.resolve("known-sources.txt.tmp");
    Files.writeString(leftover, "old");
    Files.setPosixFilePermissions(leftover, PosixFilePermissions.fromString("rw-r--r--"));
    configured(10).record(ip("203.0.113.9"));

    assertTrue(sources.saveIfChanged(file));

    assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(file));
  }

  @Test
  void theSnapshotIsStillWrittenWhereThereAreNoPosixRights(@TempDir final Path dir)
      throws IOException {
    final Path file = dir.resolve("known-sources.txt");
    configured(10).record(ip("203.0.113.9"));

    assertTrue(sources.saveIfChanged(file));

    assertTrue(Files.readString(file, StandardCharsets.UTF_8).contains("203.0.113.0/24"));
  }

  @Test
  void aSnapshotIsOnlyWrittenWhenSomethingWasRecordedSinceTheLastOne(@TempDir final Path dir)
      throws IOException {
    final Path file = dir.resolve("known-sources.txt");
    configured(10);

    assertFalse(sources.saveIfChanged(file), "nothing recorded yet");
    assertFalse(Files.exists(file));

    sources.record(ip("203.0.113.9"));
    assertTrue(sources.saveIfChanged(file));
    assertFalse(sources.saveIfChanged(file), "unchanged since the last save");

    sources.record(ip("203.0.113.9"));
    assertTrue(sources.saveIfChanged(file), "a login renews the time of the prefix");
  }

  @Test
  void loadingKeepsTheTimeOfTheLastLoginSoOldPrefixesStillExpire(@TempDir final Path dir)
      throws IOException {
    final Path file = dir.resolve("known-sources.txt");
    configured(10).record(ip("203.0.113.9"));
    sources.saveIfChanged(file);
    now.addAndGet(TTL + 1);

    final KnownSources restarted = new KnownSources(now::get);
    restarted.configure(10, TTL);

    assertEquals(0, restarted.load(file), "the only prefix is older than the TTL");
    assertFalse(restarted.contains(ip("203.0.113.9")));
  }

  @Test
  void loadingSkipsGarbageAndRespectsTheMaximum(@TempDir final Path dir) throws IOException {
    final Path file = dir.resolve("known-sources.txt");
    final long fresh = now.get();
    Files.write(file, List.of(
        "not a prefix\t" + fresh,
        "203.0.1.0/24\tnot-a-time",
        "203.0.2.0/25\t" + fresh,
        "",
        "203.0.3.0/24\t" + (fresh - 3_000),
        "203.0.4.0/24\t" + (fresh - 2_000),
        "203.0.5.0/24\t" + (fresh - 1_000),
        "2001:db8:6::/48\t" + fresh), StandardCharsets.UTF_8);
    configured(3);

    assertEquals(3, sources.load(file));

    assertEquals(3, sources.size());
    assertFalse(sources.contains(ip("203.0.3.1")), "the oldest of the valid lines is dropped");
    assertTrue(sources.contains(ip("203.0.5.1")));
    assertTrue(sources.contains(ip("2001:db8:6::1")));
  }

  @Test
  void aMissingFileLoadsNothing(@TempDir final Path dir) throws IOException {
    assertEquals(0, configured(3).load(dir.resolve("absent.txt")));
    assertEquals(0, sources.size());
  }
}
