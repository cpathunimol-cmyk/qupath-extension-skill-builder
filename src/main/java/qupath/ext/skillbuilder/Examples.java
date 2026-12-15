package qupath.ext.skillbuilder;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import qupath.lib.gui.images.servers.RenderedImageServer;
import qupath.lib.gui.viewer.QuPathViewer;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.regions.RegionRequest;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Example images: exported from QuPath, imported from files, or fetched (open licences only) from Wikimedia Commons. */
final class Examples {

    private static final String COMMONS = "https://commons.wikimedia.org";
    private static final Pattern OPEN_LICENCE = Pattern.compile("(CC[ -]?BY|CC0|public domain|^PD)", Pattern.CASE_INSENSITIVE);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    /** What the user says about an example. */
    record Details(String organ, String cardSlug, String entity, String stain, String confirmedBy, String notes,
                   boolean localOnly, int maxSide, String licence, String author, String sourceUrl) {
    }

    private Examples() {
    }

    static Path folder(Path skill, Details d) {
        Path dir = skill.resolve("examples").resolve(d.organ());
        return d.localOnly() ? dir.resolve("local") : dir;
    }

    // ---------------------------------------------------------------- from QuPath

    /**
     * Saves the selected object's bounding box (or the visible part of the image) as a JPEG of at most maxSide
     * pixels, rendered with the viewer's current display settings and without overlays, plus a sidecar .md.
     * The image's name and path are not written anywhere, to keep identifiers out.
     */
    static Path exportFromViewer(QuPathViewer viewer, Path skill, Details d) throws IOException {
        ImageData<BufferedImage> imageData = viewer == null ? null : viewer.getImageData();
        if (imageData == null)
            throw new IOException("Open an image in QuPath first");
        ImageServer<BufferedImage> server = imageData.getServer();
        int x, y, w, h;
        String what;
        var selected = imageData.getHierarchy().getSelectionModel().getSelectedObject();
        if (selected != null && selected.hasROI() && selected.getROI().isArea()) {
            var roi = selected.getROI();
            x = (int) Math.floor(roi.getBoundsX());
            y = (int) Math.floor(roi.getBoundsY());
            w = (int) Math.ceil(roi.getBoundsWidth());
            h = (int) Math.ceil(roi.getBoundsHeight());
            what = "bounding box of the selected " + selected.getClass().getSimpleName().replace("PathObject", "").toLowerCase(Locale.ROOT);
        } else {
            var r = viewer.getDisplayedRegionShape().getBounds();
            x = r.x;
            y = r.y;
            w = r.width;
            h = r.height;
            what = "visible part of the image";
        }
        x = Math.max(0, x);
        y = Math.max(0, y);
        w = Math.min(w, server.getWidth() - x);
        h = Math.min(h, server.getHeight() - y);
        if (w <= 0 || h <= 0)
            throw new IOException("Nothing to export: the region is outside the image");
        double downsample = Math.max(1.0, Math.max(w, h) / (double) d.maxSide());
        var request = RegionRequest.createInstance(server.getPath(), downsample, x, y, w, h,
                viewer.getZPosition(), viewer.getTPosition());
        BufferedImage img;
        try {
            var rendered = new RenderedImageServer.Builder(imageData).display(viewer.getImageDisplay()).build();
            img = rendered.readRegion(request);
        } catch (Exception e) {
            img = server.readRegion(request);
        }
        if (img == null)
            throw new IOException("QuPath returned no pixels for this region");
        img = toRgb(fit(img, d.maxSide()));

        String scale = "";
        var cal = server.getPixelCalibration();
        if (cal.hasPixelSizeMicrons()) {
            double um = cal.getAveragedPixelSizeMicrons() * downsample;
            scale = String.format(Locale.ROOT, "%.2f µm per pixel in this image (about %s objective)", um,
                    objective(um));
        }
        Path out = folder(skill, d).resolve(d.cardSlug() + "--case-" + LocalDateTime.now().format(STAMP) + ".jpg");
        writeJpeg(img, out);
        String region = img.getWidth() + "×" + img.getHeight() + " px, " + what
                + String.format(Locale.ROOT, ", downsample %.1f", downsample);
        writeLocalSidecar(out, d, scale, region);
        return out;
    }

    /** Rough objective equivalent of a pixel size (0.25 um/px ~ 40x). */
    static String objective(double umPerPixel) {
        double mag = 10.0 / umPerPixel;
        for (int m : new int[]{40, 20, 10, 5, 2})
            if (mag >= m * 0.75)
                return m + "×";
        return "1×";
    }

    private static void writeLocalSidecar(Path img, Details d, String scale, String region) throws IOException {
        boolean confirmed = d.confirmedBy() != null && !d.confirmedBy().isBlank();
        var sb = new StringBuilder("# " + img.getFileName() + "\n\n");
        sb.append("- **Entity:** ").append(d.entity()).append('\n');
        sb.append("- **Organ:** ").append(d.organ()).append('\n');
        sb.append("- **Status:** local case; ").append(confirmed ? "diagnosis confirmed by " + d.confirmedBy().strip()
                : "diagnosis not confirmed yet").append(". Keep held-out test cases out of this folder.\n");
        if (d.stain() != null && !d.stain().isBlank())
            sb.append("- **Stain:** ").append(d.stain().strip()).append('\n');
        if (!scale.isEmpty())
            sb.append("- **Scale:** ").append(scale).append('\n');
        if (region != null)
            sb.append("- **Region:** ").append(region).append('\n');
        sb.append("- **Licence:** ").append(d.licence() == null || d.licence().isBlank()
                ? "own material; ask before sharing outside this skill" : d.licence().strip()).append('\n');
        if (d.author() != null && !d.author().isBlank())
            sb.append("- **Author:** ").append(d.author().strip()).append('\n');
        if (d.sourceUrl() != null && !d.sourceUrl().isBlank())
            sb.append("- **Source:** ").append(d.sourceUrl().strip()).append('\n');
        sb.append("- **Added:** ").append(Util.today()).append("\n\n");
        sb.append("## Deciding features\n\n").append(d.notes() == null || d.notes().isBlank()
                ? "(What in this field supports the diagnosis; pitfalls; stain quality.)" : d.notes().strip()).append("\n");
        Util.write(sidecar(img), sb.toString());
    }

    // ---------------------------------------------------------------- from a file

    /** Copies an image file (resized, as JPEG) into examples/ with a sidecar. */
    static Path importFile(Path file, Path skill, Details d, boolean external) throws IOException {
        BufferedImage img = ImageIO.read(file.toFile());
        if (img == null)
            throw new IOException("Can't read " + file.getFileName() + " as an image (use JPEG, PNG or TIFF)");
        img = toRgb(fit(img, d.maxSide()));
        String base = Util.slug(file.getFileName().toString().replaceFirst("\\.[^.]+$", ""));
        Path out = folder(skill, d).resolve(d.cardSlug() + "--" + (base.isEmpty() ? "image" : base) + ".jpg");
        writeJpeg(img, out);
        if (external) {
            var sb = new StringBuilder("# " + file.getFileName() + "\n\n");
            sb.append("- **Entity (as labelled by source page):** ").append(d.entity()).append('\n');
            sb.append("- **Organ:** ").append(d.organ()).append('\n');
            sb.append("- **Status:** external reference image; diagnosis as labelled by the source, not a locally "
                    + "confirmed case. Do not use in the held-out test set.\n");
            sb.append("- **Author:** ").append(blankTo(d.author(), "unknown")).append('\n');
            sb.append("- **Licence:** ").append(blankTo(d.licence(), "not stated")).append('\n');
            sb.append("- **Source:** ").append(blankTo(d.sourceUrl(), "not stated")).append('\n');
            sb.append("- **Retrieved:** ").append(Util.today()).append("\n\n");
            sb.append("## Local notes\n\n").append(blankTo(d.notes(), "(Add your own assessment: key features visible, pitfalls, stain quality.)")).append('\n');
            Util.write(sidecar(out), sb.toString());
        } else {
            writeLocalSidecar(out, d, "", img.getWidth() + "×" + img.getHeight() + " px, imported from a file");
        }
        return out;
    }

    // ---------------------------------------------------------------- from Wikimedia Commons

    /**
     * Downloads up to {@code max} of the page's images that are on Wikimedia Commons under an open licence (CC BY,
     * CC BY-SA, CC0, public domain) into {@code dir}, named {@code <cardSlug>--<file>.jpg}, each with a sidecar.
     * Licence, author and caption come from the public File: description page (robots.txt allows those pages,
     * not the API), and the image from the nearest ready-made thumbnail size.
     */
    static List<Path> fromCommons(List<String> imageNames, String entity, String organ, String cardSlug, String pageUrl,
                                  Path dir, int max, int maxSide, Consumer<String> log) throws IOException, InterruptedException {
        Set<String> words = words(entity);
        var cands = new ArrayList<>(imageNames.stream()
                .filter(n -> n.toLowerCase(Locale.ROOT).matches(".*\\.(jpe?g|png)$")).distinct().toList());
        cands.sort((a, b) -> overlap(words, b) - overlap(words, a));   // stable: keeps page order on ties
        var saved = new ArrayList<Path>();
        int tried = 0;
        for (String name : cands) {
            if (saved.size() >= max || tried >= max * 3)
                break;
            tried++;
            String page = COMMONS + "/wiki/File:" + URLEncoder.encode(name.replace(' ', '_'), StandardCharsets.UTF_8)
                    .replace("%2F", "/");
            Document doc;
            try {
                doc = Jsoup.parse(new String(Ingest.get(page, log).body(), StandardCharsets.UTF_8), page);
            } catch (IOException e) {
                log.accept("  image skipped: " + name + " (" + e.getMessage() + ")");
                continue;
            }
            String lic = text(doc, ".licensetpl_short");
            if (lic.isEmpty() && !doc.select(".licensetpl").text().toLowerCase(Locale.ROOT).contains("public domain"))
                continue;
            if (lic.isEmpty())
                lic = "Public domain";
            if (!OPEN_LICENCE.matcher(lic).find())
                continue;
            String url = pickSize(doc, maxSide);
            if (url == null)
                continue;
            BufferedImage img;
            try {
                img = ImageIO.read(new ByteArrayInputStream(Ingest.get(url, log).body()));
            } catch (IOException e) {
                log.accept("  image skipped: " + name + " (" + e.getMessage() + ")");
                continue;
            }
            if (img == null || Math.max(img.getWidth(), img.getHeight()) < 300)
                continue;
            Path out = dir.resolve(cardSlug + "--" + Util.slug(name.replaceFirst("\\.[^.]+$", "")) + ".jpg");
            writeJpeg(toRgb(fit(img, maxSide)), out);
            var aut = doc.selectFirst("#fileinfotpl_aut");
            String author = aut != null && aut.nextElementSibling() != null ? aut.nextElementSibling().text().strip() : "";
            String desc = text(doc, ".description").replaceFirst("^(English|Italiano|Deutsch|Français|Español):\\s*", "");
            String note = "# " + name + "\n\n"
                    + "- **Entity (as labelled by source page):** " + entity + "\n"
                    + "- **Organ:** " + organ + "\n"
                    + "- **Status:** external reference image; diagnosis as labelled by the source, not a locally "
                    + "confirmed case. Do not use in the held-out test set.\n"
                    + "- **Author:** " + blankTo(author, "unknown") + "\n"
                    + "- **Licence:** " + lic.strip() + " (" + blankTo(text(doc, ".licensetpl_link"), "see file page") + ")\n"
                    + "- **File page:** " + page + "\n"
                    + "- **Used on:** " + pageUrl + "\n"
                    + "- **Retrieved:** " + Util.today() + "\n\n"
                    + "## Source caption\n\n" + blankTo(Util.cut(desc, 600), "(none)") + "\n\n"
                    + "## Local notes\n\n(Add your own assessment: key features visible, pitfalls, stain quality.)\n";
            Util.write(sidecar(out), note);
            saved.add(out);
        }
        return saved;
    }

    private static String text(Document doc, String css) {
        var e = doc.selectFirst(css);
        return e == null ? "" : e.text().strip();
    }

    /** The smallest ready-made thumbnail at least maxSide wide, else the largest one, else the original. */
    private static String pickSize(Document doc, int maxSide) {
        String best = null;
        int bestW = 0;
        String largest = null;
        int largestW = 0;
        for (var a : doc.select(".mw-filepage-other-resolutions a[href]")) {
            var m = java.util.regex.Pattern.compile("([\\d,.]+)\\s*\u00d7\\s*([\\d,.]+)").matcher(a.text());
            if (!m.find())
                continue;
            int w = Integer.parseInt(m.group(1).replaceAll("[,.]", ""));
            int h = Integer.parseInt(m.group(2).replaceAll("[,.]", ""));
            int side = Math.max(w, h);
            if (side >= maxSide && (best == null || side < bestW)) {
                best = a.absUrl("href");
                bestW = side;
            }
            if (side > largestW) {
                largest = a.absUrl("href");
                largestW = side;
            }
        }
        if (best == null) {
            var full = doc.selectFirst(".fullImageLink a[href]");
            best = full != null ? full.absUrl("href") : largest;
        }
        return best == null ? null : best.replaceFirst("\\?utm_.*$", "");
    }

    private static Set<String> words(String s) {
        var out = new HashSet<String>();
        for (String w : Util.fold(s).split("[^a-z]+"))
            if (w.length() >= 4)
                out.add(w);
        return out;
    }

    private static int overlap(Set<String> words, String title) {
        int n = 0;
        for (String w : words(title))
            if (words.contains(w))
                n++;
        return n;
    }

    // ---------------------------------------------------------------- image helpers

    static Path sidecar(Path img) {
        return img.resolveSibling(img.getFileName().toString().replaceFirst("\\.[^.]+$", ".md"));
    }

    static BufferedImage fit(BufferedImage img, int maxSide) {
        int w = img.getWidth(), h = img.getHeight();
        double s = Math.min(1.0, maxSide / (double) Math.max(w, h));
        if (s >= 1.0)
            return img;
        int nw = Math.max(1, (int) Math.round(w * s)), nh = Math.max(1, (int) Math.round(h * s));
        var out = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
        var g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(img, 0, 0, nw, nh, null);
        g.dispose();
        return out;
    }

    static BufferedImage toRgb(BufferedImage img) {
        if (img.getType() == BufferedImage.TYPE_INT_RGB || img.getType() == BufferedImage.TYPE_3BYTE_BGR)
            return img;
        var out = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
        var g = out.createGraphics();
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, img.getWidth(), img.getHeight());
        g.drawImage(img, 0, 0, null);
        g.dispose();
        return out;
    }

    static void writeJpeg(BufferedImage img, Path out) throws IOException {
        Files.createDirectories(out.getParent());
        var writer = ImageIO.getImageWritersByFormatName("jpg").next();
        var param = writer.getDefaultWriteParam();
        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        param.setCompressionQuality(0.9f);
        try (var ios = ImageIO.createImageOutputStream(out.toFile())) {
            writer.setOutput(ios);
            writer.write(null, new IIOImage(img, null, null), param);
        } finally {
            writer.dispose();
        }
    }

    private static String blankTo(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s.strip();
    }
}
