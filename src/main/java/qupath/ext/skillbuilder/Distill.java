package qupath.ext.skillbuilder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Turns fetched source text into draft reference cards in {@code <skill>/staging/<organ>/}, checks each draft
 * against its source, and moves approved drafts into {@code references/}.
 */
final class Distill {

    static final String DRAFT_MARK = "> **Review:** DRAFT";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Set<String> STOP = Set.of("with", "without", "from", "that", "this", "which", "usually", "often",
            "have", "more", "less", "than", "into", "also", "been", "were", "their", "there", "they", "these", "those",
            "when", "where", "while", "other", "some", "such", "most", "very", "only", "both", "each", "either", "page",
            "commonly", "typically", "generally", "rarely", "frequently", "feature", "features", "seen", "present",
            "della", "delle", "degli", "nella", "nelle", "sono", "come", "anche", "oppure", "nessun");
    private static final Map<String, String> INFOBOX_LABEL = Map.ofEntries(
            Map.entry("LM", "Microscopy"), Map.entry("Micro", "Microscopy"),
            Map.entry("LM DDx", "Differential (light microscopy)"), Map.entry("LMDDx", "Differential (light microscopy)"),
            Map.entry("IHC", "IHC"), Map.entry("Stains", "Stains"), Map.entry("Molecular", "Molecular"),
            Map.entry("Subtypes", "Subtypes"), Map.entry("Site", "Site"), Map.entry("Gross", "Gross"),
            Map.entry("Prevalence", "Prevalence"), Map.entry("Prognosis", "Prognosis"),
            Map.entry("Associated Dx", "Associated diagnoses"), Map.entry("Clinical history", "Clinical history"));

    /** A draft as saved in staging, with what the checker found. */
    /** The model gave no usable text (cut off while thinking, or empty): not the same as "the source doesn't cover it". */
    static final class EmptyReply extends IOException {
        EmptyReply(String msg) {
            super(msg);
        }
    }

    static final class DraftInfo {
        String entity;
        String organ;
        String slug;
        String sourceId;
        boolean localOnly;
        double grounding = 1;
        List<String> ungrounded = new ArrayList<>();
        String made;
    }

    record Grounding(double score, List<String> ungrounded) {
    }

    private Distill() {
    }

    // ---------------------------------------------------------------- templates

    static String cardTemplate(Path skill) {
        Path own = skill.resolve("card-template.md");
        if (Files.isRegularFile(own))
            return Util.readOr(own, "");
        return resource(isPathology(skill) ? "card-template-pathology.md" : "card-template-generic.md");
    }

    static boolean isPathology(Path skill) {
        return skill.getFileName().toString().contains("patholog");
    }

    static String resource(String name) {
        try (InputStream in = Distill.class.getResourceAsStream(name)) {
            return in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    // ---------------------------------------------------------------- entities

    /** Asks the model which entities the source covers well enough for a card. */
    static List<String> listEntities(Ingest.Fetched f, Llm.Config llm, Consumer<String> log) throws IOException, InterruptedException {
        String text = f.text();
        int budget = llm.sourceBudget();
        if (text.length() > budget) {
            // Headings first (they name the entities), then the start of the text
            var heads = new StringBuilder();
            for (String line : text.split("\n")) {
                String t = line.strip();
                if (t.startsWith("#") || (t.length() > 3 && t.length() < 70 && !t.endsWith(".") && Character.isUpperCase(t.charAt(0))
                        && !t.contains(",") && t.split("\\s+").length <= 8))
                    heads.append(t).append('\n');
                if (heads.length() > budget / 3)
                    break;
            }
            text = "HEADINGS AND SHORT LINES:\n" + heads + "\nSTART OF THE TEXT:\n"
                    + Util.cut(text, Math.max(2000, budget - heads.length()));
        }
        String system = "You read source documents and list what they describe. Reply with JSON only.";
        String user = "List the distinct entities that the TEXT below describes in enough detail for a reference card "
                + "(at least a few sentences of specific features): diagnoses, lesions or tumour types, or topics such as "
                + "a grading system, an IHC panel or a reporting protocol. Use the text's own names, in its language. "
                + "Each item is only the name (a few words), with no explanation or definition after it. "
                + "Reply with a JSON array of strings only, at most 25 items, most important first.\n\n"
                + "TEXT (" + f.title() + "):\n\"\"\"\n" + text + "\n\"\"\"";
        String reply = Llm.complete(llm, system, user, log);
        var out = new LinkedHashSet<String>();
        int a = reply.indexOf('['), b = reply.lastIndexOf(']');
        if (a >= 0 && b > a) {
            try {
                JsonArray arr = JsonParser.parseString(reply.substring(a, b + 1)).getAsJsonArray();
                arr.forEach(e -> out.add(shortName(e.getAsString())));
            } catch (Exception ignored) {
            }
        }
        if (out.isEmpty())
            for (String line : reply.split("\n"))
                if (line.strip().matches("^([-*]|\\d+[.)])\\s+.+"))
                    out.add(shortName(line.strip().replaceFirst("^([-*]|\\d+[.)])\\s+", "").replace("\"", "")));
        out.removeIf(String::isBlank);
        return new ArrayList<>(out).subList(0, Math.min(25, out.size()));
    }

    /**
     * Just the name of an entity. Local models often answer "Name: a long explanation", which would become a card title
     * and a file name of a hundred characters: keep what comes before the first ": ", and cap the length.
     */
    static String shortName(String raw) {
        String t = raw == null ? "" : raw.strip();
        int colon = t.indexOf(": ");
        if (colon >= 3)
            t = t.substring(0, colon).strip();
        if (t.length() > 100) {
            int cut = t.lastIndexOf(' ', 100);
            t = t.substring(0, cut > 40 ? cut : 100).strip();
        }
        return t;
    }

    // ---------------------------------------------------------------- excerpts

    /** The parts of the text that are about the entity, within the budget (the whole text if it fits). */
    static String excerpt(String text, String entity, int budget) {
        if (text.length() <= budget)
            return text;
        String[] paras = text.split("\n\\s*\n");
        String name = Util.fold(entity);
        var words = new ArrayList<String>();
        for (String w : name.split("[^\\p{L}\\p{N}]+"))
            if (w.length() >= 4 && !STOP.contains(w))
                words.add(w.substring(0, Math.min(6, w.length())));
        int[] score = new int[paras.length];
        for (int i = 0; i < paras.length; i++) {
            String p = Util.fold(paras[i]);
            if (p.contains(name))
                score[i] += 3;
            int hits = 0;
            for (String w : words)
                if (p.contains(w))
                    hits++;
            if (!words.isEmpty() && hits * 2 >= words.size())
                score[i] += 1;
        }
        boolean[] keep = new boolean[paras.length];
        for (int i = 0; i < paras.length; i++)
            if (score[i] >= 3 || (score[i] > 0 && words.size() <= 2))
                for (int j = Math.max(0, i - 1); j <= Math.min(paras.length - 1, i + 3); j++)
                    keep[j] = true;
        var sb = new StringBuilder();
        String lastPage = null, writtenPage = null;
        for (int i = 0; i < paras.length && sb.length() < budget; i++) {
            Matcher pm = Pattern.compile("\\[p\\. (\\d+)]").matcher(paras[i]);
            while (pm.find())
                lastPage = pm.group();
            if (!keep[i])
                continue;
            if (lastPage != null && !paras[i].contains(lastPage) && !lastPage.equals(writtenPage))
                sb.append(lastPage).append('\n');
            writtenPage = lastPage;
            sb.append(paras[i].strip()).append("\n\n");
        }
        if (sb.length() < 500)
            return Util.cut(text, budget);
        return Util.cut(sb.toString(), budget);
    }

    // ---------------------------------------------------------------- drafting

    /** Writes one draft card (plus its source excerpt and checks) to staging. Returns null if the source doesn't cover it. */
    static DraftInfo draft(Path skill, Sources.Source src, Ingest.Fetched f, String entity, Llm.Config llm,
                           boolean noLlm, Consumer<String> log) throws IOException, InterruptedException {
        String organ = src.organ;
        String excerpt = excerpt(f.text(), entity, noLlm ? 20_000 : llm.sourceBudget());
        String body;
        String how;
        if (noLlm) {
            body = verbatimBody(f, excerpt);
            how = "Extracted and reformatted from the source with QuPath Skill Builder";
        } else {
            String system = "You write concise reference cards for a skill used by an AI assistant in QuPath. You only "
                    + "restate what the source text says: no outside knowledge, no guesses. Reply in Markdown only.";
            String user = "Entity: " + entity + "\n" + (isPathology(skill) ? "Organ: " : "Topic: ") + organ + "\n\n"
                    + "Write the reference card body for this entity using only the SOURCE TEXT below.\n"
                    + "Rules:\n"
                    + "- Use only facts stated in the source text. If it doesn't cover a field or section, leave that field or section out.\n"
                    + "- Keep the source's terminology and language; be concise; prefer bullet points.\n"
                    + "- When the text has page markers like [p. 12], end each bullet with the page it came from, e.g. (p. 12).\n"
                    + "- If the source text does not describe this entity at all, reply with exactly NOT_COVERED.\n"
                    + "- Output only the card body in this layout (omit empty fields and sections, no title line):\n\n"
                    + cardTemplate(skill).strip() + "\n\n"
                    + "SOURCE TEXT (from " + f.citation() + "):\n\"\"\"\n" + excerpt + "\n\"\"\"";
            String raw = Llm.complete(llm, system, user, log);
            body = cleanReply(raw);
            if (body.isBlank())
                throw new EmptyReply(entity + ": the model ran out of tokens before writing the card (thinking uses them too)");
            if (body.strip().startsWith("NOT_COVERED")) {
                log.accept("  " + entity + ": not covered by this source - skipped");
                return null;
            }
            how = "Summarised from the source by an LLM (" + llm.describe() + ") with QuPath Skill Builder";
        }
        String slug = Util.slug(entity);
        var info = new DraftInfo();
        info.entity = entity;
        info.organ = organ;
        info.slug = slug;
        info.sourceId = src.id;
        info.localOnly = src.localOnly;
        info.made = Util.today();
        Grounding g = noLlm ? new Grounding(1, List.of()) : grounding(body, f.text());
        info.grounding = g.score();
        info.ungrounded = g.ungrounded();
        String licence = src.licence == null || src.licence.isBlank() ? "licence not stated" : src.licence;
        String card = "# " + entity + "\n\n"
                + "> **Source:** " + f.citation() + "  \n"
                + "> **Licence:** " + licence + ". " + how + (src.localOnly ? "; kept on this computer only" : "")
                + ". Check it against the source" + (isPathology(skill) ? " and current WHO/CAP criteria" : "")
                + " before relying on it.  \n"
                + DRAFT_MARK + " - not reviewed yet (made " + Util.today() + ").\n\n"
                + (isPathology(skill) ? "**Organ:** " : "**Topic:** ") + organ + "\n\n"
                + body.strip() + "\n";
        Path dir = stagingDir(skill, organ);
        Util.write(dir.resolve(slug + ".md"), card);
        Util.write(dir.resolve(slug + ".source.md"), "Source: " + f.citation() + "\n\n" + excerpt);
        Util.write(dir.resolve(slug + ".json"), GSON.toJson(info));
        return info;
    }

    private static String verbatimBody(Ingest.Fetched f, String excerpt) {
        var sb = new StringBuilder();
        if (!f.infobox().isEmpty()) {
            sb.append("## At a glance\n\n");
            for (var e : f.infobox().entrySet()) {
                String label = INFOBOX_LABEL.get(e.getKey());
                if (label != null)
                    sb.append("- **").append(label).append(":** ").append(e.getValue()).append('\n');
            }
            sb.append('\n');
        }
        // Keep the page's own headings, one level below the card title
        String text = excerpt.replaceAll("(?m)^# ", "## ");
        if (!text.contains("\n## ") && !text.startsWith("## "))
            sb.append("## Source text\n\n");
        sb.append(text.strip()).append('\n');
        return sb.toString();
    }

    private static String cleanReply(String reply) {
        String t = reply.replaceAll("(?m)^```[a-zA-Z]*\\s*$", "").strip();
        if (t.startsWith("NOT_COVERED"))
            return t;
        int i = t.indexOf("## ");
        if (i > 0)
            t = t.substring(i);
        // The header (source, licence, review) is written by the extension, never by the model
        t = t.replaceAll("(?m)^> \\*\\*(Source|Licence|Review):\\*\\*.*\\n?", "");
        return t.strip();
    }

    // ---------------------------------------------------------------- checks

    /**
     * How much of the card can be found in the source: the share of bullets whose significant words (stems) appear
     * in the source text. Cheap, language-agnostic, and good at catching invented content.
     */
    static Grounding grounding(String body, String source) {
        Set<String> stems = new HashSet<>();
        for (String w : Util.fold(source).split("[^\\p{L}\\p{N}]+"))
            if (w.length() >= 3)
                stems.add(w.substring(0, Math.min(6, w.length())));
        int total = 0, ok = 0;
        var bad = new ArrayList<String>();
        for (String line : body.split("\n")) {
            String t = line.strip();
            if (!t.startsWith("- ") && !t.matches("^\\d+[.)] .*"))
                continue;
            String content = t.replaceAll("\\(p\\. ?[\\d–-]+\\)", "").replaceAll("\\*\\*[^*]+:\\*\\*", "");
            var words = new ArrayList<String>();
            for (String w : Util.fold(content).split("[^\\p{L}\\p{N}]+")) {
                boolean marker = w.matches(".*\\d.*") && w.length() >= 2;
                if ((w.length() >= 4 || marker) && !STOP.contains(w))
                    words.add(w.substring(0, Math.min(6, w.length())));
            }
            if (words.isEmpty())
                continue;
            total++;
            long found = words.stream().filter(stems::contains).count();
            if (found >= Math.ceil(words.size() * 0.6))
                ok++;
            else
                bad.add(Util.cut(t, 160));
        }
        return new Grounding(total == 0 ? 1 : (double) ok / total, bad);
    }

    // ---------------------------------------------------------------- staging

    static Path stagingDir(Path skill, String organ) {
        return skill.resolve("staging").resolve(organ);
    }

    /** All drafts, all organs: "organ/slug". */
    static List<String> drafts(Path skill) {
        var out = new ArrayList<String>();
        Path st = skill.resolve("staging");
        if (!Files.isDirectory(st))
            return out;
        try (Stream<Path> organs = Files.list(st)) {
            for (Path o : organs.sorted().toList()) {
                if (!Files.isDirectory(o))
                    continue;
                try (Stream<Path> files = Files.list(o)) {
                    files.map(p -> p.getFileName().toString())
                            .filter(n -> n.endsWith(".md") && !n.endsWith(".source.md"))
                            .sorted().forEach(n -> out.add(o.getFileName() + "/" + n.substring(0, n.length() - 3)));
                }
            }
        } catch (IOException ignored) {
        }
        return out;
    }

    static DraftInfo info(Path skill, String organ, String slug) {
        Path p = stagingDir(skill, organ).resolve(slug + ".json");
        try {
            return GSON.fromJson(Util.read(p), DraftInfo.class);
        } catch (Exception e) {
            var d = new DraftInfo();
            d.organ = organ;
            d.slug = slug;
            d.entity = slug;
            return d;
        }
    }

    /** Where an approved card goes. */
    static Path destination(Path skill, String organ, String slug, boolean localOnly) {
        Path dir = skill.resolve("references").resolve(organ);
        return (localOnly ? dir.resolve("local") : dir).resolve(slug + ".md");
    }

    /** Moves the draft (and its staged images) into references/ and examples/, marked as reviewed. */
    static Path approve(Path skill, String organ, String slug) throws IOException {
        Path dir = stagingDir(skill, organ);
        var info = info(skill, organ, slug);
        String card = Util.read(dir.resolve(slug + ".md"));
        card = card.replaceFirst("(?m)^> \\*\\*Review:\\*\\* DRAFT.*$",
                Matcher.quoteReplacement("> **Review:** reviewed " + Util.today() + "."));
        Path dest = destination(skill, organ, slug, info.localOnly);
        Util.write(dest, card);
        Path imgs = dir.resolve("images");
        if (Files.isDirectory(imgs)) {
            Path exDir = skill.resolve("examples").resolve(organ);
            if (info.localOnly)
                exDir = exDir.resolve("local");
            Files.createDirectories(exDir);
            try (Stream<Path> s = Files.list(imgs)) {
                for (Path p : s.toList())
                    if (p.getFileName().toString().startsWith(slug + "--"))
                        Files.move(p, exDir.resolve(p.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        discard(skill, organ, slug);
        return dest;
    }

    /** Deletes a draft, its source excerpt, its checks and its staged images. */
    static void discard(Path skill, String organ, String slug) throws IOException {
        Path dir = stagingDir(skill, organ);
        for (String ext : List.of(".md", ".source.md", ".json"))
            Files.deleteIfExists(dir.resolve(slug + ext));
        Path imgs = dir.resolve("images");
        if (Files.isDirectory(imgs))
            try (Stream<Path> s = Files.list(imgs)) {
                for (Path p : s.toList())
                    if (p.getFileName().toString().startsWith(slug + "--"))
                        Files.deleteIfExists(p);
            }
        deleteIfEmpty(imgs);
        deleteIfEmpty(dir);
        deleteIfEmpty(skill.resolve("staging"));
    }

    private static void deleteIfEmpty(Path dir) throws IOException {
        if (!Files.isDirectory(dir))
            return;
        try (Stream<Path> s = Files.list(dir)) {
            if (s.findAny().isEmpty())
                Files.delete(dir);
        }
    }
}
