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

import static com.google.common.truth.Truth.assertThat;

import java.util.UUID;
import org.junit.Test;

public class SocketCommandTest {

  private static final String D = ISocketCommand.PARAM_DELIMITER;

  @Test
  public void senderInfoCommand_twoArgConstructor_omitsTokenInSerialization() {
    final String uuid = UUID.randomUUID().toString();
    final SenderInfoCommand cmd = new SenderInfoCommand(uuid, "com.example.demo");

    assertThat(cmd.getName()).isEqualTo(SenderInfoCommand.NAME);
    assertThat(cmd.senderId).isEqualTo(uuid);
    assertThat(cmd.packageName).isEqualTo("com.example.demo");
    assertThat(cmd.token).isEmpty();
    assertThat(cmd.getParams()).asList().containsExactly(uuid, "com.example.demo").inOrder();
    assertThat(cmd.toString()).isEqualTo("/sender" + D + uuid + D + "com.example.demo");
  }

  @Test
  public void senderInfoCommand_nullToken_normalizesToEmptyString() {
    final String uuid = UUID.randomUUID().toString();
    final SenderInfoCommand cmd = new SenderInfoCommand(uuid, "com.example.demo", null);

    assertThat(cmd.token).isEmpty();
    assertThat(cmd.getParams()).asList().containsExactly(uuid, "com.example.demo").inOrder();
    assertThat(cmd.toString()).isEqualTo("/sender" + D + uuid + D + "com.example.demo");
  }

  @Test
  public void senderInfoCommand_withToken_includesTokenInSerialization() {
    final String uuid = UUID.randomUUID().toString();
    final String token = "deadbeef0123456789";
    final SenderInfoCommand cmd = new SenderInfoCommand(uuid, "com.example.demo", token);

    assertThat(cmd.token).isEqualTo(token);
    assertThat(cmd.getParams()).asList().containsExactly(uuid, "com.example.demo", token).inOrder();
    assertThat(cmd.toString()).isEqualTo("/sender" + D + uuid + D + "com.example.demo" + D + token);
  }

  @Test
  public void signalCommand_stopAndCustomSignals_behaviorAndEquality() {
    assertThat(SignalCommand.STOP.getName()).isEqualTo("stop");
    assertThat(SignalCommand.STOP.toString()).isEqualTo("/stop");

    final SignalCommand stopCopy = new SignalCommand("stop");
    final SignalCommand custom = new SignalCommand("ping");

    assertThat(stopCopy).isEqualTo(SignalCommand.STOP);
    assertThat(stopCopy.hashCode()).isEqualTo(SignalCommand.STOP.hashCode());
    assertThat(custom).isNotEqualTo(SignalCommand.STOP);
    assertThat(custom).isNotEqualTo("ping");
    assertThat(custom.toString()).isEqualTo("/ping");
  }
}
