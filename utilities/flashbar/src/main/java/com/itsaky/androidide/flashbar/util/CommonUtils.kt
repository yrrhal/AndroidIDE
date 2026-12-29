package com.itsaky.androidide.flashbar.util

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.util.DisplayMetrics
import android.view.Surface.ROTATION_0
import android.view.Surface.ROTATION_180
import android.view.Surface.ROTATION_270
import android.view.Surface.ROTATION_90
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.itsaky.androidide.flashbar.util.NavigationBarPosition.BOTTOM
import com.itsaky.androidide.flashbar.util.NavigationBarPosition.LEFT
import com.itsaky.androidide.flashbar.util.NavigationBarPosition.RIGHT
import com.itsaky.androidide.flashbar.util.NavigationBarPosition.TOP
import kotlin.math.roundToInt

internal fun Activity.getStatusBarHeightInPx(): Int {
  val rectangle = Rect()

  window.decorView.getWindowVisibleDisplayFrame(rectangle)

  val statusBarHeight = rectangle.top
  val contentViewTop = window.findViewById<View>(Window.ID_ANDROID_CONTENT).top
  return if (contentViewTop == 0) { // Actionbar is not present
    statusBarHeight
  } else {
    contentViewTop - statusBarHeight
  }
}

internal fun Activity.getNavigationBarPosition(): NavigationBarPosition {
  val display = ContextCompat.getDisplayOrDefault(this)
  return when (display.rotation) {
    ROTATION_0 -> BOTTOM
    ROTATION_90 -> RIGHT
    ROTATION_180 -> TOP
    ROTATION_270 -> LEFT
    else -> BOTTOM
  }
}

internal fun Activity.getNavigationBarSizeInPx(
  windowInsets: WindowInsetsCompat? = null
): Int {
  val resolvedInsets = windowInsets
    ?: window?.decorView?.let(ViewCompat::getRootWindowInsets)
    ?: return 0
  val navBarInsets = resolvedInsets.getInsets(WindowInsetsCompat.Type.navigationBars())

  return when (getNavigationBarPosition()) {
    LEFT -> navBarInsets.left
    RIGHT -> navBarInsets.right
    TOP -> navBarInsets.top
    BOTTOM -> navBarInsets.bottom
  }
}

internal fun Activity?.getRootView(): ViewGroup? {
  if (this == null || window == null) {
    return null
  }
  return window.decorView as ViewGroup
}

internal fun Context.convertDpToPx(dp: Int): Int {
  return (dp * (resources.displayMetrics.xdpi / DisplayMetrics.DENSITY_DEFAULT)).roundToInt()
}

internal fun Context.convertPxToDp(px: Int): Int {
  return (px / (resources.displayMetrics.xdpi / DisplayMetrics.DENSITY_DEFAULT)).roundToInt()
}

inline fun <T : View> T.afterMeasured(crossinline f: T.() -> Unit) {
  viewTreeObserver.addOnGlobalLayoutListener(
    object : ViewTreeObserver.OnGlobalLayoutListener {
      override fun onGlobalLayout() {
        if (measuredWidth > 0 && measuredHeight > 0) {
          viewTreeObserver.removeOnGlobalLayoutListener(this)
          f()
        }
      }
    }
  )
}

internal enum class NavigationBarPosition {
  BOTTOM,
  RIGHT,
  LEFT,
  TOP
}
