package org.pnx.beacon.proxy.auth;

import com.sun.net.httpserver.HttpServer;
import org.jose4j.jwk.HttpsJwks;
import org.jose4j.jwk.JsonWebKey;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SigningKeysTest {

    @Test
    void knownKeysStayInUseWhileTheServiceIsDown() throws Exception {
        String jwks = "{\"keys\":[" + JsonWebKey.Factory.newJwk(Crypto.generateKeyPair().getPublic()).toJson() + "]}";
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/keys", exchange -> {
            byte[] body = jwks.getBytes(StandardCharsets.UTF_8);
            // Expired at once: the next use refreshes them.
            exchange.getResponseHeaders().add("Cache-Control", "max-age=0");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        String uri = "http://127.0.0.1:" + server.getAddress().getPort() + "/keys";
        HttpsJwks keys = MojangAuthenticator.signingKeys(uri);
        assertEquals(1, keys.getJsonWebKeys().size());

        server.stop(0);
        Thread.sleep(1100);
        long start = System.nanoTime();
        assertEquals(1, keys.getJsonWebKeys().size(), "the outage keeps the keys known");
        assertTrue(System.nanoTime() - start < 15_000_000_000L, "a dead service is given up on quickly");
    }
}
