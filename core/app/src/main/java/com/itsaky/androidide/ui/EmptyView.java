/************************************************************************************
 * This file is part of AndroidIDE.
 *
 *
 *
 * AndroidIDE is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AndroidIDE is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 *
 **************************************************************************************/

package com.itsaky.androidide.ui;

import android.content.Context;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.RelativeLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.google.android.material.button.MaterialButton;
import com.itsaky.androidide.R;
import com.itsaky.androidide.utils.ResourceUtilsKt;

public class EmptyView extends RelativeLayout {

  private static final int MESSAGE_TEXTVIEW = View.generateViewId();
  private static final int ACTION_BUTTON = View.generateViewId();

  private CharSequence message = null;

  public EmptyView(Context context) {
    this(context, null);
  }

  public EmptyView(Context context, AttributeSet attrs) {
    this(context, attrs, 0);
  }

  public EmptyView(Context context, AttributeSet attrs, int defStyleAttr) {
    this(context, attrs, defStyleAttr, 0);
  }

  public EmptyView(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes) {
    super(context, attrs, defStyleAttr, defStyleRes);

    init();
  }

  private void init() {

    removeAllViews();

    TextView text = new TextView(getContext());
    text.setId(MESSAGE_TEXTVIEW);
    text.setText(getMessage());
    text.setTextColor(ResourceUtilsKt.resolveAttr(getContext(), R.attr.colorSecondaryVariant));
    text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
    text.setGravity(Gravity.CENTER);

    LayoutParams params = new LayoutParams(-2, -2);
    params.addRule(CENTER_IN_PARENT);

    addView(text, params);

    MaterialButton actionButton = new MaterialButton(getContext());
    actionButton.setId(ACTION_BUTTON);
    actionButton.setVisibility(View.GONE);

    LayoutParams buttonParams = new LayoutParams(-2, -2);
    buttonParams.addRule(BELOW, MESSAGE_TEXTVIEW);
    buttonParams.addRule(CENTER_HORIZONTAL);
    buttonParams.topMargin =
        (int)
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 12f, getResources().getDisplayMetrics());

    addView(actionButton, buttonParams);
  }

  public void setAction(@Nullable CharSequence label, @Nullable OnClickListener listener) {
    final MaterialButton button = findViewById(ACTION_BUTTON);
    if (button == null) {
      return;
    }

    if (TextUtils.isEmpty(label) || listener == null) {
      button.setVisibility(View.GONE);
      button.setOnClickListener(null);
    } else {
      button.setText(label);
      button.setOnClickListener(listener);
      button.setVisibility(View.VISIBLE);
    }
  }

  public void setMessage(CharSequence message) {
    this.message = message;

    final TextView text = findViewById(MESSAGE_TEXTVIEW);
    if (text != null) {
      text.setText(getMessage());
    }
  }

  @NonNull
  public CharSequence getMessage() {
    return TextUtils.isEmpty(message) ? getContext().getString(R.string.msg_empty_view) : message;
  }
}
