package no.difi.meldingsutveksling.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * A {@link ListAppender} that keeps only the events logged by the thread that started it. Test classes run concurrently
 * (see junit-platform.properties), so an appender on a shared logger would otherwise also get the events of other test
 * classes that log through the same class at the same time. MockMvc handles the request on the thread of the test.
 */
public class CurrentThreadListAppender extends ListAppender<ILoggingEvent> {

    private volatile String threadName;

    @Override
    public void start() {
        threadName = Thread.currentThread().getName();
        super.start();
    }

    @Override
    protected void append(ILoggingEvent event) {
        if (event.getThreadName().equals(threadName)) {
            super.append(event);
        }
    }
}
