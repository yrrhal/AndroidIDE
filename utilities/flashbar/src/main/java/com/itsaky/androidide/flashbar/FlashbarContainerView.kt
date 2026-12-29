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

package com.itsaky.androidide.flashbar

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.HapticFeedbackConstants.VIRTUAL_KEY
import android.view.MotionEvent
import android.view.MotionEvent.ACTION_DOWN
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.RelativeLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.itsaky.androidide.flashbar.Flashbar.Companion.DURATION_INDEFINITE
import com.itsaky.androidide.flashbar.Flashbar.DismissEvent
import com.itsaky.androidide.flashbar.Flashbar.DismissEvent.*
import com.itsaky.androidide.flashbar.Flashbar.Vibration.DISMISS
import com.itsaky.androidide.flashbar.SwipeDismissTouchListener.DismissCallbacks
import com.itsaky.androidide.flashbar.anim.FlashAnim
import com.itsaky.androidide.flashbar.Flashbar.OnBarDismissListener
import com.itsaky.androidide.flashbar.Flashbar.OnBarShowListener
import com.itsaky.androidide.flashbar.Flashbar.OnTapListener
import com.itsaky.androidide.flashbar.Flashbar.Vibration
import com.itsaky.androidide.flashbar.Flashbar.Vibration.SHOW
import com.itsaky.androidide.flashbar.anim.FlashAnimBarBuilder
import com.itsaky.androidide.flashbar.anim.FlashAnimIconBuilder
import com.itsaky.androidide.flashbar.util.NavigationBarPosition.*
import com.itsaky.androidide.flashbar.util.afterMeasured
import com.itsaky.androidide.flashbar.util.getNavigationBarPosition
import com.itsaky.androidide.flashbar.util.getNavigationBarSizeInPx
import com.itsaky.androidide.flashbar.util.getRootView

/**
 * Container withView matching the height and width of the parent to hold a FlashbarView.
 * It will occupy the entire screens size but will be completely transparent. The
 * FlashbarView inside is the only visible component in it.
 */
internal class FlashbarContainerView(context: Context)
    : RelativeLayout(context), DismissCallbacks {

    private val dismissRunnable = Runnable { dismissInternal(TIMEOUT) }

    internal lateinit var parentFlashbar: Flashbar

    private lateinit var flashbarView: FlashbarView

    private lateinit var enterAnimBuilder: FlashAnimBarBuilder
    private lateinit var exitAnimBuilder: FlashAnimBarBuilder
    private lateinit var vibrationTargets: List<Vibration>

    private var onBarShowListener: OnBarShowListener? = null
    private var onBarDismissListener: OnBarDismissListener? = null
    private var onTapOutsideListener: OnTapListener? = null
    private var overlayColor: Int? = null
    private var iconAnimBuilder: FlashAnimIconBuilder? = null

    private var duration = DURATION_INDEFINITE
    private var isBarShowing = false
    private var isBarShown = false
    private var isBarDismissing = false
    private var barDismissOnTapOutside: Boolean = false
    private var earlyDismissalRequested = false
    private var showOverlay: Boolean = false
    private var overlayBlockable: Boolean = false
    private var isAccessibilityFocused = false
    private var isInputFocused = false

    private val globalFocusChangeListener =
        ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
            updateInputFocus(newFocus)
        }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (viewTreeObserver.isAlive) {
            viewTreeObserver.addOnGlobalFocusChangeListener(globalFocusChangeListener)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(dismissRunnable)
        if (viewTreeObserver.isAlive) {
            viewTreeObserver.removeOnGlobalFocusChangeListener(globalFocusChangeListener)
        }
        isAccessibilityFocused = false
        isInputFocused = false
        super.onDetachedFromWindow()
    }

    override fun onRequestSendAccessibilityEvent(
        child: View,
        event: AccessibilityEvent
    ): Boolean {
        if (::flashbarView.isInitialized && child === flashbarView) {
            when (event.eventType) {
                AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED -> {
                    isAccessibilityFocused = true
                    pauseDismissTimer()
                }
                AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED -> {
                    val stillFocused = hasAnyAccessibilityFocus(flashbarView)
                    isAccessibilityFocused = stillFocused
                    if (!stillFocused) {
                        resumeDismissTimer()
                    }
                }
            }
        }
        return super.onRequestSendAccessibilityEvent(child, event)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            ACTION_DOWN -> {
                val rect = Rect()
                flashbarView.getHitRect(rect)

                // Checks if the tap was outside the bar
                if (!rect.contains(event.x.toInt(), event.y.toInt())) {
                    onTapOutsideListener?.onTap(parentFlashbar)

                    if (barDismissOnTapOutside) {
                        dismissInternal(TAP_OUTSIDE)
                    }
                }
            }
        }
        return super.onInterceptTouchEvent(event)
    }

    override fun onSwipe(isSwiping: Boolean) {
        isBarDismissing = isSwiping
        if (isSwiping) {
            onBarDismissListener?.onDismissing(parentFlashbar, true)
        }
    }

    override fun onDismiss(view: View) {
        removeCallbacks(dismissRunnable)

        (parent as? ViewGroup)?.removeView(this@FlashbarContainerView)
        isBarShown = false

        flashbarView.stopIconAnimation()

        if (vibrationTargets.contains(DISMISS)) {
            performHapticFeedback(VIRTUAL_KEY)
        }

        onBarDismissListener?.onDismissed(parentFlashbar, SWIPE)
    }

    internal fun attach(flashbarView: FlashbarView) {
        this.flashbarView = flashbarView
    }

    internal fun construct() {
        isHapticFeedbackEnabled = true

        if (showOverlay) {
            setBackgroundColor(overlayColor!!)

            if (overlayBlockable) {
                isClickable = true
                isFocusable = true
            }
        }

        addView(flashbarView)
    }

    internal fun addParent(flashbar: Flashbar) {
        this.parentFlashbar = flashbar
    }

    internal fun adjustOrientation(activity: Activity) {
        applyNavigationBarMargins(activity)

        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            applyNavigationBarMargins(activity, insets)
            insets
        }

        if (isAttachedToWindow) {
            ViewCompat.requestApplyInsets(this)
        } else {
            addOnAttachStateChangeListener(object : OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    applyNavigationBarMargins(activity)
                    ViewCompat.requestApplyInsets(v)
                }

                override fun onViewDetachedFromWindow(v: View) = Unit
            })
        }
    }

    private fun applyNavigationBarMargins(
        activity: Activity,
        insets: WindowInsetsCompat? = null
    ) {
        val flashbarContainerViewLp =
            (layoutParams as? LayoutParams) ?: LayoutParams(MATCH_PARENT, MATCH_PARENT)

        val navigationBarPosition = activity.getNavigationBarPosition()
        val navigationBarSize = activity.getNavigationBarSizeInPx(insets)

        flashbarContainerViewLp.setMargins(0, 0, 0, 0)
        when (navigationBarPosition) {
            LEFT -> flashbarContainerViewLp.leftMargin = navigationBarSize
            TOP -> flashbarContainerViewLp.topMargin = navigationBarSize
            RIGHT -> flashbarContainerViewLp.rightMargin = navigationBarSize
            BOTTOM -> flashbarContainerViewLp.bottomMargin = navigationBarSize
        }

        layoutParams = flashbarContainerViewLp
    }


    internal fun show(activity: Activity) {
        if (isBarShowing || isBarShown) return

        val activityRootView = activity.getRootView() ?: return

        // Only add the withView to the parent once
        if (this.parent == null) activityRootView.addView(this)

        activityRootView.afterMeasured {
            val enterAnim = enterAnimBuilder.withView(flashbarView).build()
            enterAnim.start(object : FlashAnim.InternalAnimListener {
                override fun onStart() {
                    isBarShowing = true
                    onBarShowListener?.onShowing(parentFlashbar)
                }

                override fun onUpdate(progress: Float) {
                    onBarShowListener?.onShowProgress(parentFlashbar, progress)
                }

                override fun onStop() {
                    isBarShowing = false
                    isBarShown = true

                    flashbarView.startIconAnimation(iconAnimBuilder)

                    if (vibrationTargets.contains(SHOW)) {
                        performHapticFeedback(VIRTUAL_KEY)
                    }

                    onBarShowListener?.onShown(parentFlashbar)

                    if (earlyDismissalRequested) {
                        earlyDismissalRequested = false
                        dismiss()
                    } else {
                        handleDismiss()
                    }
                }
            })
        }
    }

    internal fun dismiss() {
        dismissInternal(MANUAL)
    }

    internal fun isBarShowing() = isBarShowing

    internal fun isBarShown() = isBarShown

    internal fun setDuration(duration: Long) {
        this.duration = duration
    }

    internal fun setBarShowListener(listener: OnBarShowListener?) {
        this.onBarShowListener = listener
    }

    internal fun setBarDismissListener(listener: OnBarDismissListener?) {
        this.onBarDismissListener = listener
    }

    internal fun setBarDismissOnTapOutside(dismiss: Boolean) {
        this.barDismissOnTapOutside = dismiss
    }

    internal fun setOnTapOutsideListener(listener: OnTapListener?) {
        this.onTapOutsideListener = listener
    }

    internal fun setOverlay(overlay: Boolean) {
        this.showOverlay = overlay
    }

    internal fun setOverlayColor(color: Int) {
        this.overlayColor = color
    }

    internal fun setOverlayBlockable(blockable: Boolean) {
        this.overlayBlockable = blockable
    }

    internal fun setEnterAnim(builder: FlashAnimBarBuilder) {
        this.enterAnimBuilder = builder
    }

    internal fun setExitAnim(builder: FlashAnimBarBuilder) {
        this.exitAnimBuilder = builder
    }

    internal fun enableSwipeToDismiss(enable: Boolean) {
        this.flashbarView.enableSwipeToDismiss(enable, this)
    }

    internal fun setVibrationTargets(targets: List<Vibration>) {
        this.vibrationTargets = targets
    }

    internal fun setIconAnim(builder: FlashAnimIconBuilder?) {
        this.iconAnimBuilder = builder
    }

    internal fun resolveEffectiveDuration(): Long {
        if (duration == DURATION_INDEFINITE || duration <= 0L) {
            return DURATION_INDEFINITE
        }

        val accessibilityManager =
            context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
                ?: return duration

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var contentFlags = AccessibilityManager.FLAG_CONTENT_TEXT
            if (::flashbarView.isInitialized && flashbarView.hasVisibleIcon()) {
                contentFlags = contentFlags or AccessibilityManager.FLAG_CONTENT_ICONS
            }
            if (::flashbarView.isInitialized && flashbarView.hasVisibleActions()) {
                contentFlags = contentFlags or AccessibilityManager.FLAG_CONTENT_CONTROLS
            }

            val baseTimeout = duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val recommended =
                accessibilityManager.getRecommendedTimeoutMillis(baseTimeout, contentFlags)
            if (recommended == Int.MAX_VALUE || recommended <= 0) {
                DURATION_INDEFINITE
            } else {
                recommended.toLong()
            }
        } else {
            if (accessibilityManager.isTouchExplorationEnabled || accessibilityManager.isEnabled) {
                DURATION_INDEFINITE
            } else {
                duration
            }
        }
    }

    private fun isDismissTimerPaused(): Boolean {
        return isAccessibilityFocused ||
            isInputFocused ||
            (::flashbarView.isInitialized && flashbarView.hasFocus())
    }

    private fun pauseDismissTimer() {
        removeCallbacks(dismissRunnable)
    }

    private fun resumeDismissTimer() {
        if (!isBarShown || isBarDismissing || isDismissTimerPaused()) {
            return
        }
        handleDismiss()
    }

    private fun updateInputFocus(newFocus: View?) {
        if (!::flashbarView.isInitialized) return
        val focused =
            (newFocus != null && isDescendantOrSelf(flashbarView, newFocus)) ||
                flashbarView.hasFocus()
        if (focused == isInputFocused) return
        isInputFocused = focused
        if (focused) {
            pauseDismissTimer()
        } else {
            resumeDismissTimer()
        }
    }

    private fun isDescendantOrSelf(parent: View, target: View): Boolean {
        var current: View? = target
        while (current != null) {
            if (current === parent) return true
            current = current.parent as? View
        }
        return false
    }

    private fun hasAnyAccessibilityFocus(view: View): Boolean {
        if (view.isAccessibilityFocused) return true
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (hasAnyAccessibilityFocus(view.getChildAt(i))) {
                    return true
                }
            }
        }
        return false
    }

    private fun handleDismiss() {
        removeCallbacks(dismissRunnable)
        if (!isBarShown || isBarDismissing || isDismissTimerPaused()) {
            return
        }
        val effectiveDuration = resolveEffectiveDuration()
        if (effectiveDuration != DURATION_INDEFINITE) {
            postDelayed(dismissRunnable, effectiveDuration)
        }
    }

    private fun dismissInternal(event: DismissEvent) {
        if (isBarShowing) {
            // Flashbar is currently being shown
            // but a dismissal has been requested
            // take this into account and dismiss flashbar afterwards
            earlyDismissalRequested = true
            return
        }

        if (isBarDismissing || !isBarShown) {
            return
        }

        removeCallbacks(dismissRunnable)

        val exitAnim = exitAnimBuilder.withView(flashbarView).build()
        exitAnim.start(object : FlashAnim.InternalAnimListener {
            override fun onStart() {
                isBarDismissing = true
                onBarDismissListener?.onDismissing(parentFlashbar, false)
            }

            override fun onUpdate(progress: Float) {
                onBarDismissListener?.onDismissProgress(parentFlashbar, progress)
            }

            override fun onStop() {
                isBarDismissing = false
                isBarShown = false

                if (vibrationTargets.contains(DISMISS)) {
                    performHapticFeedback(VIRTUAL_KEY)
                }

                onBarDismissListener?.onDismissed(parentFlashbar, event)

                post { (parent as? ViewGroup)?.removeView(this@FlashbarContainerView) }
            }
        })
    }
}
