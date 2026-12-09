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

import com.btcvelocity.proxy.security.HandshakeHosts;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@code advanced.plugin-channel-filter}: observe by default, refused when it cannot work. */
class PluginChannelConfigTest {

  private static final String OBSERVE = "plugin-channel-filter = \"observe\"";
  private static final String DEFAULT_LIST =
      "plugin-channel-allowed = [\"minecraft:*\", \"floodgate:*\", \"geyser:*\"]";
  /** What the shipped file listed before btc:* was dropped (no client uses a btc: channel). */
  private static final String LEGACY_LIST =
      "plugin-channel-allowed = [\"minecraft:*\", \"floodgate:*\", \"geyser:*\", \"btc:*\"]";

  private static VelocityConfiguration read(final Path dir, final String filterLine,
      final String listLine) throws IOException {
    final Path secret = dir.resolve("forwarding.secret");
    Files.writeString(secret, "secret");
    String text;
    try (InputStream in = VelocityConfiguration.class.getClassLoader()
        .getResourceAsStream("default-velocity.toml")) {
      text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    assertTrue(text.contains(OBSERVE), "the filter ships in observe");
    assertTrue(text.contains(DEFAULT_LIST), "the list ships with vanilla, Floodgate and Geyser");
    text = text.replace(OBSERVE, filterLine).replace(DEFAULT_LIST, listLine)
        .replace("forwarding-secret-file = \"forwarding.secret\"",
            "forwarding-secret-file = '" + secret + "'");
    final Path file = dir.resolve("velocity.toml");
    Files.writeString(file, text, StandardCharsets.UTF_8);
    return VelocityConfiguration.read(file);
  }

  @Test
  void theShippedFileObservesAndDoesNotAllowBtcChannels(@TempDir final Path dir)
      throws IOException {
    final VelocityConfiguration config = read(dir, OBSERVE, DEFAULT_LIST);

    assertTrue(config.validate());
    assertEquals(HandshakeHosts.Mode.OBSERVE, config.getPluginChannels().mode());
    assertEquals(HandshakeHosts.Verdict.ADMIT, config.getPluginChannels().check("floodgate:skin"));
    assertEquals(HandshakeHosts.Verdict.OBSERVED, config.getPluginChannels().check("evilmod:x"));
    assertEquals(HandshakeHosts.Verdict.OBSERVED, config.getPluginChannels().check("btc:bridge"),
        "a client must not write on a btc: channel");
  }

  @Test
  void anOldFileThatHoldsExactlyTheFormerDefaultLosesBtcStar(@TempDir final Path dir)
      throws IOException {
    final VelocityConfiguration config = read(dir, OBSERVE, LEGACY_LIST);

    assertEquals(HandshakeHosts.Verdict.OBSERVED, config.getPluginChannels().check("btc:bridge"));
    assertEquals(HandshakeHosts.Verdict.ADMIT, config.getPluginChannels().check("geyser:x"));
  }

  @Test
  void aListTheOperatorEditedKeepsBtcStar(@TempDir final Path dir) throws IOException {
    final VelocityConfiguration config = read(dir, OBSERVE,
        "plugin-channel-allowed = [\"minecraft:*\", \"btc:*\"]");

    assertEquals(HandshakeHosts.Verdict.ADMIT, config.getPluginChannels().check("btc:bridge"));
  }

  @Test
  void aKeyMissingFromAnOldFileMeansObserveWithTheDefaultList(@TempDir final Path dir)
      throws IOException {
    final VelocityConfiguration config = read(dir, "", "");

    assertTrue(config.validate());
    assertEquals(HandshakeHosts.Mode.OBSERVE, config.getPluginChannels().mode());
    assertEquals(HandshakeHosts.Verdict.ADMIT, config.getPluginChannels().check("geyser:x"));
  }

  @Test
  void enforceAndTheListAreRead(@TempDir final Path dir) throws IOException {
    final VelocityConfiguration config = read(dir, "plugin-channel-filter = \"ENFORCE\"",
        "plugin-channel-allowed = [\"minecraft:*\", \"worldedit:cui\"]");

    assertTrue(config.validate());
    assertEquals(HandshakeHosts.Verdict.REFUSE, config.getPluginChannels().check("floodgate:skin"));
    assertEquals(HandshakeHosts.Verdict.ADMIT, config.getPluginChannels().check("worldedit:cui"));
  }

  @Test
  void anUnknownModeIsRefused(@TempDir final Path dir) throws IOException {
    for (String bad : new String[] {"\"block\"", "\"\"", "true"}) {
      assertFalse(read(dir, "plugin-channel-filter = " + bad, DEFAULT_LIST).validate(), bad);
    }
  }

  @Test
  void enforceWithAnEmptyListIsRefusedButObserveIsNot(@TempDir final Path dir) throws IOException {
    assertFalse(read(dir, "plugin-channel-filter = \"enforce\"", "plugin-channel-allowed = []")
        .validate());
    assertTrue(read(dir, OBSERVE, "plugin-channel-allowed = []").validate());
  }

  @Test
  void anEntryThatCanNeverMatchIsRefused(@TempDir final Path dir) throws IOException {
    assertFalse(read(dir, OBSERVE, "plugin-channel-allowed = [\"*:skin\"]").validate());
    assertFalse(read(dir, OBSERVE, "plugin-channel-allowed = [\" \"]").validate());
  }
}
