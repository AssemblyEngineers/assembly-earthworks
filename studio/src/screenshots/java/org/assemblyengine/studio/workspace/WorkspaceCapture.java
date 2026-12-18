package org.assemblyengine.studio.workspace;

import java.awt.Toolkit;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.ElementCells;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.workspace.drawing.ExtensionCommand;
import org.assemblyengine.studio.workspace.inspector.DesignMessages;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.ReportedStop;
import org.assemblyengine.studio.workspace.site.ElementSelection;

/// Mounts module registrations in Studio's real toolbar and inspector without a world or engine
/// process.
public final class WorkspaceCapture implements ActionContext, AutoCloseable {
  private final SiteActions actions = new SiteActions();
  private final WorkspaceToolbar toolbar =
      new WorkspaceToolbar("Earthworks", WorkspaceToolbar.Mode.LOCAL, this);
  private final ElementSelection selection = new ElementSelection();
  private final ElementInspector inspector;
  private final DesignMessages messages;
  private List<ReportedStop> stops = List.of();
  private List<String> fits = List.of("berm");

  /// Uses the host's namespaced command ids and declared toolbar order.
  public WorkspaceCapture(
      Map<String, Contributions.Action> registered,
      Map<String, Viewport.Tool> tools,
      Contributions.ToolbarGroup group,
      List<Contributions.InspectorSection> sections) {
    var language = language();
    inspector =
        new ElementInspector(
            language,
            new SchematicView(),
            selection,
            new WorkspaceClient(ServeChannel.over(language)),
            (edit, done) -> {
              throw new AssertionError("The capture does not write settings");
            },
            this::run,
            true);
    inspector.hideTitle();
    messages =
        new DesignMessages(
            inspector,
            _ -> {},
            language,
            null,
            selection,
            (_, _) -> {},
            name -> name.equals("grade") ? stops : List.of(),
            (_, _) -> {},
            _ -> {});

    for (var action : registered.values())
      actions.register(
          SiteActions.SiteAction.of(id(action.id()), action.title(), action.run())
              .availableWhen(() -> action.unavailableReason().get().orElse(null)));
    for (var tool : tools.values())
      actions.register(
          SiteActions.SiteAction.of(
                  id(tool.actionId()),
                  tool.title(),
                  () -> {
                    throw new AssertionError("This capture does not start worker sessions");
                  })
              .availableWhen(() -> tool.unavailableReason().get().orElse(null)));
    var commands =
        group.actionIds().stream()
            .map(command -> toolbarCommand(command, registered, tools))
            .toList();
    toolbar.extensionGroups(
        List.of(new WorkspaceToolbar.ExtensionGroup("earthworks", group.title(), commands)));
    for (var section : sections)
      inspector.extensionSection(
          section.id(),
          "earthworks",
          section.title(),
          section.content().get(),
          section.stateLine(),
          section.message());
    selection.select("grade");
    settleForm();
  }

  /// Carries the module registrations through the real toolbar renderer.
  private static ExtensionCommand toolbarCommand(
      String command, Map<String, Contributions.Action> actions, Map<String, Viewport.Tool> tools) {
    var tool = tools.get(command);
    if (tool != null)
      return new ExtensionCommand(
          id(command), tool.title(), tool.description(), tool.icon(), null, () -> false);
    var action = actions.get(command);
    return new ExtensionCommand(
        id(command),
        action.title(),
        action.description(),
        action.icon().orElse(null),
        action.shortcut().orElse(null),
        null);
  }

  public static String id(String command) {
    return ModuleContext.actionId("earthworks", command);
  }

  /// Returns the docked Inspector, including element facts, the extension and the generated form.
  public JComponent inspector() {
    return inspector;
  }

  /// Supplies a long Landforms to fit list to check the host's scrolling.
  public void fits(List<String> names) {
    fits = names;
    inspector.refresh();
    settleForm();
  }

  /// Exercises the actual Inspector stop card with a stop from a runtime without subjects.
  public void showStop(String reason, boolean earlierDesign) {
    var cell = new Point(4, -60, 6);
    var stop = new JobClient.Stop(reason, new Span(cell, cell));
    stops = List.of(new ReportedStop(stop, true, earlierDesign));
    messages.refresh();
  }

  public void showStopDetails() {
    messages.toggleDetails();
  }

  /// Keeps the established legacy-file failure capture independent of the preceding solver stop.
  public void clearStop() {
    stops = List.of();
    messages.refresh();
  }

  /// The real Inspector posts its finished members request back to the event thread.
  private static void settleForm() {
    var loop = Toolkit.getDefaultToolkit().getSystemEventQueue().createSecondaryLoop();
    SwingUtilities.invokeLater(loop::exit);
    if (!loop.enter()) throw new AssertionError("Could not lay out the generated settings");
  }

  private LanguageServer language() {
    var unavailable = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (_, method, args) ->
                switch (method.getName()) {
                  case "state" -> LanguageServer.State.READY;
                  case "elements" ->
                      List.of(
                          new Element(
                              "grade",
                              "earthwork",
                              "earthworks",
                              "grade.ae",
                              0,
                              12,
                              new Box(4, -64, 4, 10, -56, 10)),
                          new Element("berm", "landform", "earthworks", "grade.ae", 14, 18, null));
                  case "elementsSnapshot" -> Optional.of("0".repeat(64));
                  case "fileVersions" -> Map.of("grade.ae", 1);
                  case "elementCells" ->
                      Optional.of(
                          new ElementCells(
                              "grade",
                              Map.of("grade.ae", 1),
                              List.of(new Run(-60, 6, 4, 7, "write", "minecraft:dirt"))));
                  case "request" -> CompletableFuture.completedFuture(reply((String) args[0]));
                  default -> method.invoke(unavailable, args);
                });
  }

  /// Passes the example design's member values through the host's real schema and form.
  private Map<String, Object> reply(String method) {
    var result = new LinkedHashMap<String, Object>();
    result.put("snapshot", "0".repeat(64));
    result.put("compile", 1L);
    result.put("versions", Map.of("grade.ae", 1L));
    result.put("stale", false);
    switch (method) {
      case "ae/workspace/members" -> {
        result.put(
            "element", Map.of("name", "grade", "kind", "earthwork", "component", "earthworks"));
        result.put("members", members());
      }
      case "ae/workspace/settings" -> result.put("groups", List.of());
      default -> throw new AssertionError(method);
    }
    return result;
  }

  /// Gives the real form representative shapes, named references and presentation facts.
  private List<Map<String, Object>> members() {
    var areas =
        member(
            "areas", "RECORDS", List.of(field("box", "BOX")), List.of(Map.of("box", box(4, 10))));
    areas.put("label", "Areas");
    areas.put("singular", "Area");
    var level = field("level", "INTEGER");
    level.put("label", "Pad level");
    level.put("coordinate", "y");
    var pads =
        member(
            "pads",
            "RECORDS",
            List.of(field("box", "BOX"), level),
            List.of(Map.of("box", box(6, 7), "level", -60L)));
    pads.put("label", "Pads");
    pads.put("singular", "Pad");

    var references = member("fits", "ELEMENTS", List.of(), fits);
    references.put("label", "Landforms to fit");
    references.put("singular", "Landform");
    var heightLimit = member("max_change", "INTEGER", List.of(), null);
    heightLimit.put("label", "Height change limit");
    return List.of(areas, pads, references, heightLimit);
  }

  private static Map<String, Object> field(String name, String type) {
    var field = new LinkedHashMap<String, Object>();
    field.put("name", name);
    field.put("type", type);
    field.put("words", null);
    return field;
  }

  private static Map<String, Object> box(long min, long max) {
    return Map.of("min", List.of(min, -64L, min), "max", List.of(max, -56L, max));
  }

  /// A written value has a range in the fixture's effective design text.
  private static Map<String, Object> member(
      String name, String type, List<Map<String, Object>> fields, Object value) {
    var member = field(name, type);
    member.put("presence", "optional");
    member.put("fields", fields.isEmpty() ? null : fields);
    member.put("value", value);
    member.put(
        "range",
        value == null
            ? null
            : Map.of(
                "start", Map.of("line", 1L, "character", 2L),
                "end", Map.of("line", 1L, "character", 3L)));
    return member;
  }

  public void refresh() {
    toolbar.refreshExtensionAvailability();
  }

  @Override
  public String commandLine(String id) {
    return null;
  }

  @Override
  public void status(String text) {
    throw new AssertionError(text);
  }

  @Override
  public void run(String id) {
    actions.run(id);
  }

  @Override
  public SiteActions siteActions() {
    return actions;
  }

  @Override
  public String unavailableReason(String id) {
    return actions.has(id) ? actions.unavailableReason(id) : null;
  }

  @Override
  public void close() {
    inspector.dispose();
    actions.close();
  }
}
