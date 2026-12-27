package com.vikasdubey.torrential.gui.fx;

import com.vikasdubey.torrential.gui.presenter.LimitsPresenter;
import com.vikasdubey.torrential.gui.presenter.MainPresenter;
import com.vikasdubey.torrential.gui.service.BandwidthLimits;
import javafx.geometry.Insets;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.stage.Stage;

/** Global bandwidth limits. The dialog stays open until the values validate. */
final class LimitsDialog {
    private final Dialog<Void> dialog = new Dialog<>();

    LimitsDialog(Stage owner, MainPresenter presenter) {
        BandwidthLimits current = presenter.limits();
        TextField down = new TextField(LimitsPresenter.toField(current.maxDownBytesPerSecond()));
        TextField up = new TextField(LimitsPresenter.toField(current.maxUpBytesPerSecond()));
        down.setPromptText("Unlimited");
        up.setPromptText("Unlimited");
        Label error = new Label();
        error.setStyle("-fx-text-fill: #c0392b;");

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        grid.setPadding(new Insets(12));
        grid.addRow(0, new Label("Download limit (KiB/s):"), down);
        grid.addRow(1, new Label("Upload limit (KiB/s):"), up);
        grid.add(new Label("Leave blank or 0 for unlimited."), 0, 2, 2, 1);
        grid.add(error, 0, 3, 2, 1);

        dialog.initOwner(owner);
        dialog.setTitle("Speed limits");
        dialog.getDialogPane().setContent(grid);
        ButtonType apply = new ButtonType("Apply", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(apply, ButtonType.CANCEL);
        dialog.getDialogPane().lookupButton(apply).addEventFilter(javafx.event.ActionEvent.ACTION, e -> {
            String problem = presenter.applyLimits(down.getText(), up.getText());
            if (problem != null) {
                error.setText(problem);
                e.consume();
            }
        });
    }

    void showAndWait(ThemeManager themes) {
        themes.style(dialog);
        dialog.showAndWait();
    }
}
