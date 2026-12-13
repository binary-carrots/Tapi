# Tapi roadmap

Status as of interfaces. What is left comes
first; what is done is summed up at the end, with the details (how, what
was measured, what was rejected) in [DONE.md](DONE.md). Coverage numbers
are in [SUPPORT.md](SUPPORT.md).

## Tests

Everything under Done has tests. Prefix `xvfb-run -a` to the ones that
need a display when there is none.

| Command | Checks | Display |
| --- | --- | --- |
| `jolt -A:dev run -m runner` | 129 tests, 6924 assertions | no |
| `jolt -A:dev run -m it.gtk-smoke` | 158 | yes |
| `jolt -A:dev run -m it.gtk-leaks` | 42 | yes |
| `jolt -A:dev run -m it.gtk-callbacks` | 40 | yes |
| `jolt -A:dev run -m it.gtk-classes` | 33 | yes |
| `jolt -A:dev run -m it.editor` | 30 | yes |
| `jolt -A:dev run -m it.gtk-templates` | 43 | yes |
| `jolt -A:dev run -m it.gtk-signals` | 27 | yes |
| `jolt -A:dev run -m it.gtk-interfaces` | 23 | yes |
| `jolt -A:dev run -m it.gtk-vfuncs` | 20 | yes |
| `jolt -A:dev run -m it.gtk-actions` | 87 | yes |
| `jolt -A:dev run -m it.gtk-structs` | 28 | yes |
| `jolt -A:dev run -m it.gtk-containers` | 20 | yes |
| `jolt -A:dev run -m it.gtk-cairo` | 43 | yes |
| `jolt -A:dev run -m it.gtk-holds` | 14 | yes |
| `jolt -A:dev run -m it.late-gtk` | 6 | yes |
| `jolt -A:dev run -m it.make-all` | 145 | yes |
| `jolt -A:dev run -m it.background` | 1 | yes |
| `jolt -A:dev run -m load-check` | every generated namespace and C function | no |
| `jolt -A:dev run -m holds-check` | tapi.holds against the GIR files | no |
| `jolt -A:dev run -m stress [seconds] [section]` | stress application | yes |

## Next

Stabilize before expanding: correctness of what exists comes before more
generated namespaces. In order:

1. **Callbacks, the rest.** Callback types whose arguments or result Tapi
   cannot convert yet:
   - an out argument (`gdk_cursor_new_from_callback`'s size and hotspot)
   - a string result (`g_option_*_set_translate_func`, which C does not free)
   - an array argument (`g_log_set_writer_func`'s fields,
     `gsk_path_foreach`'s points, `g_signal_add_emission_hook`'s values)
   - a fundamental-type result (`gsk_render_replay_set_node_filter`)

   The 10 callbacks without user_data still listed wait on other work:
   - widget subclasses: `gtk_builder_cscope_add_callback_symbol` (not
     needed for templates, which have :callbacks),
     `g_signal_override_class_handler`, `gtk_custom_layout_new`
   - a thread question: `g_task_run_in_thread`
   - user data handed over another way: `gdk_content_register_serializer`
     and deserializer (through `get_user_data`), the `g_test_add_*`
     functions

   `g_signal_group_connect_data` and `_swapped` are covered by
   `connect_closure`.
2. **ParamSpec values.** One property still throws
   `:tapi/unsupported-property-type`.
3. **Slow growth under load.** The stress application with every section
   grows by about 1 MB a minute (344 to 351 MB in 8 minutes), with every
   count flat; no section or pair with templates does it alone. Not known
   yet whether it is the allocator or a leak in C.
4. **GLib containers, the rest.** None common in applications:
   - a returned GHashTable of strings (`g_uri_parse_params`)
   - lists of raw pointers or ParamSpecs
   - a list of Pango items as an argument
   - out parameters and properties holding a list
5. **Performance: widget tree changes.** Box append + remove costs 6.4 µs,
   against 2.4-2.9 µs in gjs and PyGObject. The `notify::parent` rooting
   (`reroot!` in `tapi.ownership`) runs twice per pair; profile it and cut
   what it costs on top of the callback itself.

An item is done when it has tests and a section in the stress application
(`examples/stress.clj`). The full one-hour stress run, with every section,
comes at the end of this list. Rerun `dev/BENCH_NOTES.md` after any change
to calls, handles or signals.

## After that

- **Arrays, the rest.** Arrays of structs and of objects, fixed-size ones,
  buffers C fills for the caller (`g_input_stream_read`; use `read-bytes`),
  arrays in callbacks, a signal's arrays of numbers, and GLib.ByteArray
  and PtrArray.
- **`inout` parameters.** Rejected for now.
- **Classes defined in Clojure, the rest:**
  - virtual functions, the rest: those that report a GError (70, nearly
    all Gio's), take arrays or lists, or answer a string, record, variant
    or list; each generated file lists its own. SUPPORT.md does not count
    virtual functions yet
  - default handlers for their signals (Vala's `virtual signal`), and
    detailed ones of their own
  - an interface's parent version (`g_type_interface_peek_parent`): a
    subclass re-implementing an interface cannot call its parent's yet
  - interfaces other than GListModel whose functions C calls unchecked:
    `tapi.class`'s `required-functions` lists only GListModel
  - enum, flags and boxed properties; read-only and construct-only
    properties
- **Actions, the rest:**
  - class shortcuts: `gtk_widget_class_add_shortcut` for class actions
  - accels for an action with a parameter (one shortcut per target:
    `{"<Control>1" 100}`)
  - accels for a widget's group (a GtkShortcutController with named
    actions)
- **Non-GObject fundamental types** (`GParamSpec`, `GdkEvent`,
  `GskRenderNode`, `GtkExpression`) are raw pointers with no lifetime
  management. They need handles that use their own ref/unref functions
  (`glib:ref-func` in the GIR).
- **Objects returned from signal handlers** are passed back as borrowed
  pointers; a signal whose return is transfer=full would need `own/ref!`.
- **Object data.** `g_object_set_data` is withheld. If Clojure values need
  to ride on an object, store them on the handle (like signal handlers),
  not in C.
- **Constants.** Not generated yet. Whole namespaces are done
  (`generate all`).
- **`:blocking` calls with string arguments.** Jolt refuses the
  combination, so synchronous calls such as `g_dbus_connection_call_sync`
  hold up other threads' garbage collection. The generator could pass the
  string as C memory of its own.
- **Sugar layer.** Conveniences over the generated layer, which stays a
  plain mirror of C. First candidate: a `run` that adds the program name to
  `-main`'s args itself (the generated `run` takes argv as C does).
- **Running code on GTK's thread (`tapi.main`), research.**
  `examples/hello_repl.clj` queues functions for GTK's thread with
  `g_idle_add`, as an experiment. An application does not need it (inside
  `g_application_run` everything runs on the main thread); a REPL or
  background work does. To decide once there are real applications:
  - does `run-on-main` block and return a value, or only queue?
  - how does an exception reach the caller? (`own/main-thread?` can tell a
    caller where it is)
  - does it share tapi.ownership's main-thread release queue?
  - are application helpers needed beyond the generated Gtk.Application?

## Open questions and known limitations

### Lifetimes

- **Callbacks reached after their owner's handle is collected.** A
  `notified` callback owned by a handle is gone once the collector
  reclaims the handle, but the object is released only at the next drain
  of reclaimed arenas. If C calls the callback in between it gets zero: a
  list box dropped while still bound to a live model gets NULL from its
  factory, and GTK logs a critical. Jolt has no hook right after a
  collection, and draining inside the callback could finalize the object
  GTK is using. Workaround: unbind before dropping. gjs has the same
  window.
- **Widgets kept alive outside their tree.** A widget's handle is rooted
  only through its parent's handle. If some other C owner (a list model, a
  builder) keeps the widget alive after its whole ancestor tree is freed,
  and Clojure holds no handle to it, the handle is collected and the
  widget's signal handlers stop firing. Rare; related to the
  collected-handle race.
- **Collected-handle race.** If a handle is collected and C takes a new
  reference to the object before anything acquires a new handle, the old
  handlers are lost. PyGObject has the same edge case.
- **Cycles through shared objects are not freed.** A handle C holds is
  rooted globally unless Tapi knows every holder: a widget's parent, or
  the holders `tapi.holds` lists (controllers, factories, actions, groups,
  buffers, breakpoints, toasts). List models, adjustments, menus, files
  and textures are shared with holders Tapi cannot see (a sort model
  wrapping a store, a scrollbar sharing an adjustment), so they stay
  global: a GListStore whose item's handler captures the store keeps the
  store, and a model whose handler captures its view keeps the view.
  Freeing those would need every holder known, constructors that wrap a
  model included; not planned until an application needs it.
- **tapi.holds is kept by hand.** GIR does not say which functions keep
  their arguments. `jolt -A:dev run -m holds-check` lists new callables taking a
  listed kind; run it after the GIR files change.
- **Raw pointers pin.** Connecting a signal through a raw pointer pins its
  handle for the life of the process (a raw pointer carries no lifetime).
- **Class state off GTK's thread.** A class's state should change on
  GTK's thread: notify handlers run where the `swap!` runs.
- **Releases off GTK's thread, under load.** Every release now goes
  through the queue and the main loop (see DONE.md, Releases between
  events), so the stress application runs the queue constantly; no
  section drops handles on another thread yet.

### Types

- **Graphene's SIMD types, opaque structs.** `graphene_simd4f_t` and what
  embeds it (matrices, points3d, boxes) need 16-byte alignment, which Jolt
  layouts cannot express; 30 caller-allocated out parameters wait on them.
  Opaque structs have no layout.
- **Records are not type-checked** like objects: `boxed/ptr` takes any
  handle or pointer.
- **No writing a field through a handle** (`boxed/assoc!`): build a new
  value from a map.
- **`filename` strings** are treated as UTF-8; GLib's filename encoding can
  differ.
- **Deprecated callables are skipped**, so `widget/show!` and `hide!`
  (GTK 4.10) do not exist; use `set-visible!`. Generate them behind a flag?

### GTK and GLib behaviour

- **GTK keeps a text buffer alive once a range was selected in it** (GTK
  4.24 and main; the same in plain C, with or without a view). Since GTK
  commit f53848c360 the buffer's selection content holds a reference on
  the buffer that is never dropped, so each select-and-clear leaks one,
  and every Ctrl+C/Ctrl+X in a text view leaks the copied text and its
  source buffer. Reported upstream with a C reproduction; a fix with a test
  is ready for a merge request. Until a GTK release has it, the stress
  application edits through iterators, not selections.
- **A main loop with a timer always due starves idle callbacks**, and
  GtkTextView lays its text out in idles: replacing a shown buffer's text
  on every 2 ms tick grows memory steadily (plain C does the same). The
  stress application edits a buffer no view shows.

### Project

- **Linux, tested on x86-64 only.** No other architecture has run the
  tests, and `deps.edn` names Linux libraries only.
- **Signal cost.** Each emission looks up the handle once with
  `own/acquire`. Cheap, but not measured on high-frequency signals
  (motion, draw).
- **XML.** `tapi.xml` is hand-written and parses every system GIR file
  tried. `jolt-lang/xml` (libxml2-based) is an alternative: less code, one
  more native dependency. Undecided.
- **Relationship to glimmer / glimmer-gtk / glitter.** They appear to
  hand-write their own GTK bindings and add reactive UI on top. Tapi aims
  to be the broad, generated low-level layer underneath; not yet verified
  against their code.
- **One dependency or one per library.** A project that depends on Tapi
  loads every library in Tapi's `:jolt/native` on its first require of a
  Tapi namespace (Jolt loads a dependency's libraries then), so an app
  using only GTK needs libadwaita installed too, and adding WebKitGTK
  here would make every app need it. Split into one dependency per
  library (core, gtk, adw, webkit), each declaring its own libraries,
  and an app loads what it depends on. Not decided; first,
  tapi.action calls GTK functions directly, so the core is not GTK-free.
- **Packaging.** Meson, Flatpak and gresource notes are in the
  conversation history, not here yet. The Flatpak build is the riskiest
  part (offline dependency resolution for `jolt build`).

## Conventions worth keeping

### Calls

- Bindings mirror C. Inherited functions are called through their own
  namespace on the child's handle; nothing is re-exported.
- Generated namespaces exclude `clojure.core` names they shadow and are
  meant to be used through an alias (`gtk.widget/name`, not `:refer`).
- Commands return their first argument, so both `doto` and `->` work. The
  README builds widgets with `doto`: it does not depend on what each call
  returns (`connect-clicked!` returns a handler id).
- Names the library defines (enums, flags, properties) are keywords; names
  the program invents (responses, pages, CSS classes, key file keys) are
  strings both ways, as they also appear in UI, CSS and other files, and as
  a keyword some could not be written (`text/html`, `Default Applications`).
- Out parameters become return values (one bare, several as a vector).
- Enums are keywords, flags sets of keywords; integers pass through.
- Property names are keywords, going in (strings work too) and coming
  back (`notify` handlers, `binding/source-property`).
- `GError**` becomes an exception: `ex-data` is
  `{:type :tapi/gerror :error :g-io-error/not-found :domain .. :code ..}`.
- Errors say what failed and what would work: an unknown enum keyword
  lists the members (`:expected`) and suggests a near miss
  (`:did-you-mean`); property errors carry `:property` (always a keyword)
  and `:object`, and suggest a near miss for an unknown name.

### Lifetimes

- When finalizing an object does work (answering a remote caller, closing
  a file descriptor), call its explicit method (`done!`, `close!`) instead
  of relying on the collector. Handles are never released behind the
  program's back (when a signal handler returns, say), because a closure
  may still hold them. See the README, "Objects that do something when
  finalized".

### What gets generated

- Bind what a Clojure program can use, not everything C exports.
  Callables that are not introspectable, varargs forms and callables
  another one shadows are not generated (`tapi.gir/usable?`). Callables
  only C can use (reference counting by hand, raw memory handed over with
  the GDestroyNotify that frees it, a callback C calls with no user_data)
  are listed in `tapi.gen`'s `withheld` table, with a reason that names
  what to use instead when there is something. The table is kept by hand:
  nothing detects such callables, so add to it when one is found. Withheld
  callables are still counted in SUPPORT.md and listed in each generated
  file's skip list.
- Optional parameters come only from `tapi.optional`, never from a GIR
  file changing.
- Generated files are committed and carry a header saying which library
  they need under `:jolt/native`.
- Bindings target the latest GTK and libadwaita. There is no
  minimum-version filter: regenerate on a current system, and a function
  newer than the running library is an unresolved symbol on older systems.
  Each generated header records the library release it was generated
  against (`pkg-config --modversion` of the GIR file's `<package>`).

## Done

One line each; [DONE.md](DONE.md) has the full notes, in the same groups.

### Foundations

- GIR parsing (`tapi.xml`, `tapi.gir`), verified on 18 system GIR files.
- Naming rules (`tapi.names`): `x?`, `x`, `verb!`, `new`, kebab-case.
- Type descriptors and FFI signatures (`tapi.types`).
- The generator (`tapi.gen`), one type per namespace, committed under
  each package's `generated/`, with a skip list at the end of each file.
- Native libraries from `deps.edn` under `:jolt/native`.
- No `eval` at run time; `jolt build --closed-world` tree-shakes an app
  (8.7 MB minimal).
- The support matrix, SUPPORT.md (`jolt -A:dev run -m support`).
- Benchmarks against C, PyGObject and gjs (`dev/bench*`,
  `dev/BENCH_NOTES.md`): calls 8-17x faster than both.

### Objects and lifetimes

- Ownership (`tapi.object`, `tapi.ownership`): toggle references, one
  canonical handle per object, main-thread release dispatcher.
- Generated code uses handles: object returns, arguments, signal
  arguments.
- Ancestor capture does not leak: handles mirror the widget tree.
- Argument handles stay reachable until the C call returns
  (`obj/keep-alive`), so a collection inside a toggle notification cannot
  take them.
- Objects a widget holds (controllers, factories, actions, groups,
  buffers, breakpoints, toasts) are rooted in their holders, from the
  hand-written table `tapi.holds`, so their handlers may capture the
  widget.
- The release dispatcher knows GTK's thread (`g_thread_self`).
- Finalization that does work: call the explicit method (`done!`).
- README states the lifetime guarantees.
- The stress application (`examples/stress.clj`), run section by section
  or all together, with flat counts and RSS.
- The leak checks pass inside a running Gtk.Application.

### Calling functions

- Inheritance and interfaces, called through their own namespaces.
- GObject itself (`gobject.object`, `initially-unowned`, `binding`).
- Argument checks before the C call (ranges, numbers, strings, nil).
- Type checks of `self` and object arguments (`g_type_is_a`).
- Enums as keywords, flags as sets of keywords.
- Property names as keywords.
- Shadowed names take the shadowing function's place.
- Free functions, grouped by C header (`glib.functions.main`, ...); a
  `gtype` in every type namespace.
- Optional arguments by name in a trailing map, from the hand-written
  table `tapi.optional`.
- Out parameters holding strings.
- An array returned with its length in an out parameter.

### Signals and callbacks

- Signals (`tapi.signal`): handlers owned by the handle; exceptions never
  reach C; handlers may return a number.
- Callbacks (`tapi.callback`): a plain function, lifetime by GIR scope.
- Callbacks without user_data, sorted out (most withheld as C-only).
- Several callbacks in one call.

### Values

- Properties (`tapi.property`): `prop/get`, `prop/set!`, checked.
- Boxed values (`tapi.boxed`) and boxed records in generated code.
- Unions and generated structs (`tapi.layout`, checked against gcc):
  fields by keyword, values from maps, caller-allocated out parameters.
- GLib's own structures as layouts (`tapi.abi`).
- GVariant values (`tapi.variant`).
- Arrays of strings, bytes (byte-arrays), numbers, booleans and enums.
- GLib lists returned as vectors, and lists of strings or objects as
  arguments.

### Classes and actions

- GObject classes defined in Clojure (`tapi.class/defclass`), state in an
  atom.
- Classes with a parent other than GObject, `:class-init`.
- Virtual functions overridden in `:class-init` (`tapi.vfunc`,
  `widget/override-snapshot!`), the parent's version called with
  `widget/parent-snapshot!`.
- A widget class unparents its instances' children on dispose.
- Class actions (`tapi.action/install-class!`, `:actions` in
  `defclass`).
- Signals of their own (`tapi.signal/new!`, `:signals` in `defclass`);
  any signal connected and emitted by name (`connect!`, `emit!`).
- Interfaces (`:implements` in `defclass`, generated `override-x!` for
  each interface's functions), a GListModel of your own among them, and
  the interfaces' properties in the state.
- Actions declared as data (`tapi.action/install!`) on an application, a
  window, a widget, or a group another object owns.

### Applications and libraries

- Gio.Application and Gtk.Application, with examples (actions, several
  windows, command line).
- libadwaita: application, window, toolbar view, header bar, status page,
  toasts.
- Cairo (`tapi.cairo`, by hand) and drawing areas.
- PangoCairo, and Pango layouts.
