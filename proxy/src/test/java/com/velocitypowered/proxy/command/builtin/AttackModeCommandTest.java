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

package com.velocitypowered.proxy.command.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.btcvelocity.proxy.security.AdmissionStats;
import com.btcvelocity.proxy.security.AttackMode;
import com.btcvelocity.proxy.security.AttackModeSettings;
import com.btcvelocity.proxy.security.HandshakeHosts;
import com.mojang.brigadier.context.CommandContext;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.proxy.VelocityServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** {@code /velocity attackmode}: the verbs reach the attack mode, each answer is translatable. */
class AttackModeCommandTest {

  private final CommandSource source = mock(CommandSource.class);
  private final AttackMode attack = new AttackMode(() -> 0L, new AdmissionStats());

  private String run(final HandshakeHosts.Mode mode, final AttackModeCommand.Action action) {
    attack.configure(new AttackModeSettings(mode, 0, 10_000, 90_000, 0, 0, 0, false, 1, 1, 0, 1));
    return run(action);
  }

  private String run(final AttackModeCommand.Action action) {
    final VelocityServer server = mock(VelocityServer.class);
    when(server.getAttackMode()).thenReturn(attack);
    @SuppressWarnings("unchecked")
    final CommandContext<CommandSource> context = mock(CommandContext.class);
    when(context.getSource()).thenReturn(source);

    new AttackModeCommand(server, action).run(context);

    final ArgumentCaptor<Component> sent = ArgumentCaptor.forClass(Component.class);
    verify(source, atLeastOnce()).sendMessage(sent.capture());
    return ((TranslatableComponent) sent.getValue()).key();
  }

  @Test
  void onSwitchesTheModeOnAndSaysWhatItDoes() {
    assertEquals("velocity.command.attackmode.started",
        run(HandshakeHosts.Mode.ENFORCE, AttackModeCommand.Action.ON));
    assertTrue(attack.isActive());
  }

  @Test
  void onInObserveModeSaysNothingIsTightened() {
    assertEquals("velocity.command.attackmode.started-observe",
        run(HandshakeHosts.Mode.OBSERVE, AttackModeCommand.Action.ON));
    assertTrue(attack.isActive());
  }

  @Test
  void onWhileTheConfigurationSaysOffIsRefused() {
    assertEquals("velocity.command.attackmode.disabled",
        run(HandshakeHosts.Mode.OFF, AttackModeCommand.Action.ON));
    assertFalse(attack.isActive());
  }

  @Test
  void offReturnsToNormal() {
    run(HandshakeHosts.Mode.ENFORCE, AttackModeCommand.Action.ON);

    assertEquals("velocity.command.attackmode.stopped", run(AttackModeCommand.Action.OFF));
    assertFalse(attack.isActive());
  }

  @Test
  void offWhenNothingIsOnSaysSo() {
    assertEquals("velocity.command.attackmode.not-active",
        run(HandshakeHosts.Mode.ENFORCE, AttackModeCommand.Action.OFF));
  }

  @Test
  void statusReportsTheStateAndNeverSwitchesAnything() {
    assertEquals("velocity.command.attackmode.status-idle",
        run(HandshakeHosts.Mode.ENFORCE, AttackModeCommand.Action.STATUS));
    assertFalse(attack.isActive());

    attack.start();
    assertEquals("velocity.command.attackmode.status", run(AttackModeCommand.Action.STATUS));

    attack.configure(new AttackModeSettings(HandshakeHosts.Mode.OBSERVE, 0, 10_000, 90_000, 0, 0, 0,
        false, 1, 1, 0, 1));
    attack.start();
    assertEquals("velocity.command.attackmode.status-observe",
        run(AttackModeCommand.Action.STATUS));
  }
}
