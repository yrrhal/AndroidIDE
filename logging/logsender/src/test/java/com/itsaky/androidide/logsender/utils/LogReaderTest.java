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

import com.itsaky.androidide.logsender.socket.ISocketCommand;
import com.itsaky.androidide.logsender.socket.SenderInfoCommand;
import com.itsaky.androidide.logsender.socket.SocketCommandParser;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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

      // Print own PID and then block so LogReader blocks in reader.readLine()
      LogReader reader =
          new LogReader(
              senderId,
              pkg,
              server.getLocalPort(),
              new String[] {"sh", "-c", "echo $$; exec sleep 60"});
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

  @Test
  public void logReader_sendsHandshakeAndStreamsLinesOverLoopback() throws Exception {
    final String senderId = UUID.randomUUID().toString();
    final String packageName = "com.example.logtest";
    final String token = "token-12345";
    final List<String> receivedLines = new ArrayList<>();
    final CountDownLatch finished = new CountDownLatch(1);

    try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      final int port = serverSocket.getLocalPort();

      final Thread serverThread =
          new Thread(
              () -> {
                try (Socket client = serverSocket.accept();
                    BufferedReader reader =
                        new BufferedReader(
                            new InputStreamReader(
                                client.getInputStream(), StandardCharsets.UTF_8))) {
                  String line;
                  while ((line = reader.readLine()) != null) {
                    receivedLines.add(line);
                  }
                } catch (Exception ignored) {
                  // test assertion below verifies received lines
                } finally {
                  finished.countDown();
                }
              });
      serverThread.start();

      final String[] cmd =
          new String[] {"/bin/sh", "-c", "printf 'first log line\\nsecond log line\\n'"};
      final LogReader logReader = new LogReader(senderId, packageName, port, token, cmd);
      logReader.start();
      logReader.join(5_000);

      assertThat(logReader.isAlive()).isFalse();
      assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(receivedLines).hasSize(3);

      final ISocketCommand handshake = SocketCommandParser.parse(receivedLines.get(0));
      assertThat(handshake).isInstanceOf(SenderInfoCommand.class);
      final SenderInfoCommand info = (SenderInfoCommand) handshake;
      assertThat(info.senderId).isEqualTo(senderId);
      assertThat(info.packageName).isEqualTo(packageName);
      assertThat(info.token).isEqualTo(token);

      assertThat(receivedLines.get(1)).isEqualTo("first log line");
      assertThat(receivedLines.get(2)).isEqualTo("second log line");
    }
  }

  @Test
  public void logReader_cancelInterruptsAndStopsStreaming() throws Exception {
    final String senderId = UUID.randomUUID().toString();
    final CountDownLatch handshakeReceived = new CountDownLatch(1);

    try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      final int port = serverSocket.getLocalPort();
      final Thread serverThread =
          new Thread(
              () -> {
                try (Socket client = serverSocket.accept();
                    BufferedReader reader =
                        new BufferedReader(
                            new InputStreamReader(
                                client.getInputStream(), StandardCharsets.UTF_8))) {
                  if (reader.readLine() != null) {
                    handshakeReceived.countDown();
                  }
                  while (reader.readLine() != null) {
                    // drain until closed
                  }
                } catch (Exception ignored) {
                }
              });
      serverThread.start();

      final String[] cmd =
          new String[] {
            "/bin/sh",
            "-c",
            "i=0; while [ $i -lt 200 ]; do echo \"line-$i\"; i=$((i+1)); sleep 0.05; done"
          };
      final LogReader logReader = new LogReader(senderId, "com.example.cancel", port, cmd);
      logReader.start();

      assertThat(handshakeReceived.await(5, TimeUnit.SECONDS)).isTrue();
      logReader.cancel();
      logReader.join(5_000);
      assertThat(logReader.isAlive()).isFalse();
    }
  }

  @Test
  public void logReader_connectionFailureTerminatesCleanly() throws Exception {
    final int closedPort;
    try (ServerSocket tmp = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      closedPort = tmp.getLocalPort();
    }

    final LogReader logReader =
        new LogReader(
            UUID.randomUUID().toString(),
            "com.example.fail",
            closedPort,
            new String[] {"/bin/sh", "-c", "echo unused"});
    logReader.start();
    logReader.join(5_000);
    assertThat(logReader.isAlive()).isFalse();
  }
}
