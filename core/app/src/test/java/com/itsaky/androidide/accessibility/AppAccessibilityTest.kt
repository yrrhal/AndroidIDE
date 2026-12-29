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

package com.itsaky.androidide.accessibility

import android.app.Application
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.R
import com.itsaky.androidide.adapters.DiagnosticItemAdapter
import com.itsaky.androidide.adapters.DiagnosticsAdapter
import com.itsaky.androidide.adapters.SearchListAdapter
import com.itsaky.androidide.adapters.viewholders.FileTreeViewHolder
import com.itsaky.androidide.lsp.models.DiagnosticItem
import com.itsaky.androidide.lsp.models.DiagnosticSeverity
import com.itsaky.androidide.models.DiagnosticGroup
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.models.SearchResult
import com.unnamed.b.atv.holder.SimpleViewHolder
import com.unnamed.b.atv.model.TreeNode
import com.unnamed.b.atv.view.AndroidTreeView
import com.unnamed.b.atv.view.TreeNodeWrapperView
import java.io.File
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.S])
class AppAccessibilityTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private lateinit var themedContext: ContextThemeWrapper

  @Before
  fun setUp() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    themedContext =
      ContextThemeWrapper(
        app,
        com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar,
      )
  }

  private fun obtainNodeInfo(view: View): AccessibilityNodeInfoCompat {
    val info = AccessibilityNodeInfoCompat.obtain()
    val delegate = ViewCompat.getAccessibilityDelegate(view)
    assertThat(delegate).isNotNull()
    delegate!!.onInitializeAccessibilityNodeInfo(view, info)
    return info
  }

  @Test
  fun `AndroidTreeView attaches default delegate to nodeContainer and keeps wrapper focusable for children`() {
    val dir = tempFolder.newFolder("src")
    val file = File(dir, "Main.java").apply { createNewFile() }

    val root = TreeNode.root()
    val folderNode = TreeNode(dir).apply { viewHolder = SimpleViewHolder(themedContext) }
    val fileNode = TreeNode(file).apply { viewHolder = SimpleViewHolder(themedContext) }
    folderNode.addChild(fileNode, false)
    root.addChild(folderNode, false)

    val treeView =
      AndroidTreeView(themedContext, root, com.itsaky.androidide.resources.R.drawable.bg_ripple)
    treeView.view

    val wrapper = folderNode.viewHolder.view as TreeNodeWrapperView
    assertThat(ViewCompat.hasAccessibilityDelegate(wrapper)).isFalse()

    val nodeContainer = wrapper.nodeContainer
    val collapsedInfo = obtainNodeInfo(nodeContainer)
    assertThat(collapsedInfo.stateDescription.toString()).isEqualTo("Collapsed")
    assertThat(collapsedInfo.actionList).contains(AccessibilityActionCompat.ACTION_EXPAND)
    assertThat(collapsedInfo.actionList).doesNotContain(AccessibilityActionCompat.ACTION_COLLAPSE)

    val delegate = ViewCompat.getAccessibilityDelegate(nodeContainer)!!
    assertThat(
        delegate.performAccessibilityAction(
          nodeContainer,
          AccessibilityNodeInfoCompat.ACTION_EXPAND,
          null,
        )
      )
      .isTrue()
    assertThat(folderNode.isExpanded).isTrue()

    val expandedInfo = obtainNodeInfo(nodeContainer)
    assertThat(expandedInfo.stateDescription.toString()).isEqualTo("Expanded")
    assertThat(expandedInfo.actionList).contains(AccessibilityActionCompat.ACTION_COLLAPSE)
    assertThat(expandedInfo.actionList).doesNotContain(AccessibilityActionCompat.ACTION_EXPAND)

    assertThat(
        delegate.performAccessibilityAction(
          nodeContainer,
          AccessibilityNodeInfoCompat.ACTION_COLLAPSE,
          null,
        )
      )
      .isTrue()
    assertThat(folderNode.isExpanded).isFalse()
  }

  @Test
  fun `FileTreeViewHolder exposes folder level, loading, expand-collapse states, and suppresses decorative icons`() {
    val dir = tempFolder.newFolder("app")
    val file = File(dir, "Build.gradle").apply { createNewFile() }

    val root = TreeNode.root()
    val dirNode = TreeNode(dir)
    val dirHolder = FileTreeViewHolder(themedContext)
    dirNode.viewHolder = dirHolder
    root.addChild(dirNode, false)

    val fileNode = TreeNode(file)
    val fileHolder = FileTreeViewHolder(themedContext)
    fileNode.viewHolder = fileHolder
    dirNode.addChild(fileNode, false)

    val dirRow = dirHolder.createNodeView(dirNode, dir)
    assertThat(dirRow.findViewById<ImageView>(R.id.filetree_chevron).importantForAccessibility)
      .isEqualTo(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
    assertThat(dirRow.findViewById<ImageView>(R.id.filetree_icon).importantForAccessibility)
      .isEqualTo(View.IMPORTANT_FOR_ACCESSIBILITY_NO)

    val collapsedInfo = obtainNodeInfo(dirRow)
    assertThat(collapsedInfo.stateDescription.toString()).isEqualTo("Collapsed, Level 1")
    assertThat(collapsedInfo.actionList).contains(AccessibilityActionCompat.ACTION_EXPAND)

    dirHolder.setLoading(true)
    val loadingInfo = obtainNodeInfo(dirRow)
    assertThat(loadingInfo.stateDescription.toString()).isEqualTo("Loading, Level 1")
    assertThat(loadingInfo.actionList).doesNotContain(AccessibilityActionCompat.ACTION_EXPAND)
    assertThat(loadingInfo.actionList).doesNotContain(AccessibilityActionCompat.ACTION_COLLAPSE)

    dirHolder.updateChevron(true)
    val expandedInfo = obtainNodeInfo(dirRow)
    assertThat(expandedInfo.stateDescription.toString()).isEqualTo("Expanded, Level 1")
    assertThat(expandedInfo.actionList).contains(AccessibilityActionCompat.ACTION_COLLAPSE)

    val fileRow = fileHolder.createNodeView(fileNode, file)
    val fileInfo = obtainNodeInfo(fileRow)
    assertThat(fileInfo.stateDescription.toString()).isEqualTo("Level 2")
    assertThat(fileInfo.actionList).doesNotContain(AccessibilityActionCompat.ACTION_EXPAND)
    assertThat(fileInfo.actionList).doesNotContain(AccessibilityActionCompat.ACTION_COLLAPSE)
  }

  @Test
  fun `DiagnosticsAdapter marks file headers as headings with counts and DiagnosticItemAdapter announces severity`() {
    val file = tempFolder.newFile("MainActivity.java")
    val errorItem =
      DiagnosticItem(
        message = "Cannot resolve symbol",
        code = "E001",
        range = Range.NONE,
        source = "javac",
        severity = DiagnosticSeverity.ERROR,
      )
    val warningItem =
      DiagnosticItem(
        message = "Unused import",
        code = "W001",
        range = Range.NONE,
        source = "javac",
        severity = DiagnosticSeverity.WARNING,
      )
    val group =
      DiagnosticGroup(
        com.itsaky.androidide.resources.R.drawable.ic_language_java,
        file,
        listOf(errorItem, warningItem),
      )

    val parent = FrameLayout(themedContext)
    val groupAdapter = DiagnosticsAdapter(listOf(group), null)
    val groupHolder = groupAdapter.onCreateViewHolder(parent, 0)
    groupAdapter.onBindViewHolder(groupHolder, 0)

    val headerView = groupHolder.itemView.findViewById<View>(R.id.info)
    val headerInfo = obtainNodeInfo(headerView)
    assertThat(headerInfo.isHeading).isTrue()
    assertThat(headerInfo.stateDescription.toString()).isEqualTo("2 items")
    assertThat(headerView.findViewById<ImageView>(R.id.icon).importantForAccessibility)
      .isEqualTo(View.IMPORTANT_FOR_ACCESSIBILITY_NO)

    val itemAdapter = DiagnosticItemAdapter(listOf(errorItem, warningItem), file, null)
    val errorHolder = itemAdapter.onCreateViewHolder(parent, 0)
    itemAdapter.onBindViewHolder(errorHolder, 0)
    assertThat(errorHolder.itemView.contentDescription.toString())
      .isEqualTo("Error: Cannot resolve symbol")
    assertThat(errorHolder.itemView.findViewById<ImageView>(R.id.icon).importantForAccessibility)
      .isEqualTo(View.IMPORTANT_FOR_ACCESSIBILITY_NO)

    val warningHolder = itemAdapter.onCreateViewHolder(parent, 0)
    itemAdapter.onBindViewHolder(warningHolder, 1)
    assertThat(warningHolder.itemView.contentDescription.toString())
      .isEqualTo("Warning: Unused import")
  }

  @Test
  fun `SearchListAdapter marks file headers as headings with match counts and suppresses icon`() {
    val file = tempFolder.newFile("Helper.kt")
    val match = SearchResult(Range.NONE, file, "fun greet() {}", "greet")
    val parent = FrameLayout(themedContext)

    val adapter = SearchListAdapter(mapOf(file to listOf(match)), {}, {})
    val holder = adapter.onCreateViewHolder(parent, 0)
    adapter.onBindViewHolder(holder, 0)

    assertThat(holder.binding.icon.importantForAccessibility)
      .isEqualTo(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
    val headerInfo = obtainNodeInfo(holder.binding.item)
    assertThat(headerInfo.isHeading).isTrue()
    assertThat(headerInfo.stateDescription.toString()).isEqualTo("1 item")
  }
}
