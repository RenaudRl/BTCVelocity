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

package com.velocitypowered.proxy.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.proxy.connection.MinecraftSessionHandler;
import com.velocitypowered.proxy.protocol.netty.MinecraftDecoder;
import com.velocitypowered.proxy.protocol.util.DeferredByteBufHolder;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Field;
import org.junit.jupiter.api.Test;

/**
 * A packet rejected because bytes are left over after decoding must have its retained buffer
 * released, otherwise the frame leaks (upstream Velocity 1b9075fc2).
 */
class MinecraftDecoderReleaseTest {

  /** Retains a slice of the first byte only, so the rest of the frame is left over. */
  static final class PartialReadPacket extends DeferredByteBufHolder implements MinecraftPacket {

    PartialReadPacket() {
      super(null);
    }

    @Override
    public void decode(final ByteBuf buf, final ProtocolUtils.Direction direction,
                       final ProtocolVersion protocolVersion) {
      this.replace(buf.readRetainedSlice(1));
    }

    @Override
    public void encode(final ByteBuf buf, final ProtocolUtils.Direction direction,
                       final ProtocolVersion protocolVersion) {
    }

    @Override
    public boolean handle(final MinecraftSessionHandler handler) {
      return true;
    }
  }

  @Test
  void releasesRetainedContentOfPacketRejectedForTrailingBytes() throws Exception {
    StateRegistry.PacketRegistry packets = new StateRegistry.PacketRegistry(
        ProtocolUtils.Direction.SERVERBOUND, StateRegistry.PLAY);
    packets.register(PartialReadPacket.class, PartialReadPacket::new,
        new StateRegistry.PacketMapping(0x42, ProtocolVersion.MINIMUM_VERSION, null, false));

    MinecraftDecoder decoder = new MinecraftDecoder(ProtocolUtils.Direction.SERVERBOUND);
    Field registry = MinecraftDecoder.class.getDeclaredField("registry");
    registry.setAccessible(true);
    registry.set(decoder, packets.getProtocolRegistry(ProtocolVersion.MINIMUM_VERSION));

    EmbeddedChannel channel = new EmbeddedChannel(decoder);
    ByteBuf frame = Unpooled.buffer();
    frame.writeByte(0x42).writeBytes(new byte[] {1, 2, 3});
    frame.retain(); // our own reference, to read the count after the decoder is done
    try {
      assertThrows(Exception.class, () -> channel.writeInbound(frame));
      assertEquals(1, frame.refCnt(), "the rejected packet kept a reference on the frame");
    } finally {
      frame.release();
      channel.finishAndReleaseAll();
    }
  }
}
