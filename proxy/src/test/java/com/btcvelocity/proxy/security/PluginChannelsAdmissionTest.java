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

import com.velocitypowered.proxy.util.ratelimit.Ratelimiters;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The client plugin channel allow list: what passes, what is dropped, what is only counted. */
class PluginChannelsAdmissionTest {

  private static ConnectionAdmission admission(final HandshakeHosts.Mode mode,
      final AdmissionStats stats) {
    final HandshakeHosts noHosts = HandshakeHosts.of(HandshakeHosts.Mode.OFF, List.of(), List.of());
    return new ConnectionAdmission(noHosts, PluginChannels.of(mode, PluginChannels.DEFAULT_ALLOWED),
        BackendAddresses.of(HandshakeHosts.Mode.OFF, List.of()), Ratelimiters.createWindowed(0, 0, 0),
        TrustedProxies.parse(List.of()), 0, stats);
  }

  @Test
  void enforceDropsAnUnknownChannelAndCountsIt() {
    final AdmissionStats stats = new AdmissionStats();
    final ConnectionAdmission admission = admission(HandshakeHosts.Mode.ENFORCE, stats);

    assertEquals(HandshakeHosts.Verdict.REFUSE, admission.checkChannel("evilmod:exploit"));
    assertEquals(HandshakeHosts.Verdict.REFUSE, admission.checkChannel("evilmod:exploit"));

    assertEquals(2, stats.count(AdmissionStats.Result.CHANNEL_REFUSED));
    assertEquals(0, stats.count(AdmissionStats.Result.CHANNEL_OBSERVED));
  }

  @Test
  void enforceLetsVanillaFloodgateAndGeyserChannelsThrough() {
    final AdmissionStats stats = new AdmissionStats();
    final ConnectionAdmission admission = admission(HandshakeHosts.Mode.ENFORCE, stats);

    for (final String channel : List.of("minecraft:brand", "floodgate:skin", "floodgate:form",
        "geyser:anything", "Minecraft:Brand")) {
      assertEquals(HandshakeHosts.Verdict.ADMIT, admission.checkChannel(channel), channel);
    }

    assertEquals(0, stats.count(AdmissionStats.Result.CHANNEL_REFUSED));
  }

  @Test
  void enforceDropsBtcChannelsFromAClientByDefault() {
    final ConnectionAdmission admission =
        admission(HandshakeHosts.Mode.ENFORCE, new AdmissionStats());

    assertEquals(HandshakeHosts.Verdict.REFUSE, admission.checkChannel("btc:bridge"));
    assertEquals(HandshakeHosts.Verdict.REFUSE, admission.checkChannel("btc:bedrock"));
  }

  @Test
  void aNamespaceStarDoesNotMatchALongerNamespace() {
    final ConnectionAdmission admission =
        admission(HandshakeHosts.Mode.ENFORCE, new AdmissionStats());

    assertEquals(HandshakeHosts.Verdict.REFUSE, admission.checkChannel("minecraftevil:x"));
    assertEquals(HandshakeHosts.Verdict.REFUSE, admission.checkChannel("geyser"));
  }

  @Test
  void observeCountsAnUnknownChannelAndNeverDropsIt() {
    final AdmissionStats stats = new AdmissionStats();
    final ConnectionAdmission admission = admission(HandshakeHosts.Mode.OBSERVE, stats);

    assertEquals(HandshakeHosts.Verdict.OBSERVED, admission.checkChannel("evilmod:exploit"));
    assertEquals(HandshakeHosts.Verdict.ADMIT, admission.checkChannel("floodgate:skin"));

    assertEquals(1, stats.count(AdmissionStats.Result.CHANNEL_OBSERVED));
    assertEquals(0, stats.count(AdmissionStats.Result.CHANNEL_REFUSED));
  }

  @Test
  void offJudgesAndCountsNothing() {
    final AdmissionStats stats = new AdmissionStats();

    assertEquals(HandshakeHosts.Verdict.ADMIT,
        admission(HandshakeHosts.Mode.OFF, stats).checkChannel("evilmod:exploit"));

    assertEquals(0, stats.count(AdmissionStats.Result.CHANNEL_OBSERVED));
    assertEquals(0, stats.count(AdmissionStats.Result.CHANNEL_REFUSED));
  }

  @Test
  void anExactEntryMatchesOnlyThatChannel() {
    final PluginChannels channels =
        PluginChannels.of(HandshakeHosts.Mode.ENFORCE, List.of("worldedit:cui"));

    assertEquals(HandshakeHosts.Verdict.ADMIT, channels.check("WorldEdit:CUI"));
    assertEquals(HandshakeHosts.Verdict.REFUSE, channels.check("worldedit:cui2"));
  }

  @Test
  void onlyAStarAtTheEndIsAValidEntry() {
    assertTrue(PluginChannels.isValidEntry("floodgate:*"));
    assertTrue(PluginChannels.isValidEntry("floodgate:skin"));
    assertFalse(PluginChannels.isValidEntry("*:skin"));
    assertFalse(PluginChannels.isValidEntry("flood*:skin"));
    assertFalse(PluginChannels.isValidEntry("  "));
  }
}
