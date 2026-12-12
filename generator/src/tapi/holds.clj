(ns tapi.holds
  "Which C functions make one object hold another. tapi.gen reads this
  table and nothing else: after a listed function returns, generated code
  roots the argument's handle in the holder's handle
  (tapi.ownership/hold-after!), so a handler on the argument that captures
  the holder does not keep the holder alive. Programs never call anything
  for this; it is why

      (widget/add-controller! row
        (doto (gesture-click/new)
          (gesture-click/connect-pressed! (fn [& _] (select! row)))))

  frees `row` once it leaves its parent, as a plain button inside it
  would be. Without the entry, GTK's reference to the controller would
  make its handle a global root, the handler would keep `row`, and `row`
  would keep the controller: a cycle through C, never freed. PyGObject and
  gjs have that cycle, and tell their users to disconnect handlers.

  Entries are {C function, the GIR parameter it holds}. The holder is the
  instance (`self`) of a method, and the new object of a constructor.

  Who may be listed. Rooting a handle in its holders is safe only when C
  keeps the object nowhere else: once every listed holder is gone, Tapi
  takes the object to be unreachable, and if some other C owner still
  had it, its handle would be collected and its handlers would stop
  running. So an object goes here only when, in practice, only its
  holders keep it: an event controller (one widget), a layout manager,
  shortcuts in their controller, a list item factory (a view, a drop-down,
  a column, often more than one: every holder counts), an action in its
  map, an action group inserted into widgets, a text view's buffer, an
  Adw breakpoint or toast. Models, adjustments, menus, files, textures and
  icons are shared with objects Tapi cannot see (a sort model wrapping a
  list store, a scrollbar sharing a scrolled window's adjustment), so they
  stay global roots: a cycle through one of them is not freed, and nothing
  that works breaks. See the README, \"Lifetimes\".

  GIR does not say which functions keep their arguments, so this table is
  kept by hand. `jolt -A:dev run -m holds-check` lists the callables of the
  system's GIR files that take an object of a kind listed here and are not
  in the table: check it after the GIR files change."
  )

(def params
  {;; Event controllers: a widget holds each one added to it
   "gtk_widget_add_controller"            "controller"
   ;; A widget's layout manager
   "gtk_widget_set_layout_manager"        "layout_manager"
   ;; Shortcuts in a shortcut controller
   "gtk_shortcut_controller_add_shortcut" "shortcut"
   ;; Actions in an action map (an application, a window, a group)
   "g_action_map_add_action"              "action"
   ;; Action groups, inserted into widgets or given to a pad controller
   "gtk_widget_insert_action_group"       "group"
   "gtk_pad_controller_new"               "group"
   ;; List item factories, whose setup and bind handlers often capture
   ;; the view they fill
   "gtk_list_view_new"                    "factory"
   "gtk_list_view_set_factory"            "factory"
   "gtk_list_view_set_header_factory"     "factory"
   "gtk_grid_view_new"                    "factory"
   "gtk_grid_view_set_factory"            "factory"
   "gtk_column_view_column_new"           "factory"
   "gtk_column_view_column_set_factory"   "factory"
   "gtk_column_view_set_row_factory"      "factory"
   "gtk_column_view_set_header_factory"   "factory"
   "gtk_drop_down_set_factory"            "factory"
   "gtk_drop_down_set_list_factory"       "factory"
   "gtk_drop_down_set_header_factory"     "factory"
   "adw_combo_row_set_factory"            "factory"
   "adw_combo_row_set_list_factory"       "factory"
   "adw_combo_row_set_header_factory"     "factory"
   ;; A text view's buffer, whose changed handler often captures the view
   "gtk_text_view_new_with_buffer"        "buffer"
   "gtk_text_view_set_buffer"             "buffer"
   ;; Adw breakpoints, held by the window, dialog or bin they apply to
   "adw_application_window_add_breakpoint" "breakpoint"
   "adw_window_add_breakpoint"            "breakpoint"
   "adw_dialog_add_breakpoint"            "breakpoint"
   "adw_breakpoint_bin_add_breakpoint"    "breakpoint"
   ;; Adw toasts, held until dismissed
   "adw_toast_overlay_add_toast"          "toast"
   "adw_preferences_dialog_add_toast"     "toast"})

(def kinds
  "The GIR types whose holders this table lists, for holds-check: a new
  callable taking one of them (or a subclass) is probably a new entry."
  #{"Gtk.EventController" "Gtk.LayoutManager" "Gtk.Shortcut" "Gio.Action"
    "Gio.ActionGroup" "Gtk.ListItemFactory" "Gtk.TextBuffer" "Adw.Breakpoint"
    "Adw.Toast"})

(def not-holding
  "Callables that take an object of a listed kind without keeping it: not
  entries, and not reported by holds-check."
  #{"gtk_widget_remove_controller" "gtk_shortcut_controller_remove_shortcut"
    "adw_breakpoint_bin_remove_breakpoint" "gtk_gesture_group"
    "gtk_gesture_is_grouped_with"
    ;; D-Bus holds the group for the connection's export: Tapi cannot see it
    "g_dbus_connection_export_action_group"})
