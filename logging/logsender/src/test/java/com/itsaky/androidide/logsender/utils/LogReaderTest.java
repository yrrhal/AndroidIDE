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

package com.itsaky.androidide.logsender.utils;

import static com.google.common.truth.Truth.assertThat;

import com.itsaky.androidide.logsender.socket.SenderInfoCommand;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.UUID;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class LogReaderTest {

  @Test
  public void cancel_unblocksReadLine_andDestroysSubprocess() throws Exception {
    final String senderId = UUID.randomUUID().toString();
    final String pkg = "com.example.test";

    try (ServerSocket server = new ServerSocket(0)) {
      server.setSoTimeout(5000);

      // Print newline + own PID and then block so LogReader blocks in reader.readLine()
      LogReader reader = new LogReader(
          senderId,
          pkg,
          server.getLocalPort(),
          new String[]{"sh", "-c", "echo ''; echo $$; exec sleep 60"}
      );
      reader.start();

      try (Socket client = server.accept();
          BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream()))) {

        String handshake = in.readLine();
        assertThat(handshake).isEqualTo(new SenderInfoCommand(senderId, pkg).toString().trim());

        String pidLine = in.readLine();
        assertThat(pidLine).isNotNull();
        long pid = Long.parseLong(pidLine.trim());

        reader.cancel();
        reader.join(5000);

        assertThat(reader.isAlive()).isFalse();

        // Give the OS a brief moment to reap the terminated child process
        long deadline = System.currentTimeMillis() + 3000;
        boolean processAlive = true;
        while (System.currentTimeMillis() < deadline) {
          int exit = new ProcessBuilder("kill", "-0", String.valueOf(pid)).start().waitFor();
          if (exit != 0) {
            processAlive = false;
            break;
          }
          Thread.sleep(50);
        }
        assertThat(processAlive).isFalse();
      }
    }
  }
}
