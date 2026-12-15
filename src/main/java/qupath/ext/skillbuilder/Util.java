package qupath.ext.skillbuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.Locale;

/** Small helpers shared by the other classes. */
final class Util {

    static final String UA = "QuPath-Skill-Builder/0.1 (+https://github.com/cpathunimol-cmyk/qupath-extension-skill-builder)";

    private Util() {
    }

    /** Lower-case ASCII file name: "Ductal carcinoma in situ" -> "ductal-carcinoma-in-situ". */
    static String slug(String s) {
        if (s == null)
            return "";
        String t = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (t.length() > 80)
            t = t.substring(0, 80).replaceAll("-+$", "");
        return t;
    }

    /** Lower-case, accents removed: for matching words across languages. */
    static String fold(String s) {
        return Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }

    static String today() {
        return LocalDate.now().toString();
    }

    static String read(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8);
    }

    static String readOr(Path p, String fallback) {
        try {
            return Files.isRegularFile(p) ? read(p) : fallback;
        } catch (IOException e) {
            return fallback;
        }
    }

    static void write(Path p, String text) throws IOException {
        if (p.getParent() != null)
            Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
    }

    static String capitalize(String s) {
        if (s == null || s.isEmpty())
            return "";
        String t = s.replace('-', ' ');
        return Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    static String cut(String s, int n) {
        if (s == null)
            return "";
        return s.length() <= n ? s : s.substring(0, n);
    }

    static boolean isImage(String name) {
        return name.toLowerCase(Locale.ROOT).matches(".*\\.(jpe?g|png|tiff?)$");
    }
}
