/*
 * Copyright (C) 2026 Velocity Contributors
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

package com.velocitypowered.proxy.protocol.netty;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.velocitypowered.proxy.protocol.ProtocolUtils;
import com.velocitypowered.proxy.protocol.packet.LegacyPingPacket;
import com.velocitypowered.proxy.protocol.packet.legacyping.LegacyMinecraftPingVersion;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * A modern frame whose VarInt length starts with 0xFE (254, 382, ...) is not a legacy ping
 * (upstream PR #1908): Floodgate handshakes land on these lengths.
 */
class LegacyPingDecoderTest {

  private static byte[] modernFrame(int bodyLength) {
    ByteBuf buf = Unpooled.buffer();
    ProtocolUtils.writeVarInt(buf, bodyLength);
    buf.writeByte(0x00); // handshake packet id
    buf.writeZero(bodyLength - 1);
    return ByteBufUtil.getBytes(buf);
  }

  private static Object decode(byte[] bytes) {
    EmbeddedChannel channel = new EmbeddedChannel(new LegacyPingDecoder());
    channel.writeInbound(Unpooled.wrappedBuffer(bytes));
    return channel.readInbound();
  }

  private static void assertPassedThrough(byte[] frame) {
    Object out = decode(frame);
    ByteBuf buf = assertInstanceOf(ByteBuf.class, out);
    assertArrayEquals(frame, ByteBufUtil.getBytes(buf));
    buf.release();
  }

  @Test
  void modernHandshakeOf254BytesIsPassedThrough() {
    byte[] frame = modernFrame(254);
    assertEquals((byte) 0xFE, frame[0]);
    assertEquals((byte) 0x01, frame[1]);
    assertPassedThrough(frame);
  }

  @Test
  void modernHandshakeOf382BytesIsPassedThrough() {
    byte[] frame = modernFrame(382);
    assertEquals((byte) 0xFE, frame[0]);
    assertPassedThrough(frame);
  }

  @Test
  void ping13IsDecoded() {
    LegacyPingPacket ping = assertInstanceOf(LegacyPingPacket.class, decode(new byte[] {(byte) 0xFE}));
    assertEquals(LegacyMinecraftPingVersion.MINECRAFT_1_3, ping.getVersion());
  }

  @Test
  void ping14IsDecoded() {
    LegacyPingPacket ping = assertInstanceOf(LegacyPingPacket.class,
        decode(new byte[] {(byte) 0xFE, 0x01}));
    assertEquals(LegacyMinecraftPingVersion.MINECRAFT_1_4, ping.getVersion());
  }

  @Test
  void ping16IsDecoded() {
    ByteBuf buf = Unpooled.buffer();
    buf.writeByte(0xFE).writeByte(0x01).writeByte(0xFA);
    writeLegacyString(buf, "MC|PingHost");
    String host = "play.example.net";
    buf.writeShort(7 + host.length() * 2);
    buf.writeByte(78);
    writeLegacyString(buf, host);
    buf.writeInt(25565);

    LegacyPingPacket ping = assertInstanceOf(LegacyPingPacket.class,
        decode(ByteBufUtil.getBytes(buf)));
    assertEquals(LegacyMinecraftPingVersion.MINECRAFT_1_6, ping.getVersion());
    assertEquals(host, ping.getVhost().getHostString());
    assertEquals(25565, ping.getVhost().getPort());
  }

  @Test
  void modernFrameOfOtherLengthIsPassedThrough() {
    byte[] frame = modernFrame(16);
    assertPassedThrough(frame);
  }

  private static void writeLegacyString(ByteBuf buf, String value) {
    buf.writeShort(value.length());
    buf.writeCharSequence(value, StandardCharsets.UTF_16BE);
  }
}
