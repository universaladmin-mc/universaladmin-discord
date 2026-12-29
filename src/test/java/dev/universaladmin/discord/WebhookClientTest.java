package dev.universaladmin.discord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.universaladmin.discord.EmbedFormatter.WebhookMessage;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WebhookClientTest {

    private static final String URL = "https://discord.com/api/webhooks/1/secret-token";
    private static final String OTHER = "https://discord.com/api/webhooks/2/other-token";

    private final List<String> bodies = Collections.synchronizedList(new ArrayList<>());
    private final List<Long> pauses = Collections.synchronizedList(new ArrayList<>());
    private final List<String> log = Collections.synchronizedList(new ArrayList<>());
    private final Deque<Object> answers = new ArrayDeque<>();
    private final CountDownLatch open = new CountDownLatch(1);
    private WebhookClient client;

    @BeforeEach
    void setUp() {
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord entry) {
                log.add(entry.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        client = new WebhookClient(logger, (url, body) -> {
            open.await();
            bodies.add(body);
            Object answer = answers.isEmpty() ? answer(204, "") : answers.poll();
            if (answer instanceof IOException e) {
                throw e;
            }
            return (WebhookClient.Answer) answer;
        }, pauses::add);
    }

    @AfterEach
    void tearDown() {
        open.countDown();
        client.close();
    }

    @Test
    void whatPilesUpGoesOutTogether() throws Exception {
        List<CompletableFuture<Integer>> results = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            results.add(client.send(URL, message("m" + i)));
        }
        open.countDown();
        for (CompletableFuture<Integer> result : results) {
            assertEquals(204, result.get(5, TimeUnit.SECONDS));
        }

        // The worker may already have taken the first one alone.
        assertTrue(bodies.size() <= 4, bodies.toString());
        assertTrue(bodies.stream().allMatch(body -> body.split("\"title\"").length - 1 <= 10));
        assertTrue(bodies.stream().allMatch(body -> body.contains("\"allowed_mentions\":{\"parse\":[]}")));
    }

    @Test
    void waitsAsLongAsDiscordAsksAndLosesNothing() throws Exception {
        open.countDown();
        answers.add(answer(429, "{\"message\": \"You are being rate limited.\", \"retry_after\": 27.5, \"global\": false}"));
        answers.add(answer(429, "{\"retry_after\": 0.3}"));

        assertEquals(204, client.send(URL, message("ban")).get(5, TimeUnit.SECONDS));
        assertEquals(3, bodies.size());
        assertTrue(pauses.contains(27_500L), pauses.toString());
        assertEquals(List.of(), log);
    }

    @Test
    void triesAgainWhenDiscordIsNotThereForAMoment() throws Exception {
        open.countDown();
        answers.add(new IOException());
        answers.add(answer(502, "<html>"));

        assertEquals(204, client.send(URL, message("ban")).get(5, TimeUnit.SECONDS));
        assertEquals(3, bodies.size());
        assertEquals(List.of(), log);
    }

    @Test
    void anOutageIsLoggedOnceAndItsEndToo() throws Exception {
        open.countDown();
        for (int i = 0; i < 10; i++) {
            answers.add(new IOException("connection reset"));
        }

        assertEquals(WebhookClient.NOT_SENT, client.send(URL, message("a")).get(5, TimeUnit.SECONDS));
        assertEquals(WebhookClient.NOT_SENT, client.send(URL, message("b")).get(5, TimeUnit.SECONDS));
        assertEquals(204, client.send(URL, message("c")).get(5, TimeUnit.SECONDS));

        assertEquals(2, log.size(), log.toString());
        assertTrue(log.get(0).contains("connection reset"));
        assertTrue(log.get(1).contains("reached again"));
    }

    @Test
    void aDeletedWebhookIsReportedOnceAndLeftAlone() throws Exception {
        open.countDown();
        answers.add(answer(404, "{\"message\": \"Unknown Webhook\", \"code\": 10015}"));

        assertEquals(404, client.send(URL, message("a")).get(5, TimeUnit.SECONDS));
        assertEquals(404, client.send(URL, message("b")).get(5, TimeUnit.SECONDS));
        assertEquals(1, bodies.size());
        assertEquals(1, log.size());
        assertFalse(log.get(0).contains("secret-token"));
        assertTrue(client.refused(URL));

        // Another webhook works, and so does this one after a reload.
        assertEquals(204, client.send(OTHER, message("c")).get(5, TimeUnit.SECONDS));
        client.forgetProblems();
        assertEquals(204, client.send(URL, message("d")).get(5, TimeUnit.SECONDS));
    }

    @Test
    void oneRefusedMessageDoesNotTakeTheOthersWithIt() throws Exception {
        CompletableFuture<Integer> first = client.send(OTHER, message("first")); // keeps the worker busy
        CompletableFuture<Integer> good = client.send(URL, message("good"));
        CompletableFuture<Integer> bad = client.send(URL, message("bad"));
        answers.add(answer(204, ""));
        answers.add(answer(400, "{\"message\": \"Invalid Form Body\"}")); // both together
        answers.add(answer(204, ""));
        answers.add(answer(400, "{\"username\": [\"Username cannot contain \\\"discord\\\"\"]}"));
        open.countDown();

        assertEquals(204, first.get(5, TimeUnit.SECONDS));
        assertEquals(204, good.get(5, TimeUnit.SECONDS));
        assertEquals(400, bad.get(5, TimeUnit.SECONDS));
        assertTrue(log.stream().anyMatch(line -> line.contains("Username cannot contain")), log.toString());
    }

    @Test
    void sendingAfterTheEndIsNotAnError() throws Exception {
        open.countDown();
        client.close();

        assertEquals(WebhookClient.NOT_SENT, client.send(URL, message("late")).get(1, TimeUnit.SECONDS));
    }

    @Test
    void aFloodDoesNotFillTheMemory() {
        for (int i = 0; i < WebhookClient.MAX_WAITING + 50; i++) {
            client.send(URL, message("m" + i));
        }
        assertEquals(1, log.size(), "said once, not fifty times");
    }

    @Test
    void readsHowLongToWait() {
        assertEquals(1500, WebhookClient.retryAfterMillis(answer(429, "{\"message\": \"...\", \"retry_after\": 1.5, \"global\": false}")));
        assertEquals(3000, WebhookClient.retryAfterMillis(new WebhookClient.Answer(429, "<html>", Map.of("retry-after", "3"))));
        assertEquals(1000, WebhookClient.retryAfterMillis(answer(429, "not json")));
    }

    private static WebhookClient.Answer answer(int status, String body) {
        return new WebhookClient.Answer(status, body, Map.of());
    }

    private static WebhookMessage message(String title) {
        return new WebhookMessage("\"username\":\"UniversalAdmin\"", "{\"title\":\"" + title + "\"}", title.length());
    }
}
