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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.proxy.connection.MinecraftSessionHandler;
import com.velocitypowered.proxy.protocol.netty.MinecraftDecoder;
import com.velocitypowered.proxy.protocol.util.DeferredByteBufHolder;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ResourceLeakDetector;
import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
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

  private static final String FRAME_HINT = "btc-leak-test-rejected-frame";
  private static final String CONTROL_HINT = "btc-leak-test-control";

  private static MinecraftDecoder decoderWithPartialReadPacket() throws Exception {
    StateRegistry.PacketRegistry packets = new StateRegistry.PacketRegistry(
        ProtocolUtils.Direction.SERVERBOUND, StateRegistry.PLAY);
    packets.register(PartialReadPacket.class, PartialReadPacket::new,
        new StateRegistry.PacketMapping(0x42, ProtocolVersion.MINIMUM_VERSION, null, false));

    MinecraftDecoder decoder = new MinecraftDecoder(ProtocolUtils.Direction.SERVERBOUND);
    Field registry = MinecraftDecoder.class.getDeclaredField("registry");
    registry.setAccessible(true);
    registry.set(decoder, packets.getProtocolRegistry(ProtocolVersion.MINIMUM_VERSION));
    return decoder;
  }

  @SuppressWarnings("unchecked")
  private static ResourceLeakDetector<ByteBuf> byteBufLeakDetector() throws Exception {
    // The detector every leak-aware ByteBuf from the default allocators reports to.
    Field field = Class.forName("io.netty.buffer.AbstractByteBuf").getDeclaredField("leakDetector");
    field.setAccessible(true);
    return (ResourceLeakDetector<ByteBuf>) field.get(null);
  }

  /** Decodes one rejected frame; nothing outside this method keeps a reference to it. */
  private static void decodeRejectedFrame() throws Exception {
    EmbeddedChannel channel = new EmbeddedChannel(decoderWithPartialReadPacket());
    // Direct buffers: the unpooled allocator only tracks those for leaks, not heap ones.
    ByteBuf frame = Unpooled.directBuffer();
    frame.writeByte(0x42).writeBytes(new byte[] {1, 2, 3});
    frame.touch(FRAME_HINT);
    try {
      assertThrows(Exception.class, () -> channel.writeInbound(frame));
    } finally {
      channel.finishAndReleaseAll();
    }
  }

  /** Allocates a buffer and drops it unreleased: the detector must report this one. */
  private static void leakControlBuffer() {
    Unpooled.directBuffer(8).writeLong(42L).touch(CONTROL_HINT);
  }

  @Test
  void paranoidLeakDetectorSeesNoLeakFromRejectedPacket() throws Exception {
    ResourceLeakDetector.Level previous = ResourceLeakDetector.getLevel();
    ResourceLeakDetector<ByteBuf> detector = byteBufLeakDetector();
    List<String> leaks = new CopyOnWriteArrayList<>();
    ResourceLeakDetector.setLevel(ResourceLeakDetector.Level.PARANOID);
    detector.setLeakListener((resourceType, records) -> leaks.add(records));
    try {
      decodeRejectedFrame();
      leakControlBuffer();

      // Leaks are reported when the detector polls its queue, on a later track(): collect
      // garbage, then allocate and release tracked buffers until the control leak shows up.
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
      int roundsAfterControl = 0;
      while (System.nanoTime() < deadline && roundsAfterControl < 5) {
        System.gc();
        Thread.sleep(20);
        Unpooled.directBuffer(1).release();
        if (leaks.stream().anyMatch(records -> records.contains(CONTROL_HINT))) {
          roundsAfterControl++;
        }
      }

      assertTrue(leaks.stream().anyMatch(records -> records.contains(CONTROL_HINT)),
          "the leak detector never reported the control buffer, the test proves nothing");
      assertFalse(leaks.stream().anyMatch(records -> records.contains(FRAME_HINT)),
          "the rejected frame leaked: " + leaks);
    } finally {
      detector.setLeakListener(null);
      ResourceLeakDetector.setLevel(previous);
    }
  }

  @Test
  void releasesRetainedContentOfPacketRejectedForTrailingBytes() throws Exception {
    EmbeddedChannel channel = new EmbeddedChannel(decoderWithPartialReadPacket());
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
