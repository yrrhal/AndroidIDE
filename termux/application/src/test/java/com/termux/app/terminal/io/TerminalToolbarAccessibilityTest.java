package com.termux.app.terminal.io;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;

import android.content.Context;
import android.view.LayoutInflater;
import android.widget.EditText;

import com.termux.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

@RunWith(RobolectricTestRunner.class)
public class TerminalToolbarAccessibilityTest {

    @Test
    public void terminalToolbarTextInputHasLocalizedHint() {
        Context context = RuntimeEnvironment.getApplication();
        EditText editText = (EditText) LayoutInflater.from(context)
            .inflate(R.layout.view_terminal_toolbar_text_input, null, false);

        String expectedHint = context.getString(R.string.hint_terminal_toolbar_text_input);
        assertNotNull(expectedHint);
        assertFalse(expectedHint.isEmpty());
        assertNotNull(editText.getHint());
        assertEquals(expectedHint, editText.getHint().toString());
    }
}
