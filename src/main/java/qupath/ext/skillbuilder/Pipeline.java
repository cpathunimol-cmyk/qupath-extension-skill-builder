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

    record Options(String entities, Llm.Config llm, boolean noLlm, boolean images, int maxSide) {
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
            if (o.entities() != null && !o.entities().isBlank()) {
                for (String e : o.entities().split("[,;\\n]"))
                    if (!e.isBlank())
                        entities.add(e.strip());
            } else if (s.type.equals(Sources.WIKI) || o.noLlm()) {
                entities.add(f.title());
            } else {
                log.accept("  asking " + o.llm().describe() + " which entities this source covers...");
                entities = Distill.listEntities(f, o.llm(), log);
                log.accept("  entities: " + String.join(", ", entities));
            }
            int n = 0;
            for (String entity : entities) {
                if (cancel.get())
                    break;
                long t0 = System.currentTimeMillis();
                var info = Distill.draft(skill, s, f, entity, o.llm(), o.noLlm(), log);
                if (info == null)
                    continue;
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
            total += n;
            s.status = n + " draft(s), " + Util.today();
            Sources.save(skill, all);
        }
        return total;
    }
}
