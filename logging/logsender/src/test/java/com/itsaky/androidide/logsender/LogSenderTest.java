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

package com.itsaky.androidide.logsender;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Process;
import android.os.RemoteException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

@RunWith(RobolectricTestRunner.class)
public class LogSenderTest {

  private static class FakeLogReceiver extends ILogReceiver.Stub {
    final AtomicInteger pingCount = new AtomicInteger(0);
    final AtomicReference<ILogSender> connectedSender = new AtomicReference<>();
    final AtomicReference<String> disconnectedPackage = new AtomicReference<>();
    final AtomicReference<String> disconnectedId = new AtomicReference<>();
    boolean throwOnConnect = false;

    @Override
    public void ping() {
      pingCount.incrementAndGet();
    }

    @Override
    public void connect(ILogSender sender) throws RemoteException {
      if (throwOnConnect) {
        throw new RemoteException("simulated remote failure");
      }
      connectedSender.set(sender);
    }

    @Override
    public void disconnect(String packageName, String senderId) {
      disconnectedPackage.set(packageName);
      disconnectedId.set(senderId);
    }
  }

  private static class RecordingContext extends ContextWrapper {
    private final String pkgName;
    boolean bindResult = true;
    int bindCalls = 0;
    int unbindCalls = 0;
    int stopServiceCalls = 0;
    Intent lastBindIntent;
    Intent lastStopIntent;

    RecordingContext(Context base, String pkgName) {
      super(base);
      this.pkgName = pkgName;
    }

    @Override
    public String getPackageName() {
      return pkgName;
    }

    @Override
    public boolean bindService(Intent service, ServiceConnection conn, int flags) {
      bindCalls++;
      lastBindIntent = service;
      return bindResult;
    }

    @Override
    public void unbindService(ServiceConnection conn) {
      unbindCalls++;
    }

    @Override
    public boolean stopService(Intent name) {
      stopServiceCalls++;
      lastStopIntent = name;
      return true;
    }
  }

  @Test
  public void initialState_hasValidUuidAndUnknownPackage() {
    final LogSender sender = new LogSender();

    assertThat(UUID.fromString(sender.getId())).isNotNull();
    assertThat(sender.getPackageName()).isEqualTo(LogSender.PACKAGE_UNKNOWN);
    assertThat(sender.getPid()).isEqualTo(Process.myPid());
    assertThat(sender.isBinding()).isFalse();
    assertThat(sender.isConnected()).isFalse();

    // Should not throw
    sender.ping();
  }

  @Test
  public void bind_rejectsAndroidIdeOwnPackage() {
    final LogSender sender = new LogSender();
    final RecordingContext ctx = new RecordingContext(
        RuntimeEnvironment.getApplication(),
        LogSender.PACKAGE_ANDROIDIDE
    );

    assertThat(sender.bind(ctx)).isFalse();
    assertThat(ctx.bindCalls).isEqualTo(0);
    assertThat(sender.isBinding()).isFalse();
    assertThat(sender.getPackageName()).isEqualTo(LogSender.PACKAGE_ANDROIDIDE);
  }

  @Test
  public void bind_bindsToLogReceiverServiceAndAvoidsDuplicateBinds() {
    final LogSender sender = new LogSender();
    final RecordingContext ctx = new RecordingContext(
        RuntimeEnvironment.getApplication(),
        "com.example.client"
    );

    assertThat(sender.bind(ctx)).isTrue();
    assertThat(sender.isBinding()).isTrue();
    assertThat(sender.getPackageName()).isEqualTo("com.example.client");
    assertThat(ctx.bindCalls).isEqualTo(1);
    assertThat(ctx.lastBindIntent.getAction()).isEqualTo(LogSender.SERVICE_ACTION);
    assertThat(ctx.lastBindIntent.getPackage()).isEqualTo(LogSender.PACKAGE_ANDROIDIDE);

    // Calling bind again while already binding returns true without re-binding
    assertThat(sender.bind(ctx)).isTrue();
    assertThat(ctx.bindCalls).isEqualTo(1);
  }

  @Test
  public void onServiceConnected_connectsReceiverAndTransitionsState() {
    final LogSender sender = new LogSender();
    final RecordingContext ctx = new RecordingContext(
        RuntimeEnvironment.getApplication(),
        "com.example.client"
    );
    final FakeLogReceiver receiver = new FakeLogReceiver();

    assertThat(sender.bind(ctx)).isTrue();
    sender.onServiceConnected(new ComponentName(LogSender.PACKAGE_ANDROIDIDE, "LogReceiver"), receiver);

    assertThat(sender.isConnected()).isTrue();
    assertThat(receiver.connectedSender.get()).isSameInstanceAs(sender);

    // Calling bind when already connected returns true without binding again
    assertThat(sender.bind(ctx)).isTrue();
    assertThat(ctx.bindCalls).isEqualTo(1);
  }

  @Test
  public void onServiceConnected_throwsOnNullBinderOrRemoteException() {
    final LogSender sender = new LogSender();
    assertThrows(
        IllegalStateException.class,
        () -> sender.onServiceConnected(new ComponentName("pkg", "cls"), null)
    );

    final FakeLogReceiver failingReceiver = new FakeLogReceiver();
    failingReceiver.throwOnConnect = true;
    assertThrows(
        RuntimeException.class,
        () -> sender.onServiceConnected(new ComponentName("pkg", "cls"), failingReceiver)
    );
  }

  @Test
  public void onServiceDisconnected_notifiesReceiverUnbindsAndResetsFlags() {
    final LogSender sender = new LogSender();
    final RecordingContext ctx = new RecordingContext(
        RuntimeEnvironment.getApplication(),
        "com.example.client"
    );
    final FakeLogReceiver receiver = new FakeLogReceiver();

    sender.bind(ctx);
    sender.onServiceConnected(new ComponentName(LogSender.PACKAGE_ANDROIDIDE, "LogReceiver"), receiver);
    sender.onServiceDisconnected(new ComponentName(LogSender.PACKAGE_ANDROIDIDE, "LogReceiver"));

    assertThat(sender.isConnected()).isFalse();
    assertThat(sender.isBinding()).isFalse();
    assertThat(receiver.pingCount.get()).isEqualTo(1);
    assertThat(receiver.disconnectedPackage.get()).isEqualTo("com.example.client");
    assertThat(receiver.disconnectedId.get()).isEqualTo(sender.getId());
    assertThat(ctx.unbindCalls).isEqualTo(1);
  }

  @Test
  public void onDisconnect_unbindsAndStopsLogSenderServiceWithoutNotifyingReceiver() {
    final LogSender sender = new LogSender();
    final RecordingContext ctx = new RecordingContext(
        RuntimeEnvironment.getApplication(),
        "com.example.client"
    );
    final FakeLogReceiver receiver = new FakeLogReceiver();

    sender.bind(ctx);
    sender.onServiceConnected(new ComponentName(LogSender.PACKAGE_ANDROIDIDE, "LogReceiver"), receiver);
    sender.onDisconnect();

    assertThat(sender.isConnected()).isFalse();
    assertThat(sender.isBinding()).isFalse();
    assertThat(receiver.disconnectedId.get()).isNull();
    assertThat(ctx.unbindCalls).isEqualTo(1);
    assertThat(ctx.stopServiceCalls).isEqualTo(1);
    assertThat(ctx.lastStopIntent.getComponent().getClassName())
        .isEqualTo(LogSenderService.class.getName());
  }

  @Test
  public void destroy_disconnectsAndUnbinds() {
    final LogSender sender = new LogSender();
    final RecordingContext ctx = new RecordingContext(
        RuntimeEnvironment.getApplication(),
        "com.example.client"
    );
    final FakeLogReceiver receiver = new FakeLogReceiver();

    sender.bind(ctx);
    sender.onServiceConnected(new ComponentName(LogSender.PACKAGE_ANDROIDIDE, "LogReceiver"), receiver);
    sender.destroy(ctx);

    assertThat(sender.isConnected()).isFalse();
    assertThat(sender.isBinding()).isFalse();
    assertThat(receiver.disconnectedPackage.get()).isEqualTo("com.example.client");
    assertThat(receiver.disconnectedId.get()).isEqualTo(sender.getId());
    assertThat(ctx.unbindCalls).isEqualTo(1);
  }
}
