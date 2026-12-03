package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.asm.riscv.Disassembler;
import io.github.alenewport.silicon.perf.pipeline.InOrderPipeline;
import java.util.List;
import javafx.geometry.VPos;
import javafx.scene.AccessibleRole;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.TextAlignment;

/**
 * A classic pipeline diagram: one row per instruction (pc and disassembly), one column per cycle,
 * each cell the stage the instruction occupies (F D X M W), {@code -} for a stall in that stage and
 * {@code *} for wrong-path fetch cycles squashed before it. The same diagram is the node's accessible
 * text.
 */
final class PipelineDiagram extends Canvas {
    private static final double ROW = 22, COL = 24, LABEL = 300, HEAD = 24;
    private final Disassembler disassembler = new Disassembler(32);
    private List<InOrderPipeline.Timing> rows = List.of();
    private long start;
    private boolean dark;

    PipelineDiagram() {
        setAccessibleRole(AccessibleRole.TEXT);
        setFocusTraversable(true);
        show(List.of(), 0, false);
    }

    void show(List<InOrderPipeline.Timing> timings, long firstInstruction, boolean darkTheme) {
        rows = timings;
        start = firstInstruction;
        dark = darkTheme;
        draw();
    }

    private void draw() {
        long first = rows.stream().mapToLong(t -> t.fetchCycle() - t.squashedBefore()).min().orElse(0);
        long last = rows.stream().mapToLong(t -> t.fetchCycle() + t.stages().length()).max().orElse(0);
        int cols = (int) Math.min(300, last - first);
        setWidth(LABEL + COL * Math.max(cols, 1) + 10);
        setHeight(HEAD + ROW * Math.max(rows.size(), 1) + 6);
        GraphicsContext g = getGraphicsContext2D();
        Color bg = dark ? Color.web("#24272c") : Color.WHITE, text = dark ? Color.web("#e8eaed") : Color.web("#1d2125");
        Color muted = dark ? Color.web("#a4acb6") : Color.web("#5b636d");
        g.setFill(bg);
        g.fillRect(0, 0, getWidth(), getHeight());
        g.setTextBaseline(VPos.CENTER);
        g.setFont(Font.font("Monospaced", 12));
        StringBuilder acc = new StringBuilder("Pipeline diagram.");
        if (rows.isEmpty()) {
            g.setFill(muted);
            g.fillText("Run a workload to see how its instructions flow through the 5-stage pipeline.", 8, HEAD / 2 + 4);
            setAccessibleText("Pipeline diagram: no run yet.");
            return;
        }
        g.setFill(muted);
        g.setTextAlign(TextAlignment.CENTER);
        for (int c = 0; c < cols; c += 5) g.fillText(String.valueOf(first + c), LABEL + c * COL + COL / 2, HEAD / 2);
        for (int r = 0; r < rows.size(); r++) {
            InOrderPipeline.Timing t = rows.get(r);
            double y = HEAD + r * ROW;
            String label = String.format("%,d %08x %s", start + r, t.pc(), disassembler.disassemble((int) t.raw(), t.pc()));
            g.setTextAlign(TextAlignment.LEFT);
            g.setFill(text);
            g.fillText(label.length() > 38 ? label.substring(0, 37) + "~" : label, 6, y + ROW / 2);
            StringBuilder cells = new StringBuilder();
            long squashFrom = t.fetchCycle() - t.squashedBefore();
            for (long cyc = squashFrom; cyc < t.fetchCycle() + t.stages().length(); cyc++) {
                char s = cyc < t.fetchCycle() ? '*' : t.stages().charAt((int) (cyc - t.fetchCycle()));
                cells.append(s);
                int c = (int) (cyc - first);
                if (c >= cols) break;
                double x = LABEL + c * COL;
                g.setFill(fill(s));
                g.fillRect(x + 1, y + 1, COL - 2, ROW - 2);
                g.setFill(dark ? Color.web("#f1f3f5") : Color.web("#111316"));
                g.setTextAlign(TextAlignment.CENTER);
                g.fillText(String.valueOf(s), x + COL / 2, y + ROW / 2);
            }
            acc.append("\nInstruction ").append(label).append(": from cycle ").append(squashFrom).append(", ").append(cells);
        }
        setAccessibleText(acc.toString());
    }

    private Color fill(char stage) {
        String[] light = {"#cfe3ff", "#d8f0d0", "#ffe3b3", "#ead7ff", "#c9eef0", "#e4e6ea", "#ffd0cc"};
        String[] darkC = {"#28466f", "#2f5a2a", "#6b4a12", "#4d3570", "#1f5b60", "#3a3f46", "#6e2b26"};
        int i = switch (stage) {
            case 'F' -> 0;
            case 'D' -> 1;
            case 'X' -> 2;
            case 'M' -> 3;
            case 'W' -> 4;
            case '-' -> 5;
            default -> 6;
        };
        return Color.web(dark ? darkC[i] : light[i]);
    }
}
