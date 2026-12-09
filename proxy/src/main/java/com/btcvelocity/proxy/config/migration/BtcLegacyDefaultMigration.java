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

package com.btcvelocity.proxy.config.migration;

import com.electronwill.nightconfig.core.file.CommentedFileConfig;

/**
 * A {@link BtcSimpleMigration} that also replaces a value that is exactly the former shipped
 * default (and its comment) with the new default. A value the operator changed is never touched.
 */
public class BtcLegacyDefaultMigration extends BtcSimpleMigration {

  private final String key;
  private final Object legacyDefault;

  protected BtcLegacyDefaultMigration(final String key, final Object defaultValue,
      final String comment, final Object legacyDefault) {
    super(key, defaultValue, comment);
    this.key = key;
    this.legacyDefault = legacyDefault;
  }

  @Override
  public boolean shouldMigrate(final CommentedFileConfig config) {
    return super.shouldMigrate(config) || legacyDefault.equals(config.get(key));
  }
}
