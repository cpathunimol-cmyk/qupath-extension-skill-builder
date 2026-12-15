package qupath.ext.skillbuilder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Fetch -> pick entities -> draft cards (+ open-licence images) for a list of sources. */
final class Pipeline {

    record Options(String entities, Llm.Config llm, boolean noLlm, boolean images, int maxSide, boolean skipExisting) {
    }

    /** What was found for a source on an earlier run, so a rerun can pick up where it stopped. */
    static final class Memo {
        List<String> entities = new ArrayList<>();
        List<String> notCovered = new ArrayList<>();
    }

    private static final com.google.gson.Gson GSON = new com.google.gson.Gson();

    private static Path memoFile(Path skill, Sources.Source s) {
        return skill.resolve(".build").resolve("entities").resolve(s.id + ".json");
    }

    private static Memo loadMemo(Path skill, Sources.Source s) {
        try {
            var m = GSON.fromJson(Util.read(memoFile(skill, s)), Memo.class);
            if (m != null && m.entities != null) {
                if (m.notCovered == null)
                    m.notCovered = new ArrayList<>();
                return m;
            }
        } catch (Exception ignored) {
        }
        return new Memo();
    }

    private static void saveMemo(Path skill, Sources.Source s, Memo m) {
        try {
            Util.write(memoFile(skill, s), GSON.toJson(m));
        } catch (IOException ignored) {
        }
    }

    /**
     * True if the entity already has an approved card or a draft. Names are matched on the file name, and a name that
     * was cut at the length limit still matches its full form.
     */
    static boolean alreadyDone(Path skill, String organ, String entity) {
        String slug = Util.slug(entity);
        if (slug.isEmpty())
            return false;
        var dirs = List.of(Distill.stagingDir(skill, organ), skill.resolve("references").resolve(organ),
                skill.resolve("references").resolve(organ).resolve("local"));
        for (Path dir : dirs) {
            if (!Files.isDirectory(dir))
                continue;
            try (var files = Files.list(dir)) {
                for (Path f : files.toList()) {
                    String n = f.getFileName().toString();
                    if (!n.endsWith(".md") || n.endsWith(".source.md") || n.equals("INDEX.md"))
                        continue;
                    String stem = n.substring(0, n.length() - 3);
                    if (stem.equals(slug) || (Math.min(stem.length(), slug.length()) >= 30
                            && (stem.startsWith(slug) || slug.startsWith(stem))))
                        return true;
                }
            } catch (IOException ignored) {
            }
        }
        return false;
    }

    private Pipeline() {
    }

    /** Returns the number of drafts written. Updates each source's title and status and saves the source list. */
    static int run(Path skill, List<Sources.Source> all, List<Sources.Source> chosen, Options o, AtomicBoolean cancel,
                   Consumer<String> log) throws IOException, InterruptedException {
        SkillIndex.ensureGitignore(skill);
        int total = 0;
        for (Sources.Source s : chosen) {
            if (cancel.get())
                break;
            log.accept("▶ " + s.type + ": " + s.location);
            Ingest.Fetched f;
            try {
                f = Ingest.fetch(s, log);
            } catch (IOException e) {
                s.status = "failed: " + Util.cut(e.getMessage(), 80);
                log.accept("  " + e.getMessage());
                Sources.save(skill, all);
                continue;
            }
            s.title = f.title();
            Util.write(skill.resolve(".build").resolve("cache").resolve(s.id + ".md"),
                    "Source: " + f.citation() + "\n\n" + f.text());
            log.accept("  " + f.title() + " - " + f.text().length() / 1000 + "k characters");
            if (f.text().strip().length() < 200) {
                s.status = "no text found";
                Sources.save(skill, all);
                continue;
            }
            List<String> entities = new ArrayList<>();
            // Entity lists are remembered per source only when the model chose them
            boolean remember = false;
            Memo memo = o.skipExisting() ? loadMemo(skill, s) : new Memo();
            if (o.entities() != null && !o.entities().isBlank()) {
                for (String e : o.entities().split("[,;\\n]"))
                    if (!e.isBlank())
                        entities.add(e.strip());
            } else if (s.type.equals(Sources.WIKI) || o.noLlm()) {
                entities.add(f.title());
            } else if (o.skipExisting() && !memo.entities.isEmpty()) {
                entities = new ArrayList<>(memo.entities);
                remember = true;
                log.accept("  using the entity list from the earlier run (" + entities.size() + " entities)");
            } else {
                log.accept("  asking " + o.llm().describe() + " which entities this source covers...");
                entities = Distill.listEntities(f, o.llm(), log);
                log.accept("  entities: " + String.join(", ", entities));
                memo = new Memo();
                memo.entities = new ArrayList<>(entities);
                remember = true;
                saveMemo(skill, s, memo);
            }
            int skipped = 0;
            int n = 0;
            for (String entity : entities) {
                if (cancel.get())
                    break;
                if (o.skipExisting() && (alreadyDone(skill, s.organ, entity) || memo.notCovered.contains(entity))) {
                    skipped++;
                    continue;
                }
                long t0 = System.currentTimeMillis();
                Distill.DraftInfo info;
                try {
                    info = Distill.draft(skill, s, f, entity, o.llm(), o.noLlm(), log);
                } catch (Distill.EmptyReply e) {
                    log.accept("  " + e.getMessage() + " - skipped; the next run will try it again"
                            + (Llm.localThinking ? "" : ", or tick 'Local models think first' if this keeps happening"));
                    continue;
                }
                if (info == null) {
                    if (remember) {
                        memo.notCovered.add(entity);
                        saveMemo(skill, s, memo);
                    }
                    continue;
                }
                n++;
                String warn = info.grounding < 0.85 ? "  ⚠ " + info.ungrounded.size() + " bullet(s) not found in the source" : "";
                boolean exists = Files.exists(Distill.destination(skill, s.organ, info.slug, s.localOnly));
                log.accept(String.format("  draft %s/%s  (%d%% found in source, %.0f s)%s%s", s.organ, info.slug,
                        Math.round(info.grounding * 100), (System.currentTimeMillis() - t0) / 1000.0, warn,
                        exists ? "  - replaces the existing card when approved" : ""));
                if (o.images() && !f.images().isEmpty()) {
                    var saved = Examples.fromCommons(f.images(), entity, s.organ, info.slug, f.pageUrl(),
                            Distill.stagingDir(skill, s.organ).resolve("images"), 3, o.maxSide(), log);
                    if (!saved.isEmpty())
                        log.accept("  " + saved.size() + " open-licence image(s) from Wikimedia Commons");
                }
            }
            if (skipped > 0)
                log.accept("  skipped " + skipped + " entit" + (skipped == 1 ? "y" : "ies")
                        + " that already have a card or draft, or that the source doesn't cover");
            total += n;
            s.status = n + " draft(s), " + Util.today();
            Sources.save(skill, all);
        }
        return total;
    }
}
