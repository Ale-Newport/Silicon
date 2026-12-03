package io.github.alenewport.silicon.app;

import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;

/**
 * The guest's console: UART output (and Verilog {@code $display} lines) above, a line of input
 * below. Enter sends the line plus a newline to the running program.
 */
final class ConsoleView extends BorderPane {
    static final int MAX_CHARS = 200_000;

    private final TextArea output = new TextArea();
    private final TextField input = new TextField();

    ConsoleView(MainWindow win) {
        output.setEditable(false);
        output.setWrapText(true);
        output.getStyleClass().add("console-output");
        output.setAccessibleText("Console output");
        input.setPromptText("Input for the program: type a line and press Enter");
        input.setAccessibleText("Console input");
        input.getStyleClass().add("console-input");
        input.setOnAction(e -> send(win));
        Button send = new Button("Send");
        send.setTooltip(new Tooltip("Send the line and a newline to the program (Enter)"));
        send.setOnAction(e -> send(win));
        Button clear = new Button("Clear");
        clear.setTooltip(new Tooltip("Clear the console output"));
        clear.setOnAction(e -> output.clear());
        HBox.setHgrow(input, Priority.ALWAYS);
        Label prompt = new Label(">");
        prompt.setLabelFor(input);
        HBox bar = new HBox(6, prompt, input, send, clear);
        bar.getStyleClass().add("console-bar");
        setCenter(output);
        setBottom(bar);
    }

    private void send(MainWindow win) {
        win.programs().input(input.getText() + "\n");
        input.clear();
    }

    TextField input() { return input; }

    String text() { return output.getText(); }

    /** Appends text, dropping the oldest output beyond {@link #MAX_CHARS}. */
    void append(String s) {
        if (s.isEmpty()) return;
        output.appendText(s);
        int extra = output.getLength() - MAX_CHARS;
        if (extra > 0) output.deleteText(0, extra);
        output.positionCaret(output.getLength());
    }

    void clear() { output.clear(); }
}
