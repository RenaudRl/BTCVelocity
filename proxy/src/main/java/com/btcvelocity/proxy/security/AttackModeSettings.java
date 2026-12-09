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

/**
 * The {@code [advanced]} attack-mode keys of one configuration, already validated.
 *
 * @param mode {@link HandshakeHosts.Mode#OFF} never switches, {@code OBSERVE} switches and counts but
 *             tightens nothing, {@code ENFORCE} switches and tightens
 * @param triggerCount counted events within the window that switch the mode on by itself; 0 = never
 *                     by itself (the command still works)
 * @param triggerWindowMillis the window those events are counted in
 * @param durationMillis how long the mode lasts after the last switch-on, before it returns to
 *                       normal on its own
 * @param handshakeTimeoutMillis the handshake deadline while the mode tightens; 0 = not tightened.
 *                               Never looser than the usual one
 * @param loginTimeoutMillis the deadline to finish the login while the mode tightens; 0 = not
 *                           tightened. Never looser than the usual one
 * @param connectionRateLimit connections a source may open per {@code connection-rate-window-ms}
 *                            while the mode tightens; 0 = the usual limit stays
 */
public record AttackModeSettings(HandshakeHosts.Mode mode, int triggerCount,
                                 long triggerWindowMillis, long durationMillis,
                                 long handshakeTimeoutMillis, long loginTimeoutMillis,
                                 int connectionRateLimit) {

  /** Attack mode switched off in the configuration: nothing ever happens. */
  public static final AttackModeSettings OFF =
      new AttackModeSettings(HandshakeHosts.Mode.OFF, 0, 1, 1, 0, 0, 0);
}
