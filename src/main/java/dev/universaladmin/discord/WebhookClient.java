package dev.universaladmin.discord;

import dev.universaladmin.discord.EmbedFormatter.WebhookMessage;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Posts embeds to the webhook one request after another on a single
 * background thread - never on the server thread. What piles up meanwhile
 * goes out together, up to ten embeds per message, and a request waits as
 * long as Discord's rate limit asks for. If Discord cannot be reached, a
 * request is tried a few times. A webhook that no longer exists is not
 * asked again until the next reload.
 *
 * <p>Problems are logged once, not per message, and never with the URL (it
 * is a secret). What cannot be delivered is dropped - logging admin actions
 * to Discord must never affect the server.
 */
final class WebhookClient implements AutoCloseable {

    /** The result of a message that never got an answer. */
    static final int NOT_SENT = -1;

    static final int MAX_WAITING = 500;

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final int MAX_EMBEDS = 10;
    private static final int MAX_CHARACTERS = 6000;
    private static final int MAX_ATTEMPTS = 5;
    private static final long MIN_INTERVAL_MILLIS = 400;
    private static final long FIRST_RETRY_MILLIS = 2_000;
    private static final long MAX_RATE_LIMIT_MILLIS = 120_000;
    private static final long CLOSE_SECONDS = 3;

    /** One request to Discord - a different one in tests. */
    interface Transport {

        Answer post(String url, String body) throws IOException, InterruptedException;

        default void close() {
        }
    }

    /** @param headers names in lower case */
    record Answer(int status, String body, Map<String, String> headers) {
    }

    /** {@link Thread#sleep} - a different one in tests. */
    interface Pause {

        void sleep(long millis) throws InterruptedException;
    }

    private record Waiting(String url, WebhookMessage message, CompletableFuture<Integer> result) {
    }

    private final BlockingQueue<Waiting> queue = new LinkedBlockingQueue<>(MAX_WAITING);
    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "UniversalAdminDiscord-webhook");
        thread.setDaemon(true);
        return thread;
    });
    private final Logger logger;
    private final Transport transport;
    private final Pause pause;

    private volatile boolean closing;
    private volatile String refusedUrl;
    private volatile int refusedStatus;
    private volatile boolean overflowing;
    private long nextAllowedAt;
    private long blockedUntil = Long.MIN_VALUE;
    private boolean unreachable;
    private String lastRefusal;

    WebhookClient(Logger logger) {
        this(logger, new HttpTransport(), Thread::sleep);
    }

    WebhookClient(Logger logger, Transport transport, Pause pause) {
        this.logger = logger;
        this.transport = transport;
        this.pause = pause;
    }

    /** Queues {@code message}; the future completes with the HTTP status, or {@link #NOT_SENT}. */
    CompletableFuture<Integer> send(String url, WebhookMessage message) {
        if (url.equals(refusedUrl)) {
            return CompletableFuture.completedFuture(refusedStatus);
        }
        Waiting waiting = new Waiting(url, message, new CompletableFuture<>());
        if (!queue.offer(waiting)) {
            if (!overflowing) {
                overflowing = true;
                logger.warning("More admin actions than Discord takes - some of them are not posted there.");
            }
            return CompletableFuture.completedFuture(NOT_SENT);
        }
        try {
            worker.execute(this::sendNext);
        } catch (RejectedExecutionException closed) {
            waiting.result().complete(NOT_SENT);
        }
        return waiting.result();
    }

    /** Whether Discord said that this webhook does not exist (any more). */
    boolean refused(String url) {
        return url.equals(refusedUrl);
    }

    /** Tries again with a webhook Discord refused - after a reload, or for a test message. */
    void forgetProblems() {
        refusedUrl = null;
        overflowing = false;
    }

    private void sendNext() {
        List<Waiting> batch = nextBatch();
        if (batch.isEmpty()) {
            return; // went out together with an earlier one
        }
        int status = post(batch);
        if (status == 400 && batch.size() > 1) {
            // One message Discord does not like must not take the others with it.
            batch.forEach(waiting -> waiting.result().complete(post(List.of(waiting))));
        } else {
            batch.forEach(waiting -> waiting.result().complete(status));
        }
    }

    /** The oldest waiting message and what may go into the same request. */
    private List<Waiting> nextBatch() {
        List<Waiting> batch = new ArrayList<>();
        int characters = 0;
        while (batch.size() < MAX_EMBEDS) {
            Waiting next = queue.peek();
            if (next == null) {
                break;
            }
            characters += next.message().characters();
            if (!batch.isEmpty() && (characters > MAX_CHARACTERS
                    || !next.url().equals(batch.get(0).url())
                    || !next.message().identity().equals(batch.get(0).message().identity()))) {
                break;
            }
            batch.add(queue.poll());
        }
        return batch;
    }

    private int post(List<Waiting> batch) {
        String url = batch.get(0).url();
        if (url.equals(refusedUrl)) {
            return refusedStatus;
        }
        if (now() < blockedUntil) {
            return 429;
        }
        String body = WebhookMessage.payload(batch.stream().map(Waiting::message).toList());
        try {
            for (int attempt = 1; ; attempt++) {
                waitFor(nextAllowedAt - now());
                String problem;
                long wait;
                int status;
                try {
                    Answer answer = transport.post(url, body);
                    status = answer.status();
                    nextAllowedAt = now() + pauseAfter(answer);
                    if (status == 429) {
                        problem = "Discord's rate limit";
                        wait = retryAfterMillis(answer);
                    } else if (status >= 500) {
                        problem = "Discord has a problem (HTTP " + status + ")";
                        wait = FIRST_RETRY_MILLIS << attempt - 1;
                    } else {
                        answered(url, status, answer.body());
                        return status;
                    }
                } catch (IOException e) {
                    status = NOT_SENT;
                    problem = "Discord cannot be reached (" + describe(e) + ")";
                    wait = FIRST_RETRY_MILLIS << attempt - 1;
                }
                if (attempt == MAX_ATTEMPTS || wait > MAX_RATE_LIMIT_MILLIS || closing) {
                    if (!unreachable) {
                        unreachable = true;
                        logger.warning(problem + " - admin actions are not posted there until it works again.");
                    }
                    if (status == 429) {
                        blockedUntil = now() + wait;
                    }
                    return status;
                }
                waitFor(wait);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return NOT_SENT;
        } catch (RuntimeException e) {
            logger.warning("Could not post to Discord: " + e.getClass().getSimpleName()); // the message could contain the URL
            return NOT_SENT;
        }
    }

    private void answered(String url, int status, String body) {
        if (unreachable) {
            unreachable = false;
            logger.info("Discord can be reached again.");
        }
        if (queue.isEmpty()) {
            overflowing = false;
        }
        if (status == 401 || status == 403 || status == 404) {
            refusedStatus = status;
            refusedUrl = url;
            logger.warning("Discord does not know this webhook (HTTP " + status + ") - it was deleted, or webhook-url is incomplete. "
                    + "Create a new one, put its URL into plugins/UniversalAdminDiscord/config.yml and run /admin discord reload. "
                    + "Nothing is posted until then.");
        } else if (status >= 300) {
            String refusal = "Discord refused a message (HTTP " + status + "): " + EmbedFormatter.limit(body.replaceAll("\\s+", " "), 300)
                    + (body.contains("username") ? " - check \"username\" in config.yml: at most 80 characters, without \"discord\" or \"clyde\"." : "");
            if (!refusal.equals(lastRefusal)) {
                lastRefusal = refusal;
                logger.warning(refusal);
            }
        } else {
            lastRefusal = null;
        }
    }

    private void waitFor(long millis) throws InterruptedException {
        if (millis > 0) {
            pause.sleep(millis);
        }
    }

    private static long now() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
    }

    /** Discord says how many requests are left and when there are new ones; without that, a short break. */
    private static long pauseAfter(Answer answer) {
        if ("0".equals(answer.headers().get("x-ratelimit-remaining"))) {
            return Math.max(MIN_INTERVAL_MILLIS, Math.min(MAX_RATE_LIMIT_MILLIS, millis(answer.headers().get("x-ratelimit-reset-after"))));
        }
        return MIN_INTERVAL_MILLIS;
    }

    /** A 429 comes with {@code {"retry_after": 1.5, ...}} (seconds), or with the header alone. */
    static long retryAfterMillis(Answer answer) {
        String body = answer.body() == null ? "" : answer.body();
        int index = body.indexOf("\"retry_after\"");
        if (index >= 0) {
            int start = body.indexOf(':', index) + 1;
            int end = start;
            while (end < body.length() && (Character.isDigit(body.charAt(end)) || ". ".indexOf(body.charAt(end)) >= 0)) {
                end++;
            }
            return millis(body.substring(start, end));
        }
        return millis(answer.headers().get("retry-after"));
    }

    private static long millis(String seconds) {
        try {
            return seconds == null ? 1000 : (long) (Double.parseDouble(seconds.trim()) * 1000);
        } catch (NumberFormatException e) {
            return 1000;
        }
    }

    private static String describe(Exception e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getClass().getSimpleName() + ": " + e.getMessage();
    }

    /** Lets what is waiting go out - a restart is logged this way - but not for longer than a few seconds. */
    @Override
    public void close() {
        closing = true;
        worker.shutdown();
        try {
            if (!worker.awaitTermination(CLOSE_SECONDS, TimeUnit.SECONDS)) {
                worker.shutdownNow();
            }
        } catch (InterruptedException e) {
            worker.shutdownNow();
            Thread.currentThread().interrupt();
        }
        transport.close();
    }

    private static final class HttpTransport implements Transport {

        private final HttpClient http = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        @Override
        public Answer post(String url, String body) throws IOException, InterruptedException {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "UniversalAdmin-Discord")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            Map<String, String> headers = new HashMap<>();
            response.headers().map().forEach((name, values) -> headers.put(name.toLowerCase(Locale.ROOT), values.get(0)));
            return new Answer(response.statusCode(), response.body(), headers);
        }

        @Override
        public void close() {
            http.shutdownNow();
        }
    }
}
