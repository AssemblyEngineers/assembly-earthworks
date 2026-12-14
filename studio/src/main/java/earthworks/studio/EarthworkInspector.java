package earthworks.studio;

import earthworks.studio.EarthworkOverlay.Terrain;
import earthworks.studio.SolveStops.Attempt;
import earthworks.studio.SolveStops.Status;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.geom.Path2D;
import java.util.List;
import java.util.Optional;
import javax.swing.AbstractButton;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.text.DefaultCaret;
import javax.swing.text.View;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Contributions.SolveStanding;
import org.assemblyengine.studio.api.Contributions.SolveStatus;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.Tokens;
import org.assemblyengine.studio.api.Workspace;

/// Keeps the solve state and its counts together without hiding the Solve action.
final class EarthworkInspector {
  static final String LEGACY_SUMMARY = "Archive the old-format ground in .ae/stores/earthworks.";
  private static final String KEEP_CURRENT =
      "Keep the saved solution and its current ground in data/ in place.";
  static final String ARCHIVE_COMMAND =
      "test ! -e .ae/earthworks-saved-ground-archive && "
          + "test ! -L .ae/earthworks-saved-ground-archive && "
          + "mv .ae/stores/earthworks .ae/earthworks-saved-ground-archive";
  private static final String FAILED_SUMMARY =
      "Earthworks could not read the files for this solve.";

  private final Tokens tokens;
  private final Contributions.Action solve;
  private final JPanel volumes = new JPanel();
  private final JTextArea solveState = prose();
  private final JTextArea solveOutcome = prose(new WarningHeading());
  private final JTextArea solveNote = prose();
  private final JTextArea solveDetail = prose();
  private final Column repair = new Column();
  private final JPanel repairActions = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
  private final JToggleButton detailToggle = new JToggleButton("Details");
  private final JButton copyReport;
  private final JButton copyCommand;
  private final JButton showFolder;
  private final JButton rollbackReceipt;
  private final SolveContent solveContent = new SolveContent();
  private final Controls.FormRow solveRow;
  private final JButton solveButton;
  private final Column stateLine = new Column();
  private final Column panel = new Column();
  private String countsDescription = "";
  private Snapshot previous;
  private Optional<SolveStatus> solveStatus = Optional.empty();

  /// One presentation snapshot: a saved or proposed projection may be unavailable.
  record Snapshot(
      SelectedEarthwork selection,
      FrozenSurface surface,
      Terrain terrain,
      Attempt attempt,
      String groundIssue,
      List<String> notices) {}

  EarthworkInspector(
      Controls controls,
      Tokens tokens,
      Contributions.Action solve,
      Runnable openFolder,
      Runnable copyArchiveCommand,
      Runnable openRollbackReceipt) {
    this.tokens = tokens;
    this.solve = solve;
    solveRow = controls.row("", solveContent);
    solveButton = compactButton(solve.title());
    copyReport = compactButton("Copy");
    copyCommand = compactButton("Copy archive command");
    showFolder = compactButton("Show folder");
    rollbackReceipt = compactButton("Open receipt");
    ((FlowLayout) repairActions.getLayout()).setHgap(tokens.size("space-4"));
    detailToggle.putClientProperty(
        "JComponent.minimumHeight", tokens.size("control-height-compact"));
    detailToggle.putClientProperty("JComponent.minimumWidth", 0);
    link(detailToggle);
    link(showFolder);
    solveButton.setActionCommand(solve.id());
    solveButton.addActionListener(_ -> solve.run().run());

    solveButton.setName("earthworks-solve");
    solveState.setName("earthworks-solve-state");
    solveOutcome.setName("earthworks-solve-outcome");
    solveOutcome.setMargin(new Insets(0, tokens.size("icon-sm") + tokens.size("space-4"), 0, 0));
    volumes.setName("earthworks-terrain-caption");
    volumes.setLayout(new BoxLayout(volumes, BoxLayout.X_AXIS));
    volumes.setOpaque(false);
    solveContent.add(solveState);
    solveContent.add(volumes);
    solveRow.setMeta(solveButton);
    solveRow.component().setName("earthworks-solve-row");
    stateLine.add(solveRow.component());
    solveNote.setName("earthworks-solve-note");
    solveDetail.setName("earthworks-solve-details");
    detailToggle.setName("earthworks-solve-details-toggle");
    detailToggle.setActionCommand("solve.details");
    detailToggle.addActionListener(_ -> showDetails(detailToggle.isSelected()));
    showFolder.setActionCommand("solve.show-folder");
    showFolder.addActionListener(_ -> openFolder.run());
    copyCommand.setActionCommand("solve.copy-command");
    copyCommand.addActionListener(_ -> copyArchiveCommand.run());
    rollbackReceipt.setActionCommand("solve.open-receipt");
    rollbackReceipt.addActionListener(_ -> openRollbackReceipt.run());
    copyReport.setActionCommand("solve.copy-report");
    copyReport.addActionListener(_ -> copy(solveDetail.getText()));
    repairActions.setOpaque(false);
    repairActions.add(rollbackReceipt);
    repairActions.add(copyCommand);
    repairActions.add(showFolder);
    repairActions.add(detailToggle);
    repairActions.add(copyReport);
    repair.setName("earthworks-solve-message");
    repair.add(solveOutcome);
    repair.add(solveNote);
    repair.add(repairActions);
    repair.add(solveDetail);
    repair.setVisible(false);
  }

  Optional<SolveStatus> solveStatus() {
    return solveStatus;
  }

  List<Contributions.Action> repairCommands() {
    return List.of(
        repairCommand(
            detailToggle, "Solve details", "Show the original solver report or recovery command."),
        repairCommand(showFolder, "Show folder", "Open the old saved ground folder."),
        repairCommand(
            copyCommand,
            "Copy archive command",
            "Copy the command for archiving the old saved ground."),
        repairCommand(
            rollbackReceipt,
            "Open receipt",
            "Open the apply receipt or copy its roll back command."),
        repairCommand(copyReport, "Copy solve report", "Copy the solver's exact report."));
  }

  private Contributions.Action repairCommand(
      AbstractButton button, String title, String description) {
    return new Contributions.Action(
        button.getActionCommand(),
        title,
        description,
        Optional.empty(),
        Optional.empty(),
        () ->
            repair.isVisible() && button.isVisible()
                ? Optional.empty()
                : Optional.of("Select an earthwork that offers this repair."),
        () -> button.doClick(0));
  }

  JPanel panel() {
    return panel;
  }

  JPanel stateLine() {
    return stateLine;
  }

  JPanel repair() {
    return repair;
  }

  /// The host owns scrolling. Each column measures its contents at the host viewport's width,
  /// including lines that wrap only when the inspector gets narrow.
  @SuppressWarnings("serial")
  private final class Column extends JPanel {
    Column() {
      super(null);
      setOpaque(false);
      setAlignmentX(Component.LEFT_ALIGNMENT);
    }

    @Override
    public Dimension getPreferredSize() {
      int width = availableWidth();
      return new Dimension(width, heightAt(width));
    }

    @Override
    public Dimension getMinimumSize() {
      return new Dimension(0, heightAt(availableWidth()));
    }

    /// Use the viewport rather than the last assigned width during a resize.
    private int availableWidth() {
      var viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, this);
      if (viewport != null && viewport.getWidth() > 0) {
        int width = viewport.getWidth();
        for (Container p = getParent(); p != viewport; p = p.getParent()) {
          var insets = p.getInsets();
          width -= insets.left + insets.right;
        }
        return Math.max(1, width);
      }
      return getWidth() > 0 ? getWidth() : tokens.size("dock-navigation-min-width");
    }

    private int heightAt(int width) {
      int height = 0;
      for (var child : getComponents()) if (child.isVisible()) height += rowHeight(child, width);
      return height;
    }

    @Override
    public void doLayout() {
      int width = getWidth();
      int y = 0;
      for (var child : getComponents()) {
        if (!child.isVisible()) continue;
        int height = rowHeight(child, width);
        child.setBounds(0, y, width, height);
        y += height;
      }
    }
  }

  private int rowHeight(Component child, int width) {
    return switch (child) {
      case Column column -> column.heightAt(width);
      case JTextArea text -> textHeight(text, width);
      default -> child.getPreferredSize().height;
    };
  }

  /// Counts leave the line when narrow; the status keeps them in its accessible name.
  @SuppressWarnings("serial")
  private final class SolveContent extends JPanel {
    SolveContent() {
      super(null);
      setOpaque(false);
    }

    @Override
    public Dimension getPreferredSize() {
      return new Dimension(
          stateWidth(), solveState.getFontMetrics(solveState.getFont()).getHeight());
    }

    @Override
    public Dimension getMinimumSize() {
      return new Dimension(0, solveState.getFontMetrics(solveState.getFont()).getHeight());
    }

    /// The counts leave the line when it is narrow, and then say nothing of their own: the status
    /// carries them in its accessible name. A hidden panel still in the accessible children would
    /// read "Last solve" for a line that shows only the status.
    @Override
    public javax.accessibility.AccessibleContext getAccessibleContext() {
      if (accessibleContext == null) {
        accessibleContext =
            new AccessibleJPanel() {
              @Override
              public int getAccessibleChildrenCount() {
                return showing().size();
              }

              @Override
              public javax.accessibility.Accessible getAccessibleChild(int index) {
                var children = showing();
                return index >= 0 && index < children.size() ? children.get(index) : null;
              }
            };
      }
      return accessibleContext;
    }

    private List<javax.accessibility.Accessible> showing() {
      var children = new java.util.ArrayList<javax.accessibility.Accessible>();
      for (var child : getComponents()) {
        if (child.isVisible() && child instanceof javax.accessibility.Accessible accessible)
          children.add(accessible);
      }
      return children;
    }

    @Override
    public void doLayout() {
      place(getWidth(), true);
    }

    private int place(int width, boolean layout) {
      int gap = tokens.size("space-8");
      var counts = volumes.getPreferredSize();
      int statusWidth = stateWidth();

      boolean showCounts = counts.width > 0 && counts.width + gap + statusWidth <= width;
      int state = Math.min(statusWidth, width);
      int statusHeight = solveState.getFontMetrics(solveState.getFont()).getHeight();
      if (layout) {
        solveState.setBounds(0, 0, state, statusHeight);
        volumes.setVisible(showCounts);
        if (showCounts)
          volumes.setBounds(
              state + gap, (statusHeight - counts.height) / 2, counts.width, counts.height);
      }
      return statusHeight;
    }

    private int stateWidth() {
      var insets = solveState.getInsets();
      return solveState.getFontMetrics(solveState.getFont()).stringWidth(solveState.getText())
          + insets.left
          + insets.right
          + tokens.size("space-2");
    }
  }

  /// Swing's wrapped text needs its width before the host asks how tall the section should be.
  private static int textHeight(JTextArea text, int width) {
    var insets = text.getInsets();
    var view = text.getUI().getRootView(text);
    view.setSize(Math.max(1, width - insets.left - insets.right), Float.MAX_VALUE);
    return (int) Math.ceil(view.getPreferredSpan(View.Y_AXIS)) + insets.top + insets.bottom;
  }

  /// No saved heights are reported as zero, and no successful solve erases an engine diagnostic.
  void render(Snapshot view) {
    updateSolve(view);
    updateOutcome(view);
    if (previous == null
        || previous.surface() != view.surface()
        || previous.terrain() != view.terrain()
        || previous.attempt().status().dimCounts() != view.attempt().status().dimCounts()) {
      var counts =
          view.attempt().status().dimCounts() && view.terrain() == Terrain.CURRENT
              ? Terrain.LAST_SOLVE
              : view.terrain();
      updateVolumes(view.surface(), counts);
    }
    describeCounts();
    if (previous == null || !previous.notices().equals(view.notices())) {
      panel.removeAll();
      for (String message : view.notices()) row(panel, message, "ui-small", "text-secondary");
    }
    previous = view;
    repair.revalidate();
    repair.repaint();
    panel.revalidate();
    panel.repaint();
    stateLine.revalidate();
    stateLine.repaint();
  }

  private void updateOutcome(Snapshot view) {
    var status = view.attempt().status();
    boolean legacy = status == Status.UNAVAILABLE;
    boolean failed = status == Status.FAILED;
    var receipt = legacy ? legacyReceipt(view.selection()) : null;
    String headline =
        legacy
            ? legacyHeadline(receipt)
            : failed ? failureHeadline(view.attempt().detail()) : view.groundIssue();
    String note = legacy ? legacyNote(view.selection(), receipt) : "";
    String detail =
        receipt instanceof SiteFiles.Applied applied
            ? applied.rollbackCommand().orElse("")
            : legacy ? ARCHIVE_COMMAND : failed ? view.attempt().detail() : "";
    boolean changed =
        !headline.equals(solveOutcome.getText())
            || !note.equals(solveNote.getText())
            || !detail.equals(solveDetail.getText());
    if (changed) {
      solveOutcome.setText(headline);
      solveNote.setText(note);
      solveDetail.setText(detail);
    }
    solveOutcome.setVisible(!headline.isEmpty());
    solveOutcome.setFont(tokens.type("ui-small"));
    solveOutcome.setForeground(tokens.color("warning-text"));
    solveNote.setFont(tokens.type("ui-small"));
    solveNote.setForeground(tokens.color("text-primary"));
    solveNote.setVisible(legacy);
    solveDetail.setFont(tokens.type("code"));
    solveDetail.setForeground(tokens.color("text-secondary"));
    showFolder.setForeground(tokens.color("accent-text"));
    detailToggle.setForeground(tokens.color("accent-text"));
    repairActions.setVisible(legacy || !detail.isBlank());
    detailToggle.setVisible(!detail.isBlank());
    showFolder.setVisible(legacy);
    rollbackReceipt.setVisible(receipt instanceof SiteFiles.Applied);
    copyCommand.setVisible(legacy && !(receipt instanceof SiteFiles.Applied));
    if (changed) showDetails(false);
    repair.setVisible(view.selection() != null && !headline.isEmpty());
  }

  static SiteFiles.AppliedReceipt legacyReceipt(SelectedEarthwork selection) {
    return selection == null
        ? new SiteFiles.Unknown()
        : selection.legacyReceipt().orElseGet(SiteFiles.Unknown::new);
  }

  static String legacyHeadline(SiteFiles.AppliedReceipt receipt) {
    return switch (receipt) {
      case SiteFiles.Applied _ -> "This earthwork's earlier changes are still in the world.";
      case SiteFiles.NotApplied _ -> LEGACY_SUMMARY;
      case SiteFiles.Unknown _ -> "No record of whether these changes were applied.";
    };
  }

  /// Never asks a builder to recapture terrain that still contains earlier earthwork changes.
  private static String legacyNote(SelectedEarthwork selection, SiteFiles.AppliedReceipt receipt) {
    return switch (receipt) {
      case SiteFiles.Applied _ ->
          "Roll back those changes first. Then archive the old-format ground in .ae/stores/earthworks and solve again.";
      case SiteFiles.NotApplied _ ->
          selection != null && selection.solveState().orElse(null) == Workspace.SolveState.ABSENT
              ? "Solve again after archiving. The next solve captures the ground fresh."
              : KEEP_CURRENT;
      case SiteFiles.Unknown _ ->
          "If earlier changes are still in the world, roll them back first. Archive the old-format ground in .ae/stores/earthworks before solving again.";
    };
  }

  private static String failureHeadline(String detail) {
    return detail.contains("IOException") || detail.contains("solver store")
        ? FAILED_SUMMARY
        : "The solve could not finish. See Details before trying again.";
  }

  private void showDetails(boolean expanded) {
    detailToggle.setSelected(expanded);
    solveDetail.setVisible(expanded);
    copyReport.setVisible(expanded && !showFolder.isVisible());
    repair.revalidate();
    repair.repaint();
  }

  static void copy(String text) {
    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
  }

  /// Theme changes rebuild labels, but leave the focused action mounted.
  void themeChanged() {
    previous = null;
  }

  /// The engine owns the solve state; a pending answer has no status text.
  private void updateSolve(Snapshot view) {
    var selection = view.selection();
    solveRow.component().setVisible(selection != null);
    if (selection == null) {
      solveStatus = Optional.empty();
      return;
    }
    var attempt = view.attempt().status();
    var standing = attempt.standing;
    if (standing == null && selection.solveState().isPresent()) {
      standing =
          switch (selection.solveState().orElseThrow()) {
            case CURRENT -> SolveStanding.SOLVED;
            case ABSENT, STALE, INVALID -> SolveStanding.NEEDS_SOLVE;
          };
    }
    solveStatus =
        standing == null
            ? Optional.empty()
            : Optional.of(
                new SolveStatus(
                    selection.name(),
                    standing,
                    Optional.of(solve.id()),
                    attempt == Status.UNAVAILABLE || attempt == Status.FAILED
                        ? Optional.of(detailToggle.getActionCommand())
                        : Optional.empty(),
                    Optional.empty()));
    String status = standing == null ? "" : standing.label();
    if (!status.equals(solveState.getText())) {
      solveState.setText(status);
      solveState.getAccessibleContext().setAccessibleName(status);
      solveState.setToolTipText(status);
    }
    solveState.setFont(tokens.type("ui-body"));
    solveState.setForeground(
        tokens.color(view.attempt().status().warning() ? "warning-text" : "text-primary"));

    var unavailable = solve.unavailableReason().get();
    solveButton.setFont(tokens.type("ui-body"));
    solveButton.setEnabled(unavailable.isEmpty());
    solveButton.setToolTipText(unavailable.orElse(solve.description()));
  }

  /// Keeps pane actions at their token height and the width of their text.
  private JButton compactButton(String title) {
    var button = new JButton(title);
    int padding = tokens.size("space-6");
    button.setMargin(new Insets(0, padding, 0, padding));
    button.putClientProperty("JComponent.minimumHeight", tokens.size("control-height-compact"));
    button.putClientProperty("JComponent.minimumWidth", 0);
    return button;
  }

  private static void link(javax.swing.AbstractButton control) {
    control.putClientProperty("JButton.buttonType", "borderless");
    control.setBorderPainted(false);
    control.setContentAreaFilled(false);
  }

  /// The swatch, label and tabular value keep their natural width even in a wide inspector.
  private void updateVolumes(FrozenSurface surface, Terrain terrain) {
    volumes.removeAll();
    countsDescription = "";
    if (surface == null) return;
    boolean stale = terrain == Terrain.LAST_SOLVE;
    String qualifier = stale ? "Last solve, before your changes: " : "";
    countsDescription =
        qualifier + "cut " + volumeWords(surface.cut()) + ", fill " + volumeWords(surface.fill());
    if (stale) {
      volumes.add(volumeLabel("· Last solve:"));
      volumes.add(Box.createHorizontalStrut(tokens.size("space-4")));
    } else if (terrain == Terrain.PROPOSED) {
      volumes.add(volumeLabel("Proposed:"));
      volumes.add(Box.createHorizontalStrut(tokens.size("space-4")));
    }
    volumes.add(volume(EarthworkOverlay.CUT_LABEL, terrain.cut, surface.cut(), stale));
    volumes.add(Box.createHorizontalStrut(tokens.size("space-4")));
    volumes.add(volumeLabel("·"));
    volumes.add(Box.createHorizontalStrut(tokens.size("space-4")));
    volumes.add(volume(EarthworkOverlay.FILL_LABEL, terrain.fill, surface.fill(), stale));
  }

  private static String volumeWords(long count) {
    return count + (count == 1 ? " cell" : " cells");
  }

  private void describeCounts() {
    String status = solveState.getText();
    String description = countsDescription.isEmpty() ? status : status + ". " + countsDescription;
    solveState.getAccessibleContext().setAccessibleName(description);
    solveState.setToolTipText(description);
    volumes.getAccessibleContext().setAccessibleName(countsDescription);
    volumes.setToolTipText(countsDescription);
  }

  private JPanel volume(String operation, String token, long count, boolean stale) {
    var fact = new JPanel();
    fact.setLayout(new BoxLayout(fact, BoxLayout.X_AXIS));
    fact.setOpaque(false);
    int gap = tokens.size("space-4");
    var label = volumeLabel(operation);
    label.setForeground(tokens.color(stale ? "text-secondary" : "text-primary"));
    label.setIcon(new Swatch(tokens.color(token), tokens.size("icon-sm")));
    label.setIconTextGap(gap);
    var value = new JLabel(Long.toString(count));
    value.setFont(tokens.type("numeric"));
    value.setForeground(tokens.color(stale ? "text-secondary" : "text-primary"));
    value.getAccessibleContext().setAccessibleName(count + (count == 1 ? " cell" : " cells"));

    fact.add(label);
    fact.add(Box.createHorizontalStrut(gap));
    fact.add(value);
    fact.add(Box.createHorizontalStrut(gap));
    var unit = volumeLabel(count == 1 ? "cell" : "cells");
    unit.setForeground(value.getForeground());
    unit.getAccessibleContext().setAccessibleName("");
    fact.add(unit);
    return fact;
  }

  private JLabel volumeLabel(String text) {
    var label = new JLabel(text);
    label.setFont(tokens.type("ui-small"));
    label.setForeground(tokens.color("text-secondary"));
    return label;
  }

  /// Colors match the overlay's labeled cut and fill shapes.
  private record Swatch(Color color, int size) implements Icon {
    @Override
    public int getIconWidth() {
      return size;
    }

    @Override
    public int getIconHeight() {
      return size;
    }

    @Override
    public void paintIcon(Component owner, Graphics graphics, int x, int y) {
      graphics.setColor(color);
      graphics.fillRect(x, y, size, size);
    }
  }

  /// The same non-colour warning cue used for a stopped solve.
  @SuppressWarnings("serial")
  private final class WarningHeading extends JTextArea {
    @Override
    protected void paintComponent(Graphics original) {
      super.paintComponent(original);
      var graphics = (Graphics2D) original.create();
      try {
        graphics.setColor(getForeground());
        graphics.setRenderingHint(
            java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
        double size = tokens.size("icon-sm");
        double stroke = tokens.size("stroke-hairline");
        graphics.setStroke(new java.awt.BasicStroke((float) stroke));
        double middle = size / 2;
        double baseline = size - stroke;
        var outline = new Path2D.Double();
        outline.moveTo(middle, stroke);
        outline.lineTo(size - stroke, baseline);
        outline.lineTo(stroke, baseline);
        outline.closePath();
        outline.moveTo(middle, size * .36);
        outline.lineTo(middle, size * .59);
        outline.moveTo(middle, size * .73);
        outline.lineTo(middle, size * .78);
        graphics.draw(outline);
      } finally {
        graphics.dispose();
      }
    }
  }

  private void row(JPanel parent, String text, String font, String color) {
    var label = prose();
    label.setText(text);
    label.setFont(tokens.type(font));
    label.setForeground(tokens.color(color));
    label.setAlignmentX(Component.LEFT_ALIGNMENT);
    label.setToolTipText(text);
    parent.add(label);
  }

  private static JTextArea prose() {
    return prose(new JTextArea());
  }

  private static JTextArea prose(JTextArea label) {
    label.setEditable(false);
    label.setFocusable(false);
    // A status or finding update should never scroll the host's inspector to this text.
    ((DefaultCaret) label.getCaret()).setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
    label.setOpaque(false);
    label.setMargin(new Insets(0, 0, 0, 0));
    label.setLineWrap(true);
    label.setWrapStyleWord(true);
    return label;
  }
}
