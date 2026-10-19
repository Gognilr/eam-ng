package com.plant.eam.ops.infra;

import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLParameters;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;

/** Q-380：实际双向TLS只读传输；返回字节仍须严格状态校验，不能直接当主机指标。 */
final class RemoteHostMonitorTransport {
    // hardcode-ok: 64KiB/2秒是协议与传输资源预算，不是监测告警策略。
    private static final int MAX_BYTES = 65536;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(2);
    private static final String CLIENT_AUTH = "1.3.6.1.5.5.7.3.2";
    private static final String SERVER_AUTH = "1.3.6.1.5.5.7.3.1";
    private static final ProxySelector DIRECT =
            new ProxySelector() {
                @Override
                public List<Proxy> select(URI uri) {
                    return List.of(Proxy.NO_PROXY);
                }

                @Override
                public void connectFailed(URI uri, SocketAddress address, IOException failure) {}
            };
    private final SslBundles bundles;
    private final Clock clock;

    RemoteHostMonitorTransport(SslBundles bundles, Clock clock) {
        this.bundles = Objects.requireNonNull(bundles);
        this.clock = Objects.requireNonNull(clock);
    }

    byte[] read(RemoteHostMonitorEndpoint endpoint) throws IOException {
        HttpClient client = null;
        CompletableFuture<HttpResponse<byte[]>> request = null;
        AtomicReference<BoundedBody> subscriber = new AtomicReference<>();
        AtomicBoolean stopping = new AtomicBoolean();
        byte[] bytes = null;
        boolean accepted = false;
        try {
            if (endpoint == null
                    || Boolean.getBoolean("jdk.internal.httpclient.disableHostnameVerification")) {
                throw new IllegalArgumentException();
            }
            SslBundle bundle = bundles.getBundle(endpoint.sslBundle());
            Set<String> trustedBefore = trustFingerprints(bundle);
            String clientBefore = fingerprint(clientCertificate(bundle));
            SSLParameters parameters = new SSLParameters(new String[] {"TLSv1.3", "TLSv1.2"});
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            client =
                    HttpClient.newBuilder()
                            .connectTimeout(REQUEST_TIMEOUT)
                            .sslContext(bundle.createSslContext())
                            .sslParameters(parameters)
                            .followRedirects(HttpClient.Redirect.NEVER)
                            .proxy(DIRECT)
                            .version(HttpClient.Version.HTTP_1_1)
                            .build();
            HttpRequest query =
                    HttpRequest.newBuilder(endpoint.uri())
                            .timeout(REQUEST_TIMEOUT)
                            .header("Accept", "application/json")
                            .header("Accept-Encoding", "identity")
                            .header("Cache-Control", "no-cache, no-store")
                            .GET()
                            .build();
            long started = System.nanoTime(); // 仅传输耗时，不作为业务时间。
            request =
                    client.sendAsync(
                            query,
                            info -> {
                                BoundedBody body = new BoundedBody();
                                if (!subscriber.compareAndSet(null, body)) {
                                    body.abort();
                                    throw new IllegalStateException();
                                }
                                if (stopping.get()) body.abort();
                                return body;
                            });
            long remaining = REQUEST_TIMEOUT.toNanos() - (System.nanoTime() - started);
            if (remaining <= 0) throw new IllegalArgumentException();
            HttpResponse<byte[]> response = request.get(remaining, TimeUnit.NANOSECONDS);
            if (System.nanoTime() - started > REQUEST_TIMEOUT.toNanos())
                throw new IllegalArgumentException();
            bytes = response.body();
            String contentType = response.headers().firstValue("Content-Type").orElse("");
            String encoding = response.headers().firstValue("Content-Encoding").orElse("identity");
            if (response.headers().allValues("Content-Type").size() != 1
                    || response.headers().allValues("Content-Encoding").size() > 1
                    // hardcode-ok: Q-379/Q-416：HTTP200是完整报文传输状态，身份仍独立验证mTLS。
                    || response.statusCode() != 200
                    || !response.uri().equals(endpoint.uri())
                    || bytes == null
                    || bytes.length == 0
                    || bytes.length > MAX_BYTES
                    || !contentType.split(";", 2)[0].trim().equalsIgnoreCase("application/json")
                    || !encoding.equalsIgnoreCase("identity")) throw new IllegalArgumentException();
            var session = response.sslSession().orElseThrow();
            var local = session.getLocalCertificates();
            var peer = session.getPeerCertificates();
            if (local == null
                    || local.length == 0
                    || peer.length == 0
                    || !(local[0] instanceof X509Certificate localLeaf)
                    || !(peer[0] instanceof X509Certificate peerLeaf))
                throw new IllegalArgumentException();
            validLeaf(localLeaf, CLIENT_AUTH);
            validLeaf(peerLeaf, SERVER_AUTH);
            if (!fingerprint(localLeaf).equals(clientBefore)
                    || !fingerprint(peerLeaf).equals(endpoint.peerCertificateSha256()))
                throw new IllegalArgumentException();
            SslBundle current = bundles.getBundle(endpoint.sslBundle());
            if (current != bundle
                    || !fingerprint(clientCertificate(current)).equals(clientBefore)
                    || !trustedBefore.equals(trustFingerprints(current)))
                throw new IllegalArgumentException();
            accepted = true;
            subscriber.get().release();
            return bytes; // 调用者拥有字节，严格消费后必须清理。
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (Exception exception) {
            throw unavailable();
        } finally {
            stopping.set(true);
            if (!accepted) {
                BoundedBody body = subscriber.get();
                if (body != null) body.abort();
                if (bytes != null) Arrays.fill(bytes, (byte) 0);
            }
            if (request != null && !request.isDone()) request.cancel(true);
            if (client != null) {
                try {
                    client.shutdownNow();
                } catch (RuntimeException failure) {
                    if (bytes != null) Arrays.fill(bytes, (byte) 0);
                    throw unavailable();
                }
            }
        }
    }

    private X509Certificate clientCertificate(SslBundle bundle) throws Exception {
        if (bundle == null || bundle.getStores() == null || bundle.getKey() == null)
            throw new IllegalArgumentException();
        var stores = bundle.getStores();
        var keys = stores.getKeyStore();
        var trust = stores.getTrustStore();
        String alias = bundle.getKey().getAlias();
        if (keys == null
                || trust == null
                || alias == null
                || alias.isBlank()
                || !keys.isKeyEntry(alias)
                || trust.size() == 0) throw new IllegalArgumentException();
        var chain = keys.getCertificateChain(alias);
        if (chain == null || chain.length == 0 || !(chain[0] instanceof X509Certificate leaf))
            throw new IllegalArgumentException();
        validLeaf(leaf, CLIENT_AUTH);
        return leaf;
    }

    private Set<String> trustFingerprints(SslBundle bundle) throws Exception {
        var trust = bundle.getStores().getTrustStore();
        // hardcode-ok: 128是CA材料遍历资源预算，不是业务策略。
        if (trust == null || trust.size() == 0 || trust.size() > 128)
            throw new IllegalArgumentException();
        Set<String> fingerprints = new HashSet<>();
        var aliases = trust.aliases();
        while (aliases.hasMoreElements()) {
            String alias = aliases.nextElement();
            if (trust.isKeyEntry(alias)
                    || !(trust.getCertificate(alias) instanceof X509Certificate ca)
                    || ca.getBasicConstraints() < 0) throw new IllegalArgumentException();
            ca.checkValidity(Date.from(clock.instant()));
            fingerprints.add(fingerprint(ca));
        }
        if (fingerprints.isEmpty()) throw new IllegalArgumentException();
        return Set.copyOf(fingerprints);
    }

    private void validLeaf(X509Certificate leaf, String purpose) throws Exception {
        leaf.checkValidity(Date.from(clock.instant()));
        var usages = leaf.getExtendedKeyUsage();
        if (leaf.getBasicConstraints() >= 0 || usages == null || !usages.contains(purpose))
            throw new IllegalArgumentException();
    }

    private static String fingerprint(X509Certificate certificate) throws Exception {
        byte[] encoded = certificate.getEncoded();
        byte[] digest = null;
        try {
            if (encoded.length == 0 || encoded.length > MAX_BYTES)
                throw new IllegalArgumentException();
            digest = MessageDigest.getInstance("SHA-256").digest(encoded);
            return HexFormat.of().formatHex(digest);
        } finally {
            Arrays.fill(encoded, (byte) 0);
            if (digest != null) Arrays.fill(digest, (byte) 0);
        }
    }

    private static IOException unavailable() {
        return new IOException("远程主机监测认证或传输未确认");
    }

    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> completed = new CompletableFuture<>();
        private final byte[] buffer = new byte[MAX_BYTES];
        private Flow.Subscription subscription;
        private int count;
        private boolean terminal;
        private byte[] emitted;

        @Override
        public CompletionStage<byte[]> getBody() {
            return completed;
        }

        @Override
        public synchronized void onSubscribe(Flow.Subscription value) {
            if (terminal || subscription != null) {
                value.cancel();
                return;
            }
            subscription = value;
            value.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            Flow.Subscription next;
            synchronized (this) {
                if (terminal) return;
                long length = count;
                for (ByteBuffer item : items) {
                    length += item.remaining();
                    if (length > MAX_BYTES) {
                        abort();
                        return;
                    }
                }
                for (ByteBuffer item : items) {
                    int size = item.remaining();
                    item.get(buffer, count, size);
                    count += size;
                }
                next = subscription;
            }
            if (next != null) next.request(1);
        }

        @Override
        public synchronized void onError(Throwable failure) {
            abort();
        }

        @Override
        public synchronized void onComplete() {
            if (terminal) return;
            terminal = true;
            emitted = Arrays.copyOf(buffer, count);
            Arrays.fill(buffer, (byte) 0);
            if (!completed.complete(emitted)) Arrays.fill(emitted, (byte) 0);
        }

        synchronized void release() {
            emitted = null;
        }

        synchronized void abort() {
            terminal = true;
            try {
                if (subscription != null) subscription.cancel();
            } catch (RuntimeException failure) {
                /* 取消失败仍完成安全异常并清字节。 */
            } finally {
                Arrays.fill(buffer, (byte) 0);
                if (emitted != null) {
                    Arrays.fill(emitted, (byte) 0);
                    emitted = null;
                }
                completed.completeExceptionally(unavailable());
            }
        }
    }
}
