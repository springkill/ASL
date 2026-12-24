package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class McpRemoteTransportTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Test public void rejectsMalformedPairing() {
        String invite = "mdssh1:phone:server:22:18765:AAAAC3NzaC1lZDI1NTE5AAAAI" + "A".repeat(43)
                + ":" + "A".repeat(43);
        assertEquals(18765, new McpRemotePair(invite).forward);
        // ssh-keygen -lf of the same all-zero Ed25519 key.
        assertEquals("SHA256:kmYcvdi2GkPeWxB6XLjrZB8JHsy2Hm8luHMFp9GMvqk", new McpRemotePair(invite).hostFingerprint());
        for (String invalid : new String[]{"", invite.replace("server", "a,b"), invite.replace("phone", "-o"),
                invite.replace("22:", "65536:"), invite.replace("18765", "0"), invite + ":other",
                invite.replace("server", "host\nbad"), invite.replace("AAAAC", "AAAAX")})
            assertThrows(IllegalArgumentException.class, () -> new McpRemotePair(invalid));
    }

    private McpRemoteIdentity identity() throws Exception {
        Path path = temp.getRoot().toPath().resolve("test.p12");
        var tool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "test", "-keystore", path.toString(), "-storetype", "PKCS12",
                "-storepass", "fixture", "-keyalg", "EC", "-groupname", "secp256r1",
                "-dname", "CN=Fixture", "-validity", "1").inheritIO().start();
        try {
            assertTrue(tool.waitFor(30, TimeUnit.SECONDS));
            assertEquals(0, tool.exitValue());
        } finally { tool.destroyForcibly(); }
        var store = KeyStore.getInstance("PKCS12");
        try (var stream = Files.newInputStream(path)) { store.load(stream, "fixture".toCharArray()); }
        return new McpRemoteIdentity((PrivateKey) store.getKey("test", "fixture".toCharArray()),
                (X509Certificate) store.getCertificate("test"));
    }

    @Test(timeout = 60000) public void phoneAndControllerUsePinnedTlsAndRecheckEveryRequest() throws Exception {
        var identity = identity();
        String binary = System.getenv("MAGICDESK_TEST_SSH");
        var ssh = binary == null ? null : new McpRemoteSsh(Path.of(binary), temp.newFolder("phone").toPath());
        String key = ssh == null ? "" : ssh.publicKey();
        if (ssh != null) assertEquals(key, ssh.publicKey());
        var helper = new ProcessBuilder("python3", "-B", "tests/remote_peer.py", identity.fingerprint, key)
                .directory(Path.of("../scripts").toFile()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        Process tunnel = null;
        var active = new AtomicReference<McpRemotePair>();
        var backend = new MagicDeskMcpHttpServerTest.EmptyBackend();
        try (var reader = new BufferedReader(new InputStreamReader(helper.getInputStream(), StandardCharsets.UTF_8));
                var writer = new OutputStreamWriter(helper.getOutputStream(), StandardCharsets.UTF_8);
                var server = MagicDeskMcpHttpServer.remote(new McpJsonRpcHandler(backend),
                        identity.tls, header -> {
                            var pair = active.get();
                            return pair != null && pair.authorized(header);
                        })) {
            server.start("127.0.0.1", 0);
            int port = server.snapshot().boundPort;
            writer.write(port + "\n"); writer.flush();
            String invitation = reader.readLine();
            var pair = new McpRemotePair(invitation);
            active.set(pair);
            if (ssh != null) {
                int parent = Integer.parseInt(reader.readLine());
                String phone = key.split(" ")[1];
                var wrong = new McpRemotePair(invitation.replace(pair.hostKey.split(" ")[1], phone));
                assertRejected(ssh.forward(wrong, port, parent));
                tunnel = ssh.forward(pair, port, parent).redirectError(ProcessBuilder.Redirect.INHERIT).start();
                assertEquals('R', tunnel.getInputStream().read());
                assertRejected(ssh.forward(pair, port, parent));
            }
            writer.write("ready\n"); writer.flush();
            assertEquals("pin rejected", reader.readLine());
            assertEquals("ping twice", reader.readLine());
            assertEquals(2, server.snapshot().requests);
            assertEquals(2, server.snapshot().connections);
            active.set(null);
            writer.write("revoked\n"); writer.flush();
            assertEquals("denied", reader.readLine());
            assertEquals(3, server.snapshot().requests);
            if (tunnel != null) tunnel.destroyForcibly().waitFor();
            assertTrue(helper.waitFor(5, TimeUnit.SECONDS));
            assertEquals(0, helper.exitValue());
        } finally {
            if (tunnel != null) tunnel.destroyForcibly();
            if (!helper.waitFor(5, TimeUnit.SECONDS)) helper.destroyForcibly();
        }
    }

    /** Every fragment arrives well inside the socket timeout, so only an absolute deadline ends these. */
    @Test(timeout = 60000) public void trickledHandshakeAndRequestCannotHoldAWorker() throws Exception {
        var identity = identity();
        var trustAll = new javax.net.ssl.X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String type) { }
            @Override public void checkServerTrusted(X509Certificate[] chain, String type) { }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        var controller = javax.net.ssl.SSLContext.getInstance("TLS");
        controller.init(null, new javax.net.ssl.TrustManager[]{trustAll}, null);
        try (var server = MagicDeskMcpHttpServer.remote(
                new McpJsonRpcHandler(new MagicDeskMcpHttpServerTest.EmptyBackend()),
                identity.tls, header -> false, 1500, 1500)) {
            server.start("127.0.0.1", 0);
            int port = server.snapshot().boundPort;
            try (var raw = new java.net.Socket("127.0.0.1", port)) {
                raw.getOutputStream().write(new byte[]{0x16, 3, 1, 0x40, 0});
                assertDisconnects(raw);
            }
            try (var tls = (javax.net.ssl.SSLSocket) controller.getSocketFactory()
                    .createSocket("127.0.0.1", port)) {
                tls.startHandshake();
                assertDisconnects(tls);
            }
            assertEquals(0, server.snapshot().requests);
        }
    }

    /** Revocation closes the listener. A connection blocked in a TLS read must end with it. */
    @Test(timeout = 60000) public void closingTheListenerEndsAnIdleConnection() throws Exception {
        var server = MagicDeskMcpHttpServer.remote(
                new McpJsonRpcHandler(new MagicDeskMcpHttpServerTest.EmptyBackend()), identity().tls, header -> false);
        server.start("127.0.0.1", 0);
        try (var raw = new java.net.Socket("127.0.0.1", server.snapshot().boundPort)) {
            raw.setSoTimeout(10000);
            raw.getOutputStream().write(new byte[]{0x16, 3, 1, 0x40, 0});
            server.close();
            assertEnded(raw);
        } finally { server.close(); }
    }

    private static void assertDisconnects(java.net.Socket socket) throws Exception {
        long start = System.nanoTime();
        try {
            while (true) {
                socket.getOutputStream().write('A');
                socket.getOutputStream().flush();
                assertTrue("still accepting trickled bytes", System.nanoTime() - start < 15_000_000_000L);
                Thread.sleep(50);
            }
        } catch (java.io.IOException closed) {
            // The peer closed a transport which still had bytes in flight.
        }
    }

    private static void assertEnded(java.net.Socket socket) throws Exception {
        try { assertEquals(-1, socket.getInputStream().read()); }
        catch (java.net.SocketTimeoutException stillOpen) { throw new AssertionError(stillOpen); }
        catch (java.net.SocketException reset) { /* unread bytes turn the close into a reset */ }
    }

    private static void assertRejected(ProcessBuilder request) throws Exception {
        Process child = request.start();
        try {
            assertTrue(child.waitFor(5, TimeUnit.SECONDS));
            assertNotEquals(0, child.exitValue());
            assertEquals(-1, child.getInputStream().read());
        } finally { child.destroyForcibly(); }
    }
}
