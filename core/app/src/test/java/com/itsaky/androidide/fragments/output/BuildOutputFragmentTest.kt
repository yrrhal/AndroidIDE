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

package com.itsaky.androidide.fragments.output

import android.app.Application
import android.graphics.Typeface
import android.os.Build
import android.os.Looper
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.databinding.FragmentNonEditableEditorBinding
import com.itsaky.androidide.editor.ui.IDEEditor
import com.itsaky.androidide.fragments.EmptyStateFragment
import com.itsaky.androidide.fragments.FragmentWithBinding
import com.itsaky.androidide.syntax.colorschemes.SchemeAndroidIDE
import com.itsaky.androidide.utils.jetbrainsMono
import com.itsaky.androidide.viewmodel.EmptyStateFragmentViewModel
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.spyk
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.S])
class BuildOutputFragmentTest {

  private lateinit var viewModel: EmptyStateFragmentViewModel

  @Before
  fun setUp() {
    viewModel = EmptyStateFragmentViewModel()
  }

  @After
  fun tearDown() {
    unmockkAll()
  }

  private fun createFragmentWithViewModel(): BuildOutputFragment {
    val fragment = spyk(BuildOutputFragment(), recordPrivateCalls = false)
    val vmStore = ViewModelStore()
    every { fragment.viewModelStore } returns vmStore
    EmptyStateFragment::class.java.getDeclaredField("emptyStateViewModel\$delegate").apply {
      isAccessible = true
      set(fragment, lazyOf(viewModel))
    }
    return fragment
  }

  private fun attachEditor(fragment: BuildOutputFragment, appended: MutableList<String>): IDEEditor {
    val editor = mockk<IDEEditor>(relaxed = true)
    every { editor.append(any<CharSequence>()) } answers {
      appended.add(firstArg<CharSequence>().toString())
      0
    }
    every { editor.release() } just runs

    val binding = mockk<FragmentNonEditableEditorBinding>(relaxed = true)
    every { binding.root } returns editor
    FragmentNonEditableEditorBinding::class.java.getDeclaredField("editor").apply {
      isAccessible = true
      set(binding, editor)
    }
    FragmentWithBinding::class.java.getDeclaredField("_binding").apply {
      isAccessible = true
      set(fragment, binding)
    }
    return editor
  }

  private fun detachEditor(fragment: BuildOutputFragment) {
    FragmentWithBinding::class.java.getDeclaredField("_binding").apply {
      isAccessible = true
      set(fragment, null)
    }
  }

  @Suppress("UNCHECKED_CAST")
  private fun getUnsavedLines(fragment: BuildOutputFragment): List<String> {
    val field = BuildOutputFragment::class.java.getDeclaredField("unsavedLines")
    field.isAccessible = true
    return field.get(fragment) as List<String>
  }

  @Test
  fun `appendOutput ignores null input`() {
    val fragment = createFragmentWithViewModel()
    val appended = mutableListOf<String>()

    fragment.appendOutput(null)
    shadowOf(Looper.getMainLooper()).idle()

    assertThat(getUnsavedLines(fragment)).isEmpty()
    assertThat(viewModel.isEmpty.value).isTrue()

    attachEditor(fragment, appended)
    fragment.appendOutput(null)
    shadowOf(Looper.getMainLooper()).idle()

    assertThat(appended).isEmpty()
    assertThat(viewModel.isEmpty.value).isTrue()
  }

  @Test
  fun `appendOutput handles concurrent calls from multiple threads without errors`() {
    val fragment = createFragmentWithViewModel()
    val appended = mutableListOf<String>()
    attachEditor(fragment, appended)

    val threadCount = 8
    val linesPerThread = 50
    val executor = Executors.newFixedThreadPool(threadCount)
    val startLatch = CountDownLatch(1)
    val doneLatch = CountDownLatch(threadCount)
    val errors = CopyOnWriteArrayList<Throwable>()

    for (t in 0 until threadCount) {
      executor.submit {
        try {
          startLatch.await()
          for (i in 0 until linesPerThread) {
            fragment.appendOutput("thread-$t-line-$i")
          }
        } catch (e: Throwable) {
          errors.add(e)
        } finally {
          doneLatch.countDown()
        }
      }
    }

    startLatch.countDown()
    assertThat(doneLatch.await(10, TimeUnit.SECONDS)).isTrue()
    executor.shutdownNow()

    shadowOf(Looper.getMainLooper()).idle()

    assertThat(errors).isEmpty()
    assertThat(appended).hasSize(threadCount * linesPerThread)
    assertThat(appended.all { it.endsWith("\n") }).isTrue()
    assertThat(viewModel.isEmpty.value).isFalse()
  }

  @Test
  fun `appendOutput buffers safely when view is destroyed before queued UI runnable runs`() {
    val fragment = createFragmentWithViewModel()
    val appended = mutableListOf<String>()
    attachEditor(fragment, appended)

    val workerDone = CountDownLatch(1)
    val worker = Thread {
      fragment.appendOutput("line-before-destroy")
      workerDone.countDown()
    }
    worker.start()
    assertThat(workerDone.await(5, TimeUnit.SECONDS)).isTrue()

    // Simulate onDestroyView clearing _binding before the queued UI runnable executes
    detachEditor(fragment)

    // Drain the main looper: should buffer instead of throwing NullPointerException
    shadowOf(Looper.getMainLooper()).idle()

    assertThat(appended).isEmpty()
    assertThat(getUnsavedLines(fragment)).containsExactly("line-before-destroy")
    assertThat(viewModel.isEmpty.value).isTrue()
  }

  @Test
  fun `onViewCreated drains buffered lines and marks view non-empty`() {
    val fragment = createFragmentWithViewModel()
    val appended = mutableListOf<String>()

    // Buffer lines while editor is null
    val workerDone = CountDownLatch(1)
    Thread {
      fragment.appendOutput("  first buffered line  ")
      fragment.appendOutput("second buffered line")
      workerDone.countDown()
    }.start()
    assertThat(workerDone.await(5, TimeUnit.SECONDS)).isTrue()
    shadowOf(Looper.getMainLooper()).idle()

    assertThat(getUnsavedLines(fragment)).hasSize(2)
    assertThat(viewModel.isEmpty.value).isTrue()

    // Attach editor and drain via onViewCreated
    attachEditor(fragment, appended)
    every { fragment.getString(any()) } returns "No build output"
    every { fragment.requireContext() } returns mockk(relaxed = true)

    val lifecycleOwner = mockk<LifecycleOwner>()
    val lifecycleRegistry = LifecycleRegistry(lifecycleOwner)
    lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    every { lifecycleOwner.lifecycle } returns lifecycleRegistry
    every { fragment.viewLifecycleOwner } returns lifecycleOwner

    mockkStatic("com.itsaky.androidide.utils.TypefaceUtilsKt")
    every { jetbrainsMono() } returns Typeface.MONOSPACE

    mockkStatic(SchemeAndroidIDE::class)
    every { SchemeAndroidIDE.newInstance(any()) } returns mockk(relaxed = true)

    fragment.onViewCreated(mockk<View>(relaxed = true), null)

    assertThat(appended)
      .containsExactly("first buffered line\n", "second buffered line\n")
      .inOrder()
    assertThat(getUnsavedLines(fragment)).isEmpty()
    assertThat(viewModel.isEmpty.value).isFalse()
  }
}
