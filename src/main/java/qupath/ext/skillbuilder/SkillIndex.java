package qupath.ext.skillbuilder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Skill folder layout: organs/topics, INDEX files, keywords, new skills and the checks run before sharing.
 * <p>
 * The INDEX files are rebuilt from the cards and images on disk. Hand-written text in them (headers, the Keywords
 * line, intros) is kept; only the generated lists and tables are replaced, and existing entries keep their order.
 */
final class SkillIndex {

    private static final Pattern LIST_LINK = Pattern.compile("^- \\[[^\\]]*]\\(([^)]+)\\)");
    private static final Pattern TABLE_LINK = Pattern.compile("\\[`([^`]+)`]\\(");
    private static final String LOCAL_HEADING = "Local cards (on this computer only, not shared):";
    static final List<String> GITIGNORE = List.of(".build/", "staging/", "references/*/local/", "examples/*/local/");

    private SkillIndex() {
    }

    // ---------------------------------------------------------------- discovery

    /** Skill folders (with a SKILL.md) in the skills folder. */
    static List<String> skills(Path root) {
        var out = new ArrayList<String>();
        if (root == null || !Files.isDirectory(root))
            return out;
        try (Stream<Path> s = Files.list(root)) {
            s.filter(p -> Files.isRegularFile(p.resolve("SKILL.md"))).map(p -> p.getFileName().toString()).sorted()
                    .forEach(out::add);
        } catch (IOException ignored) {
        }
        return out;
    }

    /** Organ/topic folders under references/, in the order the top INDEX lists them, then alphabetical. */
    static List<String> organs(Path skill) {
        var found = new ArrayList<String>();
        Path refs = skill.resolve("references");
        if (Files.isDirectory(refs))
            try (Stream<Path> s = Files.list(refs)) {
                s.filter(Files::isDirectory).map(p -> p.getFileName().toString()).filter(n -> !n.startsWith("."))
                        .sorted().forEach(found::add);
            } catch (IOException ignored) {
            }
        var ordered = new LinkedHashSet<String>();
        Matcher m = Pattern.compile("(?m)^\\| *([^|`]+?) *\\|.*\\]\\(([^/)]+)/INDEX\\.md\\)").matcher(
                Util.readOr(refs.resolve("INDEX.md"), ""));
        while (m.find())
            if (found.contains(m.group(2)))
                ordered.add(m.group(2));
        ordered.addAll(found);
        return new ArrayList<>(ordered);
    }

    /** Card files of an organ, shared ones first ("x.md"), then local ones ("local/x.md"). */
    static List<String> cards(Path skill, String organ) {
        var out = new ArrayList<String>();
        Path dir = skill.resolve("references").resolve(organ);
        for (String sub : List.of("", "local")) {
            Path d = sub.isEmpty() ? dir : dir.resolve(sub);
            if (!Files.isDirectory(d))
                continue;
            try (Stream<Path> s = Files.list(d)) {
                s.map(p -> p.getFileName().toString())
                        .filter(n -> n.endsWith(".md") && !n.equals("INDEX.md") && !n.equalsIgnoreCase("README.md"))
                        .sorted().forEach(n -> out.add(sub.isEmpty() ? n : sub + "/" + n));
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    static String title(Path card) {
        for (String line : Util.readOr(card, "").split("\n"))
            if (line.startsWith("# "))
                return line.substring(2).strip();
        String n = card.getFileName().toString();
        return Util.capitalize(n.substring(0, n.length() - 3));
    }

    static String keywords(Path skill, String organ) {
        Matcher m = Pattern.compile("(?m)^Keywords:\\s*(.*)$").matcher(
                Util.readOr(skill.resolve("references").resolve(organ).resolve("INDEX.md"), ""));
        return m.find() ? m.group(1).strip() : "";
    }

    // ---------------------------------------------------------------- creating

    static Path createSkill(Path root, String name, String description, String keywords) throws IOException {
        String folder = name.startsWith("qupath-") ? Util.slug(name) : "qupath-" + Util.slug(name);
        Path skill = root.resolve(folder);
        if (Files.exists(skill.resolve("SKILL.md")))
            throw new IOException(folder + " already exists");
        String title = Util.capitalize(folder.replaceFirst("^qupath-", ""));
        String text = Distill.resource("skill-template.md").replace("{{name}}", folder)
                .replace("{{description}}", description.isBlank() ? "Use when ... (say when the assistant should read this skill)." : description.strip())
                .replace("{{keywords}}", keywords.strip()).replace("{{title}}", title);
        Util.write(skill.resolve("SKILL.md"), text);
        Util.write(skill.resolve("card-template.md"), Distill.resource("card-template-generic.md"));
        Util.write(skill.resolve("references").resolve("INDEX.md"), "# References index\n\n"
                + "Cards made with QuPath Skill Builder. Each card names its source and licence.\n\n"
                + "| Topic | Cards | Index |\n|---|---|---|\n");
        Files.createDirectories(skill.resolve("examples"));
        ensureGitignore(skill);
        return skill;
    }

    static void createOrgan(Path skill, String organ, String keywords) throws IOException {
        Path dir = skill.resolve("references").resolve(organ);
        Files.createDirectories(dir);
        Files.createDirectories(skill.resolve("examples").resolve(organ));
        Path idx = dir.resolve("INDEX.md");
        if (!Files.exists(idx))
            Util.write(idx, defaultOrganHeader(skill, organ, keywords));
        else if (!keywords.isBlank())
            setKeywords(skill, organ, keywords);
        rebuild(skill);
    }

    private static String defaultOrganHeader(Path skill, String organ, String keywords) {
        String kw = keywords == null || keywords.isBlank() ? organ.replace('-', ' ') : keywords.strip();
        return "# " + Util.capitalize(organ) + " — reference cards\n\n"
                + "One line per card: title, then a one-line summary. Each card names its own source and licence.\n\n"
                + "Keywords: " + kw + "\n\n";
    }

    static void setKeywords(Path skill, String organ, String keywords) throws IOException {
        Path idx = skill.resolve("references").resolve(organ).resolve("INDEX.md");
        String text = Util.readOr(idx, defaultOrganHeader(skill, organ, keywords));
        if (text.matches("(?s).*(?m)^Keywords:.*"))
            text = text.replaceFirst("(?m)^Keywords:.*$", Matcher.quoteReplacement("Keywords: " + keywords.strip()));
        else {
            int i = text.indexOf("\n- [");
            text = i < 0 ? text.stripTrailing() + "\n\nKeywords: " + keywords.strip() + "\n\n"
                    : text.substring(0, i).stripTrailing() + "\n\nKeywords: " + keywords.strip() + "\n" + text.substring(i);
        }
        Util.write(idx, text);
    }

    /** Keeps build files, drafts and local-only material out of git. */
    static void ensureGitignore(Path skill) throws IOException {
        Path gi = skill.resolve(".gitignore");
        String text = Util.readOr(gi, "");
        var sb = new StringBuilder(text);
        boolean header = false;
        for (String line : GITIGNORE)
            if (!text.lines().map(String::strip).toList().contains(line)) {
                if (!header && !text.isBlank() && !text.endsWith("\n"))
                    sb.append('\n');
                if (!header)
                    sb.append("# QuPath Skill Builder: build files, drafts and material kept on this computer\n");
                header = true;
                sb.append(line).append('\n');
            }
        if (header)
            Util.write(gi, sb.toString());
    }

    // ---------------------------------------------------------------- rebuilding

    /** Rebuilds every organ INDEX, the top references INDEX, the examples INDEX and the SKILL.md routing table. */
    static List<String> rebuild(Path skill) throws IOException {
        var changed = new ArrayList<String>();
        for (String organ : organs(skill))
            if (writeIfChanged(skill.resolve("references").resolve(organ).resolve("INDEX.md"), organIndex(skill, organ)))
                changed.add("references/" + organ + "/INDEX.md");
        if (writeIfChanged(skill.resolve("references").resolve("INDEX.md"), topIndex(skill)))
            changed.add("references/INDEX.md");
        if (Files.isDirectory(skill.resolve("examples")) && writeIfChanged(skill.resolve("examples").resolve("INDEX.md"), examplesIndex(skill)))
            changed.add("examples/INDEX.md");
        String skillMd = skillMdTable(skill);
        if (skillMd != null && writeIfChanged(skill.resolve("SKILL.md"), skillMd))
            changed.add("SKILL.md");
        return changed;
    }

    private static boolean writeIfChanged(Path p, String text) throws IOException {
        if (text.equals(Util.readOr(p, null)))
            return false;
        Util.write(p, text);
        return true;
    }

    static String organIndex(Path skill, String organ) {
        Path dir = skill.resolve("references").resolve(organ);
        String old = Util.readOr(dir.resolve("INDEX.md"), "");
        // Header: everything before the first card line (keeps the title, intro and Keywords line)
        String header;
        int first = indexOfLine(old, "- [");
        int local = old.indexOf(LOCAL_HEADING);
        if (old.isBlank())
            header = defaultOrganHeader(skill, organ, "");
        else if (first < 0 && local < 0)
            header = old.stripTrailing() + "\n\n";
        else
            header = old.substring(0, Math.min(first < 0 ? Integer.MAX_VALUE : first, local < 0 ? Integer.MAX_VALUE : local));
        // Remove the placeholder example line left by older "Add an organ" templates
        header = header.replaceAll("(?m)^One line per card: \\[Title]\\(file\\.md\\).*\\n(  DDx: \\.\\.\\..*\\n)?",
                "One line per card: title, then a one-line summary. Each card names its own source and licence.\n");
        if (!header.endsWith("\n\n"))
            header = header.stripTrailing() + "\n\n";

        var order = new ArrayList<String>();
        var oldSummary = new LinkedHashMap<String, String>();
        for (String line : old.split("\n")) {
            Matcher m = LIST_LINK.matcher(line);
            if (m.find() && !order.contains(m.group(1))) {
                order.add(m.group(1));
                int dash = line.indexOf(" \u2014 ");
                if (dash > 0)
                {
                    String sum = line.substring(dash + 3);   // drop only the Markdown line break ("  ")
                    oldSummary.put(m.group(1), sum.endsWith("  ") ? sum.substring(0, sum.length() - 2) : sum);
                }
            }
        }
        var all = cards(skill, organ);
        var shared = new ArrayList<String>();
        for (String f : order)
            if (all.contains(f) && !f.startsWith("local/"))
                shared.add(f);
        for (String f : all)
            if (!f.startsWith("local/") && !shared.contains(f))
                shared.add(f);
        var locals = all.stream().filter(f -> f.startsWith("local/")).toList();

        var sb = new StringBuilder(header);
        for (String f : shared)
            sb.append(cardLine(skill, organ, f, oldSummary.get(f))).append('\n');
        if (!locals.isEmpty()) {
            sb.append('\n').append(LOCAL_HEADING).append("\n\n");
            for (String f : locals)
                sb.append(cardLine(skill, organ, f, oldSummary.get(f))).append('\n');
        }
        return sb.toString();
    }

    private static int indexOfLine(String text, String prefix) {
        if (text.startsWith(prefix))
            return 0;
        int i = text.indexOf("\n" + prefix);
        return i < 0 ? -1 : i + 1;
    }

    /** One INDEX line. Keeps the previous summary text when the new one starts the same way (avoids churn). */
    private static String cardLine(Path skill, String organ, String file, String previousSummary) {
        Path card = skill.resolve("references").resolve(organ).resolve(file);
        String md = Util.readOr(card, "");
        String micro = field(md, "Microscopy");
        if (micro.isEmpty())
            micro = field(md, "Key points");
        if (micro.isEmpty())
            micro = summary(md);
        String ddx = field(md, "Differential (light microscopy)");
        String ihc = field(md, "IHC");
        int imgs = images(skill, organ, file);
        String line = "- [" + title(card) + "](" + file + ")";
        micro = Util.cut(micro, 180);
        if (previousSummary != null && !previousSummary.isEmpty() && !micro.isEmpty()) {
            int n = Math.min(60, Math.min(previousSummary.length(), micro.length()));
            if (previousSummary.regionMatches(0, micro, 0, n))
                micro = previousSummary;
        }
        if (!micro.isEmpty())
            line += " — " + micro;
        var extras = new ArrayList<String>();
        if (!ddx.isEmpty())
            extras.add("DDx: " + Util.cut(ddx, 120));
        if (!ihc.isEmpty())
            extras.add("IHC: " + Util.cut(ihc, 80));
        if (imgs > 0)
            extras.add(imgs + " example image(s)");
        if (md.contains(Distill.DRAFT_MARK))
            extras.add("NOT REVIEWED");
        if (!extras.isEmpty())
            line += "  \n  " + String.join(" · ", extras);
        return line;
    }

    static String field(String md, String key) {
        Matcher m = Pattern.compile("(?m)^- \\*\\*" + Pattern.quote(key) + ":\\*\\* (.*)$").matcher(md);
        return m.find() ? m.group(1).strip() : "";
    }

    /**
     * The intro: text between the card header and the first heading, whitespace collapsed, 140 characters (as the
     * original Libre Pathology builder did); else the first plain paragraph after the header.
     */
    private static String summary(String md) {
        var intro = new StringBuilder();
        boolean inIntro = false;
        for (String line : md.split("\n")) {
            String t = line.strip();
            if (t.startsWith("**Organ:**") || t.startsWith("**Topic:**")) {
                inIntro = true;
                continue;
            }
            if (!inIntro)
                continue;
            if (t.startsWith("#") || t.startsWith("="))
                break;
            if (!t.startsWith(">"))
                intro.append(t).append(' ');
        }
        String s = intro.toString().replaceAll("\\s+", " ").strip();
        if (!s.isEmpty())
            return Util.cut(s, 140);
        boolean pastHeader = false;
        for (String line : md.split("\n")) {
            String t = line.strip();
            if (t.startsWith("**Organ:**") || t.startsWith("**Topic:**")) {
                pastHeader = true;
                continue;
            }
            if (!pastHeader || t.isEmpty() || t.startsWith("#") || t.startsWith("-") || t.startsWith(">")
                    || t.startsWith("|") || t.startsWith("="))
                continue;
            return t;
        }
        return "";
    }

    /** Example images named after the card: examples/<organ>/<card-slug>--*.jpg (shared and local). */
    static int images(Path skill, String organ, String cardFile) {
        String slug = Path.of(cardFile).getFileName().toString().replaceFirst("\\.md$", "");
        int n = 0;
        Path ex = skill.resolve("examples").resolve(organ);
        for (Path d : List.of(ex, ex.resolve("local"))) {
            if (!Files.isDirectory(d))
                continue;
            try (Stream<Path> s = Files.list(d)) {
                n += (int) s.map(p -> p.getFileName().toString())
                        .filter(f -> f.startsWith(slug + "--") && Util.isImage(f)).count();
            } catch (IOException ignored) {
            }
        }
        return n;
    }

    static String topIndex(Path skill) {
        Path p = skill.resolve("references").resolve("INDEX.md");
        String old = Util.readOr(p, "");
        boolean pathology = Distill.isPathology(skill);
        var rows = new ArrayList<String>();
        for (String organ : organs(skill)) {
            var cards = cards(skill, organ);
            long local = cards.stream().filter(c -> c.startsWith("local/")).count();
            String count = (cards.size() - local) + (local > 0 ? " (+" + local + " local)" : "");
            rows.add("| " + organ + " | " + count + " | [`" + organ + "/INDEX.md`](" + organ + "/INDEX.md) |");
        }
        String head = "| " + (pathology ? "Organ" : "Topic") + " | Cards | Index |";
        if (old.isBlank())
            return "# References index\n\nEach card names its source and licence.\n\n" + head + "\n|---|---|---|\n"
                    + String.join("\n", rows) + (rows.isEmpty() ? "" : "\n");
        return replaceTable(old, Pattern.compile("(?m)^\\| *(Organ|Topic) *\\| *Cards *\\| *Index *\\|"), head, rows);
    }

    /** Replaces the body rows of the table whose header matches, keeping everything around it. */
    private static String replaceTable(String text, Pattern header, String newHeader, List<String> rows) {
        Matcher m = header.matcher(text);
        if (!m.find())
            return text.stripTrailing() + "\n\n" + newHeader + "\n|---|---|---|\n" + String.join("\n", rows) + "\n";
        int lineStart = m.start();
        var lines = text.substring(lineStart).split("\n", -1);
        int consumed = 0, i = 0;
        for (; i < lines.length; i++) {
            if (i >= 2 && !lines[i].startsWith("|"))
                break;
            consumed += lines[i].length() + 1;
        }
        String headerLines = lines[0] + "\n" + (lines.length > 1 ? lines[1] : "|---|---|---|") + "\n";
        String rest = text.substring(Math.min(text.length(), lineStart + consumed));
        return text.substring(0, lineStart) + headerLines + String.join("\n", rows) + (rows.isEmpty() ? "" : "\n") + rest;
    }

    static String examplesIndex(Path skill) {
        Path p = skill.resolve("examples").resolve("INDEX.md");
        String old = Util.readOr(p, "");
        // Existing row order, by image path
        var order = new ArrayList<String>();
        Matcher tm = TABLE_LINK.matcher(old);
        while (tm.find())
            order.add(tm.group(1));
        var external = new LinkedHashMap<String, String>();
        var local = new LinkedHashMap<String, String>();
        var all = new ArrayList<String>();
        for (String organ : organs(skill).isEmpty() ? exampleOrgans(skill) : mergedOrgans(skill)) {
            Path dir = skill.resolve("examples").resolve(organ);
            for (String sub : List.of("", "local")) {
                Path d = sub.isEmpty() ? dir : dir.resolve(sub);
                if (!Files.isDirectory(d))
                    continue;
                try (Stream<Path> s = Files.list(d)) {
                    s.map(x -> x.getFileName().toString()).filter(Util::isImage).sorted()
                            .forEach(n -> all.add(organ + "/" + (sub.isEmpty() ? "" : sub + "/") + n));
                } catch (IOException ignored) {
                }
            }
        }
        var sorted = new ArrayList<String>();
        for (String o : order)
            if (all.contains(o))
                sorted.add(o);
        for (String a : all)
            if (!sorted.contains(a))
                sorted.add(a);
        for (String rel : sorted) {
            Path img = skill.resolve("examples").resolve(rel);
            String note = Util.readOr(img.resolveSibling(img.getFileName().toString().replaceFirst("\\.[^.]+$", ".md")), "");
            String organ = rel.substring(0, rel.indexOf('/'));
            String entity = sidecar(note, "Entity (as labelled by source page)");
            if (entity.isEmpty())
                entity = sidecar(note, "Entity");
            String lic = note.isEmpty() ? "no sidecar .md" : licenceShort(note);
            String author = Util.cut(sidecar(note, "Author"), 40);
            String status = sidecar(note, "Status").toLowerCase(Locale.ROOT);
            String link = "[`" + rel + "`](" + rel + ")";
            if (status.startsWith("external"))
                external.put(rel, "| " + organ + " | " + entity + " | " + link + " | " + lic + " | " + author + " |");
            else
                local.put(rel, "| " + organ + " | " + entity + " | " + link + " | " + sidecar(note, "Stain") + " | "
                        + (status.isEmpty() ? "no status" : Util.cut(sidecar(note, "Status"), 60)) + " |");
        }
        String extHead = "| Organ | Entity | Image | Licence | Author |";
        String locHead = "| Organ | Entity | Image | Stain | Status |";
        String text = old.isBlank() ? "# Examples index\n\n## External reference images\n\n"
                + "Open-licensed images; diagnoses are as labelled by their source, not confirmed locally. Treat them as illustrations.\n\n"
                + extHead + "\n|---|---|---|---|---|\n\n## Local confirmed cases\n\n"
                + "Your own cases, exported from QuPath with Skill Builder. These carry more weight than the external images.\n"
                : old;
        text = replaceTable(text, Pattern.compile("(?m)^\\| *Organ *\\| *Entity *\\| *Image *\\| *Licence *\\| *Author *\\|"),
                extHead, new ArrayList<>(external.values()));
        if (!local.isEmpty() || text.contains(locHead)) {
            if (!text.contains("## Local confirmed cases"))
                text = text.stripTrailing() + "\n\n## Local confirmed cases\n";
            if (!text.contains(locHead)) {
                int i = text.indexOf("## Local confirmed cases");
                int end = text.indexOf("\n## ", i + 5);
                String section = end < 0 ? text.substring(i) : text.substring(i, end);
                String rest = end < 0 ? "" : text.substring(end);
                text = text.substring(0, i) + section.stripTrailing() + "\n\n" + locHead + "\n|---|---|---|---|---|\n"
                        + (rest.isEmpty() ? "" : "\n" + rest.stripLeading());
            }
            text = replaceTable(text, Pattern.compile("(?m)^\\| *Organ *\\| *Entity *\\| *Image *\\| *Stain *\\| *Status *\\|"),
                    locHead, new ArrayList<>(local.values()));
        }
        return text.endsWith("\n") ? text : text + "\n";
    }

    private static List<String> mergedOrgans(Path skill) {
        var set = new LinkedHashSet<>(organs(skill));
        set.addAll(exampleOrgans(skill));
        return new ArrayList<>(set);
    }

    private static List<String> exampleOrgans(Path skill) {
        var out = new ArrayList<String>();
        try (Stream<Path> s = Files.list(skill.resolve("examples"))) {
            s.filter(Files::isDirectory).map(p -> p.getFileName().toString()).sorted().forEach(out::add);
        } catch (IOException ignored) {
        }
        return out;
    }

    static String sidecar(String note, String key) {
        Matcher m = Pattern.compile("(?m)^- \\*\\*" + Pattern.quote(key) + ":\\*\\* (.*)$").matcher(note);
        return m.find() ? m.group(1).strip() : "";
    }

    private static String licenceShort(String note) {
        Matcher m = Pattern.compile("\\*\\*Licence:\\*\\* ([^(\\n]*)").matcher(note);
        return m.find() ? m.group(1).strip() : "";
    }

    /** Adds organs missing from SKILL.md's routing table (rows before "Anything else"). Null if there's no such table. */
    static String skillMdTable(Path skill) {
        Path p = skill.resolve("SKILL.md");
        String text = Util.readOr(p, "");
        Matcher head = Pattern.compile("(?m)^( *)\\| *(Organ|Topic) *\\| *Index *\\|").matcher(text);
        if (!head.find())
            return null;
        String indent = head.group(1);
        var lines = new ArrayList<>(List.of(text.split("\n", -1)));
        int start = text.substring(0, head.start()).split("\n", -1).length - 1;
        int end = start + 2;
        while (end < lines.size() && lines.get(end).strip().startsWith("|"))
            end++;
        int insertAt = end;
        for (int i = start + 2; i < end; i++)
            if (lines.get(i).toLowerCase(Locale.ROOT).contains("anything else")) {
                insertAt = i;
                break;
            }
        String table = String.join("\n", lines.subList(start, end));
        var add = new ArrayList<String>();
        for (String organ : organs(skill))
            if (!table.contains("references/" + organ + "/INDEX.md"))
                add.add(indent + "| " + Util.capitalize(organ) + " | `references/" + organ + "/INDEX.md` |");
        if (add.isEmpty())
            return text;
        lines.addAll(insertAt, add);
        return String.join("\n", lines);
    }

    // ---------------------------------------------------------------- checks

    private static final Pattern PHI = Pattern.compile(
            "\\b[A-Z]{6}\\d{2}[A-Z]\\d{2}[A-Z]\\d{3}[A-Z]\\b"                // Italian codice fiscale
                    + "|\\b(MRN|DOB|SSN|codice fiscale|data di nascita|nato il|nata il)\\b"
                    + "|\\b\\d{2}[/.-]\\d{2}[/.-](19|20)\\d{2}\\b",               // dates like 01/02/1960
            Pattern.CASE_INSENSITIVE);

    /** Problems worth fixing before sharing the skill. Each line starts with "ERROR" or "check". */
    static List<String> check(Path skill) {
        var out = new ArrayList<String>();
        if (!Files.isRegularFile(skill.resolve("SKILL.md")))
            out.add("ERROR  SKILL.md is missing");
        else {
            String s = Util.readOr(skill.resolve("SKILL.md"), "");
            if (!s.startsWith("---") || !s.contains("\nname:") || !s.contains("\ndescription:"))
                out.add("ERROR  SKILL.md needs a frontmatter block with name and description");
        }
        for (String organ : organs(skill)) {
            Path dir = skill.resolve("references").resolve(organ);
            String idx = Util.readOr(dir.resolve("INDEX.md"), "");
            if (idx.isEmpty())
                out.add("ERROR  references/" + organ + "/INDEX.md is missing (press Rebuild indexes)");
            String kw = keywords(skill, organ);
            if (kw.isEmpty())
                out.add("check  references/" + organ + ": no Keywords line, so local models can't pick this "
                        + (Distill.isPathology(skill) ? "organ" : "topic") + " from the request");
            else
                for (String k : kw.split(","))
                    if (!k.isBlank() && k.strip().length() < 3)
                        out.add("check  references/" + organ + ": keyword '" + k.strip() + "' is very short and may match unrelated words");
            var cards = cards(skill, organ);
            if (cards.isEmpty())
                out.add("check  references/" + organ + ": no cards yet");
            for (String c : cards) {
                String md = Util.readOr(dir.resolve(c), "");
                String where = "references/" + organ + "/" + c;
                if (!md.contains("**Source:**"))
                    out.add("ERROR  " + where + ": no Source line");
                if (!md.contains("**Licence:**"))
                    out.add("ERROR  " + where + ": no Licence line");
                else if (md.contains("licence not stated"))
                    out.add("check  " + where + ": licence not stated");
                if (md.contains(Distill.DRAFT_MARK))
                    out.add("check  " + where + ": still marked DRAFT");
                if (!c.startsWith("local/") && !idx.contains("(" + c + ")"))
                    out.add("check  " + where + ": not listed in the INDEX (press Rebuild indexes)");
                if (!c.startsWith("local/") && md.matches("(?s).*Licence:\\*\\* (Copyright|Copyrighted|All rights reserved).*"))
                    out.add("ERROR  " + where + ": copyrighted source in a shared card - move it to local/");
            }
            Matcher m = LIST_LINK.matcher("");
            for (String line : idx.split("\n")) {
                m.reset(line);
                if (m.find() && !m.group(1).startsWith("http") && !Files.exists(dir.resolve(m.group(1))))
                    out.add("ERROR  references/" + organ + "/INDEX.md links to a missing file: " + m.group(1));
            }
        }
        Path ex = skill.resolve("examples");
        if (Files.isDirectory(ex))
            try (Stream<Path> s = Files.walk(ex)) {
                for (Path img : s.filter(p -> Util.isImage(p.getFileName().toString())).toList()) {
                    String rel = "examples/" + ex.relativize(img).toString().replace('\\', '/');
                    Path note = img.resolveSibling(img.getFileName().toString().replaceFirst("\\.[^.]+$", ".md"));
                    if (!Files.isRegularFile(note)) {
                        out.add("ERROR  " + rel + ": no sidecar .md (source, licence, diagnosis)");
                        continue;
                    }
                    String n = Util.readOr(note, "");
                    if (!n.contains("**Licence:**"))
                        out.add("ERROR  " + rel + ": sidecar has no Licence line");
                    if (PHI.matcher(n).find())
                        out.add("ERROR  " + rel + ": sidecar may contain patient identifiers (dates, IDs) - check it");
                    try {
                        var dim = imageSize(img);
                        if (dim != null && Math.max(dim[0], dim[1]) > 2048)
                            out.add("check  " + rel + ": " + dim[0] + "x" + dim[1] + " px - large images cost a lot of context; 1024-1600 px is enough");
                    } catch (IOException ignored) {
                    }
                    if (Files.size(img) > 3_000_000)
                        out.add("check  " + rel + ": " + Files.size(img) / 1_000_000 + " MB");
                }
            } catch (IOException ignored) {
            }
        Path gi = skill.resolve(".gitignore");
        String g = Util.readOr(gi, "");
        for (String line : GITIGNORE)
            if (!g.contains(line))
                out.add("check  .gitignore doesn't exclude " + line + " (Rebuild indexes adds it)");
        return out;
    }

    private static int[] imageSize(Path img) throws IOException {
        try (var in = javax.imageio.ImageIO.createImageInputStream(img.toFile())) {
            if (in == null)
                return null;
            var readers = javax.imageio.ImageIO.getImageReaders(in);
            if (!readers.hasNext())
                return null;
            var r = readers.next();
            try {
                r.setInput(in);
                return new int[]{r.getWidth(0), r.getHeight(0)};
            } finally {
                r.dispose();
            }
        }
    }

    static Map<String, Integer> counts(Path skill) {
        var m = new LinkedHashMap<String, Integer>();
        for (String o : organs(skill))
            m.put(o, cards(skill, o).size());
        return m;
    }
}
