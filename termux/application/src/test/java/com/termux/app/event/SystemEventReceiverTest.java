package com.termux.app.event;

import android.app.Application;
import android.content.Intent;
import android.os.Build;
import androidx.test.core.app.ApplicationProvider;
import java.util.List;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowApplication;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
public class SystemEventReceiverTest {

    @Test
    public void testRegisterAndUnregisterPackageUpdateEventsOnApi34() {
        Application app = ApplicationProvider.getApplicationContext();

        SystemEventReceiver.registerPackageUpdateEvents(app);
        try {
            List<ShadowApplication.Wrapper> wrappers =
                Shadows.shadowOf(app).getRegisteredReceivers();
            boolean found = false;
            for (ShadowApplication.Wrapper wrapper : wrappers) {
                if (wrapper.getBroadcastReceiver() == SystemEventReceiver.getInstance()) {
                    found = true;
                    Assert.assertTrue(wrapper.getIntentFilter().hasAction(Intent.ACTION_PACKAGE_ADDED));
                    Assert.assertTrue(wrapper.getIntentFilter().hasAction(Intent.ACTION_PACKAGE_REMOVED));
                    Assert.assertTrue(wrapper.getIntentFilter().hasAction(Intent.ACTION_PACKAGE_REPLACED));
                    Assert.assertTrue(wrapper.getIntentFilter().hasDataScheme("package"));
                }
            }
            Assert.assertTrue("SystemEventReceiver should be registered", found);
        } finally {
            SystemEventReceiver.unregisterPackageUpdateEvents(app);
        }
    }
}
