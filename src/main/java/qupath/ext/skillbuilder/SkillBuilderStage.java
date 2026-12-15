package qupath.ext.skillbuilder;

import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.Spinner;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputDialog;
import javafx.scene.control.Tooltip;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.prefs.PathPrefs;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** The Skill Builder window: sources, review, examples, index and checks. */
public class SkillBuilderStage extends Stage {

    // Shared with QuPath LLM Assistant (same preference keys), so both use the same skills folder and servers
    private static final StringProperty SKILLS_DIR = PathPrefs.createPersistentPreference("ext.claude.skillsDir", "");
    private static final StringProperty CLAUDE_CMD = PathPrefs.createPersistentPreference("ext.claude.command", "claude");
    private static final StringProperty OLLAMA_URL = PathPrefs.createPersistentPreference("ext.claude.ollamaUrl", Llm.Backend.OLLAMA.defaultUrl);
    private static final StringProperty OPENAI_URL = PathPrefs.createPersistentPreference("ext.claude.colibriUrl", Llm.Backend.OPENAI.defaultUrl);
    // Skill Builder's own
    private static final StringProperty SKILL = PathPrefs.createPersistentPreference("ext.skillbuilder.skill", "qupath-pathology");
    private static final StringProperty BACKEND = PathPrefs.createPersistentPreference("ext.skillbuilder.backend", Llm.Backend.CLAUDE.name());
    private static final StringProperty MODEL_CLAUDE = PathPrefs.createPersistentPreference("ext.skillbuilder.claudeModel", "");
    private static final StringProperty MODEL_OLLAMA = PathPrefs.createPersistentPreference("ext.skillbuilder.ollamaModel", "");
    private static final StringProperty MODEL_OPENAI = PathPrefs.createPersistentPreference("ext.skillbuilder.openaiModel", "");
    private static final IntegerProperty MAX_SIDE = PathPrefs.createPersistentPreference("ext.skillbuilder.maxSide", 1024);
    private static final IntegerProperty LOCAL_TIMEOUT = PathPrefs.createPersistentPreference("ext.skillbuilder.localTimeoutMin", 10);
    private static final BooleanProperty THINKING = PathPrefs.createPersistentPreference("ext.skillbuilder.localThinking", false);
    private static final BooleanProperty SKIP_EXISTING = PathPrefs.createPersistentPreference("ext.skillbuilder.skipExisting", true);
    private static final BooleanProperty IMAGES = PathPrefs.createPersistentPreference("ext.skillbuilder.images", true);

    static final String GUIDE_URL = "https://github.com/cpathunimol-cmyk/qupath-extension-skill-builder#readme";
    private static final List<String> LICENCES = List.of(
            "CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/)",
            "CC BY-SA 4.0 (https://creativecommons.org/licenses/by-sa/4.0/)",
            "CC BY-NC-SA 4.0 (https://creativecommons.org/licenses/by-nc-sa/4.0/)",
            "CC0 / public domain",
            "Own material",
            "Copyrighted - personal use only");

    private final QuPathGUI qupath;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r, "skill-builder");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean cancel = new AtomicBoolean();
    private final AtomicReference<Process> running = new AtomicReference<>();
    private final BooleanProperty busy = new SimpleBooleanProperty(false);
    private List<Sources.Source> sources = new ArrayList<>();

    // Top bar
    private final TextField skillsDirField = new TextField();
    private final ComboBox<String> skillBox = new ComboBox<>();
    private final ComboBox<String> organBox = new ComboBox<>();
    private final ComboBox<Llm.Backend> backendBox = new ComboBox<>(FXCollections.observableArrayList(Llm.Backend.values()));
    private final ComboBox<String> modelBox = new ComboBox<>();
    private final TextField urlField = new TextField();
    // Sources
    private final TableView<Sources.Source> table = new TableView<>();
    private final TextField entitiesField = new TextField();
    private final CheckBox noLlmBox = new CheckBox("No LLM: copy the cleaned source text");
    private final CheckBox imagesBox = new CheckBox("Open-licence images from wiki pages");
    private final CheckBox skipBox = new CheckBox("Skip what already has a card or draft");
    private final CheckBox thinkBox = new CheckBox("Local models think first (slower)");
    // Review
    private final ListView<String> draftList = new ListView<>();
    private final Map<String, Distill.DraftInfo> draftInfo = new LinkedHashMap<>();
    private final Label draftLabel = new Label("Select a draft.");
    private final TextArea draftArea = new TextArea();
    private final TextArea sourceArea = new TextArea();
    // Examples
    private final ComboBox<String> cardBox = new ComboBox<>();
    private final Map<String, String> cardFiles = new LinkedHashMap<>();
    private final TextField entityField = new TextField();
    private final TextField stainField = new TextField("H&E");
    private final TextField confirmedField = new TextField();
    private final TextArea notesArea = new TextArea();
    private final CheckBox exampleLocalBox = new CheckBox("Keep on this computer only");
    private final ListView<String> exampleList = new ListView<>();
    private final ImageView preview = new ImageView();
    // Log
    private final TextArea log = new TextArea();
    private boolean updating;

    public SkillBuilderStage(QuPathGUI qupath) {
        this.qupath = qupath;
        setTitle("QuPath Skill Builder");
        if (qupath != null)
            initOwner(qupath.getStage());

        var tabs = new TabPane(new Tab("1  Sources", sourcesTab()), new Tab("2  Review drafts", reviewTab()),
                new Tab("3  Examples", examplesTab()), new Tab("4  Index & check", indexTab()));
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.getSelectionModel().selectedIndexProperty().addListener((o, a, b) -> {
            if (b.intValue() == 1)
                refreshDrafts();
            if (b.intValue() == 2)
                refreshExamples();
        });

        log.setEditable(false);
        log.setWrapText(true);
        log.setPrefRowCount(8);
        var cancelBtn = new Button("Stop");
        cancelBtn.disableProperty().bind(busy.not());
        cancelBtn.setOnAction(e -> {
            cancel.set(true);
            var p = running.get();
            if (p != null)
                p.destroyForcibly();
            Llm.abort();
            say("Stopping...");
        });
        var spinner = new ProgressIndicator();
        spinner.setPrefSize(18, 18);
        spinner.visibleProperty().bind(busy);
        var clear = new Button("Clear");
        clear.setOnAction(e -> log.clear());
        var logBar = new HBox(6, new Label("Log"), spinner, cancelBtn, clear);
        logBar.setAlignment(Pos.CENTER_LEFT);
        var bottom = new VBox(4, logBar, log);
        bottom.setPadding(new Insets(4, 8, 8, 8));

        var split = new SplitPane(tabs, bottom);
        split.setOrientation(Orientation.VERTICAL);
        split.setDividerPositions(0.72);
        var root = new BorderPane(split);
        root.setTop(topBar());
        setScene(new Scene(root, 1060, 760));

        refreshSkills();
        say("QuPath Skill Builder: add sources (tab 1), review the draft cards (tab 2), add example images (tab 3), "
                + "then rebuild the indexes and check the skill (tab 4).\nGuide: " + GUIDE_URL);
    }

    // ================================================================ top bar

    private Node topBar() {
        skillsDirField.setPromptText(defaultSkillsDir().toString());
        skillsDirField.setText(SKILLS_DIR.get());
        skillsDirField.setOnAction(e -> saveSkillsDir());
        skillsDirField.focusedProperty().addListener((o, a, b) -> {
            if (!b)
                saveSkillsDir();
        });
        HBox.setHgrow(skillsDirField, Priority.ALWAYS);
        var choose = new Button("Choose...");
        choose.setOnAction(e -> {
            var dc = new DirectoryChooser();
            dc.setTitle("Folder that contains your skills (e.g. ~/.claude/skills)");
            var cur = skillsRoot();
            if (Files.isDirectory(cur))
                dc.setInitialDirectory(cur.toFile());
            File f = dc.showDialog(this);
            if (f != null) {
                skillsDirField.setText(f.getAbsolutePath());
                saveSkillsDir();
            }
        });
        skillBox.setPrefWidth(200);
        skillBox.valueProperty().addListener((o, a, b) -> {
            if (updating || b == null)
                return;
            SKILL.set(b);
            onSkillChanged();
        });
        var newSkill = new Button("New skill...");
        newSkill.setOnAction(e -> newSkill());
        var openSkill = new Button("Open folder");
        openSkill.setOnAction(e -> open(skill()));

        organBox.setPrefWidth(160);
        organBox.valueProperty().addListener((o, a, b) -> {
            if (!updating)
                refreshExamples();
        });
        var addOrgan = new Button("Add...");
        addOrgan.setOnAction(e -> addOrgan());
        var keywords = new Button("Keywords...");
        keywords.setTooltip(new Tooltip("Words that make QuPath LLM Assistant pick this organ/topic for a local model"));
        keywords.setOnAction(e -> editKeywords());

        Llm.Backend b;
        try {
            b = Llm.Backend.valueOf(BACKEND.get());
        } catch (Exception ex) {
            b = Llm.Backend.CLAUDE;
        }
        backendBox.setValue(b);
        backendBox.valueProperty().addListener((o, x, y) -> onBackendChanged());
        modelBox.setEditable(true);
        modelBox.setPrefWidth(200);
        modelBox.valueProperty().addListener((o, x, y) -> {
            if (!updating)
                modelPref(backendBox.getValue()).set(y == null ? "" : y.strip());
        });
        urlField.setPrefColumnCount(16);
        urlField.setOnAction(e -> saveUrl());
        urlField.focusedProperty().addListener((o, x, y) -> {
            if (!y)
                saveUrl();
        });
        var refresh = new Button("↻");
        refresh.setTooltip(new Tooltip("List the models the local server offers"));
        refresh.setOnAction(e -> refreshModels());
        onBackendChanged();

        var grid = formGrid();
        grid.setPadding(new Insets(8));
        grid.addRow(0, new Label("Skills folder"), row(skillsDirField, choose), new Label("Skill"),
                row(skillBox, newSkill, openSkill));
        grid.addRow(1, new Label("Organ / topic"), row(organBox, addOrgan, keywords), new Label("LLM"),
                row(backendBox, modelBox, urlField, refresh));
        GridPane.setHgrow(grid.getChildren().get(1), Priority.ALWAYS);
        return grid;
    }

    /** Two-column form: labels keep their full width, fields take the rest. */
    private static GridPane formGrid() {
        var grid = new GridPane();
        grid.setHgap(6);
        grid.setVgap(6);
        var labels = new javafx.scene.layout.ColumnConstraints();
        labels.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        var fields = new javafx.scene.layout.ColumnConstraints();
        fields.setHgrow(Priority.ALWAYS);
        grid.getColumnConstraints().addAll(labels, fields);
        return grid;
    }

    private javafx.scene.layout.FlowPane optionsRow() {
        var p = new javafx.scene.layout.FlowPane(12, 4, noLlmBox, imagesBox, skipBox, thinkBox);
        p.setAlignment(Pos.CENTER_LEFT);
        return p;
    }

    private static HBox row(Node... nodes) {
        var h = new HBox(6, nodes);
        h.setAlignment(Pos.CENTER_LEFT);
        return h;
    }

    private Path defaultSkillsDir() {
        return Path.of(System.getProperty("user.home"), ".claude", "skills");
    }

    private Path skillsRoot() {
        String s = SKILLS_DIR.get();
        return s == null || s.isBlank() ? defaultSkillsDir() : Path.of(s.strip());
    }

    private Path skill() {
        String s = skillBox.getValue();
        return s == null ? null : skillsRoot().resolve(s);
    }

    private String organ() {
        String o = organBox.getValue();
        return o == null ? "" : Util.slug(o);
    }

    private void saveSkillsDir() {
        String v = skillsDirField.getText().strip();
        if (!v.equals(SKILLS_DIR.get())) {
            SKILLS_DIR.set(v);
            refreshSkills();
        }
    }

    private void refreshSkills() {
        updating = true;
        var list = SkillIndex.skills(skillsRoot());
        skillBox.getItems().setAll(list);
        String want = SKILL.get();
        skillBox.setValue(list.contains(want) ? want : list.isEmpty() ? null : list.get(0));
        updating = false;
        if (list.isEmpty())
            say("No skills in " + skillsRoot() + " yet. Choose the folder that holds them, or press New skill...");
        onSkillChanged();
    }

    private void onSkillChanged() {
        var skill = skill();
        sources = skill == null ? new ArrayList<>() : Sources.load(skill);
        table.getItems().setAll(sources);
        refreshOrgans(null);
        refreshDrafts();
    }

    private void refreshOrgans(String select) {
        updating = true;
        var skill = skill();
        var list = skill == null ? List.<String>of() : SkillIndex.organs(skill);
        String cur = select != null ? select : organBox.getValue();
        organBox.getItems().setAll(list);
        organBox.setValue(list.contains(cur) ? cur : list.isEmpty() ? null : list.get(0));
        updating = false;
        refreshExamples();
    }

    private void onBackendChanged() {
        var b = backendBox.getValue();
        BACKEND.set(b.name());
        updating = true;
        urlField.setVisible(b.local());
        urlField.setManaged(b.local());
        if (b.local())
            urlField.setText(urlPref(b).get());
        modelBox.getItems().clear();
        if (b == Llm.Backend.CLAUDE)
            modelBox.getItems().setAll("", "sonnet", "opus", "haiku");
        modelBox.setPromptText(b == Llm.Backend.CLAUDE ? "CLI default (or sonnet, opus...)" : "model");
        modelBox.setValue(modelPref(b).get());
        updating = false;
        if (b.local())
            refreshModels();
    }

    private StringProperty modelPref(Llm.Backend b) {
        return switch (b) {
            case CLAUDE -> MODEL_CLAUDE;
            case OLLAMA -> MODEL_OLLAMA;
            case OPENAI -> MODEL_OPENAI;
        };
    }

    private StringProperty urlPref(Llm.Backend b) {
        return b == Llm.Backend.OLLAMA ? OLLAMA_URL : OPENAI_URL;
    }

    private void saveUrl() {
        var b = backendBox.getValue();
        if (b.local() && !urlField.getText().isBlank() && !urlField.getText().strip().equals(urlPref(b).get())) {
            urlPref(b).set(urlField.getText().strip());
            refreshModels();
        }
    }

    private void refreshModels() {
        var b = backendBox.getValue();
        if (!b.local())
            return;
        String url = urlPref(b).get();
        worker.submit(() -> {
            try {
                var models = Llm.models(b, url);
                Platform.runLater(() -> {
                    if (backendBox.getValue() != b)
                        return;
                    updating = true;
                    String keep = modelPref(b).get();
                    modelBox.getItems().setAll(models);
                    modelBox.setValue(keep != null && !keep.isBlank() ? keep : models.isEmpty() ? "" : models.get(0));
                    updating = false;
                    modelPref(b).set(modelBox.getValue() == null ? "" : modelBox.getValue());
                });
            } catch (Exception e) {
                say("Can't list models at " + url + ": " + e.getMessage()
                        + (b == Llm.Backend.OPENAI ? "\n  (start colibri from QuPath LLM Assistant, or run 'coli start')" : ""));
            }
        });
    }

    private Llm.Config llm() {
        var b = backendBox.getValue();
        String model = modelBox.getValue() == null ? "" : modelBox.getValue().strip();
        Llm.localTimeoutMinutes = Math.max(1, LOCAL_TIMEOUT.get());
        Llm.localThinking = THINKING.get();
        String cmd = claudeCommand(CLAUDE_CMD.get());
        if (b == Llm.Backend.CLAUDE && !cmd.equals(CLAUDE_CMD.get() == null ? "" : CLAUDE_CMD.get().trim()))
            say("Note: the shared 'claude command' setting is '" + CLAUDE_CMD.get().trim()
                    + "' (set by QuPath LLM Assistant), which is not Claude Code. Using 'claude' instead.");
        return new Llm.Config(b, model, b.local() ? urlPref(b).get() : "", cmd, running);
    }

    /**
     * The command that starts Claude Code. The setting is shared with QuPath LLM Assistant, which can hold something
     * else (e.g. "ollama" for its Ollama backend); running that with Claude's options fails, so fall back to "claude".
     */
    static String claudeCommand(String shared) {
        String c = shared == null ? "" : shared.trim();
        return c.toLowerCase(java.util.Locale.ROOT).contains("claude") ? c : "claude";
    }

    // ================================================================ 1 sources

    private Node sourcesTab() {
        var cOrgan = new TableColumn<Sources.Source, String>("Organ / topic");
        cOrgan.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().getOrgan()));
        var cType = new TableColumn<Sources.Source, String>("Type");
        cType.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().getType()));
        var cLabel = new TableColumn<Sources.Source, String>("Source");
        cLabel.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().getLabel()));
        cLabel.setPrefWidth(380);
        var cLic = new TableColumn<Sources.Source, String>("Licence");
        cLic.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().getLicence()));
        cLic.setPrefWidth(150);
        var cShare = new TableColumn<Sources.Source, String>("Sharing");
        cShare.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().getSharing()));
        var cStatus = new TableColumn<Sources.Source, String>("Status");
        cStatus.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().getStatus()));
        cStatus.setPrefWidth(150);
        table.getColumns().setAll(List.of(cOrgan, cType, cLabel, cLic, cShare, cStatus));
        table.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        table.setPlaceholder(new Label("No sources yet: add web pages, wiki pages (e.g. Libre Pathology) or documents (PDF, DOCX, TXT)."));
        VBox.setVgrow(table, Priority.ALWAYS);

        var addWeb = new Button("Add web pages...");
        addWeb.setOnAction(e -> addSources(Sources.WEB));
        var addWiki = new Button("Add wiki pages...");
        addWiki.setTooltip(new Tooltip("Libre Pathology, Wikipedia or another MediaWiki site: read through its API, with revision numbers"));
        addWiki.setOnAction(e -> addSources(Sources.WIKI));
        var addDoc = new Button("Add documents...");
        addDoc.setOnAction(e -> addSources(Sources.FILE));
        var remove = new Button("Remove");
        remove.setOnAction(e -> {
            var sel = new ArrayList<>(table.getSelectionModel().getSelectedItems());
            if (sel.isEmpty())
                return;
            sources.removeAll(sel);
            saveSources();
        });

        entitiesField.setPromptText("Entities (optional, comma-separated). Empty: wiki page = one card; documents: the LLM lists them");
        HBox.setHgrow(entitiesField, Priority.ALWAYS);
        noLlmBox.setTooltip(new Tooltip("Faithful and fast, but long: use for open-licence wikis. Cards then carry the source's own wording."));
        skipBox.selectedProperty().bindBidirectional(SKIP_EXISTING);
        skipBox.setTooltip(new Tooltip("Makes a rerun pick up where the last one stopped: entities that already have an approved card or "
                + "a draft, or that the source doesn't cover, are not asked for again. Untick to redo everything."));
        thinkBox.selectedProperty().bindBidirectional(THINKING);
        thinkBox.setTooltip(new Tooltip("For Ollama and similar local models that can reason before they answer. Off (recommended): faster, and the "
                + "whole answer budget goes to the card. On: slower, and the model may use up its limit before writing anything."));
        imagesBox.selectedProperty().bindBidirectional(IMAGES);
        imagesBox.setTooltip(new Tooltip("Downloads up to 3 images per page from Wikimedia Commons, CC BY / CC BY-SA / CC0 / public domain only"));
        var make = new Button("Make draft cards");
        make.setDefaultButton(true);
        make.disableProperty().bind(busy);
        make.setOnAction(e -> makeDrafts());

        var note = new Label("Only add sources whose terms allow this use. Copyrighted material (textbooks, WHO books, CAP protocols, "
                + "most articles and commercial sites) must stay on this computer: tick 'this computer only' when you add it.");
        note.setWrapText(true);
        note.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        note.setStyle("-fx-opacity: 0.75;");
        var box = new VBox(6, row(addWeb, addWiki, addDoc, remove), table, note,
                row(entitiesField), optionsRow(),
                row(new Label("Selected sources, or all if none:"), make));
        box.setPadding(new Insets(8));
        return box;
    }

    private void addSources(String type) {
        var skill = skill();
        if (skill == null) {
            say("Choose or create a skill first.");
            return;
        }
        List<String> locations = new ArrayList<>();
        var grid = formGrid();
        var where = new TextArea();
        where.setPrefRowCount(6);
        where.setPrefColumnCount(50);
        var wikiBase = new TextField("https://librepathology.org/wiki/");
        if (type.equals(Sources.FILE)) {
            var fc = new FileChooser();
            fc.setTitle("Documents to add");
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Documents", "*.pdf", "*.docx", "*.txt", "*.md", "*.html", "*.htm"));
            var files = fc.showOpenMultipleDialog(this);
            if (files == null || files.isEmpty())
                return;
            files.forEach(f -> locations.add(f.getAbsolutePath()));
            grid.addRow(0, new Label("Documents"), new Label(files.size() + " file(s): " + Util.cut(
                    String.join(", ", files.stream().map(File::getName).toList()), 120)));
        } else if (type.equals(Sources.WIKI)) {
            where.setPromptText("Page titles, one per line, e.g.\nFibroadenoma\nPhyllodes tumour");
            grid.addRow(0, new Label("Wiki address"), wikiBase);
            grid.addRow(1, new Label("Pages"), where);
        } else {
            where.setPromptText("Page addresses, one per line (https://...)");
            grid.addRow(0, new Label("Pages"), where);
        }
        var organ = new ComboBox<String>(FXCollections.observableArrayList(organBox.getItems()));
        organ.setEditable(true);
        organ.setValue(organ());
        var licence = new ComboBox<String>(FXCollections.observableArrayList(LICENCES));
        licence.setEditable(true);
        licence.setPrefWidth(420);
        if (type.equals(Sources.WIKI))
            licence.setValue(Ingest.defaultLicence(wikiBase.getText()));
        wikiBase.textProperty().addListener((o, a, b) -> licence.setValue(Ingest.defaultLicence(b)));
        var local = new CheckBox("Keep on this computer only (cards go to references/<organ>/local/, not shared)");
        licence.valueProperty().addListener((o, a, b) -> {
            if (b != null && b.toLowerCase().matches(".*(copyright|personal use|all rights).*"))
                local.setSelected(true);
        });
        grid.addRow(grid.getRowCount(), new Label("Organ / topic"), organ);
        grid.addRow(grid.getRowCount(), new Label("Licence"), licence);
        grid.add(local, 1, grid.getRowCount());
        var dlg = new Dialog<ButtonType>();
        dlg.initOwner(this);
        dlg.setTitle("Add " + type + "s");
        dlg.getDialogPane().setContent(grid);
        dlg.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        Optional<ButtonType> r = dlg.showAndWait();
        if (r.isEmpty() || r.get() != ButtonType.OK)
            return;
        String o = Util.slug(organ.getEditor().getText());
        if (o.isEmpty()) {
            say("Give an organ or topic.");
            return;
        }
        String lic = licence.getEditor().getText().strip();
        if (!type.equals(Sources.FILE))
            for (String line : where.getText().split("\n")) {
                String t = line.strip();
                if (t.isEmpty())
                    continue;
                if (type.equals(Sources.WIKI) && !t.startsWith("http"))
                    t = wikiBase.getText().strip().replaceAll("/*$", "/") + t.replace(' ', '_');
                if (!t.matches("https?://.+")) {
                    say("Skipped (not a web address): " + t);
                    continue;
                }
                locations.add(t);
            }
        if (lic.isEmpty())
            say("No licence given: cards will say 'licence not stated' and Check will flag them.");
        try {
            if (!SkillIndex.organs(skill).contains(o))
                SkillIndex.createOrgan(skill, o, "");
        } catch (IOException e) {
            say("Couldn't create " + o + ": " + e.getMessage());
        }
        for (String loc : locations)
            sources.add(new Sources.Source(o, type, loc, lic, local.isSelected()));
        saveSources();
        refreshOrgans(o);
        say("Added " + locations.size() + " source(s) to " + o + ". Press Make draft cards.");
    }

    private void saveSources() {
        table.getItems().setAll(sources);
        try {
            Sources.save(skill(), sources);
        } catch (IOException e) {
            say("Couldn't save the source list: " + e.getMessage());
        }
    }

    private void makeDrafts() {
        var skill = skill();
        if (skill == null)
            return;
        var chosen = new ArrayList<>(table.getSelectionModel().getSelectedItems());
        if (chosen.isEmpty())
            chosen.addAll(sources);
        if (chosen.isEmpty()) {
            say("Add a source first.");
            return;
        }
        var options = new Pipeline.Options(entitiesField.getText(), llm(), noLlmBox.isSelected(), imagesBox.isSelected(),
                MAX_SIDE.get(), skipBox.isSelected());
        say("\nMaking draft cards from " + chosen.size() + " source(s) with "
                + (options.noLlm() ? "no LLM (cleaned source text)" : options.llm().describe()) + "...");
        run(() -> {
            int n = Pipeline.run(skill, sources, chosen, options, cancel, this::say);
            say("Done: " + n + " draft card(s). Review them in tab 2.");
            Platform.runLater(() -> {
                table.getItems().setAll(sources);
                table.refresh();
                refreshDrafts();
            });
        });
    }

    // ================================================================ 2 review

    private Node reviewTab() {
        draftList.setPrefWidth(280);
        draftList.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    return;
                }
                var info = draftInfo.get(item);
                boolean warn = info != null && info.grounding < 0.85;
                setText((warn ? "⚠ " : "") + item);
            }
        });
        draftList.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> showDraft(b));
        draftArea.setWrapText(true);
        draftArea.setStyle("-fx-font-family: monospace;");
        sourceArea.setWrapText(true);
        sourceArea.setEditable(false);
        sourceArea.setStyle("-fx-font-family: monospace; -fx-opacity: 0.9;");
        var texts = new SplitPane(labelled("Draft card (you can edit it)", draftArea), labelled("Source excerpt the card was made from", sourceArea));
        draftLabel.setWrapText(true);
        VBox.setVgrow(texts, Priority.ALWAYS);

        var save = new Button("Save edits");
        save.setOnAction(e -> saveDraft());
        var approve = new Button("Approve");
        approve.setDefaultButton(true);
        approve.setOnAction(e -> approveSelected());
        var reject = new Button("Discard");
        reject.setOnAction(e -> discardSelected());
        var approveAll = new Button("Approve all without ⚠");
        approveAll.setOnAction(e -> approveAllClean());
        var refresh = new Button("Refresh");
        refresh.setOnAction(e -> refreshDrafts());
        for (var b : List.of(save, approve, reject, approveAll))
            b.disableProperty().bind(busy);
        var right = new VBox(6, draftLabel, texts, row(save, approve, reject, new Label("   "), approveAll, refresh));
        right.setPadding(new Insets(0, 0, 0, 6));
        var split = new SplitPane(labelled("Drafts (organ/card)", draftList), right);
        split.setDividerPositions(0.25);
        var box = new VBox(split);
        VBox.setVgrow(split, Priority.ALWAYS);
        box.setPadding(new Insets(8));
        return box;
    }

    private static Node labelled(String label, Node node) {
        var l = new Label(label);
        l.setStyle("-fx-font-weight: bold;");
        var v = new VBox(4, l, node);
        VBox.setVgrow(node, Priority.ALWAYS);
        return v;
    }

    private void refreshDrafts() {
        var skill = skill();
        String keep = draftList.getSelectionModel().getSelectedItem();
        draftInfo.clear();
        var list = skill == null ? List.<String>of() : Distill.drafts(skill);
        for (String d : list) {
            int i = d.indexOf('/');
            draftInfo.put(d, Distill.info(skill, d.substring(0, i), d.substring(i + 1)));
        }
        draftList.getItems().setAll(list);
        if (keep != null && list.contains(keep))
            draftList.getSelectionModel().select(keep);
        else if (!list.isEmpty())
            draftList.getSelectionModel().select(0);
        else
            showDraft(null);
    }

    private void showDraft(String key) {
        var skill = skill();
        if (key == null || skill == null) {
            draftArea.clear();
            sourceArea.clear();
            draftLabel.setText(draftList.getItems().isEmpty() ? "No drafts. Make some from tab 1." : "Select a draft.");
            return;
        }
        int i = key.indexOf('/');
        String organ = key.substring(0, i), slug = key.substring(i + 1);
        Path dir = Distill.stagingDir(skill, organ);
        draftArea.setText(Util.readOr(dir.resolve(slug + ".md"), ""));
        sourceArea.setText(Util.readOr(dir.resolve(slug + ".source.md"), ""));
        var info = draftInfo.get(key);
        var sb = new StringBuilder();
        if (info != null) {
            sb.append(String.format("%d%% of the bullets were found in the source.", Math.round(info.grounding * 100)));
            if (!info.ungrounded.isEmpty())
                sb.append(" Check these against the source:\n  • ").append(String.join("\n  • ", info.ungrounded));
            if (info.localOnly)
                sb.append("\nGoes to references/").append(organ).append("/local/ (this computer only).");
            if (Files.exists(Distill.destination(skill, organ, slug, info.localOnly)))
                sb.append("\nApproving replaces the existing card ").append(slug).append(".md.");
        }
        int imgs = countStagedImages(dir, slug);
        if (imgs > 0)
            sb.append("\n").append(imgs).append(" image(s) come with it (staging/").append(organ).append("/images/).");
        draftLabel.setText(sb.toString());
    }

    private static int countStagedImages(Path dir, String slug) {
        try (var s = Files.list(dir.resolve("images"))) {
            return (int) s.filter(p -> p.getFileName().toString().startsWith(slug + "--") && Util.isImage(p.getFileName().toString())).count();
        } catch (IOException e) {
            return 0;
        }
    }

    private String[] selectedDraft() {
        String key = draftList.getSelectionModel().getSelectedItem();
        if (key == null)
            return null;
        int i = key.indexOf('/');
        return new String[]{key.substring(0, i), key.substring(i + 1)};
    }

    private void saveDraft() {
        var d = selectedDraft();
        if (d == null)
            return;
        try {
            Util.write(Distill.stagingDir(skill(), d[0]).resolve(d[1] + ".md"), draftArea.getText());
            say("Saved " + d[0] + "/" + d[1]);
        } catch (IOException e) {
            say("Couldn't save: " + e.getMessage());
        }
    }

    private void approveSelected() {
        var d = selectedDraft();
        if (d == null)
            return;
        saveDraft();
        var skill = skill();
        var info = draftInfo.get(d[0] + "/" + d[1]);
        Path dest = Distill.destination(skill, d[0], d[1], info != null && info.localOnly);
        if (Files.exists(dest) && !confirm("Replace the existing card " + skill.relativize(dest) + "?"))
            return;
        try {
            Path p = Distill.approve(skill, d[0], d[1]);
            var changed = SkillIndex.rebuild(skill);
            say("Approved: " + skill.relativize(p) + (changed.isEmpty() ? "" : "  (updated " + String.join(", ", changed) + ")"));
        } catch (IOException e) {
            say("Couldn't approve: " + e.getMessage());
        }
        refreshDrafts();
        refreshOrgans(null);
    }

    private void discardSelected() {
        var d = selectedDraft();
        if (d == null || !confirm("Discard the draft " + d[0] + "/" + d[1] + " (and its images)?"))
            return;
        try {
            Distill.discard(skill(), d[0], d[1]);
            say("Discarded " + d[0] + "/" + d[1]);
        } catch (IOException e) {
            say("Couldn't discard: " + e.getMessage());
        }
        refreshDrafts();
    }

    private void approveAllClean() {
        var skill = skill();
        var clean = draftInfo.entrySet().stream().filter(e -> e.getValue().grounding >= 0.85).map(Map.Entry::getKey).toList();
        if (clean.isEmpty()) {
            say("Every draft has a ⚠: review them one by one.");
            return;
        }
        if (!confirm("Approve " + clean.size() + " draft(s) without ⚠? Existing cards with the same names are replaced.\n"
                + "Read them first: the check only tells whether their words appear in the source, not whether they are right."))
            return;
        int n = 0;
        for (String key : clean) {
            int i = key.indexOf('/');
            try {
                Distill.approve(skill, key.substring(0, i), key.substring(i + 1));
                n++;
            } catch (IOException e) {
                say("Couldn't approve " + key + ": " + e.getMessage());
            }
        }
        try {
            SkillIndex.rebuild(skill);
        } catch (IOException e) {
            say("Couldn't rebuild the indexes: " + e.getMessage());
        }
        say("Approved " + n + " card(s) and rebuilt the indexes.");
        refreshDrafts();
        refreshOrgans(null);
    }

    // ================================================================ 3 examples

    private Node examplesTab() {
        cardBox.setPrefWidth(360);
        cardBox.setPromptText("Pick the card this image illustrates (optional)");
        cardBox.valueProperty().addListener((o, a, b) -> {
            if (b != null && cardFiles.containsKey(b))
                entityField.setText(b.replaceFirst("\\s+\\(local\\)$", ""));
        });
        entityField.setPromptText("Diagnosis / entity shown");
        stainField.setPromptText("H&E, Ki-67...");
        confirmedField.setPromptText("e.g. FM, histology + IHC (empty = not confirmed)");
        notesArea.setPromptText("Deciding features in this field, pitfalls, stain quality. No patient details.");
        notesArea.setPrefRowCount(4);
        notesArea.setWrapText(true);
        exampleLocalBox.setSelected(true);
        exampleLocalBox.setTooltip(new Tooltip("Saved to examples/<organ>/local/, which git ignores. Untick only for images you may share."));
        var maxSide = new Spinner<Integer>(256, 2048, MAX_SIDE.get(), 128);
        maxSide.setEditable(true);
        maxSide.setPrefWidth(90);
        maxSide.valueProperty().addListener((o, a, b) -> MAX_SIDE.set(b));

        var grid = formGrid();
        grid.addRow(0, new Label("Card"), cardBox);
        grid.addRow(1, new Label("Entity"), entityField);
        grid.addRow(2, new Label("Stain"), stainField);
        grid.addRow(3, new Label("Confirmed by"), confirmedField);
        grid.addRow(4, new Label("Notes"), notesArea);
        grid.addRow(5, new Label("Longest side"), row(maxSide, new Label("px")));
        grid.add(exampleLocalBox, 1, 6);

        var fromQuPath = new Button("Add the selected annotation (or the current view) from QuPath");
        fromQuPath.setDefaultButton(true);
        fromQuPath.setOnAction(e -> exportFromQuPath());
        var fromFile = new Button("Add image files...");
        fromFile.setOnAction(e -> importImages());
        var left = new VBox(8, grid, fromQuPath, fromFile, new Label(
                "The image is saved as JPEG, rendered as you see it but without annotations. The image name is not recorded."));
        ((Label) left.getChildren().get(3)).setWrapText(true);
        ((Label) left.getChildren().get(3)).setStyle("-fx-opacity: 0.75;");
        left.setPrefWidth(470);

        preview.setFitWidth(360);
        preview.setFitHeight(300);
        preview.setPreserveRatio(true);
        exampleList.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> {
            var skill = skill();
            if (b == null || skill == null) {
                preview.setImage(null);
                return;
            }
            Path p = skill.resolve("examples").resolve(organ()).resolve(b);
            preview.setImage(new javafx.scene.image.Image(p.toUri().toString(), 720, 600, true, true, true));
        });
        var remove = new Button("Move to Trash");
        remove.setOnAction(e -> removeExample());
        var openNote = new Button("Open note");
        openNote.setOnAction(e -> {
            String sel = exampleList.getSelectionModel().getSelectedItem();
            if (sel != null)
                open(Examples.sidecar(skill().resolve("examples").resolve(organ()).resolve(sel)));
        });
        VBox.setVgrow(exampleList, Priority.ALWAYS);
        var right = new VBox(6, new Label("Example images for this organ / topic"), exampleList, preview, row(openNote, remove));
        var box = new HBox(12, left, right);
        HBox.setHgrow(right, Priority.ALWAYS);
        box.setPadding(new Insets(8));
        return box;
    }

    private void refreshExamples() {
        var skill = skill();
        cardFiles.clear();
        exampleList.getItems().clear();
        String organ = organ();
        if (skill == null || organ.isEmpty()) {
            cardBox.getItems().clear();
            return;
        }
        for (String f : SkillIndex.cards(skill, organ)) {
            String title = SkillIndex.title(skill.resolve("references").resolve(organ).resolve(f));
            cardFiles.put(title + (f.startsWith("local/") ? "  (local)" : ""), f);
        }
        String keep = cardBox.getValue();
        cardBox.getItems().setAll(cardFiles.keySet());
        if (keep != null && cardFiles.containsKey(keep))
            cardBox.setValue(keep);
        Path ex = skill.resolve("examples").resolve(organ);
        for (String sub : List.of("", "local/")) {
            try (var s = Files.list(ex.resolve(sub.isEmpty() ? "." : sub))) {
                s.map(p -> p.getFileName().toString()).filter(Util::isImage).sorted().forEach(n -> exampleList.getItems().add(sub + n));
            } catch (IOException ignored) {
            }
        }
    }

    private Examples.Details details(String licence, String author, String source, boolean local) {
        String card = cardBox.getValue() == null ? null : cardFiles.get(cardBox.getValue());
        String entity = entityField.getText().strip();
        String slug = card != null ? Path.of(card).getFileName().toString().replaceFirst("\\.md$", "") : Util.slug(entity);
        return new Examples.Details(organ(), slug.isEmpty() ? "unsorted" : slug, entity.isEmpty() ? "not stated" : entity,
                stainField.getText(), confirmedField.getText(), notesArea.getText(), local, MAX_SIDE.get(),
                licence, author, source);
    }

    private void exportFromQuPath() {
        var skill = skill();
        if (skill == null || organ().isEmpty()) {
            say("Choose a skill and an organ first.");
            return;
        }
        if (qupath == null || qupath.getViewer() == null || qupath.getViewer().getImageData() == null) {
            say("Open an image in QuPath first.");
            return;
        }
        if (entityField.getText().isBlank()) {
            say("Say which entity the image shows (pick a card or type it).");
            return;
        }
        var d = details("", "", "", exampleLocalBox.isSelected());
        var viewer = qupath.getViewer();
        run(() -> {
            Path p = Examples.exportFromViewer(viewer, skill, d);
            say("Saved " + skill.relativize(p) + " and its note. Add your deciding features to the note if you haven't.");
            SkillIndex.rebuild(skill);
            Platform.runLater(this::refreshExamples);
        });
    }

    private void importImages() {
        var skill = skill();
        if (skill == null || organ().isEmpty()) {
            say("Choose a skill and an organ first.");
            return;
        }
        var fc = new FileChooser();
        fc.setTitle("Example images");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Images", "*.jpg", "*.jpeg", "*.png", "*.tif", "*.tiff"));
        var files = fc.showOpenMultipleDialog(this);
        if (files == null || files.isEmpty())
            return;
        var external = new CheckBox("From someone else (a website, a paper, a colleague)");
        var licence = new ComboBox<String>(FXCollections.observableArrayList(LICENCES));
        licence.setEditable(true);
        licence.setPrefWidth(420);
        var author = new TextField();
        var source = new TextField();
        source.setPromptText("Address of the file page, or the reference");
        var local = new CheckBox("Keep on this computer only");
        local.setSelected(exampleLocalBox.isSelected());
        var grid = formGrid();
        grid.add(external, 1, 0);
        grid.addRow(1, new Label("Licence"), licence);
        grid.addRow(2, new Label("Author"), author);
        grid.addRow(3, new Label("Source"), source);
        grid.add(local, 1, 4);
        var dlg = new Dialog<ButtonType>();
        dlg.initOwner(this);
        dlg.setTitle("Add " + files.size() + " image(s) as examples of " + entityField.getText());
        dlg.getDialogPane().setContent(grid);
        dlg.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        if (dlg.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK)
            return;
        if (external.isSelected() && !local.isSelected() && licence.getEditor().getText().isBlank()) {
            say("Images from others need a licence before they can be shared - or tick 'this computer only'.");
            return;
        }
        var d = details(licence.getEditor().getText(), author.getText(), source.getText(), local.isSelected());
        boolean ext = external.isSelected();
        run(() -> {
            for (File f : files) {
                Path p = Examples.importFile(f.toPath(), skill, d, ext);
                say("Added " + skill.relativize(p));
            }
            SkillIndex.rebuild(skill);
            Platform.runLater(this::refreshExamples);
        });
    }

    private void removeExample() {
        String sel = exampleList.getSelectionModel().getSelectedItem();
        if (sel == null)
            return;
        Path img = skill().resolve("examples").resolve(organ()).resolve(sel);
        if (!confirm("Move " + sel + " and its note to the Trash?"))
            return;
        try {
            for (Path p : List.of(img, Examples.sidecar(img)))
                if (Files.exists(p) && !(java.awt.Desktop.isDesktopSupported()
                        && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.MOVE_TO_TRASH)
                        && java.awt.Desktop.getDesktop().moveToTrash(p.toFile())))
                    throw new IOException("this system has no Trash for Java; delete " + p + " yourself");
            SkillIndex.rebuild(skill());
            say("Moved " + sel + " to the Trash.");
        } catch (Exception e) {
            say("Couldn't remove it: " + e.getMessage());
        }
        refreshExamples();
    }

    // ================================================================ 4 index & check

    private Node indexTab() {
        var rebuild = new Button("Rebuild indexes");
        rebuild.setOnAction(e -> run(() -> {
            var skill = skill();
            SkillIndex.ensureGitignore(skill);
            var changed = SkillIndex.rebuild(skill);
            say(changed.isEmpty() ? "Indexes already up to date." : "Rebuilt: " + String.join(", ", changed));
            Platform.runLater(() -> refreshOrgans(null));
        }));
        var check = new Button("Check skill");
        check.setOnAction(e -> run(() -> {
            var skill = skill();
            var problems = SkillIndex.check(skill);
            long errors = problems.stream().filter(p -> p.startsWith("ERROR")).count();
            say("\nCheck of " + skill.getFileName() + ": " + SkillIndex.counts(skill) + " cards per "
                    + (Distill.isPathology(skill) ? "organ" : "topic") + ", " + Distill.drafts(skill).size() + " draft(s) waiting");
            problems.forEach(this::say);
            say(problems.isEmpty() ? "No problems found." : errors + " error(s), " + (problems.size() - errors) + " thing(s) to check.");
        }));
        for (var b : List.of(rebuild, check))
            b.disableProperty().bind(busy);
        var openIndex = new Button("Open the organ's INDEX.md");
        openIndex.setOnAction(e -> open(skill().resolve("references").resolve(organ()).resolve("INDEX.md")));
        var guide = new Button("Guide");
        guide.setOnAction(e -> {
            if (qupath != null)
                QuPathGUI.openInBrowser(GUIDE_URL);
            else
                say(GUIDE_URL);
        });
        var text = new Label("""
                Rebuild indexes rewrites each references/<organ>/INDEX.md, references/INDEX.md, examples/INDEX.md and the \
                routing table in SKILL.md from the files on disk. Text you wrote in them (titles, intros, the Keywords line) \
                is kept; existing entries keep their order. It runs by itself after you approve a card or add an example.

                Check skill looks for cards without a source or licence, drafts not yet reviewed, broken links, images without \
                a note, notes that may contain patient identifiers, oversized images, and copyrighted cards outside local/.

                Sharing: .build/, staging/ and every local/ folder are listed in the skill's .gitignore, so git (and the \
                skills repository) only gets reviewed, shareable cards and images.""");
        text.setWrapText(true);
        var box = new VBox(10, row(rebuild, check, openIndex, guide), text);
        box.setPadding(new Insets(8));
        return box;
    }

    // ================================================================ skills and organs

    private void newSkill() {
        var root = skillsRoot();
        var name = new TextField();
        name.setPromptText("e.g. ihc-scoring (becomes qupath-ihc-scoring)");
        var desc = new TextArea();
        desc.setPrefRowCount(3);
        desc.setWrapText(true);
        desc.setPromptText("Use when ... (QuPath LLM Assistant and Claude read this to decide when to use the skill)");
        var kw = new TextField();
        kw.setPromptText("Words in a request that should pull this skill in, comma-separated (any language)");
        var grid = formGrid();
        grid.addRow(0, new Label("Name"), name);
        grid.addRow(1, new Label("Description"), desc);
        grid.addRow(2, new Label("Keywords"), kw);
        grid.add(new Label("Created in " + root), 1, 3);
        var dlg = new Dialog<ButtonType>();
        dlg.initOwner(this);
        dlg.setTitle("New skill");
        dlg.getDialogPane().setContent(grid);
        dlg.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        if (dlg.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK || name.getText().isBlank())
            return;
        try {
            Files.createDirectories(root);
            Path p = SkillIndex.createSkill(root, name.getText(), desc.getText(), kw.getText());
            SKILL.set(p.getFileName().toString());
            refreshSkills();
            say("Created " + p + ". Add a topic (Organ / topic > Add...), then sources. Edit card-template.md to change what cards contain.");
        } catch (IOException e) {
            say("Couldn't create the skill: " + e.getMessage());
        }
    }

    private void addOrgan() {
        var skill = skill();
        if (skill == null)
            return;
        boolean path = Distill.isPathology(skill);
        var name = new TextField();
        name.setPromptText(path ? "e.g. thyroid, lung" : "e.g. ki67");
        var kw = new TextField();
        kw.setPromptText(path ? "e.g. thyroid, tiroide, follicular, papillary carcinoma" : "words that point to this topic");
        var grid = formGrid();
        grid.addRow(0, new Label(path ? "Organ" : "Topic"), name);
        grid.addRow(1, new Label("Keywords"), kw);
        grid.add(new Label("Keywords match at the start of words, case-insensitive: 'tiroid' matches tiroide and tiroideo."), 1, 2);
        var dlg = new Dialog<ButtonType>();
        dlg.initOwner(this);
        dlg.setTitle(path ? "Add an organ" : "Add a topic");
        dlg.getDialogPane().setContent(grid);
        dlg.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        if (dlg.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK)
            return;
        String o = Util.slug(name.getText());
        if (o.isEmpty())
            return;
        try {
            SkillIndex.createOrgan(skill, o, kw.getText());
            refreshOrgans(o);
            say("Added " + o + " (references/" + o + "/, examples/" + o + "/) and listed it in the indexes"
                    + (path ? " and SKILL.md." : "."));
        } catch (IOException e) {
            say("Couldn't add it: " + e.getMessage());
        }
    }

    private void editKeywords() {
        var skill = skill();
        String o = organ();
        if (skill == null || o.isEmpty())
            return;
        var dlg = new TextInputDialog(SkillIndex.keywords(skill, o));
        dlg.initOwner(this);
        dlg.setTitle("Keywords for " + o);
        dlg.setHeaderText("Words (or word starts) that point to " + o + ", comma-separated, any language.\n"
                + "QuPath LLM Assistant uses them to give local models the right index. Avoid stems that start other words.");
        dlg.getEditor().setPrefColumnCount(50);
        dlg.showAndWait().ifPresent(k -> {
            try {
                SkillIndex.setKeywords(skill, o, k);
                say("Keywords for " + o + ": " + k);
            } catch (IOException e) {
                say("Couldn't save them: " + e.getMessage());
            }
        });
    }

    // ================================================================ helpers

    private interface Job {
        void run() throws Exception;
    }

    private void run(Job job) {
        if (busy.get()) {
            say("Busy - wait for the current step, or press Stop.");
            return;
        }
        if (skill() == null) {
            say("Choose or create a skill first.");
            return;
        }
        cancel.set(false);
        busy.set(true);
        worker.submit(() -> {
            try {
                job.run();
            } catch (InterruptedException e) {
                say("Stopped.");
            } catch (Throwable e) {
                // Throwable, not Exception: a class-loading problem (NoClassDefFoundError, LinkageError...) is an Error,
                // and would otherwise end the task silently, leaving the log stuck on its last line
                if (cancel.get() && e instanceof Exception) {
                    say("Stopped.");
                } else {
                    say("Error: " + describe(e));
                    org.slf4j.LoggerFactory.getLogger(SkillBuilderStage.class).error("Skill Builder step failed", e);
                }
            } finally {
                String freed = Llm.unloadUsed();
                if (freed != null)
                    say("Released " + freed + " from memory.");
                Platform.runLater(() -> busy.set(false));
            }
        });
    }

    /** "NoClassDefFoundError: org/x/Y (caused by ClassNotFoundException: org.x.Y)": never just "null". */
    static String describe(Throwable e) {
        var sb = new StringBuilder(e.getClass().getSimpleName());
        if (e.getMessage() != null)
            sb.append(": ").append(e.getMessage());
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root)
            root = root.getCause();
        if (root != e) {
            sb.append(" (caused by ").append(root.getClass().getSimpleName());
            if (root.getMessage() != null)
                sb.append(": ").append(root.getMessage());
            sb.append(")");
        }
        return sb.toString();
    }

    private static final DateTimeFormatter LOG_TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    /** Appends a line to the log, prefixed with the time it was written (not the time the UI got round to showing it). */
    void say(String msg) {
        String line = stamp(msg, LocalTime.now()) + "\n";
        if (Platform.isFxApplicationThread())
            log.appendText(line);
        else
            Platform.runLater(() -> log.appendText(line));
    }

    /** "[10:03:41] text"; leading blank lines stay in front of the stamp, and blank messages are left blank. */
    static String stamp(String msg, LocalTime t) {
        if (msg == null || msg.isBlank())
            return msg == null ? "" : msg;
        int i = 0;
        while (i < msg.length() && msg.charAt(i) == '\n')
            i++;
        return msg.substring(0, i) + "[" + LOG_TIME.format(t) + "] " + msg.substring(i);
    }

    private boolean confirm(String msg) {
        var a = new Alert(Alert.AlertType.CONFIRMATION, msg, ButtonType.OK, ButtonType.CANCEL);
        a.initOwner(this);
        a.setHeaderText(null);
        return a.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
    }

    private void open(Path p) {
        if (p == null || !Files.exists(p)) {
            say("Not found: " + p);
            return;
        }
        new Thread(() -> {
            try {
                java.awt.Desktop.getDesktop().open(p.toFile());
            } catch (Exception e) {
                say("Couldn't open " + p + ": " + e.getMessage());
            }
        }, "skill-builder-open").start();
    }
}
