package com.regionalai.floatingball.server.common.outbound;

import org.apache.http.client.HttpClient;
import org.apache.http.client.methods.HttpRequestBase;
import org.apache.http.client.methods.HttpUriRequest;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import java.net.URI;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Cancellation owns the HTTP request itself, including connect/header/body waits. */
public final class CancellableStreamingRequestFactory extends HttpComponentsClientHttpRequestFactory {
    private static final ThreadLocal<Cancellation> CURRENT = new ThreadLocal<Cancellation>();

    public CancellableStreamingRequestFactory(HttpClient client) { super(client); }

    public static AutoCloseable bind(Cancellation cancellation) {
        CURRENT.set(cancellation);
        return CURRENT::remove;
    }

    @Override
    protected HttpUriRequest createHttpUriRequest(HttpMethod method, URI uri) {
        HttpUriRequest request = super.createHttpUriRequest(method, uri);
        Cancellation cancellation = CURRENT.get();
        if (cancellation != null) cancellation.attach((HttpRequestBase) request);
        return request;
    }

    public static final class Cancellation {
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicReference<HttpRequestBase> request = new AtomicReference<HttpRequestBase>();
        private void attach(HttpRequestBase value) {
            request.set(value);
            if (cancelled.get()) value.abort();
        }
        public void cancel() {
            cancelled.set(true);
            HttpRequestBase active = request.getAndSet(null);
            if (active != null) active.abort();
        }
    }
}
