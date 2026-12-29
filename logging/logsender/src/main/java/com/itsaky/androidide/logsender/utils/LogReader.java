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

import com.itsaky.androidide.logsender.socket.ISocketCommand;
import com.itsaky.androidide.logsender.socket.SenderInfoCommand;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Reads application logs with `logcat`.
 *
 * @author Akash Yadav
 */
public class LogReader extends Thread {

  private final String senderId;
  private final String packageName;
  private final int port;
  private final String token;
  private final ProcessBuilder processBuilder;
  private final AtomicBoolean isInterrupted = new AtomicBoolean(false);
  private volatile Process activeProcess;
  private volatile Socket activeSocket;

  public LogReader(String senderId, String packageName, int port) {
    this(senderId, packageName, port, "", defaultCmd());
  }

  public LogReader(String senderId, String packageName, int port, String token) {
    this(senderId, packageName, port, token, defaultCmd());
  }

  public LogReader(String senderId, String packageName, int port, String[] cmd) {
    this(senderId, packageName, port, "", cmd);
  }

  public LogReader(String senderId, String packageName, int port, String token, String[] cmd) {
    super("AndroidIDE-LogReader");
    this.senderId = senderId;
    this.packageName = packageName;
    this.port = port;
    this.token = token == null ? "" : token;

    this.processBuilder = new ProcessBuilder(cmd);
    this.processBuilder.redirectErrorStream(true);
  }

  private static String[] defaultCmd() {
    return new String[] {"logcat", "-v", "threadtime"};
  }

  @Override
  public void run() {
    Logger.info("Starting to read logs...");
    Socket socket = null;
    Process process = null;
    try {
      if (isInterrupted.get()) {
        return;
      }

      socket = new Socket(InetAddress.getLoopbackAddress(), port);
      this.activeSocket = socket;
      if (isInterrupted.get()) {
        return;
      }

      process = processBuilder.start();
      this.activeProcess = process;
      if (isInterrupted.get()) {
        return;
      }

      try (final BufferedReader reader =
          new BufferedReader(new InputStreamReader(process.getInputStream()))) {

        final OutputStream outputStream = socket.getOutputStream();

        // Send the sender info
        writeCommand(
            new SenderInfoCommand(this.senderId, this.packageName, this.token), outputStream);

        String line;
        while (!isInterrupted.get() && (line = reader.readLine()) != null) {
          line += "\n";
          outputStream.write(line.getBytes(StandardCharsets.UTF_8));
        }

      } catch (IOException ioError) {
        if (!isInterrupted.get()) {
          Logger.error("Error reading from the logcat process or writing to the socket", ioError);
        }
      }
    } catch (IOException ioError) {
      if (!isInterrupted.get()) {
        Logger.error("Error creating the socket or starting the process", ioError);
      }
    } finally {
      this.activeProcess = null;
      this.activeSocket = null;
      if (process != null) {
        process.destroy();
      }
      if (socket != null) {
        try {
          socket.close();
        } catch (IOException e) {
          Logger.debug("Error closing LogReader socket", e);
        }
      }
    }
  }

  private void writeCommand(ISocketCommand command, OutputStream outputStream) throws IOException {
    outputStream.write((command.toString() + "\n").getBytes(StandardCharsets.UTF_8));
    outputStream.flush();
  }

  public void cancel() {
    this.isInterrupted.set(true);
    final Process process = this.activeProcess;
    if (process != null) {
      process.destroy();
    }
    final Socket socket = this.activeSocket;
    if (socket != null) {
      try {
        socket.close();
      } catch (IOException e) {
        Logger.debug("Error closing LogReader socket on cancel", e);
      }
    }
    this.interrupt();
  }
}
