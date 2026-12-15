package qupath.ext.skillbuilder;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipInputStream;

/**
 * Turns a source (web page, MediaWiki page, PDF, DOCX, text) into plain Markdown-like text.
 * Respects robots.txt and a polite delay between requests to the same site.
 */
final class Ingest {

    /** What a source turned into. {@code infobox} and {@code images} are only filled for wiki pages. */
    record Fetched(String title, String text, String citation, Map<String, String> infobox, List<String> images,
                   String pageUrl) {
    }

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(15)).build();
    private static final Map<String, Robots> ROBOTS = new ConcurrentHashMap<>();
    private static final Map<String, Long> LAST_REQUEST = new ConcurrentHashMap<>();
    private static final Pattern DROP_HEADINGS = Pattern.compile(
            "references|see also|external links|further reading|bibliography|navigation|sign out|gallery|images",
            Pattern.CASE_INSENSITIVE);

    private Ingest() {
    }

    static Fetched fetch(Sources.Source s, Consumer<String> log) throws IOException, InterruptedException {
        return switch (s.type) {
            case Sources.WIKI -> fetchWiki(s.location, log);
            case Sources.FILE -> readFile(Path.of(s.location), log);
            default -> fetchWeb(s.location, log);
        };
    }

    // ---------------------------------------------------------------- web

    static Fetched fetchWeb(String url, Consumer<String> log) throws IOException, InterruptedException {
        var res = get(url, log);
        String type = res.headers().firstValue("content-type").orElse("").toLowerCase(Locale.ROOT);
        byte[] body = res.body();
        String retrieved = Util.today();
        if (type.contains("pdf") || url.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            var f = pdf(body, log);
            return new Fetched(f.title.isBlank() ? lastSegment(url) : f.title, f.text,
                    citation(f.title.isBlank() ? lastSegment(url) : f.title, url, null, retrieved), Map.of(), List.of(), url);
        }
        Document doc = Jsoup.parse(new String(body, charset(type)), url);
        String title = doc.title().isBlank() ? lastSegment(url) : doc.title().trim();
        Element main = mainContent(doc);
        String text = toMarkdown(main);
        return new Fetched(title, text, citation(title, url, null, retrieved), Map.of(), List.of(), url);
    }

    private static Element mainContent(Document doc) {
        doc.select("script, style, noscript, nav, header, footer, aside, form, iframe, svg, button, "
                + ".navbox, .toc, #toc, .mw-editsection, .reference, .references, .sidebar, .advert, .cookie, "
                + "[role=navigation], [aria-hidden=true]").remove();
        for (String sel : List.of("#mw-content-text", "article", "main", "[role=main]", "#content", ".content"))
            if (!doc.select(sel).isEmpty())
                return doc.selectFirst(sel);
        return doc.body();
    }

    // ---------------------------------------------------------------- MediaWiki

    /**
     * A MediaWiki page (Libre Pathology, Wikipedia...), through the wiki's API: text, revision, infobox and the
     * names of the image files the page uses.
     */
    static Fetched fetchWiki(String pageUrl, Consumer<String> log) throws IOException, InterruptedException {
        URI u = URI.create(pageUrl);
        String path = u.getRawPath() == null ? "" : u.getRawPath();
        String title;
        if (path.contains("/wiki/"))
            title = URLDecoder.decode(path.substring(path.indexOf("/wiki/") + 6), StandardCharsets.UTF_8);
        else if (u.getRawQuery() != null && u.getRawQuery().contains("title="))
            title = URLDecoder.decode(u.getRawQuery().replaceAll(".*title=([^&]*).*", "$1"), StandardCharsets.UTF_8);
        else
            throw new IOException("Not a wiki page address (expected .../wiki/<Title>): " + pageUrl);
        title = title.replace('_', ' ');
        String api;
        try {
            api = apiBase(u, log);
        } catch (IOException e) {
            // No API, or robots.txt keeps programs off it (as on Wikipedia): read the normal page instead
            log.accept("  " + e.getMessage() + " - reading the page itself");
            return fetchWikiHtml(pageUrl, log);
        }
        String q = api + "?action=parse&format=json&formatversion=2&redirects=1&prop=text%7Crevid%7Cimages%7Cdisplaytitle&page="
                + URLEncoder.encode(title, StandardCharsets.UTF_8);
        JsonObject json = JsonParser.parseString(new String(get(q, log).body(), StandardCharsets.UTF_8)).getAsJsonObject();
        if (json.has("error"))
            throw new IOException("Wiki says: " + json.getAsJsonObject("error").get("info").getAsString());
        JsonObject p = json.getAsJsonObject("parse");
        String realTitle = p.get("title").getAsString();
        long revid = p.has("revid") ? p.get("revid").getAsLong() : 0;
        String revDate = "";
        try {
            String q2 = api + "?action=query&format=json&formatversion=2&prop=revisions&rvprop=ids%7Ctimestamp&titles="
                    + URLEncoder.encode(realTitle, StandardCharsets.UTF_8);
            JsonObject j2 = JsonParser.parseString(new String(get(q2, log).body(), StandardCharsets.UTF_8)).getAsJsonObject();
            revDate = j2.getAsJsonObject("query").getAsJsonArray("pages").get(0).getAsJsonObject()
                    .getAsJsonArray("revisions").get(0).getAsJsonObject().get("timestamp").getAsString().substring(0, 10);
        } catch (Exception ignored) {
        }
        List<String> images = new ArrayList<>();
        if (p.has("images"))
            for (JsonElement e : p.getAsJsonArray("images"))
                images.add(e.getAsString().replace('_', ' '));
        Document doc = Jsoup.parseBodyFragment(p.get("text").getAsString(), u.getScheme() + "://" + u.getHost());
        Map<String, String> infobox = infobox(doc);
        String text = cleanWiki(doc.body());
        String site = siteName(u.getHost());
        String url = u.getScheme() + "://" + u.getHost() + "/wiki/"
                + URLEncoder.encode(realTitle.replace(' ', '_'), StandardCharsets.UTF_8).replace("%2F", "/");
        String cit = site + ", \"" + realTitle + "\", " + url + " ("
                + (revid > 0 ? "revision " + revid + (revDate.isEmpty() ? "" : ", " + revDate) + "; " : "")
                + "retrieved " + Util.today() + ").";
        return new Fetched(realTitle, text, cit, infobox, images, url);
    }

    /** A wiki page read as HTML (when the API is off limits): text, infobox, image names and revision id. */
    static Fetched fetchWikiHtml(String pageUrl, Consumer<String> log) throws IOException, InterruptedException {
        var res = get(pageUrl, log);
        String html = new String(res.body(), StandardCharsets.UTF_8);
        Document doc = Jsoup.parse(html, pageUrl);
        URI u = URI.create(pageUrl);
        String title = doc.selectFirst("#firstHeading") != null ? doc.selectFirst("#firstHeading").text().strip() : doc.title();
        Matcher rev = Pattern.compile("\"wgRevisionId\":(\\d+)").matcher(html);
        String revision = rev.find() ? "revision " + rev.group(1) : null;
        var images = new ArrayList<String>();
        for (Element a : doc.select("a.mw-file-description[href], a.image[href]")) {
            String href = URLDecoder.decode(a.attr("href"), StandardCharsets.UTF_8);
            int i = href.indexOf(':', href.indexOf("/wiki/"));
            if (href.contains("/wiki/") && i > 0)
                images.add(href.substring(i + 1).replace('_', ' '));
        }
        Element content = doc.selectFirst("#mw-content-text .mw-parser-output");
        if (content == null)
            content = mainContent(doc);
        Map<String, String> infobox = infobox(content);
        String text = cleanWiki(content);
        return new Fetched(title, text, citation(title, pageUrl, revision, Util.today()), infobox, images, pageUrl);
    }

    private static Map<String, String> infobox(Element doc) {
        Map<String, String> infobox = new LinkedHashMap<>();
        Element box = doc.selectFirst("table.infobox");
        if (box != null) {
            for (Element tr : box.select("tr")) {
                Element th = tr.selectFirst("th, td.infobox-label");
                Element td = tr.select("td").last();
                if (th == null || td == null || th == td || tr.select("th[colspan]").size() > 0)
                    continue;
                String k = th.text().trim(), v = td.text().trim();
                if (!k.isEmpty() && !v.isEmpty())
                    infobox.put(k, v);
            }
            box.remove();
        }
        return infobox;
    }

    private static String cleanWiki(Element root) {
        root.select(".mw-editsection, .reference, .references, .navbox, .toc, #toc, .thumb, figure, .gallery, "
                + "table.wikitable.mbox, .mbox-small, .noprint, .hatnote, .shortdescription, style, table.infobox").remove();
        return toMarkdown(root);
    }

    private static String apiBase(URI u, Consumer<String> log) throws IOException, InterruptedException {
        String root = u.getScheme() + "://" + u.getHost();
        for (String cand : List.of(root + "/w/api.php", root + "/api.php", root + "/wiki/api.php")) {
            try {
                var r = get(cand + "?action=query&meta=siteinfo&format=json", log);
                if (r.statusCode() == 200 && new String(r.body(), StandardCharsets.UTF_8).contains("\"query\""))
                    return cand;
            } catch (IOException ignored) {
            }
        }
        throw new IOException("Couldn't find the wiki's API at " + root + " (tried /w/api.php and /api.php)");
    }

    static String siteName(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        if (h.contains("librepathology"))
            return "Libre Pathology";
        if (h.endsWith("wikipedia.org"))
            return "Wikipedia";
        if (h.contains("commons.wikimedia"))
            return "Wikimedia Commons";
        return host.replaceFirst("^www\\.", "");
    }

    /** Default licence for well-known open wikis, else empty (the user must say). */
    static String defaultLicence(String url) {
        String h = url.toLowerCase(Locale.ROOT);
        if (h.contains("librepathology.org"))
            return "CC BY-NC-SA 4.0 (https://creativecommons.org/licenses/by-nc-sa/4.0/)";
        if (h.contains("wikipedia.org"))
            return "CC BY-SA 4.0 (https://creativecommons.org/licenses/by-sa/4.0/)";
        return "";
    }

    // ---------------------------------------------------------------- files

    static Fetched readFile(Path f, Consumer<String> log) throws IOException {
        if (!Files.isRegularFile(f))
            throw new IOException("File not found: " + f);
        String name = f.getFileName().toString();
        String lower = name.toLowerCase(Locale.ROOT);
        String title;
        String text;
        if (lower.endsWith(".pdf")) {
            var p = pdf(Files.readAllBytes(f), log);
            title = p.title.isBlank() ? stripExt(name) : p.title;
            text = p.text;
        } else if (lower.endsWith(".docx")) {
            text = docx(Files.readAllBytes(f));
            title = stripExt(name);
        } else if (lower.endsWith(".html") || lower.endsWith(".htm")) {
            Document doc = Jsoup.parse(Files.readString(f));
            title = doc.title().isBlank() ? stripExt(name) : doc.title();
            text = toMarkdown(mainContent(doc));
        } else if (lower.endsWith(".doc") || lower.endsWith(".pages") || lower.endsWith(".odt")) {
            throw new IOException("Save " + name + " as PDF or DOCX first.");
        } else {
            text = Files.readString(f);
            title = stripExt(name);
        }
        String cit = "\"" + title + "\", " + name + " (local document; read " + Util.today() + ").";
        return new Fetched(title, text, cit, Map.of(), List.of(), "");
    }

    private record Pdf(String title, String text) {
    }

    /** PDF text with a [p. N] marker at the start of each page, so cards can cite pages. */
    private static Pdf pdf(byte[] data, Consumer<String> log) throws IOException {
        long t0 = System.nanoTime();
        long lastNote = t0;
        log.accept(String.format("  reading PDF (%.1f MB)...", data.length / 1_048_576.0));
        try (var doc = Loader.loadPDF(data)) {
            var stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            var sb = new StringBuilder();
            int n = doc.getNumberOfPages();
            log.accept("  " + n + " page(s), extracting text...");
            for (int i = 1; i <= n; i++) {
                stripper.setStartPage(i);
                stripper.setEndPage(i);
                String t = stripper.getText(doc).strip();
                if (!t.isEmpty())
                    sb.append("[p. ").append(i).append("]\n").append(fixPdfText(t)).append("\n\n");
                // slow or very long PDFs: say where we are, at most every 10 s
                long now = System.nanoTime();
                if (i < n && now - lastNote > 10_000_000_000L) {
                    log.accept("  ...page " + i + "/" + n + " (" + Llm.elapsed(now - t0) + ")");
                    lastNote = now;
                }
            }
            log.accept("  text extracted from " + n + " page(s) in " + Llm.elapsed(System.nanoTime() - t0));
            String title = doc.getDocumentInformation() == null ? null : doc.getDocumentInformation().getTitle();
            String text = sb.toString();
            if (text.replaceAll("\\[p\\. \\d+]|\\s", "").length() < 100 * Math.max(1, Math.min(n, 3)))
                log.accept("  this PDF has almost no text layer - it is probably scanned. Run OCR on it first"
                        + " (e.g. 'ocrmypdf in.pdf out.pdf', or export as searchable PDF) and add it again.");
            return new Pdf(title == null ? "" : title.trim(), text);
        }
    }

    /** Joins hyphenated line breaks and lines that are clearly the same paragraph. */
    private static String fixPdfText(String t) {
        t = t.replaceAll("(\\p{L})-\\n(\\p{Ll})", "$1$2");
        t = t.replaceAll("([^.:;!?\\n])\\n(\\p{Ll})", "$1 $2");
        return t;
    }

    /** Text from a .docx (paragraphs, headings and list items), without any extra library. */
    static String docx(byte[] data) throws IOException {
        String xml = null;
        try (var zin = new ZipInputStream(new ByteArrayInputStream(data))) {
            for (var e = zin.getNextEntry(); e != null; e = zin.getNextEntry())
                if (e.getName().equals("word/document.xml")) {
                    xml = new String(zin.readAllBytes(), StandardCharsets.UTF_8);
                    break;
                }
        }
        if (xml == null)
            throw new IOException("Not a valid .docx file");
        var sb = new StringBuilder();
        Matcher para = Pattern.compile("<w:p[ >].*?</w:p>", Pattern.DOTALL).matcher(xml);
        Pattern run = Pattern.compile("<w:t(?: [^>]*)?>([^<]*)</w:t>|<w:tab/>|<w:br/>");
        Pattern style = Pattern.compile("<w:pStyle w:val=\"([^\"]+)\"");
        while (para.find()) {
            String p = para.group();
            var line = new StringBuilder();
            Matcher r = run.matcher(p);
            while (r.find())
                line.append(r.group(1) != null ? r.group(1) : (r.group().startsWith("<w:tab") ? "\t" : "\n"));
            String text = org.jsoup.parser.Parser.unescapeEntities(line.toString(), false).strip();
            if (text.isEmpty())
                continue;
            Matcher st = style.matcher(p);
            String s = st.find() ? st.group(1).toLowerCase(Locale.ROOT) : "";
            if (s.matches("(heading|titolo|title)\\s*1?"))
                sb.append("\n# ").append(text).append("\n\n");
            else if (s.matches("(heading|titolo)\\s*([2-6])"))
                sb.append("\n").append("#".repeat(Math.min(4, Integer.parseInt(s.replaceAll("\\D", "")))))
                        .append(" ").append(text).append("\n\n");
            else if (p.contains("<w:numPr>") || s.contains("list"))
                sb.append("- ").append(text).append("\n");
            else
                sb.append(text).append("\n\n");
        }
        return sb.toString().replaceAll("\n{3,}", "\n\n").strip() + "\n";
    }

    // ---------------------------------------------------------------- HTML -> Markdown

    /** Headings, paragraphs, lists and tables; links and formatting become plain text. */
    static String toMarkdown(Element root) {
        var sb = new StringBuilder();
        walk(root, sb, 0);
        String t = sb.toString().replace(' ', ' ').replaceAll("[ \\t]+\\n", "\n").replaceAll("\n{3,}", "\n\n");
        return dropSections(t).strip() + "\n";
    }

    private static void walk(Element el, StringBuilder sb, int depth) {
        for (Node n : el.childNodes()) {
            if (n instanceof TextNode tn) {
                String s = tn.text();
                if (!s.isBlank())
                    sb.append(s.replaceAll("\\s+", " "));
                continue;
            }
            if (!(n instanceof Element e))
                continue;
            String tag = e.tagName();
            switch (tag) {
                case "h1", "h2", "h3", "h4", "h5", "h6" -> {
                    String h = e.text().trim();
                    if (!h.isEmpty())
                        sb.append("\n\n").append("#".repeat(Math.min(4, tag.charAt(1) - '0' + 1))).append(' ')
                                .append(h).append("\n\n");
                }
                case "p", "div", "section", "article", "blockquote", "dd", "dt", "figcaption", "center" -> {
                    sb.append("\n\n");
                    walk(e, sb, depth);
                    sb.append("\n\n");
                }
                case "br" -> sb.append('\n');
                case "ul", "ol" -> {
                    sb.append('\n');
                    int i = 1;
                    for (Element li : e.children()) {
                        if (!li.tagName().equals("li"))
                            continue;
                        sb.append('\n').append("  ".repeat(depth)).append(tag.equals("ol") ? (i++) + ". " : "- ");
                        var inner = new StringBuilder();
                        walk(li, inner, depth + 1);
                        sb.append(inner.toString().strip().replaceAll("\n{2,}", "\n"));
                    }
                    sb.append("\n\n");
                }
                case "table" -> {
                    sb.append("\n\n");
                    for (Element tr : e.select("tr")) {
                        var cells = tr.select("> th, > td");
                        if (cells.isEmpty())
                            continue;
                        var row = new ArrayList<String>();
                        for (Element c : cells)
                            row.add(c.text().trim().replace("|", "/"));
                        sb.append("| ").append(String.join(" | ", row)).append(" |\n");
                    }
                    sb.append('\n');
                }
                case "pre" -> sb.append("\n\n").append(e.wholeText().strip()).append("\n\n");
                case "img", "script", "style", "sup" -> {
                }
                default -> walk(e, sb, depth);
            }
        }
    }

    /** Drops "References", "See also", "External links"... and everything under them, up to the next heading of the same level. */
    private static String dropSections(String md) {
        var out = new StringBuilder();
        int dropLevel = 0;
        for (String line : md.split("\n", -1)) {
            Matcher m = Pattern.compile("^(#{1,6}) (.*)$").matcher(line);
            if (m.matches()) {
                int lvl = m.group(1).length();
                if (dropLevel > 0 && lvl <= dropLevel)
                    dropLevel = 0;
                if (dropLevel == 0 && DROP_HEADINGS.matcher(m.group(2).trim()).matches()) {
                    dropLevel = lvl;
                    continue;
                }
            }
            if (dropLevel == 0)
                out.append(line).append('\n');
        }
        return out.toString();
    }

    // ---------------------------------------------------------------- HTTP

    static HttpResponse<byte[]> get(String url, Consumer<String> log) throws IOException, InterruptedException {
        URI u = URI.create(url);
        String host = u.getScheme() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
        Robots robots = ROBOTS.computeIfAbsent(host, Ingest::loadRobots);
        String pathAndQuery = (u.getRawPath() == null || u.getRawPath().isEmpty() ? "/" : u.getRawPath())
                + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery());
        if (!robots.allows(pathAndQuery))
            throw new IOException("The site's robots.txt asks automated clients not to fetch " + url);
        long wait = Math.max(1000, robots.delayMs);
        synchronized (LAST_REQUEST) {
            long last = LAST_REQUEST.getOrDefault(host, 0L);
            long sleep = last + wait - System.currentTimeMillis();
            if (sleep > 0)
                Thread.sleep(sleep);
            LAST_REQUEST.put(host, System.currentTimeMillis());
        }
        var req = HttpRequest.newBuilder(u).header("User-Agent", Util.UA).timeout(Duration.ofSeconds(60)).GET().build();
        IOException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                var res = HTTP.send(req, HttpResponse.BodyHandlers.ofByteArray());
                if (res.statusCode() == 429 || res.statusCode() >= 500) {
                    last = new IOException("HTTP " + res.statusCode() + " from " + url);
                    Thread.sleep(3000L * (attempt + 1));
                    continue;
                }
                if (res.statusCode() >= 400)
                    throw new IOException("HTTP " + res.statusCode() + " from " + url);
                return res;
            } catch (java.net.ConnectException | java.net.http.HttpTimeoutException e) {
                last = new IOException("Can't reach " + u.getHost() + ": " + e.getMessage(), e);
                Thread.sleep(2000);
            }
        }
        throw last;
    }

    private record Robots(List<String> disallow, List<String> allow, long delayMs) {
        boolean allows(String path) {
            String best = null;
            boolean ok = true;
            for (String a : allow)
                if (!a.isEmpty() && path.startsWith(a) && (best == null || a.length() > best.length())) {
                    best = a;
                    ok = true;
                }
            for (String d : disallow)
                if (!d.isEmpty() && path.startsWith(d) && (best == null || d.length() > best.length())) {
                    best = d;
                    ok = false;
                }
            return ok;
        }
    }

    private static Robots loadRobots(String host) {
        var dis = new ArrayList<String>();
        var allow = new ArrayList<String>();
        long delay = 0;
        try {
            var req = HttpRequest.newBuilder(URI.create(host + "/robots.txt")).header("User-Agent", Util.UA)
                    .timeout(Duration.ofSeconds(15)).GET().build();
            var res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200)
                return new Robots(dis, allow, 0);
            boolean applies = false, sawRules = false;
            for (String raw : res.body().split("\n")) {
                String line = raw.replaceAll("#.*", "").trim();
                int c = line.indexOf(':');
                if (c < 0)
                    continue;
                String k = line.substring(0, c).trim().toLowerCase(Locale.ROOT), v = line.substring(c + 1).trim();
                if (k.equals("user-agent")) {
                    if (sawRules) {
                        applies = false;
                        sawRules = false;
                    }
                    String agent = v.toLowerCase(Locale.ROOT);
                    applies |= agent.equals("*") || agent.startsWith("qupath-skill-builder");
                } else {
                    sawRules = true;
                    if (!applies)
                        continue;
                    if (k.equals("disallow"))
                        dis.add(v.replace("*", ""));
                    else if (k.equals("allow"))
                        allow.add(v.replace("*", ""));
                    else if (k.equals("crawl-delay"))
                        try {
                            delay = Math.max(delay, (long) (Double.parseDouble(v) * 1000));
                        } catch (NumberFormatException ignored) {
                        }
                }
            }
        } catch (Exception ignored) {
        }
        return new Robots(dis, allow, Math.min(delay, 30_000));
    }

    // ---------------------------------------------------------------- misc

    static String citation(String title, String url, String revision, String retrieved) {
        URI u = URI.create(url);
        return siteName(u.getHost()) + ", \"" + title + "\", " + url + " (" + (revision == null ? "" : revision + "; ")
                + "retrieved " + retrieved + ").";
    }

    private static java.nio.charset.Charset charset(String contentType) {
        Matcher m = Pattern.compile("charset=([\\w-]+)").matcher(contentType);
        try {
            return m.find() ? java.nio.charset.Charset.forName(m.group(1)) : StandardCharsets.UTF_8;
        } catch (Exception e) {
            return StandardCharsets.UTF_8;
        }
    }

    private static String lastSegment(String url) {
        String p = URI.create(url).getPath();
        if (p == null || p.isBlank() || p.equals("/"))
            return URI.create(url).getHost();
        String s = p.replaceAll("/+$", "");
        return URLDecoder.decode(s.substring(s.lastIndexOf('/') + 1), StandardCharsets.UTF_8);
    }

    private static String stripExt(String name) {
        int i = name.lastIndexOf('.');
        return i > 0 ? name.substring(0, i) : name;
    }
}
