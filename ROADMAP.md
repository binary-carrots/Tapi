# Tapi roadmap

Status as of 2026-12-15: libsoup and WebKitGTK are packages of their own
(`soup`, `webkit`), and the real application has begun: Govar, a feed
reader, in its own repository, reading articles in a web view.
What it runs into orders the Backlog. What is left comes first;
what is done is summed up at the end, with the details (how, what was
measured, what was rejected) in [DONE.md](DONE.md). Coverage numbers are in
[SUPPORT.md](SUPPORT.md).

## Tests

Everything under Done has tests. Prefix `xvfb-run -a` to the ones that
need a display when there is none.

| Command | Checks | Display |
| --- | --- | --- |
| `jolt -A:dev run -m runner` | 133 tests, 7238 assertions | no |
| `jolt -A:dev run -m it.gtk-smoke` | 158 | yes |
| `jolt -A:dev run -m it.gtk-leaks` | 42 | yes |
| `jolt -A:dev run -m it.gtk-callbacks` | 48 | yes |
| `jolt -A:dev run -m it.gtk-classes` | 33 | yes |
| `jolt -A:dev run -m it.editor` | 31 | yes |
| `jolt -A:dev run -m it.gtk-templates` | 43 | yes |
| `jolt -A:dev run -m it.gtk-signals` | 27 | yes |
| `jolt -A:dev run -m it.gtk-interfaces` | 23 | yes |
| `jolt -A:dev run -m it.gtk-vfuncs` | 20 | yes |
| `jolt -A:dev run -m it.gtk-actions` | 87 | yes |
| `jolt -A:dev run -m it.gtk-structs` | 28 | yes |
| `jolt -A:dev run -m it.gtk-containers` | 20 | yes |
| `jolt -A:dev run -m it.gtk-cairo` | 43 | yes |
| `jolt -A:dev run -m it.late-gtk` | 6 | yes |
| `jolt -A:dev run -m it.make-all` | 145 | yes |
| `jolt -A:dev run -m it.soup` | 8 | no |
| `jolt -A:dev run -m it.webkit` | 10 | yes |
| `jolt -A:dev run -m it.background` | 1 | yes |
| `jolt -A:dev run -m load-check` | every generated namespace and C function | no |
| `jolt -A:dev run -m stress [seconds] [section]` | stress application | yes |

## Next: a real application

Govar (`~/Projects/Govar`), a libadwaita feed reader: list views with
builder factories and a list model of its own, templates, libsoup, libxml2
by hand, a future handing back to GTK with `idle-add`. Let what it runs
into order the Backlog; an item moves up when it needs one.

What it has run into so far:

- **`g_list_store_splice`** is not generated (an array of objects, see
  Arrays and containers). Replacing a list's items one append at a time
  emits a signal per item; Govar implements GListModel itself instead.
  Worth doing when the next application needs it.
- **libsoup** was not packaged: done, `soup/`. Its server side is mostly
  out (`soup_server_new` takes varargs, `soup_server_add_handler` a
  callback with a GHashTable argument); a client needs neither.
- **WebKitGTK** was not packaged: done, `webkit/`, with JavaScriptCore.
  GtkBuilder cannot guess WebKit's `_get_type` names, so a UI file's
  WebKit classes are registered first, by `:children` (README, Templates).
  WebKit's GIR misspells one function (`..._register_custom_URL_scheme`),
  withheld. JavaScriptCore's variadic and array calls (`jsc_value_function_callv`)
  wait for arrays of objects, as `g_list_store_splice` does.
- **Construct-only properties of a library's classes** cannot be given from
  Clojure: `g_object_new_with_properties` is used only by `tapi.class/new`,
  for classes defined in Clojure, and `g_object_new` is skipped (varargs).
  Govar's hidden web view needs `WebKitWebView:network-session`, which is
  construct-only; a UI file gives it instead (GtkBuilder sets construct
  properties). C does `g_object_new (WEBKIT_TYPE_WEB_VIEW, "network-session",
  session, NULL)`; a C-shaped `gobject.object/new` taking a GType and a map
  of property names to values would be the same.
- **A self-contained binary does not survive `strip`.** `jolt build` puts
  the program after the ELF image; `strip` (and flatpak-builder's debuginfo
  extraction, which runs `objcopy`) cut it off, and the binary says "boot
  payload not found". Govar's Flatpak sets `strip: false` and
  `no-debuginfo: true` on its module. Jolt's to fix or document (`--signable`
  links a complete ELF, but needs a C compiler). Worth saying in Tapi's
  README under packaging.

Everything else Govar needed was there, from C's names: search
(GtkSearchBar, GtkSearchEntry, `search-changed`), a GSettings action with
targets in a menu, `g_file_replace_contents_async`, `GtkFileDialog:save`,
`g_timeout_add_seconds` and `g_source_remove`, an icon from the resources.
What it repeated is in the Sugar layer below.

An item is done when it has tests and a section in the stress application
(`examples/stress.clj`). Rerun `dev/BENCH_NOTES.md` after any change to
calls, handles or signals, and the one-hour stress run after any change
to handles or lifetimes (with `GDK_DEBUG=no-portals`, see DONE.md; judge
memory by malloc in use).

## Backlog

Grouped by area. Within a group, what an application is likelier to need
comes first.

### Threads and the main loop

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
- **`:blocking` calls with string arguments.** Jolt refuses the
  combination, so synchronous calls such as `g_dbus_connection_call_sync`
  hold up other threads' garbage collection. The generator could pass the
  string as C memory of its own.
- **Releases off GTK's thread, under load.** Every release goes through
  the queue and the main loop (see DONE.md, Releases between events), so
  the stress application runs the queue constantly; no section drops
  handles on another thread yet. Add one.

### Classes defined in Clojure

- **Virtual functions, the rest:** those that report a GError (70, nearly
  all Gio's), take arrays or lists, or answer a string, record, variant
  or list; each generated file lists its own. SUPPORT.md does not count
  virtual functions yet.
- **Default handlers for their signals** (Vala's `virtual signal`), and
  detailed signals of their own.
- **Enum, flags and boxed properties; read-only and construct-only
  properties.**
- **An interface's parent version** (`g_type_interface_peek_parent`): a
  subclass re-implementing an interface cannot call its parent's yet.
- **Interfaces other than GListModel whose functions C calls unchecked:**
  `tapi.class`'s `required-functions` lists only GListModel.

### Actions

- Class shortcuts: `gtk_widget_class_add_shortcut` for class actions.
- Accels for an action with a parameter (one shortcut per target:
  `{"<Control>1" 100}`).
- Accels for a widget's group (a GtkShortcutController with named
  actions).

### Callbacks

- **The 10 callbacks without user_data still listed** wait on other work:
  - classes defined in Clojure, the rest: `g_signal_override_class_handler`
    (default handlers, above), `gtk_custom_layout_new`,
    `gtk_builder_cscope_add_callback_symbol` (not needed for templates,
    which have :callbacks)
  - a thread question: `g_task_run_in_thread`
  - user data handed over another way: `gdk_content_register_serializer`
    and deserializer (through `get_user_data`), the `g_test_add_*`
    functions

  `g_signal_group_connect_data` and `_swapped` are covered by
  `connect_closure`.

### Values and types

- **Non-GObject fundamental types** (`GParamSpec`, `GdkEvent`,
  `GskRenderNode`, `GtkExpression`) are raw pointers with no lifetime
  management. They need handles that use their own ref/unref functions
  (`glib:ref-func` in the GIR).
- **ParamSpec values.** One property still throws
  `:tapi/unsupported-property-type`.
- **Objects returned from signal handlers** are passed back as borrowed
  pointers; a signal whose return is transfer=full would need `own/ref!`.
- **Object data.** `g_object_set_data` is withheld. If Clojure values need
  to ride on an object, store them on the handle (like signal handlers),
  not in C.
- **`inout` parameters.** Rejected for now.
- **Constants.** Not generated yet.
### Arrays and containers

- **Arrays, the rest.** Arrays of structs and of objects, fixed-size ones,
  buffers C fills for the caller (`g_input_stream_read`; use `read-bytes`),
  a signal's arrays of numbers, and GLib.ByteArray
  and PtrArray.
- **GLib containers, the rest.** None common in applications:
  - a returned GHashTable of strings (`g_uri_parse_params`)
  - lists of raw pointers or ParamSpecs
  - a list of Pango items as an argument
  - out parameters and properties holding a list

### Sugar layer

Conveniences over the generated layer, which stays a plain mirror of C.
Ordered by how often Govar wrote the same thing:

1. **An async call and its finish.** Every async call in Govar is the call,
   a callback calling `-finish` inside `try`, and a message on failure (a
   dismissed file dialog throws too). Eight times so far: soup's
   `send-and-read`, WebKit's `evaluate-javascript`, the file dialog's
   `open` and `save`, `load-contents`, `replace-contents`, an alert
   dialog's `choose`, a URI launcher's `launch`. A form taking the call and two functions,
   for the value and for the error, would hold the `try`.
2. **Back to the main thread.** `(main/idle-add (fn [] (f) false))` is
   written in two of Govar's namespaces, for a future's result. A
   `tapi.main/on-main` (or `run-on-main`) in core would be the one.
3. **Bytes to and from strings.** `(String. ^bytes b "UTF-8")` five times:
   file contents, a response body, a resource. GBytes and `guint8*` with a
   length come back as byte arrays, which is C-shaped; a `->string`
   beside them would do.
4. **A list model from a Clojure sequence.** A file dialog's filters need
   `list-store/new` with a GType and an append per filter; Govar's own
   GListModel stands in for `g_list_store_splice` (see above). A `list-store`
   built from a sequence, splicing once, covers both.
5. A `run` that adds the program name to `-main`'s args itself (the
   generated `run` takes argv as C does).

### Project

- **Packaging.** Govar builds with Meson and as a Flatpak
  (`build-aux/flatpak/` there): Meson runs `glib-compile-resources` and
  `jolt build` in a custom target and installs the schema, desktop file,
  metainfo and icon. Offline resolution was no problem: Tapi is a
  `:local/root`, a git source in the manifest, so `jolt build` fetches
  nothing. Open: Jolt itself comes from the builder's own file (there is no
  release to download), the binary is 160 MB (GTK's bindings compiled in;
  `--closed-world` or dropping unused namespaces are the levers), and the
  strip problem above. A template (meson.build, manifest) belongs in
  Tapi once a second application needs it.
- **Signal cost.** Each emission looks up the handle once with
  `own/acquire`. Cheap, but not measured on high-frequency signals
  (motion, draw).
- **The core package calls GTK.** `tapi.action` (in core) calls GTK
  functions directly, so core is not GTK-free. Otherwise each package
  (core, gtk, adw) declares only the libraries its own bindings call.

## Known limitations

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
- **Collected-handle race.** If a handle is collected and C takes a new
  reference to the object before anything acquires a new handle, the old
  handlers are lost. PyGObject has the same edge case.
- **Cycles through C are not freed.** A handler capturing an object that
  holds its own (an ancestor, a widget holding its controller) keeps both
  alive, a closed window included, as in PyGObject, gjs and java-gi. The
  README says how to write handlers instead ("Cycles through C"). Tapi
  once followed the widget tree and a table of holders (`tapi.holds`) to
  free them; removed, see DONE.md.
- **Raw pointers pin.** Connecting a signal through a raw pointer pins its
  handle for the life of the process (a raw pointer carries no lifetime).
- **Class state off GTK's thread.** A class's state should change on
  GTK's thread: notify handlers run where the `swap!` runs.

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

### Platform

- **Linux, tested on x86-64 only.** No other architecture has run the
  tests, and `deps.edn` names Linux libraries only.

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
  another one shadows are not generated (`giran.gir/usable?`). Callables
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

- GIR parsing, verified on 18 system GIR files; since 2026-12-15 in
  Giran, a library of its own (`giran.xml`, `giran.gir`).
- Naming rules (`tapi.names`): `x?`, `x`, `verb!`, `new`, kebab-case.
- Type descriptors and FFI signatures (`tapi.types`).
- The generator (`tapi.gen`), one type per namespace, committed under
  each package's `generated/`, with a skip list at the end of each file.
- Native libraries from `deps.edn` under `:jolt/native`.
- No `eval` at run time; `jolt build --closed-world` tree-shakes an app
  (8.7 MB minimal).
- The support matrix, SUPPORT.md (`jolt -A:dev run -m support`).
- Benchmarks against C, PyGObject, gjs and java-gi (`dev/bench*`,
  `dev/BENCH_NOTES.md`): calls 5x faster than gjs and 12x
  faster than PyGObject, level with java-gi.

### Objects and lifetimes

- Ownership (`tapi.object`, `tapi.ownership`): toggle references, one
  canonical handle per object, main-thread release dispatcher.
- Generated code uses handles: object returns, arguments, signal
  arguments.
- Argument handles stay reachable until the C call returns
  (`obj/keep-alive`), so a collection inside a toggle notification cannot
  take them.
- Handlers that capture what holds their object leak, as in other
  bindings; the README shows how to reach it from the handler instead.
- The release dispatcher knows GTK's thread (`g_thread_self`).
- Finalization that does work: call the explicit method (`done!`).
- README states the lifetime guarantees.
- The stress application (`examples/stress.clj`), run section by section
  or all together, with flat counts and memory split into Jolt's heap,
  malloc in use and resident memory; the one-hour run with every
  section passes (malloc in use 10.6 -> 10.7 MB).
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
- Deprecated types and functions, marked for clj-kondo and clojure-lsp,
  warning once when first called.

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
- libsoup 3, a package of its own (`soup`); its async calls take
  `:io-priority` and `:cancellable` as options.
- WebKitGTK 6 and JavaScriptCore, a package (`webkit`): web views,
  policy decisions, JavaScript and its values.
- `load-check` covers every package `deps.edn` names (it had missed `soup`).
