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

package com.itsaky.androidide.utils

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.window.layout.WindowMetrics
import androidx.window.layout.WindowMetricsCalculator
import androidx.window.layout.WindowMetricsCalculatorDecorator
import com.google.common.truth.Truth.assertThat
import com.termux.shared.view.ViewUtils
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.O, Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class DisplayHelpersTest {

  @After
  fun tearDown() {
    WindowMetricsCalculator.reset()
  }

  @Test
  fun `ViewUtils getDisplaySize throws IllegalArgumentException for non-visual context`() {
    val appContext: Context = ApplicationProvider.getApplicationContext()

    val currentEx = assertThrows(IllegalArgumentException::class.java) {
      ViewUtils.getDisplaySize(appContext, true)
    }
    assertThat(currentEx.message).contains("non-visual Context")

    val wrappedAppContext = ContextWrapper(appContext)
    val maxEx = assertThrows(IllegalArgumentException::class.java) {
      ViewUtils.getDisplaySize(wrappedAppContext, false)
    }
    assertThat(maxEx.message).contains("non-visual Context")
  }

  @Test
  fun `ViewUtils getDisplaySize delegates to WindowMetricsCalculator for Activity and ContextWrapper`() {
    val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    val calculator = WindowMetricsCalculator.getOrCreate()
    val expectedCurrent = calculator.computeCurrentWindowMetrics(activity).bounds
    val expectedMax = calculator.computeMaximumWindowMetrics(activity).bounds

    assertThat(ViewUtils.getDisplaySize(activity, true))
      .isEqualTo(Point(expectedCurrent.width(), expectedCurrent.height()))
    assertThat(ViewUtils.getDisplaySize(activity, false))
      .isEqualTo(Point(expectedMax.width(), expectedMax.height()))
    assertThat(ViewUtils.getDisplaySize(ContextWrapper(activity), true))
      .isEqualTo(Point(expectedCurrent.width(), expectedCurrent.height()))
  }

  @Test
  fun `ViewUtils getDisplaySize and getDisplayOrientation distinguish current vs maximum bounds`() {
    val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    WindowMetricsCalculator.overrideDecorator(object : WindowMetricsCalculatorDecorator {
      override fun decorate(calculator: WindowMetricsCalculator): WindowMetricsCalculator {
        return object : WindowMetricsCalculator {
          override fun computeCurrentWindowMetrics(activity: Activity): WindowMetrics {
            return WindowMetrics(Rect(0, 0, 600, 800))
          }

          override fun computeMaximumWindowMetrics(activity: Activity): WindowMetrics {
            return WindowMetrics(Rect(0, 0, 1080, 1920))
          }
        }
      }
    })

    assertThat(ViewUtils.getDisplaySize(activity, true)).isEqualTo(Point(600, 800))
    assertThat(ViewUtils.getDisplaySize(activity, false)).isEqualTo(Point(1080, 1920))
    assertThat(ViewUtils.getDisplayOrientation(activity)).isEqualTo(Configuration.ORIENTATION_PORTRAIT)

    WindowMetricsCalculator.overrideDecorator(object : WindowMetricsCalculatorDecorator {
      override fun decorate(calculator: WindowMetricsCalculator): WindowMetricsCalculator {
        return object : WindowMetricsCalculator {
          override fun computeCurrentWindowMetrics(activity: Activity): WindowMetrics {
            return WindowMetrics(Rect(0, 0, 960, 1080))
          }

          override fun computeMaximumWindowMetrics(activity: Activity): WindowMetrics {
            return WindowMetrics(Rect(0, 0, 1920, 1080))
          }
        }
      }
    })

    assertThat(ViewUtils.getDisplaySize(activity, true)).isEqualTo(Point(960, 1080))
    assertThat(ViewUtils.getDisplaySize(activity, false)).isEqualTo(Point(1920, 1080))
    assertThat(ViewUtils.getDisplayOrientation(activity)).isEqualTo(Configuration.ORIENTATION_LANDSCAPE)
  }
}
