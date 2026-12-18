package io.mangoo.persistence;

import com.mongodb.connection.ConnectionId;
import com.mongodb.event.CommandFailedEvent;
import com.mongodb.event.CommandListener;
import com.mongodb.event.CommandStartedEvent;
import com.mongodb.event.CommandSucceededEvent;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

public final class MongoCommandListener implements CommandListener {

    private final Tracer tracer;
    private final ConcurrentMap<CommandKey, Span> spans =
            new ConcurrentHashMap<>();

    public MongoCommandListener(OpenTelemetry openTelemetry) {
        this.tracer = Objects.requireNonNull(openTelemetry)
                .getTracer("io.mangoo.persistence");
    }

    @Override
    public void commandStarted(CommandStartedEvent event) {
        var key = new CommandKey(
                event.getConnectionDescription().getConnectionId(),
                event.getRequestId());

        var span = tracer.spanBuilder(event.getCommandName())
                .setSpanKind(SpanKind.CLIENT)
                .setAttribute("db.system.name", "mongodb")
                .setAttribute("db.namespace", event.getDatabaseName())
                .setAttribute("db.operation.name", event.getCommandName())
                .startSpan();

        var previous = spans.put(key, span);
        if (previous != null) {
            previous.end();
        }
    }

    @Override
    public void commandSucceeded(CommandSucceededEvent event) {
        var key = new CommandKey(
                event.getConnectionDescription().getConnectionId(),
                event.getRequestId());

        var span = spans.remove(key);
        if (span != null) {
            span.end();
        }
    }

    @Override
    public void commandFailed(CommandFailedEvent event) {
        var key = new CommandKey(
                event.getConnectionDescription().getConnectionId(),
                event.getRequestId());

        var span = spans.remove(key);
        if (span != null) {
            try {
                span.setStatus(StatusCode.ERROR);
                span.setAttribute("error.type",
                        event.getThrowable().getClass().getName());
            } finally {
                span.end();
            }
        }
    }

    private record CommandKey(
            ConnectionId connectionId,
            int requestId) {
    }
}
