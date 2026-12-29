/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.itsaky.androidide.logsender.socket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.UUID;
import org.junit.Test;

public class SocketCommandParserTest {

  private static final String D = ISocketCommand.PARAM_DELIMITER;

  @Test
  public void testParseMalformedInputsReturnNullWithoutThrowing() {
    final String uuid = UUID.randomUUID().toString();

    assertNull(SocketCommandParser.parse(null));
    assertNull(SocketCommandParser.parse(""));
    assertNull(SocketCommandParser.parse("/"));
    assertNull(SocketCommandParser.parse("sender" + D + uuid + D + "com.example.app"));
    assertNull(SocketCommandParser.parse("/sender" + D + uuid));
    assertNull(SocketCommandParser.parse("/sender" + D + uuid + D));
    assertNull(SocketCommandParser.parse("/sender" + D + "not-a-uuid" + D + "com.example.app"));
    assertNull(SocketCommandParser.parse("/sender" + D + uuid + D + D + "secret"));
    assertNull(SocketCommandParser.parse("/sender" + D + uuid + D + "com.example.app" + D + "tok" + D + "extra"));
    assertNull(SocketCommandParser.parse("/" + D));
    assertNull(SocketCommandParser.parse("/unknown"));
  }

  @Test
  public void testParseStopSignal() {
    final ISocketCommand cmd = SocketCommandParser.parse("/stop");
    assertEquals(SignalCommand.STOP, cmd);
  }

  @Test
  public void testParseSenderInfoWithoutToken() {
    final String uuid = UUID.randomUUID().toString();
    final ISocketCommand cmd = SocketCommandParser.parse("/sender" + D + uuid + D + "com.example.app");
    assertNotNull(cmd);
    assertTrue(cmd instanceof SenderInfoCommand);
    final SenderInfoCommand senderCmd = (SenderInfoCommand) cmd;
    assertEquals(uuid, senderCmd.senderId);
    assertEquals("com.example.app", senderCmd.packageName);
    assertEquals("", senderCmd.token);
  }

  @Test
  public void testParseSenderInfoWithTokenRoundTrip() {
    final String uuid = UUID.randomUUID().toString();
    final String token = "0123456789abcdef0123456789abcdef";
    final SenderInfoCommand original = new SenderInfoCommand(uuid, "com.example.app", token);
    final ISocketCommand parsed = SocketCommandParser.parse(original.toString());
    assertNotNull(parsed);
    assertTrue(parsed instanceof SenderInfoCommand);
    final SenderInfoCommand senderCmd = (SenderInfoCommand) parsed;
    assertEquals(uuid, senderCmd.senderId);
    assertEquals("com.example.app", senderCmd.packageName);
    assertEquals(token, senderCmd.token);
  }
}
