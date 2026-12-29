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

package com.itsaky.androidide.logging;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import com.itsaky.androidide.logging.encoder.IDELogFormatLayout;
import com.itsaky.androidide.utils.ILogger;
import com.itsaky.androidide.utils.LogTagUtils;
import com.itsaky.androidide.utils.LogUtils;
import org.junit.Test;

public class LoggerFrameworkTest {

  @Test
  public void trimTagIfNeeded_preservesShortTagsAndTruncatesLongTags() {
    assertThat(LogTagUtils.trimTagIfNeeded("ShortTag", 23)).isEqualTo("ShortTag");

    String trimmed = LogTagUtils.trimTagIfNeeded("com.itsaky.androidide.VeryLongLoggerTagName", 15);
    assertThat(trimmed).hasLength(15);
    assertThat(trimmed).startsWith("..");
    assertThat(trimmed).endsWith("LoggerTagName");
  }

  @Test
  public void logUtils_preProcessesTagsAndFormatsChainedStackTraces() {
    assertThat(LogUtils.isJvm()).isTrue();
    assertThat(LogUtils.preProcessLogTag("My Logger/Tag:1")).isEqualTo("My_Logger_Tag_1");
    assertThat(LogUtils.preProcessLogTag("valid.Tag_01")).isEqualTo("valid.Tag_01");

    RuntimeException cause = new IllegalStateException("root-cause");
    RuntimeException wrapper = new RuntimeException("outer-failure", cause);
    String trace = LogUtils.getFullStackTrace(wrapper);
    assertThat(trace).contains("IllegalStateException: root-cause");
    assertThat(trace).contains("Caused by: java.lang.RuntimeException: outer-failure");
  }

  @Test
  public void ideLoggerLevel_forCharMapsAllLevelsAndRejectsInvalidChar() {
    assertThat(ILogger.Level.forChar('d')).isEqualTo(ILogger.Level.DEBUG);
    assertThat(ILogger.Level.forChar('W')).isEqualTo(ILogger.Level.WARNING);
    assertThat(ILogger.Level.forChar('e')).isEqualTo(ILogger.Level.ERROR);
    assertThat(ILogger.Level.forChar('i')).isEqualTo(ILogger.Level.INFO);
    assertThat(ILogger.Level.forChar('v')).isEqualTo(ILogger.Level.VERBOSE);
    assertThat(ILogger.Level.forChar('t')).isEqualTo(ILogger.Level.VERBOSE);

    assertThrows(IllegalArgumentException.class, () -> ILogger.Level.forChar('Z'));
  }

  @Test
  public void ideLogFormatLayout_formatsEventWithAndWithoutMessage() {
    LoggerContext context = new LoggerContext();
    Logger logger = context.getLogger("com.itsaky.androidide.SampleComponent");
    LoggingEvent event =
        new LoggingEvent(
            Logger.FQCN, logger, Level.WARN, "Disk space low: {}", null, new Object[] {"5MB"});
    event.setThreadName("worker-1");

    IDELogFormatLayout layout = new IDELogFormatLayout();
    String full = layout.doLayout(event);
    assertThat(full).contains(" WARN ");
    assertThat(full).contains("[worker-1]");
    assertThat(full).contains("SampleComponent: Disk space low: 5MB");

    layout.setOmitMessage(true);
    String headerOnly = layout.doLayout(event);
    assertThat(headerOnly).contains("SampleComponent: ");
    assertThat(headerOnly).doesNotContain("Disk space low");
  }
}
