package org.odyssey.mod.update;

import java.net.*;
import java.net.http.*;
import java.net.http.HttpResponse.*;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;

public final class Offline extends HttpClient {
    private final byte[] data;

    private Offline(byte[] data) { this.data = data; }

    public static UpdateTransport download(UpdateManifest manifest, byte[] data) {
        return new UpdateTransport(new Offline(data), manifest.jarUrl()::equals, Duration.ofSeconds(5));
    }

    public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, BodyHandler<T> handler) {
        var info = new ResponseInfo() {
            public int statusCode() { return 200; }
            public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (k, v) -> true); }
            public Version version() { return Version.HTTP_1_1; }
        };
        var sink = handler.apply(info);
        sink.onSubscribe(new Flow.Subscription() {
            public void request(long n) {}
            public void cancel() {}
        });
        sink.onNext(List.of(ByteBuffer.wrap(data)));
        sink.onComplete();
        return sink.getBody().<HttpResponse<T>>thenApply(body -> new HttpResponse<T>() {
            public T body() { return body; }
            public int statusCode() { return info.statusCode(); }
            public HttpHeaders headers() { return info.headers(); }
            public Version version() { return info.version(); }
            public HttpRequest request() { return request; }
            public URI uri() { return request.uri(); }
            public Optional<HttpResponse<T>> previousResponse() { return Optional.empty(); }
            public Optional<SSLSession> sslSession() { return Optional.empty(); }
        }).toCompletableFuture();
    }

    public Optional<CookieHandler> cookieHandler() { throw new UnsupportedOperationException(); }
    public Optional<Duration> connectTimeout() { throw new UnsupportedOperationException(); }
    public Redirect followRedirects() { throw new UnsupportedOperationException(); }
    public Optional<ProxySelector> proxy() { throw new UnsupportedOperationException(); }
    public SSLContext sslContext() { throw new UnsupportedOperationException(); }
    public SSLParameters sslParameters() { throw new UnsupportedOperationException(); }
    public Optional<Authenticator> authenticator() { throw new UnsupportedOperationException(); }
    public Version version() { throw new UnsupportedOperationException(); }
    public Optional<Executor> executor() { throw new UnsupportedOperationException(); }
    public <T> HttpResponse<T> send(HttpRequest r, BodyHandler<T> h) { throw new UnsupportedOperationException(); }
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest r, BodyHandler<T> h, PushPromiseHandler<T> p) {
        throw new UnsupportedOperationException();
    }
}
