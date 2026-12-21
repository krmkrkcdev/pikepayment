package io.pikepayment.payment.messaging;

import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** The current trace as text, in the W3C format that HTTP, gRPC and the message listeners understand as well. */
@Component
public class CurrentTrace {

    static final String HEADER = "traceparent";

    private final ObjectProvider<Tracer> tracer;
    private final ObjectProvider<Propagator> propagator;

    public CurrentTrace(ObjectProvider<Tracer> tracer, ObjectProvider<Propagator> propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    /** Null if nothing is being traced. Tracing must never be the reason why a message is not sent. */
    String header() {
        Tracer current = tracer.getIfAvailable();
        Propagator format = propagator.getIfAvailable();
        TraceContext context = current == null ? null : current.currentTraceContext().context();
        if (context == null || format == null) {
            return null;
        }
        Map<String, String> headers = new HashMap<>();
        format.inject(context, headers, Map::put);
        return headers.get(HEADER);
    }
}
