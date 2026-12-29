package com.unnamed.b.atv.view;

import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;

import com.unnamed.b.atv.R;
import com.unnamed.b.atv.model.TreeNode;

import java.io.File;

/**
 * Default {@link AccessibilityDelegateCompat} attached to a {@link TreeNodeWrapperView}'s header
 * container so expand/collapse state and actions are exposed without depending on app modules.
 */
public class TreeNodeAccessibilityDelegate extends AccessibilityDelegateCompat {

  private final AndroidTreeView treeView;
  private final TreeNode node;
  private final View clickTarget;

  public TreeNodeAccessibilityDelegate(
      @NonNull AndroidTreeView treeView,
      @NonNull TreeNode node,
      @NonNull View clickTarget) {
    this.treeView = treeView;
    this.node = node;
    this.clickTarget = clickTarget;
  }

  public void attachTo(@NonNull View host) {
    ViewCompat.setAccessibilityDelegate(host, this);
    ViewCompat.setStateDescription(host, buildStateDescription(host.getContext()));
  }

  public void updateState(@NonNull View host) {
    ViewCompat.setStateDescription(host, buildStateDescription(host.getContext()));
    host.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
  }

  @Override
  public void onInitializeAccessibilityNodeInfo(
      @NonNull View host, @NonNull AccessibilityNodeInfoCompat info) {
    super.onInitializeAccessibilityNodeInfo(host, info);

    info.setStateDescription(buildStateDescription(host.getContext()));

    if (isExpandableNode()) {
      if (node.isExpanded()) {
        info.removeAction(AccessibilityActionCompat.ACTION_EXPAND);
        info.addAction(AccessibilityActionCompat.ACTION_COLLAPSE);
      } else {
        info.removeAction(AccessibilityActionCompat.ACTION_COLLAPSE);
        info.addAction(AccessibilityActionCompat.ACTION_EXPAND);
      }
    } else {
      info.removeAction(AccessibilityActionCompat.ACTION_EXPAND);
      info.removeAction(AccessibilityActionCompat.ACTION_COLLAPSE);
    }
  }

  @Override
  public boolean performAccessibilityAction(
      @NonNull View host, int action, @Nullable Bundle args) {
    if (isExpandableNode()) {
      if (action == AccessibilityNodeInfoCompat.ACTION_EXPAND && !node.isExpanded()) {
        if (treeView.isAutoToggleEnabled()) {
          treeView.expandNode(node);
        } else {
          clickTarget.performClick();
        }
        return true;
      }
      if (action == AccessibilityNodeInfoCompat.ACTION_COLLAPSE && node.isExpanded()) {
        if (treeView.isAutoToggleEnabled()) {
          treeView.collapseNode(node);
        } else {
          clickTarget.performClick();
        }
        return true;
      }
    }
    return super.performAccessibilityAction(host, action, args);
  }

  private boolean isExpandableNode() {
    if (!node.isLeaf()) {
      return true;
    }
    final File value = node.getValue();
    return value != null && value.isDirectory();
  }

  @Nullable
  private CharSequence buildStateDescription(@NonNull Context context) {
    if (!isExpandableNode()) {
      return null;
    }
    return context.getString(
        node.isExpanded() ? R.string.atv_state_expanded : R.string.atv_state_collapsed);
  }
}
