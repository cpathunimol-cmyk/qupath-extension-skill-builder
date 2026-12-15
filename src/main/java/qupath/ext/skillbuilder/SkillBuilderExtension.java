package qupath.ext.skillbuilder;

import javafx.scene.control.MenuItem;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.extensions.QuPathExtension;

/** Adds Extensions > Skill Builder > QuPath Skill Builder... */
public class SkillBuilderExtension implements QuPathExtension {

    private SkillBuilderStage stage;

    @Override
    public void installExtension(QuPathGUI qupath) {
        var item = new MenuItem("QuPath Skill Builder...");
        item.setOnAction(e -> {
            if (stage == null)
                stage = new SkillBuilderStage(qupath);
            stage.show();
            stage.toFront();
        });
        qupath.getMenu("Extensions>Skill Builder", true).getItems().add(item);
    }

    @Override
    public String getName() {
        return "QuPath Skill Builder";
    }

    @Override
    public String getDescription() {
        return "Build skills for QuPath LLM Assistant and fill them with reference cards and example images from web pages, "
                + "wiki pages, documents (PDF, DOCX) and QuPath images, with a review step before anything is added.";
    }
}
