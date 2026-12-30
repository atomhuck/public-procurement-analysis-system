package ru.sfedu.procurement.search.index;

import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** Реальный HTTP на loopback. Никаких обращений к энкодеру рабочего места. */
class EncoderClientTest {
    static final String FP = "2ecd2e3a7972a8b8cb35b08db27abb969d6393235264092665cad07c58ffd37b";
    static final String READY = """
            {"model":"intfloat/multilingual-e5-small","revision":"614241f622f53c4eeff9890bdc4f31cfecc418b3",
            "modelHash":"ca456c06b3a9505ddfd9131408916dd79290368331e7d76bb621f1cba6bc8665",
            "tokenizerHash":"0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39",
            "normalization":"nfc-space-v1","pooling":"masked-mean-l2-v1","dimension":384,"protocol":1,
            "maxTokens":512,"fingerprint":"%s"}
            """.formatted(FP);
    static final String UNIT = "[1" + ",0".repeat(383) + "]";
    static final String ROW = """
            {"key":"0","tokens":512,"truncated":true,"vector":%s}
            """.formatted(UNIT);
    static final String RESPONSE = """
            {"fingerprint":"%s","items":[%s]}
            """.formatted(FP, ROW);
    private volatile String reply, request;
    private volatile int status;
    private HttpServer server;
    private EncoderClient client;

    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/", exchange -> {
            try (exchange) {
                request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                byte[] body = reply.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status,body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        client = new EncoderClient(true, URI.create("http://127.0.0.1:"+server.getAddress().getPort()), FP);
        status=200;
    }

    @AfterEach void stop() { server.stop(0); }

    @Test void refusesUntrustedLocationAndDisabledMode() {
        var disabled = new EncoderClient(false,"http://encoder:8081","");
        assertFalse(disabled.enabled());
        assertFalse(disabled.available());
        assertThrows(EncoderClient.Unavailable.class, () -> disabled.query("Тест"));
        assertFalse(new EncoderClient(true,"http://example.invalid",FP).enabled());
        assertFalse(new EncoderClient(true,"http://encoder:8081","bad").enabled());
        assertTrue(new EncoderClient(true,"http://encoder:8081",FP).enabled());
    }

    @Test void checksManifestAndHandlesOutage() {
        reply = READY;
        assertTrue(client.available());
        assertEquals(FP,client.fingerprint());
        reply = READY.replace("512", "128");
        assertFalse(client.available());
        reply = READY.replace(FP,"bad");
        assertFalse(client.available());
        reply = "{";
        assertFalse(client.available());
        status=503;
        assertFalse(client.available());
        status=200;
        Thread.currentThread().interrupt();
        try { assertFalse(client.available()); } finally { assertTrue(Thread.interrupted()); }
    }

    @Test void sendsOrdinalKeysAndNoDatabaseFields() throws Exception {
        reply=RESPONSE;
        assertEquals(1, client.query("Схема")[0]);
        var body = JSON.readTree(request);
        assertEquals("query", body.get("kind").asText());
        assertEquals(3,body.size());
        assertEquals(2,body.at("/items/0").size());
        assertEquals("Схема",body.at("/items/0/text").asText());
        reply=RESPONSE.replace(ROW, ROW + "," + ROW.replace("\"0\"","\"1\""));
        var result=client.passages(List.of("Первое","Второе"));
        assertEquals(512,result.get(1).tokens());
        assertTrue(result.get(1).truncated());
        assertEquals("passage", JSON.readTree(request).get("kind").asText());
        assertEquals("1", JSON.readTree(request).at("/items/1/key").asText());
    }

    @Test void rejectsEntireInvalidBatch() {
        for (String invalid : List.of(
                RESPONSE.replace(FP,"bad"), RESPONSE.replace(ROW,""), RESPONSE.replace(ROW,ROW+","+ROW),
                RESPONSE.replace("\"0\"","\"1\""), RESPONSE.replace("512","0"), RESPONSE.replace("512","513"),
                RESPONSE.replace("512","1.1"), RESPONSE.replace("true","null"), RESPONSE.replace("items","x"),
                RESPONSE.replace(UNIT,"[0]"), RESPONSE.replace("[1","[2"), RESPONSE.replace("[1","[null"),
                RESPONSE.replace("[1","[1e200"), RESPONSE.replace("[1","[0"), RESPONSE.replace("[1","[\"1\""))) {
            reply=invalid;
            assertThrows(EncoderClient.Unavailable.class, () -> client.query("Тест"));
        }
        assertThrows(EncoderClient.Unavailable.class, () -> client.passages(List.of()));
        assertThrows(EncoderClient.Unavailable.class, () -> client.passages(Collections.nCopies(17,"Тест")));
        assertThrows(EncoderClient.Unavailable.class, () -> client.passages(List.of("к".repeat(524288))));
    }
}
