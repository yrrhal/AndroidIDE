package com.termux.shared.activities;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import android.content.Intent;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import com.termux.shared.R;
import com.termux.shared.models.TextIOInfo;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;

@RunWith(RobolectricTestRunner.class)
public class TextIOAccessibilityTest {

    private TextIOActivity createActivity(TextIOInfo info) {
        Intent intent = new Intent(RuntimeEnvironment.getApplication(), TextIOActivity.class);
        intent.putExtra(TextIOActivity.EXTRA_TEXT_IO_INFO_OBJECT, info);
        ActivityController<TextIOActivity> controller = Robolectric.buildActivity(TextIOActivity.class, intent);
        controller.get().setTheme(androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar);
        return controller.create().get();
    }

    @Test
    public void labelVisibleLinksToEditTextAndClearsFallbackHint() {
        TextIOInfo info = new TextIOInfo("test_action", "test_sender");
        info.setTitle("Custom Title");
        info.setLabelEnabled(true);
        info.setLabel("Enter notes");

        TextIOActivity activity = createActivity(info);

        TextView label = activity.findViewById(R.id.text_io_label);
        EditText editText = activity.findViewById(R.id.text_io_text);

        assertEquals(View.VISIBLE, label.getVisibility());
        assertEquals(R.id.text_io_text, label.getLabelFor());
        assertNull(editText.getHint());
    }

    @Test
    public void labelHiddenUsesTitleAsFallbackHint() {
        TextIOInfo info = new TextIOInfo("test_action", "test_sender");
        info.setTitle("Commit Message");
        info.setLabelEnabled(false);

        TextIOActivity activity = createActivity(info);

        TextView label = activity.findViewById(R.id.text_io_label);
        EditText editText = activity.findViewById(R.id.text_io_text);

        assertEquals(View.GONE, label.getVisibility());
        assertNotNull(editText.getHint());
        assertEquals("Commit Message", editText.getHint().toString());
    }

    @Test
    public void labelHiddenWithoutTitleUsesDefaultFallbackHint() {
        TextIOInfo info = new TextIOInfo("test_action", "test_sender");
        info.setLabelEnabled(false);

        TextIOActivity activity = createActivity(info);

        EditText editText = activity.findViewById(R.id.text_io_text);
        String expectedHint = activity.getString(R.string.hint_text_io_input);

        assertNotNull(editText.getHint());
        assertEquals(expectedHint, editText.getHint().toString());
    }
}
