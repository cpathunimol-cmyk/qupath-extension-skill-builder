package qupath.ext.skillbuilder;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** One-shot text completions from Claude Code (CLI), Ollama, or an OpenAI-compatible server such as colibri. */
final class Llm {

    enum Backend {
        CLAUDE("Claude Code", ""),
        OLLAMA("Ollama (local)", "http://127.0.0.1:11434"),
        OPENAI("colibri / OpenAI-compatible (local)", "http://127.0.0.1:8000");

        final String label;
        final String defaultUrl;

        Backend(String label, String defaultUrl) {
            this.label = label;
            this.defaultUrl = defaultUrl;
        }

        boolean local() {
            return this != CLAUDE;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /** Backend + model + server address (or claude command), plus the running process so it can be cancelled. */
    record Config(Backend backend, String model, String url, String claudeCommand, AtomicReference<Process> running) {
        String describe() {
            String m = model == null || model.isBlank() ? "default model" : model;
            return backend == Backend.CLAUDE ? "Claude Code (" + m + ")" : m + " via " + backend.label;
        }

        /** Characters of source text to send per card: local models have small context windows. */
        int sourceBudget() {
            return backend == Backend.CLAUDE ? 60_000 : 14_000;
        }
    }

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private static final Gson GSON = new Gson();

    private Llm() {
    }

    /** Seconds between "still waiting" lines while a model call is running. */
    private static final int HEARTBEAT_SECONDS = 30;

    private static final ScheduledExecutorService HEARTBEAT = Executors.newSingleThreadScheduledExecutor(r -> {
        var t = new Thread(r, "skill-builder-heartbeat");
        t.setDaemon(true);
        return t;
    });

    /**
     * Same as {@link #complete(Config, String, String)}, but writes a "still waiting" line to the log every
     * {@value #HEARTBEAT_SECONDS} s, so a slow call can be told apart from a hung one.
     */
    static String complete(Config c, String system, String user, Consumer<String> log)
            throws IOException, InterruptedException {
        long t0 = System.nanoTime();
        ScheduledFuture<?> beat = HEARTBEAT.scheduleAtFixedRate(() -> {
            try {
                log.accept("  ...still waiting on " + c.describe() + " (" + elapsed(System.nanoTime() - t0) + ")");
            } catch (RuntimeException ignored) {
                // never let a logging problem kill the schedule or the call
            }
        }, HEARTBEAT_SECONDS, HEARTBEAT_SECONDS, TimeUnit.SECONDS);
        try {
            return complete(c, system, user);
        } finally {
            beat.cancel(false);
        }
    }

    /** "45s" or "2m10s". */
    static String elapsed(long nanos) {
        long s = TimeUnit.NANOSECONDS.toSeconds(nanos);
        return s < 60 ? s + "s" : (s / 60) + "m" + String.format("%02d", s % 60) + "s";
    }

    static String complete(Config c, String system, String user) throws IOException, InterruptedException {
        String out = switch (c.backend()) {
            case CLAUDE -> claude(c, system, user);
            case OLLAMA -> ollama(c, system, user);
            case OPENAI -> openAi(c, system, user);
        };
        return out.replaceAll("(?s)<think>.*?</think>", "").strip();
    }

    // ---------------------------------------------------------------- Claude Code CLI

    private static String claude(Config c, String system, String user) throws IOException, InterruptedException {
        var sys = Files.createTempFile("skill-builder-system", ".md");
        try {
            Files.writeString(sys, system, StandardCharsets.UTF_8);
            String cmd = c.claudeCommand() == null || c.claudeCommand().isBlank() ? "claude" : c.claudeCommand().trim();
            String model = c.model() == null ? "" : c.model().trim();
            List<String> args = new ArrayList<>();
            boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
            if (windows) {
                args.addAll(List.of("cmd", "/c", cmd, "-p", "--tools", "", "--no-session-persistence",
                        "--system-prompt-file", sys.toString()));
                if (!model.isEmpty())
                    args.addAll(List.of("--model", model));
            } else {
                // GUI apps on macOS/Linux often lack the user's PATH: run through the login shell
                String shell = System.getenv("SHELL");
                if (shell == null || shell.isBlank())
                    shell = "/bin/sh";
                args.addAll(List.of(shell, "-lc", cmd + " -p --tools \"\" --no-session-persistence --system-prompt-file "
                        + quote(sys.toString()) + (model.isEmpty() ? "" : " --model " + quote(model))));
            }
            var pb = new ProcessBuilder(args).redirectErrorStream(true);
            pb.directory(new java.io.File(System.getProperty("java.io.tmpdir")));
            if (!windows) {
                String home = System.getProperty("user.home");
                String extra = home + "/.local/bin:" + home + "/.claude/local:/opt/homebrew/bin:/usr/local/bin";
                pb.environment().put("PATH", extra + ":" + pb.environment().getOrDefault("PATH", "/usr/bin:/bin"));
            }
            Process p = pb.start();
            if (c.running() != null)
                c.running().set(p);
            try (var os = p.getOutputStream()) {
                os.write(user.getBytes(StandardCharsets.UTF_8));
            }
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = p.waitFor();
            if (c.running() != null)
                c.running().set(null);
            if (out.contains("Failed to authenticate") || out.contains("Not logged in") || out.contains("Invalid API key"))
                throw new IOException("claude isn't logged in: run 'claude auth login' in a terminal, or pick a local model");
            if (code != 0)
                throw new IOException("claude exited with code " + code + ": " + Util.cut(out.strip(), 400));
            return out;
        } finally {
            Files.deleteIfExists(sys);
        }
    }

    private static String quote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    // ---------------------------------------------------------------- Ollama

    private static String ollama(Config c, String system, String user) throws IOException, InterruptedException {
        if (c.model() == null || c.model().isBlank())
            throw new IOException("Choose an Ollama model first (press ↻ to list them)");
        var body = new JsonObject();
        body.addProperty("model", c.model());
        body.addProperty("stream", false);
        body.add("messages", messages(system, user));
        var opts = new JsonObject();
        opts.addProperty("temperature", 0.2);
        int tokens = (system.length() + user.length()) * 2 / 7 + 3000;
        int ctx = 4096;
        while (ctx < tokens && ctx < 32768)
            ctx *= 2;
        opts.addProperty("num_ctx", ctx);
        body.add("options", opts);
        JsonObject r = post(trim(c.url()) + "/api/chat", body);
        return r.getAsJsonObject("message").get("content").getAsString();
    }

    // ---------------------------------------------------------------- OpenAI-compatible (colibri, LM Studio, llama.cpp)

    private static String openAi(Config c, String system, String user) throws IOException, InterruptedException {
        String model = c.model();
        if (model == null || model.isBlank()) {
            var ids = models(c.backend(), c.url());
            if (ids.isEmpty())
                throw new IOException("The server at " + c.url() + " lists no models");
            model = ids.get(0);
        }
        var body = new JsonObject();
        body.addProperty("model", model);
        body.addProperty("stream", false);
        body.addProperty("temperature", 0.2);
        body.addProperty("enable_thinking", false);
        body.add("messages", messages(system, user));
        JsonObject r = post(trim(c.url()) + "/v1/chat/completions", body);
        return r.getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("message").get("content").getAsString();
    }

    // ---------------------------------------------------------------- shared

    /** Model names the local server offers (chat models only for Ollama). */
    static List<String> models(Backend b, String url) throws IOException, InterruptedException {
        var out = new ArrayList<String>();
        if (b == Backend.OLLAMA) {
            JsonObject r = getJson(trim(url) + "/api/tags");
            for (JsonElement e : r.getAsJsonArray("models")) {
                var m = e.getAsJsonObject();
                if (m.has("capabilities")) {
                    boolean chat = false;
                    for (JsonElement cap : m.getAsJsonArray("capabilities"))
                        chat |= cap.getAsString().equals("completion");
                    if (!chat)
                        continue;
                }
                out.add(m.get("name").getAsString());
            }
        } else if (b == Backend.OPENAI) {
            JsonObject r = getJson(trim(url) + "/v1/models");
            for (JsonElement e : r.getAsJsonArray("data"))
                out.add(e.getAsJsonObject().get("id").getAsString());
        }
        return out;
    }

    private static JsonArray messages(String system, String user) {
        var arr = new JsonArray();
        for (var m : List.of(Map.of("role", "system", "content", system), Map.of("role", "user", "content", user)))
            arr.add(GSON.toJsonTree(m));
        return arr;
    }

    private static JsonObject post(String url, JsonObject body) throws IOException, InterruptedException {
        var req = HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json")
                .timeout(Duration.ofMinutes(60))
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body), StandardCharsets.UTF_8)).build();
        return send(req, url);
    }

    private static JsonObject getJson(String url) throws IOException, InterruptedException {
        return send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20)).GET().build(), url);
    }

    private static JsonObject send(HttpRequest req, String url) throws IOException, InterruptedException {
        HttpResponse<String> res;
        try {
            res = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (java.net.ConnectException e) {
            throw new IOException("Can't reach " + url + " - is the server running?");
        }
        if (res.statusCode() >= 400)
            throw new IOException("HTTP " + res.statusCode() + " from " + url + ": " + Util.cut(res.body(), 300));
        return JsonParser.parseString(res.body()).getAsJsonObject();
    }

    static String trim(String url) {
        String u = url == null ? "" : url.trim();
        while (u.endsWith("/"))
            u = u.substring(0, u.length() - 1);
        if (u.endsWith("/v1"))
            u = u.substring(0, u.length() - 3);
        return u;
    }
}
