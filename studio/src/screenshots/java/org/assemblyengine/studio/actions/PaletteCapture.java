package org.assemblyengine.studio.actions;

import java.awt.event.ActionEvent;
import javax.swing.KeyStroke;

/// Dispatches a registered extension action through the palette's Enter binding.
public final class PaletteCapture {
  private PaletteCapture() {}

  public static void choose(ActionContext context, String id) {
    var picker = CommandPalette.createPicker(context);
    var list = picker.results();
    for (int i = 0; i < list.getModel().getSize(); i++) {
      if (!list.getModel().getElementAt(i).id().equals(id)) continue;
      list.setSelectedIndex(i);
      var search = picker.search();
      Object binding = search.getInputMap().get(KeyStroke.getKeyStroke("ENTER"));
      search
          .getActionMap()
          .get(binding)
          .actionPerformed(new ActionEvent(search, ActionEvent.ACTION_PERFORMED, "ENTER"));
      return;
    }
    throw new AssertionError("Missing palette action " + id);
  }
}
