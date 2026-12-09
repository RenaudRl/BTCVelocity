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

import com.btcvelocity.proxy.security.AttackModeSettings;
import com.btcvelocity.proxy.security.HandshakeHosts;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The attack-mode keys: observe and no automatic switch as shipped, refused when unusable. */
class AttackModeConfigTest {

  private static final String MODE = "attack-mode = \"observe\"";
  private static final String TRIGGER = "attack-trigger-count = 0";
  private static final String WINDOW = "attack-trigger-window-seconds = 10";
  private static final String DURATION = "attack-duration-seconds = 300";

  private static VelocityConfiguration read(final Path dir, final String mode, final String trigger,
      final String window, final String duration) throws IOException {
    final Path secret = dir.resolve("forwarding.secret");
    Files.writeString(secret, "secret");
    final String text;
    try (InputStream in = VelocityConfiguration.class.getClassLoader()
        .getResourceAsStream("default-velocity.toml")) {
      text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    for (String shipped : new String[] {MODE, TRIGGER, WINDOW, DURATION}) {
      assertTrue(text.contains(shipped), shipped + " must ship in the default file");
    }
    final Path file = dir.resolve("velocity.toml");
    Files.writeString(file, text.replace(MODE, mode).replace(TRIGGER, trigger)
        .replace(WINDOW, window).replace(DURATION, duration)
        .replace("forwarding-secret-file = \"forwarding.secret\"",
            "forwarding-secret-file = '" + secret + "'"), StandardCharsets.UTF_8);
    return VelocityConfiguration.read(file);
  }

  private static final AttackModeSettings SHIPPED =
      new AttackModeSettings(HandshakeHosts.Mode.OBSERVE, 0, 10_000, 300_000);

  @Test
  void theShippedFileObservesAndNeverSwitchesByItself(@TempDir final Path dir) throws IOException {
    final VelocityConfiguration config = read(dir, MODE, TRIGGER, WINDOW, DURATION);

    assertTrue(config.validate());
    assertEquals(SHIPPED, config.getAttackModeSettings());
  }

  @Test
  void keysMissingFromAnOldFileMeanTheShippedValues(@TempDir final Path dir) throws IOException {
    final VelocityConfiguration config = read(dir, "", "", "", "");

    assertTrue(config.validate());
    assertEquals(SHIPPED, config.getAttackModeSettings());
  }

  @Test
  void theValuesAreReadInMilliseconds(@TempDir final Path dir) throws IOException {
    final VelocityConfiguration config = read(dir, "attack-mode = \"ENFORCE\"",
        "attack-trigger-count = 50", "attack-trigger-window-seconds = 30",
        "attack-duration-seconds = 600");

    assertTrue(config.validate());
    assertEquals(new AttackModeSettings(HandshakeHosts.Mode.ENFORCE, 50, 30_000, 600_000),
        config.getAttackModeSettings());
  }

  @Test
  void anUnreadableModeReadsAsOff(@TempDir final Path dir) throws IOException {
    final VelocityConfiguration config = read(dir, "attack-mode = \"block\"", TRIGGER, WINDOW,
        DURATION);

    assertFalse(config.validate());
    assertEquals(HandshakeHosts.Mode.OFF, config.getAttackModeSettings().mode());
  }

  @Test
  void unusableValuesAreRefused(@TempDir final Path dir) throws IOException {
    for (String bad : new String[] {"\"\"", "true", "7"}) {
      assertFalse(read(dir, "attack-mode = " + bad, TRIGGER, WINDOW, DURATION).validate(), bad);
    }
    assertFalse(read(dir, MODE, "attack-trigger-count = -1", WINDOW, DURATION).validate());
    assertFalse(read(dir, MODE, "attack-trigger-count = 5", "attack-trigger-window-seconds = 0",
        DURATION).validate());
    assertTrue(read(dir, MODE, TRIGGER, "attack-trigger-window-seconds = 0", DURATION).validate(),
        "the window does not matter while the threshold is 0");
    assertFalse(read(dir, MODE, TRIGGER, WINDOW, "attack-duration-seconds = 0").validate());
    assertTrue(read(dir, "attack-mode = \"off\"", TRIGGER, WINDOW, "attack-duration-seconds = 0")
        .validate(), "the duration does not matter while the mode is off");
  }
}
