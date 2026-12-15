package qupath.ext.skillbuilder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The sources added to a skill, kept in {@code <skill>/.build/sources.json} (not shared: .build is git-ignored).
 */
final class Sources {

    static final String WEB = "web page";
    static final String WIKI = "wiki page";
    static final String FILE = "document";

    /** One web page, wiki page or document. */
    static final class Source {
        String id = UUID.randomUUID().toString().substring(0, 8);
        String organ = "";
        String type = WEB;
        /** URL or absolute file path. */
        String location = "";
        String title = "";
        String licence = "";
        boolean localOnly;
        /** Last outcome, e.g. "3 drafts (2026-12-15)". */
        String status = "new";

        Source() {
        }

        Source(String organ, String type, String location, String licence, boolean localOnly) {
            this.organ = organ;
            this.type = type;
            this.location = location;
            this.licence = licence;
            this.localOnly = localOnly;
        }

        public String getOrgan() {
            return organ;
        }

        public String getType() {
            return type;
        }

        public String getLabel() {
            return title == null || title.isBlank() ? location : title + "  –  " + location;
        }

        public String getLicence() {
            return licence;
        }

        public String getSharing() {
            return localOnly ? "this computer only" : "shared with the skill";
        }

        public String getStatus() {
            return status;
        }
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private Sources() {
    }

    static Path file(Path skill) {
        return skill.resolve(".build").resolve("sources.json");
    }

    static List<Source> load(Path skill) {
        try {
            Path f = file(skill);
            if (!Files.isRegularFile(f))
                return new ArrayList<>();
            List<Source> list = GSON.fromJson(Util.read(f), new TypeToken<List<Source>>() { }.getType());
            return list == null ? new ArrayList<>() : new ArrayList<>(list);
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    static void save(Path skill, List<Source> list) throws IOException {
        Util.write(file(skill), GSON.toJson(list));
    }
}
