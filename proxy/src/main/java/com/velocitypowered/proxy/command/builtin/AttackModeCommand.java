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

import com.btcvelocity.proxy.security.AttackMode;
import com.btcvelocity.proxy.security.HandshakeHosts;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.context.CommandContext;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.proxy.VelocityServer;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;

/**
 * The branches of {@code /velocity attackmode}: {@code on}, {@code off} and {@code status}.
 *
 * <p>The mode lasts {@code attack-duration-seconds} after {@code on}, like an automatic switch, and
 * returns to normal by itself. In observe mode it only logs and counts.</p>
 *
 * @param server the proxy
 * @param action what this branch does
 */
record AttackModeCommand(VelocityServer server, Action action) implements Command<CommandSource> {

  /** What a branch of the command does. */
  enum Action { ON, OFF, STATUS }

  @Override
  public int run(final CommandContext<CommandSource> context) {
    final AttackMode attack = server.getAttackMode();
    final CommandSource source = context.getSource();
    switch (action) {
      case ON -> source.sendMessage(start(attack));
      case OFF -> source.sendMessage(Component.translatable(attack.stop()
          ? "velocity.command.attackmode.stopped" : "velocity.command.attackmode.not-active"));
      case STATUS -> source.sendMessage(status(attack.status()));
      default -> throw new AssertionError(action);
    }
    return Command.SINGLE_SUCCESS;
  }

  private static Component start(final AttackMode attack) {
    if (!attack.start()) {
      return Component.translatable("velocity.command.attackmode.disabled");
    }
    final AttackMode.Status status = attack.status();
    return Component.translatable(status.mode() == HandshakeHosts.Mode.OBSERVE
            ? "velocity.command.attackmode.started-observe" : "velocity.command.attackmode.started")
        .arguments(Argument.numeric("seconds", seconds(status)));
  }

  private static Component status(final AttackMode.Status status) {
    if (!status.active()) {
      return Component.translatable("velocity.command.attackmode.status-idle")
          .arguments(Argument.string("mode", status.mode().name().toLowerCase(Locale.ROOT)));
    }
    return Component.translatable(status.mode() == HandshakeHosts.Mode.OBSERVE
            ? "velocity.command.attackmode.status-observe" : "velocity.command.attackmode.status")
        .arguments(Argument.numeric("seconds", seconds(status)));
  }

  private static long seconds(final AttackMode.Status status) {
    return TimeUnit.MILLISECONDS.toSeconds(status.remainingMillis());
  }
}
