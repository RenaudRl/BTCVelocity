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

package com.velocitypowered.proxy.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.btcvelocity.proxy.security.AdmissionStats;
import com.btcvelocity.proxy.security.AttackMode;
import com.btcvelocity.proxy.security.AttackModeSettings;
import com.btcvelocity.proxy.security.ConnectionAdmission;
import com.btcvelocity.proxy.security.HandshakeHosts;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The attack-mode keys: observe and no automatic switch as shipped, refused when unusable. */
class AttackModeConfigTest {

  private static final AttackModeSettings SHIPPED = new AttackModeSettings(
      HandshakeHosts.Mode.OBSERVE, 0, 10_000, 300_000, 2_000, 10_000, 10, false, 20_000,
      168L * 3_600_000, 300_000, 3);

  /**
   * Reads the shipped file with some lines replaced.
   *
   * @param overrides {@code key = value} lines; each replaces the shipped line of that key (which
   *                  must exist), or removes it when the value is empty
   */
  private static VelocityConfiguration read(final Path dir, final String... overrides)
      throws IOException {
    final Path secret = dir.resolve("forwarding.secret");
    Files.writeString(secret, "secret");
    String text;
    try (InputStream in = VelocityConfiguration.class.getClassLoader()
        .getResourceAsStream("default-velocity.toml")) {
      text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    for (String override : overrides) {
      final String key = override.substring(0, override.indexOf(" = "));
      final Pattern line = Pattern.compile("(?m)^" + Pattern.quote(key) + " = .*$");
      assertTrue(line.matcher(text).find(), key + " must ship in the default file");
      text = line.matcher(text).replaceFirst(
          Matcher.quoteReplacement(override.endsWith(" = ") ? "" : override));
    }
    final Path file = dir.resolve("velocity.toml");
    Files.writeString(file, text.replace("forwarding-secret-file = \"forwarding.secret\"",
        "forwarding-secret-file = '" + secret + "'"), StandardCharsets.UTF_8);
    return VelocityConfiguration.read(file);
  }

  @Test
  void theShippedFileObservesAndNeverSwitchesByItself(@TempDir final Path dir) throws IOException {
    final VelocityConfiguration config = read(dir);

    assertTrue(config.validate());
    assertEquals(SHIPPED, config.getAttackModeSettings());
  }

  @Test
  void keysMissingFromAnOldFileMeanTheShippedValues(@TempDir final Path dir) throws IOException {
    final VelocityConfiguration config = read(dir, "attack-mode = ", "attack-trigger-count = ",
        "attack-trigger-window-seconds = ", "attack-duration-seconds = ",
        "attack-handshake-timeout-ms = ", "attack-login-timeout-ms = ",
        "attack-connection-rate-limit = ", "attack-known-sources-only = ",
        "attack-known-sources-max = ", "attack-known-sources-ttl-hours = ",
        "attack-known-sources-file = ", "attack-known-sources-save-seconds = ",
        "attack-known-source-min-play-seconds = ", "attack-known-source-max-per-account = ");

    assertTrue(config.validate());
    assertEquals(SHIPPED, config.getAttackModeSettings());
  }

  @Test
  void theValuesAreReadInMilliseconds(@TempDir final Path dir) throws IOException {
    final VelocityConfiguration config = read(dir, "attack-mode = \"ENFORCE\"",
        "attack-trigger-count = 50", "attack-trigger-window-seconds = 30",
        "attack-duration-seconds = 600", "attack-handshake-timeout-ms = 1500",
        "attack-login-timeout-ms = 8000", "attack-connection-rate-limit = 3",
        "attack-known-sources-only = true", "attack-known-sources-max = 500",
        "attack-known-sources-ttl-hours = 24", "attack-known-source-min-play-seconds = 60",
        "attack-known-source-max-per-account = 5");

    assertTrue(config.validate());
    assertEquals(new AttackModeSettings(HandshakeHosts.Mode.ENFORCE, 50, 30_000, 600_000, 1_500,
        8_000, 3, true, 500, 24L * 3_600_000, 60_000, 5), config.getAttackModeSettings());
  }

  @Test
  void anUnreadableModeReadsAsOff(@TempDir final Path dir) throws IOException {
    final VelocityConfiguration config = read(dir, "attack-mode = \"block\"");

    assertFalse(config.validate());
    assertEquals(HandshakeHosts.Mode.OFF, config.getAttackModeSettings().mode());
  }

  @Test
  void unusableValuesAreRefused(@TempDir final Path dir) throws IOException {
    for (String bad : new String[] {"\"\"", "true", "7"}) {
      assertFalse(read(dir, "attack-mode = " + bad).validate(), bad);
    }
    assertFalse(read(dir, "attack-trigger-count = -1").validate());
    assertFalse(read(dir, "attack-trigger-count = 1").validate(),
        "the count is of distinct networks: 1 would let a single client switch the mode on");
    assertTrue(read(dir, "attack-trigger-count = 2").validate());
    assertFalse(read(dir, "attack-trigger-count = 5", "attack-trigger-window-seconds = 0").validate());
    assertTrue(read(dir, "attack-trigger-window-seconds = 0").validate(),
        "the window does not matter while the threshold is 0");
    assertFalse(read(dir, "attack-duration-seconds = 0").validate());
    assertTrue(read(dir, "attack-mode = \"off\"", "attack-duration-seconds = 0").validate(),
        "the duration does not matter while the mode is off");
    assertFalse(read(dir, "attack-handshake-timeout-ms = -1").validate());
    assertFalse(read(dir, "attack-login-timeout-ms = -1").validate());
    assertFalse(read(dir, "attack-connection-rate-limit = -1").validate());
    assertFalse(read(dir, "attack-known-sources-max = 0").validate());
    assertFalse(read(dir, "attack-known-sources-ttl-hours = 0").validate());
    assertFalse(read(dir, "attack-known-sources-save-seconds = 0").validate());
    assertFalse(read(dir, "attack-known-sources-file = \"\"").validate());
    assertFalse(read(dir, "attack-known-source-min-play-seconds = -1").validate());
    assertTrue(read(dir, "attack-known-source-min-play-seconds = 0").validate(),
        "0 records the network at login, as before");
    assertFalse(read(dir, "attack-known-source-max-per-account = 0").validate());
    assertTrue(read(dir, "attack-mode = \"off\"", "attack-known-sources-max = 0").validate(),
        "the set does not matter while the mode is off");
  }

  @Test
  void theSnapshotFileAndItsIntervalAreRead(@TempDir final Path dir) throws IOException {
    final VelocityConfiguration shipped = read(dir);
    assertEquals("known-sources.txt", shipped.getAttackKnownSourcesFile());
    assertEquals(300, shipped.getAttackKnownSourcesSaveSeconds());

    final VelocityConfiguration custom = read(dir, "attack-known-sources-file = \"data/ks.txt\"",
        "attack-known-sources-save-seconds = 30");
    assertEquals("data/ks.txt", custom.getAttackKnownSourcesFile());
    assertEquals(30, custom.getAttackKnownSourcesSaveSeconds());
  }

  @Test
  void theAdmissionTightensItsLimitsOnlyWhileTheModeEnforces(@TempDir final Path dir)
      throws IOException {
    final VelocityConfiguration config = read(dir, "attack-mode = \"enforce\"",
        "connection-rate-limit = 50", "attack-connection-rate-limit = 1",
        "handshake-timeout-ms = 5000");
    final AdmissionStats stats = new AdmissionStats();
    final AttackMode attack = new AttackMode(System::currentTimeMillis, stats);
    attack.configure(config.getAttackModeSettings());
    final ConnectionAdmission admission = config.createConnectionAdmission(stats, attack);
    final InetAddress client = InetAddress.ofLiteral("203.0.113.9");

    assertEquals(5_000, admission.handshakeTimeoutMillis());
    assertTrue(admission.admitConnection(client));
    assertTrue(admission.admitConnection(client));

    attack.start();

    assertEquals(2_000, admission.handshakeTimeoutMillis());
    assertEquals(10_000, admission.loginTimeoutMillis(30_000));
    assertTrue(admission.admitConnection(client));
    assertFalse(admission.admitConnection(client));
  }

  @Test
  void anAttackLimitOfZeroKeepsTheUsualLimit(@TempDir final Path dir) throws IOException {
    final VelocityConfiguration config = read(dir, "attack-mode = \"enforce\"",
        "connection-rate-limit = 2", "attack-connection-rate-limit = 0");
    final AdmissionStats stats = new AdmissionStats();
    final AttackMode attack = new AttackMode(System::currentTimeMillis, stats);
    attack.configure(config.getAttackModeSettings());
    final ConnectionAdmission admission = config.createConnectionAdmission(stats, attack);
    final InetAddress client = InetAddress.ofLiteral("203.0.113.9");

    attack.start();

    assertTrue(admission.admitConnection(client));
    assertTrue(admission.admitConnection(client));
    assertFalse(admission.admitConnection(client), "the usual limit of 2, not unlimited");
  }
}
