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
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@code advanced.backend-address-filter}: observe by default, an empty list admits everything. */
class BackendAddressConfigTest {

  private static final String OBSERVE = "backend-address-filter = \"observe\"";
  private static final String NO_NETWORKS = "backend-allowed-networks = []";
  private static final InetSocketAddress OUTSIDE =
      new InetSocketAddress(InetAddress.ofLiteral("203.0.113.9"), 25565);
  private static final InetSocketAddress INSIDE =
      new InetSocketAddress(InetAddress.ofLiteral("10.20.3.4"), 25565);

  private static VelocityConfiguration read(final Path dir, final String filterLine,
      final String networksLine) throws IOException {
    final Path secret = dir.resolve("forwarding.secret");
    Files.writeString(secret, "secret");
    String text;
    try (InputStream in = VelocityConfiguration.class.getClassLoader()
        .getResourceAsStream("default-velocity.toml")) {
      text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    assertTrue(text.contains(OBSERVE), "the filter ships in observe");
    assertTrue(text.contains(NO_NETWORKS), "the list ships empty");
    text = text.replace(OBSERVE, filterLine).replace(NO_NETWORKS, networksLine)
        .replace("forwarding-secret-file = \"forwarding.secret\"",
            "forwarding-secret-file = '" + secret + "'");
    final Path file = dir.resolve("velocity.toml");
    Files.writeString(file, text, StandardCharsets.UTF_8);
    return VelocityConfiguration.read(file);
  }

  @Test
  void theShippedFileObservesWithAnEmptyListAndIsValid(@TempDir final Path dir) throws IOException {
    final VelocityConfiguration config = read(dir, OBSERVE, NO_NETWORKS);

    assertTrue(config.validate());
    assertEquals(HandshakeHosts.Mode.OBSERVE, config.getBackendAddresses().mode());
    assertTrue(config.getBackendAddresses().isUnrestricted());
    assertEquals(HandshakeHosts.Verdict.ADMIT, config.getBackendAddresses().check(OUTSIDE));
  }

  @Test
  void aKeyMissingFromAnOldFileMeansObserveWithAnEmptyList(@TempDir final Path dir)
      throws IOException {
    final VelocityConfiguration config = read(dir, "", "");

    assertTrue(config.validate());
    assertEquals(HandshakeHosts.Mode.OBSERVE, config.getBackendAddresses().mode());
    assertTrue(config.getBackendAddresses().isUnrestricted());
  }

  @Test
  void enforceAndTheNetworksAreRead(@TempDir final Path dir) throws IOException {
    final VelocityConfiguration config = read(dir, "backend-address-filter = \"ENFORCE\"",
        "backend-allowed-networks = [\"10.20.0.0/16\"]");

    assertTrue(config.validate());
    assertEquals(HandshakeHosts.Verdict.REFUSE, config.getBackendAddresses().check(OUTSIDE));
    assertEquals(HandshakeHosts.Verdict.ADMIT, config.getBackendAddresses().check(INSIDE));
  }

  @Test
  void enforceWithAnEmptyListIsRefusedButObserveIsNot(@TempDir final Path dir) throws IOException {
    assertFalse(read(dir, "backend-address-filter = \"enforce\"", NO_NETWORKS).validate());
    assertTrue(read(dir, OBSERVE, NO_NETWORKS).validate());
    assertTrue(read(dir, "backend-address-filter = \"enforce\"",
        "backend-allowed-networks = [\"127.0.0.1/32\"]").validate());
  }

  @Test
  void anUnknownModeOrAnUnreadableNetworkIsRefused(@TempDir final Path dir) throws IOException {
    for (String bad : new String[] {"\"block\"", "\"\"", "true"}) {
      assertFalse(read(dir, "backend-address-filter = " + bad, NO_NETWORKS).validate(), bad);
    }
    assertFalse(read(dir, OBSERVE, "backend-allowed-networks = [\"backend.example.com\"]").validate());
    assertFalse(read(dir, OBSERVE, "backend-allowed-networks = [\"10.0.0.0/4\"]").validate());
  }
}
