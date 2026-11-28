package dev.storm.npcaddon.build;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Asks a language model to design a structure, over plain HTTPS: either Claude through Anthropic's Messages API (the
 * official Java library cannot be bundled into a mod) or any model on OpenRouter. The model answers with a list of shapes (boxes of one block each) in the coordinates of the
 * chosen area, which {@link AreaPlan} turns into blocks. Only the instruction and the shape of the ground are sent: no
 * player names or other details. Requests run off the server thread. Nothing here depends on Minecraft.
 */
final class Architect {
    /** Who is asked: where, and which settings and environment variable hold the key. */
    enum Service {
        ANTHROPIC("https://api.anthropic.com/v1/messages", "ANTHROPIC_API_KEY", "llm.apiKey", "llm.model"),
        OPENROUTER("https://openrouter.ai/api/v1/chat/completions", "OPENROUTER_API_KEY", "llm.openRouterApiKey",
            "llm.openRouterModel");

        final URI endpoint;
        private final String variable;
        private final String keySetting;
        private final String modelSetting;

        Service(String endpoint, String variable, String keySetting, String modelSetting) {
            this.endpoint = URI.create(endpoint);
            this.variable = variable;
            this.keySetting = keySetting;
            this.modelSetting = modelSetting;
        }
    }

    private static final String API_VERSION = "2026-10-21";
    private static final String FALLBACK_BETA = "server-side-fallback-2026-07-01";
    private static final int MAX_TOKENS = 32000;
    private static final int ATTEMPTS = 3;
    private static final Duration LIMIT = Duration.ofMinutes(5);
    private static final Logger LOGGER = LoggerFactory.getLogger("npcaddon/architect");

    /** One box of a single block; later shapes replace earlier ones, and air clears. */
    record Shape(String block, int u1, int y1, int v1, int u2, int y2, int v2, boolean hollow, boolean followGround) {}

    record Design(String summary, List<Shape> shapes) {}

    /** What came back: a design, or a reason there is none. */
    record Reply(Design design, String error, long inputTokens, long outputTokens) {
        static Reply failed(String why) {
            return new Reply(null, why, 0, 0);
        }
    }

    private static final String SYSTEM = """
        You design structures for builder characters in the game Minecraft 1.20.1. They place your blocks one at a time \
        in an existing world.

        Coordinates are local to the building area: u runs from 0 to width-1 (left to right as the person ordering sees \
        it), v from 0 (the near edge, by that person) to depth-1 (the far edge, usually the side threats come from), and \
        y is height, where 0 is the first free block above the ground. The request lists the ground height of every \
        column relative to the base level; '#' marks a column with no usable ground.

        Answer with shapes: boxes filled with one block, from corner (u1, y1, v1) to corner (u2, y2, v2) inclusive, \
        applied in order, so later shapes replace earlier ones and minecraft:air carves openings. A block is written as \
        a block state, for example minecraft:barrel[facing=up]. With hollow, only the outer faces of the box are \
        filled. Use followGround=true for things that should hug uneven terrain (walls, fences, clutter), where y \
        counts from the ground of each column, and false for things that must stay level (roofs, floors, platforms), \
        where y counts from the base level.

        Only air, plants, snow and water in the world can be built into. Make everything stand on the ground or on \
        other blocks of the design. Characters cannot climb while building, so keep structures under about 12 blocks \
        tall unless asked. Use vanilla blocks that exist in 1.20.1, with block states where direction matters; block \
        state directions are world directions, given in the request. Chests and other containers are built empty. Do \
        not use command blocks, ores or blocks of precious materials. Vary materials and details so the result looks \
        hand made, and keep it within the number of blocks the request allows. Give a one-sentence summary.""";

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread t = new Thread(task, "npcaddon-architect");
        t.setDaemon(true);
        return t;
    });

    private Architect() {}

    /** @param key the API key; empty to use the service's environment variable */
    static CompletableFuture<Reply> ask(Service service, String key, String model, String request) {
        String use = key.isBlank() ? System.getenv(service.variable) : key.strip();
        if (use == null || use.isBlank()) {
            return CompletableFuture.completedFuture(
                Reply.failed("No API key: set " + service.keySetting + " in config/npcaddon-common.toml"));
        }
        return CompletableFuture.supplyAsync(
            () -> call(service, service.endpoint, use, model.strip(), request), WORKER);
    }

    /** Whether the model accepts the automatic retry on another model when it declines a request. */
    private static boolean hasFallback(String model) {
        return model.startsWith("claude-opus-5") || model.startsWith("claude-sonnet-5-5")
            || model.startsWith("claude-fable-5-");
    }

    static Reply call(Service service, URI endpoint, String key, String model, String request) {
        boolean claude = service == Service.ANTHROPIC;
        try {
            HttpRequest.Builder http = HttpRequest.newBuilder(endpoint)
                .timeout(LIMIT)
                .header("content-type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                    claude ? body(model, request) : openRouterBody(model, request), StandardCharsets.UTF_8));
            if (claude) {
                http.header("x-api-key", key).header("anthropic-version", API_VERSION);
                if (hasFallback(model)) http.header("anthropic-beta", FALLBACK_BETA);
            } else {
                http.header("authorization", "Bearer " + key);
            }
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build();
            HttpResponse<String> response = send(client, http.build());
            int status = response.statusCode();
            if (status == 200) return claude ? read(response.body()) : readOpenRouter(response.body());
            LOGGER.warn("Design request failed with status {}: {}", status, clip(response.body()));
            return Reply.failed(switch (status) {
                case 401 -> "The API key was not accepted: check " + service.keySetting
                    + " in config/npcaddon-common.toml";
                case 402 -> "The API account is out of credit";
                case 403 -> "The request was refused (permissions, spending limit or moderation; see the log)";
                case 404 -> "Unknown model '" + model + "': check " + service.modelSetting + " in the config";
                case 429 -> "The API rate limit was reached: try again shortly";
                case 503 -> "No provider can serve '" + model + "' right now: try again or choose another model";
                default -> status >= 500 ? "The API is having trouble (error " + status + "): try again shortly"
                    : "The API rejected the request (error " + status + "; check " + service.modelSetting
                        + " and the log)";
            });
        } catch (IOException e) {
            LOGGER.warn("Design request could not reach the API", e);
            return Reply.failed("Could not reach the API: check the internet connection");
        } catch (TimeoutException e) {
            return Reply.failed("The model took too long: ask for something smaller");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Reply.failed("The request was interrupted");
        } catch (RuntimeException | ExecutionException e) {
            // A problem here must never leave the player waiting.
            LOGGER.warn("Design request failed", e);
            return Reply.failed("The request failed (details in the log)");
        }
    }

    /** Sends the request, trying again after rate limits, server errors and lost connections. */
    private static HttpResponse<String> send(HttpClient client, HttpRequest request)
            throws IOException, InterruptedException, TimeoutException, ExecutionException {
        for (int attempt = 1; ; attempt++) {
            long wait = 1000L << attempt;
            CompletableFuture<HttpResponse<String>> pending =
                client.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            try {
                // The whole answer, not only its start, has to arrive in time.
                HttpResponse<String> response = pending.get(LIMIT.toSeconds(), TimeUnit.SECONDS);
                int status = response.statusCode();
                if (attempt >= ATTEMPTS || status != 429 && status != 408 && status < 500) return response;
                wait = response.headers().firstValue("retry-after").map(v -> retryAfter(v)).orElse(wait);
            } catch (TimeoutException e) {
                pending.cancel(true);
                throw e;
            } catch (ExecutionException e) {
                if (!(e.getCause() instanceof IOException io)) throw e;
                if (attempt >= ATTEMPTS) throw io;
            }
            Thread.sleep(wait);
        }
    }

    private static long retryAfter(String seconds) {
        try {
            return Math.max(1, Math.min(60, Long.parseLong(seconds.strip()))) * 1000;
        } catch (NumberFormatException e) {
            return 5000;
        }
    }

    private static String clip(String s) {
        return s.length() > 600 ? s.substring(0, 600) : s;
    }

    private static JsonObject object(Object... pairs) {
        JsonObject out = new JsonObject();
        for (int i = 0; i < pairs.length; i += 2) {
            Object v = pairs[i + 1];
            String k = (String) pairs[i];
            if (v instanceof JsonElement e) out.add(k, e);
            else if (v instanceof Number n) out.addProperty(k, n);
            else if (v instanceof Boolean b) out.addProperty(k, b);
            else out.addProperty(k, (String) v);
        }
        return out;
    }

    private static JsonArray array(Object... items) {
        JsonArray out = new JsonArray();
        for (Object item : items) {
            if (item instanceof JsonElement e) out.add(e);
            else out.add((String) item);
        }
        return out;
    }

    /** An object schema with every property required and no others allowed. */
    private static JsonObject strict(JsonObject properties) {
        JsonArray required = new JsonArray();
        properties.keySet().forEach(required::add);
        return object("type", "object", "properties", properties, "required", required,
            "additionalProperties", false);
    }

    /** What an answer has to look like. */
    private static JsonObject schema() {
        JsonObject shape = new JsonObject();
        shape.add("block", object("type", "string"));
        for (String name : new String[]{"u1", "y1", "v1", "u2", "y2", "v2"}) {
            shape.add(name, object("type", "integer"));
        }
        shape.add("hollow", object("type", "boolean"));
        shape.add("followGround", object("type", "boolean"));
        return strict(object("summary", object("type", "string"),
            "shapes", object("type", "array", "items", strict(shape))));
    }

    private static String body(String model, String request) {
        JsonObject body = object("model", model, "max_tokens", MAX_TOKENS, "stream", true, "system", SYSTEM,
            "messages", array(object("role", "user", "content", request)),
            "output_config", object("effort", "medium",
                "format", object("type", "json_schema", "schema", schema())));
        if (hasFallback(model)) body.addProperty("fallbacks", "default");
        return new Gson().toJson(body);
    }

    private static String openRouterBody(String model, String request) {
        JsonObject body = object("model", model, "max_tokens", MAX_TOKENS,
            "messages", array(object("role", "system", "content", SYSTEM),
                object("role", "user", "content", request)),
            "response_format", object("type", "json_schema",
                "json_schema", object("name", "design", "strict", true, "schema", schema())),
            // Only providers that can hold the model to that format.
            "provider", object("require_parameters", true));
        return new Gson().toJson(body);
    }

    /** Reads an OpenRouter answer, which can report an error even though the request itself succeeded. */
    static Reply readOpenRouter(String response) {
        try {
            JsonObject answer = JsonParser.parseString(response.strip()).getAsJsonObject();
            JsonArray choices = answer.getAsJsonArray("choices");
            if (answer.has("error") || choices == null || choices.isEmpty()) {
                LOGGER.warn("OpenRouter reported an error: {}", clip(response));
                return Reply.failed("The model's provider failed (details in the log): try again");
            }
            JsonObject choice = choices.get(0).getAsJsonObject();
            JsonObject message = choice.getAsJsonObject("message");
            String stop = string(choice, "finish_reason");
            if (stop.equals("content_filter") || !string(message, "refusal").isEmpty()) {
                return Reply.failed("The model declined that request");
            }
            if (stop.equals("length")) return Reply.failed("The design was too long: ask for something smaller");
            String text = string(message, "content").strip();
            if (stop.equals("error") || choice.has("error") || text.isEmpty()) {
                LOGGER.warn("OpenRouter sent no full answer: {}", clip(response));
                return Reply.failed("The model sent no full design: try again");
            }
            JsonObject usage = answer.getAsJsonObject("usage");
            long in = usage == null ? 0 : usage.get("prompt_tokens").getAsLong();
            long out = usage == null ? 0 : usage.get("completion_tokens").getAsLong();
            return design(text, in, out);
        } catch (JsonParseException | IllegalStateException | NullPointerException | ClassCastException
                 | NumberFormatException | UnsupportedOperationException e) {
            LOGGER.warn("Could not read the model's answer: {}", clip(response), e);
            return Reply.failed("The answer could not be read (details in the log): try again");
        }
    }

    /** The design in the model's text; throws the exceptions the readers catch. */
    private static Reply design(String text, long in, long out) {
        // Some models wrap the JSON in a code block despite the format.
        int from = text.indexOf('{');
        int to = text.lastIndexOf('}');
        JsonObject answer = JsonParser.parseString(from >= 0 && to > from ? text.substring(from, to + 1) : text)
            .getAsJsonObject();
        List<Shape> shapes = new ArrayList<>();
        for (JsonElement element : answer.getAsJsonArray("shapes")) {
            JsonObject s = element.getAsJsonObject();
            shapes.add(new Shape(string(s, "block"), number(s, "u1"), number(s, "y1"), number(s, "v1"),
                number(s, "u2"), number(s, "y2"), number(s, "v2"), s.get("hollow").getAsBoolean(),
                s.get("followGround").getAsBoolean()));
        }
        return new Reply(new Design(string(answer, "summary"), shapes), null, in, out);
    }

    /** Puts the answer together from the event stream. */
    static Reply read(String events) {
        StringBuilder text = new StringBuilder();
        String stop = "";
        long in = 0;
        long out = 0;
        try {
            for (String line : (Iterable<String>) events.lines()::iterator) {
                if (!line.startsWith("data:")) continue;
                JsonObject event = JsonParser.parseString(line.substring(5).strip()).getAsJsonObject();
                switch (string(event, "type")) {
                    case "message_start" -> {
                        JsonObject usage = event.getAsJsonObject("message").getAsJsonObject("usage");
                        in = usage.get("input_tokens").getAsLong();
                    }
                    case "content_block_start" -> {
                        // Another model took over: what the first one wrote no longer counts.
                        if ("fallback".equals(string(event.getAsJsonObject("content_block"), "type"))) {
                            text.setLength(0);
                        }
                    }
                    case "content_block_delta" -> {
                        JsonObject delta = event.getAsJsonObject("delta");
                        if ("text_delta".equals(string(delta, "type"))) text.append(string(delta, "text"));
                    }
                    case "message_delta" -> {
                        stop = string(event.getAsJsonObject("delta"), "stop_reason");
                        JsonObject usage = event.getAsJsonObject("usage");
                        if (usage != null) out = usage.get("output_tokens").getAsLong();
                    }
                    case "error" -> {
                        LOGGER.warn("The API reported an error mid-answer: {}", clip(line));
                        return Reply.failed("The API stopped with an error (details in the log): try again");
                    }
                    default -> {
                    }
                }
            }
            if (stop.equals("refusal")) return Reply.failed("The model declined that request");
            if (stop.equals("max_tokens")) return Reply.failed("The design was too long: ask for something smaller");
            if (!stop.equals("end_turn") || text.length() == 0) return Reply.failed("The model sent no full design");
            return design(text.toString(), in, out);
        } catch (JsonParseException | IllegalStateException | NullPointerException | ClassCastException
                 | NumberFormatException | UnsupportedOperationException e) {
            LOGGER.warn("Could not read the model's answer", e);
            return Reply.failed("The answer could not be read (details in the log): try again");
        }
    }

    private static String string(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? "" : e.getAsString();
    }

    private static int number(JsonObject o, String key) {
        return o.get(key).getAsInt();
    }
}
