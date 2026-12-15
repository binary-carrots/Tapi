# Tapi: what is done, in detail

The notes behind the Done summary in [ROADMAP.md](ROADMAP.md): how each
piece works, what was measured, what was considered and rejected, and how
it is tested. Each entry was written when its work was done, so its
numbers (SUPPORT.md percentages, check counts) are from then, and a later
entry can supersede an earlier one. SUPPORT.md has today's numbers.

## Foundations

- GIR parsing (`tapi.xml`, `tapi.gir`) verified on 18 system GIR files.
- Naming rules (`tapi.names`): `x?` for boolean getters (`is_x` keeps its
  prefix: `is-x?`), `x` for other getters,
  `verb!` for commands, `new` for constructors (once `make`: `new` is a special form only unqualified), plain kebab-case otherwise.
- Type descriptors and FFI signatures (`tapi.types`): 99%+ of Gtk, Adw and Gio
  callables are expressible. "Expressible" is not "marshalled".
- Generator (`tapi.gen`) for one type per namespace; Button, Window and Widget
  are generated and committed under `generated/`. Unsupported marshalling is
  skipped and listed at the end of each file.
- Native libraries come from `deps.edn` under `:jolt/native`.
- No `eval` at run time: signal descriptors are built with the
  `tapi.signal/sig` macro, which makes each C signature's callable at compile
  time. `jolt build --closed-world` can tree-shake a Tapi app, and a
  minimal one (`dev/size_probe.clj`) builds to 8.7 MB with `--opt
  --closed-world --boot small`, down from 17.1 MB.
- Support matrix (`SUPPORT.md`, written by `jolt -A:dev run -m support` through
  `tapi.support`): for Gtk, Gdk, Gsk, Gio, GObject, GLib, Adw and Pango, every
  introspectable, non-deprecated callable, signal and property is
  implemented, understood (types expressible, marshalling not written),
  unsupported (types not expressible) or withheld, with one row per
  construct that keeps items out, by namespace, and where it is on this
  roadmap. Callables and signals take their status from the generator
  (`gen/callable-status`, `gen/signal-status`, also used to emit), so the
  matrix cannot disagree with `generated/`; a test checks it against a
  generated file's skip list. Properties are judged by GIR type. When written:
  Gtk 94.4% of callables implemented (99.2% expressible), Adw 98.4%,
  Gio 83.3%, GLib 81.1%. The largest gaps: callbacks (321 items, most of
  them async), non-string arrays, caller-allocated out parameters (101),
  GLists (62), out parameters holding strings (49, not on this roadmap
  yet), struct by value (76).
- Binding overhead measured against C, PyGObject and gjs (`dev/bench*`,
  `dev/BENCH_NOTES.md`). Calls are 8-17x faster than PyGObject and gjs, and
  widget creation matches them. Signals cache one foreign-callable per C
  signature and dispatch through fixed-arity handlers: emit 2.7 -> 1.8 µs,
  connect 1.28 ms -> 2.6 µs.

## Objects and lifetimes

- Ownership (`tapi.object`, `tapi.ownership`): toggle references, one canonical
  handle per object, main-thread release dispatcher.
- Generated code uses handles: object returns go through `own/adopt`
  (transfer=full) or `own/acquire` (transfer=none, sinks floating
  constructor results), object arguments through `obj/ptr` (a handle or a
  borrowed raw pointer), transfer=full arguments pass `(own/ref! x)`, and
  signal handlers receive handles. Classes rooted at a fundamental type other
  than GObject (ParamSpec, Gdk events, Gsk render nodes, Gtk expressions) are
  marked `:fundamental` and stay raw pointers.
- Ancestor capture no longer leaks. A widget's handle is held by its
  parent's handle (`tapi.object/kids`) instead of a global root, so the
  handles mirror the widget tree, and `notify::parent` keeps them in step.
  A button whose handler captures its window, a grandchild capturing it,
  and a list row whose delete button captures the row are all freed once
  GTK lets go of the top (the window is destroyed, the row removed). No
  `g_object_run_dispose` or disconnecting needed. Before, the cycle ran
  through C: every widget C owned was a global root, so the button held its
  handler, which held the window. GTK is found at run time
  (`gtk_widget_get_type`), so tapi.ownership still works without it. Cost,
  measured: handle creation unchanged (~34 µs per button, GTK's own work);
  an append/remove pair ~7 µs slower (two `notify::parent` callbacks);
  calls and emissions untouched. Checked by `it.gtk-leaks` scenarios 5-5d
  (window, grandchild, removed row, reparenting), which fail on the old
  code.
- Objects a widget holds, from a table (`tapi.holds`). A handle C holds
  was a global root unless it was a widget with a parent, so a click
  gesture whose handler captured its row kept the row forever (200 of
  200 rows leaked in a test), and so did a list view's factory, a text
  view's buffer, an overlay's toast. PyGObject and gjs leak the same way:
  gjs's toggle_down says wrappers are "unconditionally held alive as long
  as the GObject has >1 references", as there is "no notion of who owns
  the reference", and PyGObject lets Python's cycle collector see an
  object's closures only while its ref_count is 1; their guides say to
  disconnect handlers. GIR does not say which functions keep an argument,
  so tapi.holds lists them by hand, as tapi.optional lists optional
  parameters: 29 C functions (add_controller, set_layout_manager,
  add_shortcut, g_action_map_add_action, insert_action_group, the list
  item factory constructors and setters of list, grid and column views,
  drop-downs and Adw combo rows, a text view's buffer, Adw breakpoints and
  toasts). After the call, generated code runs `own/hold-after!`, which
  takes the call's result first, so the argument's handle cannot be
  collected before C holds the object; a method's holder is self, a
  constructor's the new object; the docstring says so. `hold-by!` now
  records several holders, any of which keeps the object (a factory shared
  by a drop-down's button and popup, a group inserted into two widgets).
  Only objects nothing else holds in practice are listed: once every
  known holder is gone, Tapi takes the object for unreachable, so a model
  or an adjustment, shared with holders Tapi cannot see (a sort model, a
  scrollbar), stays a global root, leaky but never broken.
  `jolt -A:dev run -m holds-check` lists callables taking a listed kind (or a
  subclass) that are in neither the table nor its not-holding set (35
  callables today, all accounted for). New: gtk.event-controller,
  gtk.gesture-click. Tested: it.gtk-holds (a controller, a factory given
  to a constructor, a group in two widgets with the surviving one still
  running it, a buffer, a toast; each handler captures its holder; every
  freed check fails without hold-after!, and the two-widget check fails
  with a single holder per object), tapi.gen-test (the emitted call and
  docstring, refused entries), tapi.holds-test, and the widgets stress
  section (each card has a click gesture capturing it).
- Handles kept reachable across the C call (`obj/keep-alive`). Generated
  code passed object arguments to C as raw pointers, and nothing used the
  handle after its pointer was read. When C took the first reference of
  its own during the call (a row's set_child on a new box), GObject's
  toggle notification ran Clojure code, where a collection could run: the
  argument's handle was collected right there, before the notification
  could root it. The box stayed in its row with no handle, and so did the
  button rooted in it, whose clicked handler was lost. This was the
  stress application's rare lost Delete click (about 1 in 14 three-minute
  runs, the old code too). Jolt also drains collected arenas whenever an
  arena is made, so a handle collected mid-call could even be released
  during the call. Now every generated call is wrapped in
  `(obj/keep-alive call arg ...)` over its object and record arguments,
  and over self except in a command (which returns self) and in a
  property getter (GIR's `glib:get-property`, now read as `:getter-of`),
  which only reads; `own/ref!` and `boxed/call-with` keep theirs the same
  way. keep-alive compares each handle with an object none can be, so the
  use cannot be dropped. 880 generated calls are wrapped. Cost: within
  noise for setters, append/remove, emit and connect; a non-getter method
  pays about 7 ns (a getter measured 35 -> 42 ns before getters were
  exempted). Tested: it.gtk-leaks runs a full collection at
  every toggle notification (`own/on-toggle`) while building 50 rows like
  the stress application's; all 50 Delete clicks fire, 0 without the fix.
  15 full stress runs (180 s) after the fix: no lost click.
- The release dispatcher knows GTK's thread. Before, "main thread" meant
  whichever thread owned GLib's default main context at the moment, so a
  thread that acquired the context (or ran `g_main_context_iteration`
  itself) counted, and `flush!` ran queued releases on any thread that
  called it. Now GTK's thread is recorded once, by GLib's own thread
  identity (`g_thread_self`, the OS thread, so Jolt fibers do not confuse
  it): the first time a thread is seen owning the default context, or by
  `own/claim-main-thread!` in programs that call gtk_init without a loop
  (the test suites). From then on only that thread is the main thread.
  `flush!`, `collect!` and `shutdown!` throw `:tapi/wrong-thread` on any
  other thread while releases are pending, and leave the queue alone.
  Tested (`tapi.ownership-test/gtk-thread`): another thread is not the main
  thread even while it owns the context, cannot claim it, and cannot flush.
- Releases between events. Every release is now queued and run by an idle
  source on GTK's thread; before, one on GTK's thread ran at once. Found
  with the first list model defined in Clojure: Jolt drains its reclaimed
  arenas (and so runs releases) whenever FFI memory is allocated, which
  includes the middle of a call C made into Clojure. A list model's
  get_item runs while GTK rearranges its rows, and a row freed there,
  through a handle the collector had just reclaimed, left GTK holding
  freed memory. Bisected from a crashing repro down to the release timing.
  The idle source has G_PRIORITY_DEFAULT, not G_PRIORITY_DEFAULT_IDLE, so
  that a timer that is always due cannot hold the queue back. Cost
  (`dev/BENCH_NOTES.md`): about 2-3 µs more on making, freeing and
  collecting a button (32 -> 35 µs); everything else unchanged. With every
  release queued, `collect!` answers what the queue ran, flushing until it
  stays empty: it answered what its own drain found, so a handle Jolt had
  drained on its own (inside a release, say) was released uncounted, and a
  loop of collections that stops at 0 (the stress application's) could
  stop before a chain of releases was done. Tested: `tapi.ownership-test`
  (a release on the main thread waits for the loop; `collect!` counts one
  drained before it), the `models` stress section.
- A borrowed floating object is not sunk. `own/acquire` (transfer=none)
  takes a plain g_object_ref; the new `own/sink`, for a constructor's
  transfer=none result and `class/new`, adopts a floating object and
  borrows any other. Before, `acquire` sank every floating object, which
  takes the floating reference over instead of adding one. Found by the
  `models` stress section: a list view's row (GtkListItemWidget) is still
  floating when GTK puts the factory's child in it, and the child's
  `notify::parent` made a handle for the row through `acquire`. That
  handle then held the row's only reference, was not rooted (its toggle
  reference was the last), and a collection there released it: freeing
  the row under GTK when GTK had not parented it yet ("invalid memory
  reference" in `items-changed!`), or, when it had, dropping the row's
  and its child's handles while GTK kept them (two handles fewer in about
  one stress sample in fifteen). Supersedes `class/new` taking a floating
  object with `acquire` (Virtual functions, above): a handle made during
  construction now leaves the floating reference for `sink`. Generated
  constructors call `own/sink` (`gen/convert-expr`, `:constructor?`).
  Tested: `tapi.ownership-test/floating-objects` (acquire leaves the
  floating reference, sink takes it, a handle made while floating, sink
  of an object that is not floating), it.gtk-interfaces (a collection in
  the child's `notify::parent` keeps the row's handle; with the old
  `acquire` the suite dies there with an invalid memory reference).
- No parent rooting, no `tapi.holds`: cycles through C are the program's
  to avoid, as in other bindings. A handle C holds is a global root again;
  a widget's handle no longer follows its parent through `notify::parent`
  (`reroot!`, `kids` in the handle), and the hand-written table of C
  functions where one object holds another (`tapi.holds`, `hold-by!`,
  `hold-after!` in generated code, `holds-check`, it.gtk-holds) is gone.
  Supersedes "Ancestor capture no longer leaks" and "Objects a widget
  holds, from a table" (above). Why: no other binding does it. PyGObject, gjs and
  java-gi root a wrapper while C holds its object and document the cycle
  (GTKX measured it, issue 1371, and documented it too); the parent
  following cost 4.3 µs of every append + remove (6.5 to 2.2 µs, see
  dev/BENCH_NOTES.md), and the table had to be kept by hand against the
  GIR files. Found on the way: in GTK 4 destroying a window does not
  break the cycle, so a handler capturing its window keeps the whole
  window. The README says so and shows how to reach the window from the
  handler instead ("Cycles through C"); the examples that captured an
  ancestor were rewritten that way: the editor's window actions are class
  actions now (each gets its window; the accels are set on the
  application), todo's row handlers hold their list item weakly, as C's
  user_data does, text_view's buffer handler reaches the view through the
  label, app_windows and app_command_line close `(widget/root self)`, and
  the stress application's windows, rows, cards and pagers do the same.
  Tried first and dropped: following the parent only for handles with
  handlers, callbacks or class state (2.6 µs for a bare widget, 7.5 for
  one with a handler, and a rule of its own). Tested: it.gtk-leaks
  rewritten to the idiom (a handler reaching its window, a grandchild
  reaching it, a row removed by its own button; `settle!` collects until
  nothing goes, as a freed tree goes one level per collection), it.editor
  (every closed window is freed: with the old window actions all four
  stay), it.gtk-actions (a doc whose actions capture it stays alive, as
  documented), it.late-gtk (a child its parent holds is a global root),
  the stress application.
- Finalization waits for a collection, and that is settled: call the
  object's explicit method, as GLib asks garbage-collected languages to.
  Found with GApplicationCommandLine: GLib answers a remote caller when
  the object is finalized, and the handler's handle kept it alive, so a
  second `app-command-line` waited for a garbage collection. GLib's own
  docs give the answer: `g_application_command_line_done` "is
  automatically called when the object is disposed — so you can omit the
  call in non-garbage collected languages", and `g_binding_unbind` exists
  so that "bindings for languages with garbage collection" need not wait
  for the last reference (also `adw_css_class_binding_unbind`, and the
  `close` functions of streams, sockets and GSubprocessLauncher, which
  are like closing any Clojure resource). Only the command line needs
  anything in practice; `cmdline/done!` is generated and the example uses
  it. `unbind` is plain C API that C code calls too, so nothing is built
  around it. Releasing handles given to a signal handler when it returns
  was considered and rejected: a closure can capture a handle without
  anything noticing, so the handle would outlive its reference (a
  use-after-free), and the canonical-handle rule would break. PyGObject
  releases on return only because Python counts references. The README
  explains this ("Objects that do something when finalized").
- README states what Tapi guarantees about lifetimes (one handle per
  object, no use-after-free through a handle, handlers as long as their
  object, which cycles are freed and which are not, threads), and that
  which platforms are supported.
- Stress application, first version (`examples/stress.clj`): inside a
  running Gtk.Application, ticks on GTK's thread churn windows (handlers
  capturing the window), list rows (Delete buttons capturing row and list;
  removal by handler, `list-box/remove!` and `remove-all!`) and box
  children (append + remove pairs, reparenting, buttons left in a box with
  no handle), with property changes and notify handlers. Samples taken at
  the same point of each cycle after forced collections must be equal for
  `tapi.ownership/stats` (handles, toggle references, rooting, pinned,
  pending), the handler registry and the created-but-not-finalized
  GObjects (counted with `g_object_weak_ref`); after teardown all return to
  the baseline. Every click must reach its handler. RSS is reported, not
  checked. 10 minutes: 112,720 ticks, 1.25 million clicks, every
  check passes. Sections can run alone (`jolt -A:dev run -m stress 120 rows`).
  RSS is flat under Xvfb (all sections, 3 minutes: 222 -> 222 MB). Under
  GTK's Broadway backend it grows about 6 KB per window opened, plain C
  included (30,000 windows: 77 -> 243 MB), so judge memory under Xvfb or a
  real display. Buttons are clicked with
  `g_signal_emit_by_name`: GTK 4's `gtk_widget_activate` emits `clicked`
  from a 250 ms timeout.
- The leak checks pass inside a running Gtk.Application too: scenarios
  1-5 run again from the `activate` handler (collections inside a C
  callback, with the main loop running), and a window the application
  holds stays alive without Clojure handles, its child's handlers keep
  working, and destroying it frees both. The application object is freed
  once `run` returns and its handles are gone.

## Calling functions

- Inheritance: functions are not re-exported. A parent type's functions are
  called on the child's handle (`(widget/set-visible! button true)`), and
  chains can mix namespaces. Checked against real GTK, including signals
  from `gtk.widget` on a button and interface returns (`widget/root`).
- Interfaces: generated like classes, one namespace each (`gtk.accessible`,
  `gtk.actionable`, `gtk.buildable`, `gtk.constraint-target`, `gtk.native`,
  `gtk.root`, `gtk.shortcut-manager`), and called the same way, on any
  implementing handle. A class's namespace docstring lists its parent and its
  interfaces as namespaces; an interface's lists its prerequisites. A type
  with nothing of its own to bind (ConstraintTarget, ShortcutManager: only
  virtual methods) still gets a namespace, saying so. Checked against real
  GTK on Button and Window handles.
- GObject itself: `gobject.object`, `gobject.initially-unowned` and
  `gobject.binding` are generated. `connect-notify!` takes an optional
  detail (`(gobject/connect-notify! w "title" f)` connects to
  `notify::title`), as does every detailed signal. `bind-property` answers a
  Binding handle.
  `freeze-notify!`, `thaw-notify!`, `notify!` and `run-dispose!` work on any
  handle. Withheld on purpose and listed in the file's skip list:
  `ref`/`unref`/`ref_sink`/`force_floating` (ownership is tapi.ownership's
  job), `get/set/steal_data` and `qdata` (raw pointers with no lifetime),
  and `get/set_property` (raw GValue; `tapi.property` covers them). Checked
  against real GTK.
- Argument checks in generated functions, inline before the C call:
  integers against their C type's range (Jolt's FFI silently wraps a value
  just outside it: 2147483648 as a gint arrived as -2147483648), floats and
  doubles are numbers (an integer is converted: `(widget/set-opacity! b 1)`
  used to fail), strings are strings (nil only where GIR allows NULL; a nil
  for a non-nullable `:string` reached C as NULL), and `self` and
  non-nullable object and record arguments are not nil. Only a failed test
  calls `tapi/bad-argument!`, which builds `{:type :tapi/bad-argument :function
  :param :expected :value}` and a message that says what was given
  (`gtk.box/new: spacing must be an integer (gint), got the string "6"`);
  the range is mentioned, with `:min`/`:max`, only when an integer breaks
  it (`margin must be at most 2147483647 (gint), got 2147483648`). Measured on
  `widget/set-margin-top!`: about 10 ns on a 58 ns call. Catching the FFI's
  error instead was considered and measured: entering a `try` costs ~33 ns
  even when nothing throws, and it would miss the NULL string and the
  wrapped integer. Enums and flags are checked by their tables, handles by
  `obj/ptr`/`boxed/ptr`; object types are checked since (type checks,
  below).
- Type checks in generated functions: `self` and every object argument
  is checked against its GIR type before the call, with
  `g_type_is_a` semantics (subclasses pass, and implementations of an
  interface). A wrong type is a `:tapi/bad-argument` naming what came
  (`self must be a GtkBox, got a GtkWindow handle`, `got a pointer to a
  GtkWindow`) instead of a GTK critical, or a crash through a raw
  pointer of another type. How: a handle records its GType when created;
  each generated file declares one `obj/type-check` per type it checks
  (shared by name across files), holding the GType it first accepted and
  a map of answers; generated functions bind `<name>-ptr` with
  `obj/checked-ptr` in place of `obj/ptr`, so the handle test is paid
  once. Measured on `widget/set-margin-top!` (best of five): 50 -> 56 ns
  on one concrete type; 65 -> 94 ns alternating two types (a map lookup;
  updating the fast path on every switch went through Jolt's protocol
  dispatch and cost more). Raw pointers are read for their GType, so they
  must point at a live GObject; integers below 64 KiB are refused as
  pointers. Records (boxed) are not type-checked yet: `boxed/ptr` takes
  any GIBoxed or pointer. Checked against real GTK (it.gtk-smoke, 11
  checks: wrong self, non-widget child, interface, subclass, raw
  pointers right and wrong, small integers, strings, nullable, alternating
  types).
- Enums and flags: an enum is a keyword, flags a set of keywords, in
  arguments, returns, out-parameters and signal arguments
  (`(widget/set-halign! b :center)`, `#{:sync-create}`). Tables are generated
  per GIR namespace (`gtk.enums`, `gobject.enums`) with the keywords in each
  docstring; `jolt -A:dev run -m generate` writes the ones the generated files use.
  Integers are accepted going in; values a table does not know come back as
  integers (an enum) or as one integer inside the set (flags). Members with
  one bit name the bits coming out; zero and mask members (`:default`,
  `:readwrite`) are accepted going in only. An unknown keyword throws
  `{:type :tapi/unknown-enum :enum "GtkAlign" :value :middle}`.
- Property names as keywords: `property_name`, `source_property`,
  `target_property` and `property` string parameters, and signal details,
  take a keyword or a string (`(gobject/bind-property b :label w :title
  #{:sync-create})`). Returned names (`binding/source-property`) are still
  strings (since changed: see Properties).
- Shadowed names, as other bindings have them: a function that GIR marks
  as shadowing another takes its name, and the shadowed one is not
  generated (`tapi.gir/usable?`). `g_timeout_add_full` is
  `main/timeout-add`, `g_idle_add_full` `main/idle-add`,
  `g_list_model_get_object` `list-model/get-item`,
  `g_object_bind_property_with_closures` `gobject/bind-property-full`,
  `gtk_widget_activate_action_variant` `widget/activate-action`, and
  `g_file_copy_async_with_closures` `file/copy-async!`.
- Free functions and `gtype`. Functions of no type are generated, grouped
  by the C header that declares them, as the C documentation groups them:
  `glib.functions.main` (gmain.h: timeouts, idles, sources, the main
  loop), `glib.functions.unicode`, `gtk.functions.show`, ... One namespace
  for all of GLib's ~480 would cost about 100 ms of loading for a program
  that wants a timeout; `glib.functions.main` loads in under 30 ms. Their
  `notified` callbacks have no owner and are held until GLib's destroy
  notify. `jolt -A:dev run -m generate GLib functions` writes every group,
  `functions.main` one. Every type namespace gets a public `gtype` (from
  GIR's `glib:get-type`), e.g. `(list-store/new (string-object/gtype))`.
  The stress application's timer is now `main/timeout-add`, with no
  hand-written FFI; `it.gtk-callbacks` checks timeouts, idles and
  `source-remove` against real GLib (25 checks).
- Optional arguments by name, in a trailing options map: where GLib's
  shorter C function leaves out the priority (`g_timeout_add` for
  `g_timeout_add_full`), so does the generated one, `(main/timeout-add 500
  f)`, and `(main/timeout-add 500 f {:priority 100})` gives it. The default
  is the one the shorter C function passes: `idle-add` uses
  G_PRIORITY_DEFAULT_IDLE (200), as g_idle_add. Required arguments by
  position, optional ones by name; an unknown key or a non-map throws
  `:tapi/bad-argument`. GIR records no defaults, so they are a hand-written
  table in tapi.gen (`param-defaults`, five entries); the code is generated
  (since moved to `tapi.optional`, below).
  By rule, not table, every `io_priority` (G_PRIORITY_DEFAULT) and every
  nullable `cancellable` (nil) is optional too, in async and synchronous
  functions alike: `(file/query-info f "standard::name" #{})`,
  `(file/query-info-async! f "standard::name" #{} cb {:io-priority 10})`. 80 functions in the
  committed bindings; a cancelled Cancellable given by name reaches C
  (it.gtk-smoke).
- Optional parameters are a hand-written table, `tapi.optional`, and the
  generator reads nothing else: a parameter becomes optional only when it
  is written there, never because a GIR file changed. Two groups:
  `by-hand` (the main-loop priorities, each with its reason) and `io`
  (every io_priority and nullable cancellable, 350 functions). The rules
  that found `io` moved to `tapi.optional-rules`, which the generator does
  not load; `jolt -A:dev run -m optional-check` (`generator/dev/optional_check.clj`) runs
  them over the system's GIR files and lists where they and the table
  differ (none today; exit 1 if any), and `--print` writes their entries
  in the table's syntax. Tested: the table's shape (`tapi.optional-test`:
  a default that reads, no parameter twice, by-hand apart from io), the
  generator leaving a parameter positional when the table does not list
  it and refusing an entry that names no parameter, and the rules on the
  sample GIR (`tapi.gen-test`). Regenerating every committed namespace
  from the table changes no file. A string's length stays as C has it,
  `-1` for the whole string: a rule for it was written and dropped, as
  it needed the GIR docs parsed for two characters saved.
- Out parameters holding strings: C writes a `char*` into a zeroed slot;
  a `transfer=full` string is read and freed (`tapi/take-string`), a `none`
  one copied (`tapi/peek-string`), and one C did not write is nil. 49 items:
  `gio.file/load-bytes` answers `[bytes etag]`, `gtk.file-dialog`'s
  text-file `_finish` functions the encoding, `gio.action/parse-detailed-name`
  the action name. SUPPORT.md: GLib 84.2% -> 85.7%, Gio 90.9% -> 91.7%,
  Gtk 96.1% -> 96.3%. Checked with real Gio in it.gtk-smoke (141 checks).
- A returned array with its length in an out-parameter
  (`g_application_command_line_get_arguments`) comes back as one vector;
  the length is read, not returned. Names ignore the parameters a caller
  never sees (array lengths, a callback's user_data and destroy notify),
  so `get_arguments` is the getter `arguments`.
- Deprecated types and functions are generated, always (no flag): 1411
  functions and 79 deprecated types' namespaces more, `widget/show!` and
  `tree-view/new` among them. Each is marked twice:
  - for the editor: `{:deprecated "4.10"}` on the var (GIR's
    `deprecated-version`, or `true`), `^{:deprecated ..}` on a deprecated
    type's namespace, and GIR's `<doc-deprecated>` text in the docstring.
    clj-kondo, and clojure-lsp through it, warn on the require and on each
    call. Functions of a deprecated type carry the type's note.
  - for the running program: the first thing a deprecated function does is
    `(tapi/deprecated! "gtk.widget/show! (gtk_widget_show) is deprecated
    since Gtk 4.10. Use gtk.widget/set-visible! instead.")`, which reports
    each message once per process through `tapi.core/on-deprecated`
    (stderr by default; reset it to collect or silence). A set lookup per
    call after the first.

  The notes are GIR's `<doc-deprecated>`, in Tapi's names: `name-index`
  maps GIR paths, C names and signals to the namespaces and vars Tapi
  ships, so `[method@Gtk.Widget.set_visible]` becomes
  `gtk.widget/set-visible!`, `g_date_time_to_unix()`
  `glib.date-time/to-unix`, and `#GtkListView` and a bare GtkColumnView
  their namespaces; bare C names only when they match exactly. What Tapi
  does not ship keeps GIR's or C's name. Relative links into
  a library's documentation become absolute URLs (`doc-sites`), so
  libadwaita's "See the migration guide" keeps its address.

  Rejected: a warning at build time. Jolt ignores `:inline`, has no compiler
  hook, and caches compiled namespaces, so a compile-time warning would
  show once at best; deprecated functions as macros would stop them being
  passed as values (`(map widget/show! ws)`, a callback). Generating them
  brought GLib's deprecated C plumbing too (`List`/`SList` allocators,
  `Cache`, `Relation`, `Tuples`, `Completion`, `TrashStack`, GObject's
  `ValueArray`): added to `tapi.scope` instead. SUPPORT.md counts deprecated
  items now (Gtk 2942/2986 -> 3715/3769 callables). The stress
  application's widgets section hides and shows each card through
  `hide!`/`show!`. Checked against real GTK.

## Signals and callbacks

- Signals (`tapi.signal`): handlers owned by the handle; exceptions never reach C.
- Signal handlers that return a plain number (`command-line`'s gint
  status) now reach C: the number was dropped as if the signal were void.
  A result C cannot take (nil for a gint) throws `:tapi/bad-return` inside
  the handler's try, so it is reported through `on-error` and C gets 0.
- Callbacks (`tapi.callback`): a callback parameter takes a plain Clojure
  function (or nil where GIR allows it). One C function pointer per
  callback signature, built at compile time by the `cb` macro (like
  `signal/sig`, no `eval`); user_data is a registry id, so a function is
  found without per-call compilation. Lifetime follows the GIR scope:
  `call` until the C call returns, `async` until its one call, `notified`
  until GLib's destroy notify, `forever` for good. A `notified` callback of
  a GObject method is owned by that object's handle, as signal handlers
  are, so a factory that captures its own list box is freed with it.
  Results C takes ownership of get a reference (objects) or a `g_strdup`
  copy (strings). Exceptions go to `callback/on-error`; C gets zero. The
  user_data argument of a callback type is the one GIR marks with
  `closure`, else the last `gpointer` (GAsyncReadyCallback is unmarked).
  Tested with real GTK and Gio inside an application
  (`it.gtk-callbacks`: list store sort, `bind-model!`, tick callbacks,
  `query-info-async!`, errors, nil) and a stress section (sort,
  `bind-model!` churn, an async call per cycle; the callback registry
  stays flat). SUPPORT.md: Gtk 94.4% -> 96.1% of callables, Gio 83.3% ->
  90.5%, GLib 81.1% -> 84.2%; callback items 321 -> about 70. New
  bindings: Gtk.FileDialog, Gtk.StringObject, Gio.File, Gio.FileInfo,
  Gio.ListStore, Gio.ListModel, Gio.AsyncResult, Gio.Cancellable. The
  stress application's settle! now collects until nothing is released:
  releases chain (a list box, then its model, then the model's items).
- Callbacks without user_data, sorted out. Of the 36 items, most never
  needed a new mechanism. 22 take raw C memory and the GDestroyNotify
  that frees it (`g_variant_new_from_data`, `g_task_set_task_data`,
  `g_queue_free_full`, ...): withheld, since a Clojure program has no C
  memory to hand over; the skip list names the GBytes or GValue version
  where there is one. 5 take a function C calls with no user_data at all
  (`g_list_store_find_with_equal_func`, `g_byte_array_sort`): withheld,
  pointing to the `_full` version where there is one. GIR types
  `g_cancellable_connect`'s callback as the untyped GCallback; tapi.types
  now names its real signature (`Gio.CancelledHandler`, void
  (GCancellable*, gpointer)) in a small table of such fixes, and
  `cancellable/connect` is generated (`it.gtk-callbacks`: called once
  with the cancellable, unregistered by `disconnect!`, called at once on
  a cancellable already cancelled). SUPPORT.md groups withheld rows by
  reason, without the C function to use instead.
- Several callbacks in one call, each with its own user_data and destroy
  notify: one registration per callback, nested around the C call; a
  hidden user_data or destroy notify finds its callback through GIR's
  index. `vfs/register-uri-scheme` is generated (`it.gtk-callbacks`: each
  C call reaches its own function, both destroy notifies unregister, nil
  for one registers only the other); `g_dbus_object_manager_client_new`
  and `_for_bus` generate too, untested until a namespace needs them.
  Callbacks sharing one user_data are refused. Of the 11 items, 6 more
  were C-only and are withheld (`g_boxed_type_register_static`,
  `g_error_domain_register` and `_static`, `gtk_cclosure_expression_new`,
  `g_tree_new_full`, and `g_settings_get_mapped`, whose mapping answers a
  raw pointer). `gtk_custom_layout_new` passes its three callbacks no
  user_data and stays out. Regenerating every existing namespace with the
  change gave no diff.
- Callbacks with out arguments, arrays, and results C keeps (2026-12-15).
  When a callback has an out argument, an array or an array's length, the
  handler takes a slower general path (`general-handler-fn`); every other
  callback keeps the fast one.
  - Arrays arrive as vectors. GValues are read as values. A struct
    without a GType (GLogField) is copied into a handle of its own;
    one with a GType is copied as boxed. Objects and strings are borrowed
    from C. The length argument is not passed. Some arrays have no
    length and end in NULL instead.
  - With out arguments, f answers a vector: C's result first, unless it
    is void, then one value per out argument. A GValue that the caller
    allocates is written with `tapi.value/write!`. After a throw, the
    number and pointer outs are zeroed.
  - When C keeps a string result without owning it (a translate func),
    the string is copied with `g_strdup` once per distinct string and
    kept for the rest of the process (`tapi.core/intern-string`).
  - A fundamental-type result with transfer full (GskRenderNode) is
    referenced through GIR's `ref-func` of the type or of a parent.
  - Two generator fixes came out of the live tests:
    - `g_signal_add_emission_hook`'s `data_destroy` says `destroy="3"`
      of itself, so the user_data parameter was taken for a second
      destroy notify. A destroy notify's own `destroy` is now ignored.
    - Three records with a GType are pointer types, not boxed:
      GdkToplevelSize, GdkDragSurfaceSize and GskRenderReplay.
      `g_boxed_copy` refused them with a critical. They are now plain
      structs (`tapi.types/pointer-gtype-records`). `compute-size`
      handlers get the size borrowed, and `gsk.render-replay` gains
      `free!`.
  - Newly generated: `gdk.cursor/new-from-callback`,
    `glib.option-context/set-translate-func!` (and OptionGroup's),
    `log-set-writer-func!`, `signal-add-emission-hook`,
    `gsk.path/foreach`, `gsk.render-replay/set-node-filter!`, and
    `gtk.tree-model-filter/set-modify-func!`.
  - SUPPORT.md: Gsk 89.7% -> 90.5%, GLib 89.0% -> 89.2%, Gdk 95.3% ->
    95.5%, GObject 90.4% -> 90.7%. The only callbacks still listed are
    those without user_data, plus Content(De)SerializeFunc.
  - Tests:
    - `tapi.callback-test`: out arguments, GValue outs, arrays of
      GValues, structs, NULL and NULL-terminated arrays, interned and
      referenced results.
    - `tapi.gen-test` and `tapi.types-test`: the descriptors, the
      emission hook's annotations, pointer-type records.
    - `it.gtk-callbacks`, 48 checks: path points, an emission hook on a
      real `clicked`, `--help` text through a translate func, a node
      filter on a render replay, the log writer's fields.
    - The stress callbacks section foreaches a path and adds and removes
      an emission hook each tick. Over 60 s that was about 24,000 hooks
      and 97,000 points, with the callback registry and memory flat.

## Values

- Properties (`tapi.property`, used as `prop`): `(prop/get w :label)`,
  `(prop/set! w :title "x" :default-width 640)` (pairs, answers the object)
  and `prop/names`, on any
  handle or raw pointer, through `g_object_get/set_property` and a GValue.
  Booleans, all numeric types, strings (nil is NULL), enums, flags, objects
  (interface-typed too; answered as the canonical handle), raw gpointers and
  GStrv (a vector of strings). Enum and flags tables are built from the
  type's class at run time (value nicks), which match the generated tables:
  the smoke test compares every registered Gtk enum. Mistakes throw
  ex-info before GLib is called, with `:property` and `:object`: unknown
  names (with a suggestion), write-only reads, read-only or construct-only
  writes, and values of the wrong type or outside the ParamSpec's range
  (`:tapi/bad-property-value`, with `:min`/`:max`). A `notify` handler
  gets the property's name as a keyword (not the raw ParamSpec), and
  `binding/source-property` and `target-property` return keywords. Checked against Gio
  without a display and against real GTK.
- Boxed values (`tapi.boxed`): a GIBoxed handle owns a pointer and its GType,
  and frees it with `g_boxed_free` when collected, on the main thread through
  tapi.ownership's dispatcher (`own/dispatch!`). `boxed/adopt` takes a
  transfer=full pointer, `boxed/copy` copies a borrowed one. Boxed
  properties (`GdkRGBA`, `PangoFontDescription`, `GBytes`, `GVariantType`,
  ...) read as handles that own a copy (`g_value_dup_boxed`) and take a
  handle of the property's type, a raw pointer or nil; a handle of another
  boxed type throws `:tapi/bad-property-value` naming both. Fields were not
  readable yet (they are since: see Unions and generated structs). Checked against Gio (reads, and that
  a collected handle drops its GBytes reference) and against real GTK
  (GtkTextTag colours and fonts).
- Boxed records in generated code: a record with a `glib:get-type` returns
  a GIBoxed (`boxed/adopt` for transfer=full, `boxed/copy` for
  transfer=none, out-parameters too), and signal arguments of that type
  arrive as handles owning a copy. Record arguments go through `boxed/ptr`
  (a handle or a raw pointer); a transfer=full argument passes
  `(boxed/dup t x)`, so `widget/allocate!` hands GTK its own GskTransform
  reference. Each file declares the `*_get_type` functions it calls. A
  record's own namespace (`gdk.rgba`, generated) takes handles as `self`
  and withholds the record's `free`/`unref`. Records without a GType, and
  `intern` types (GVariant, until tapi.variant), stay raw pointers. `gconstpointer` parameters
  are no longer mistaken for structs by value (`gdk_rgba_equal`). Checked
  against real GTK: `gdk.rgba` on a property's value, and a GtkTextIter
  signal argument.
- Unions and generated structs. `<union>` and record `<field>`s are parsed
  (visibility, bitfields, callback fields, anonymous nested unions and
  records). `tapi.layout` computes each record's and union's C layout from
  its field types (GIR gives no offsets) as a Jolt `layout` descriptor,
  bitfields packed into units of their declared type, low bits first.
  Checked twice: against libgirepository's offsets (generator/test/tapi/layout_test,
  every record and union in the system typelibs) and against gcc itself
  (`generator/dev/layout_check.clj` compiles `offsetof`/`sizeof` for every field:
  0 mismatches; the typelib is wrong for bitfields, anonymous unions and
  GThread, gcc is the judge there). No layout, said so in SUPPORT.md:
  Graphene's SIMD types (16-byte alignment, which Jolt layouts cannot
  express), the GStatic* locks GIR misdescribes, opaque structs.
  `tapi.boxed` handles read fields by keyword (`(:red c)`, ILookup; an
  unknown key throws with a did-you-mean), `boxed/fields` gives them as a
  map, and a value struct (every member visible, no bitfields) is built
  from a map (`rgba/from-map`, or a map wherever one is taken). Generated
  functions take struct arguments by value and by pointer (handle or map),
  return structs by value, and allocate caller-allocated out parameters
  (about 190 more callables: `gtk_widget_compute_bounds`,
  `get_preferred_size`, `get_color`, all of GtkTextIter). Gtk is at 97.6%,
  Gdk 91.6%, Pango 88.6%. A union passed by value is refused (none is, in
  the GTK stack). `boxed/live-count` counts live handles; the stress
  application prints it and checks that it stays flat. Proof:
  `examples/text_view.clj` (a text view with a status line: line, column
  and word count from iterators, uppercase and highlight a selection with
  a tag coloured from a map), `it.gtk-structs` (26 checks) and the stress
  section `structs` (text edits through iterators, tag colour from a map,
  bounds, preferred size, colour, rectangle intersection, iterator
  location in a shown view).
- GLib structures as Jolt layouts (`tapi.abi`): GTypeInstance, GTypeClass,
  GValue (with its data union), GError, GEnumValue/GFlagsValue,
  GEnumClass/GFlagsClass, GParamSpec and its ten numeric subclasses. No
  hand-written offset or pointer size is left in the runtime.
  `core/test/tapi/abi_test.clj` checks every size and field offset against
  libgirepository-2.0's typelib data (it fails on a wrong field type).
  Hot paths read with a type and an offset resolved from the layout at load
  time: a read through `place` or `read-field` costs about 190 ns, which
  tripled a generated call on a raw pointer (184 -> 562 ns). With offsets,
  `prop/get`, `prop/set!` and raw-pointer calls measure the same as before.
  Spike: unions inside structs and arrays of unions work; a nested struct
  must be written out literally (a macro splices GParamSpec into its
  subclasses); bitfields are not supported (later solved by tapi.layout: see Unions
  and generated structs).
- GVariant values (`tapi.variant`). A GIVariant handle owns one reference
  (g_variant_unref when collected; thread-safe, so no main-thread
  dispatch); `@v` is the Clojure value, `=` is g_variant_equal, and it
  prints in GVariant text format. `new` takes a type string, or infers
  one (integers are int64, maps a{sv}, homogeneous vectors a<T>, else av;
  nil and empty collections need a type), and `parse` reads text format.
  Each type converts both ways: basic types, v, m, arrays (a{..} as maps),
  tuples, dict entries; indefinite types (*, ?, r) infer what they leave
  open. GLib.Variant is its own marshal kind in tapi.types, not a boxed
  record: generated arguments take a handle or a Clojure value, lent for
  the call through `variant/call-with` (or `variant/dup` for
  transfer=full), and returns and out parameters are handles by transfer
  (`take` sinks a floating one, `borrow` takes a reference). Signal and
  callback arguments arrive as handles. Properties read as handles and
  set from a handle or a value made with the type the GParamSpecVariant
  declares (tapi.abi gains its layout). 7 generated files regenerated;
  SUPPORT.md: the 9 GVariant properties implemented (Gio 94.7% -> 97.0%
  of properties). Tested: tapi.variant-test (round trips of every type,
  inference, errors), tapi.property-test, tapi.gen-test, it.gtk-smoke (action
  state, change-state and activate handlers, targets through function and
  property, an out parameter), and a `variants` stress section: 27,500
  state changes, activations and target round trips in 60 s, live
  handles (`variant/live-count`, now a stress flat key) and RSS flat.
- Arrays of bytes, numbers, booleans and enums (84 functions: loading and
  saving files, streams, GBytes, checksums, a drop target's types). Bytes
  are byte-arrays both ways, and a string goes in as UTF-8; the others
  take a collection and answer a vector. A length parameter, in or out, is
  not a Clojure one. No bytes are an empty array, also when C gives NULL.
  - With a GAsyncReadyCallback C reads the bytes until it calls it
    (g_file_replace_contents_async makes no copy), so they are freed then
    (`tapi.core/call-keeping-bytes`), also when no callback is given.
  - GIR calls some arrays arguments that C writes into
    (g_converter_convert), and g_utf8_validate answers a pointer into its
    own argument: withheld by hand. Two arrays with one length are skipped,
    as they could differ.
  - Found on the way: methods that consume their instance
    (gsk_transform_translate, g_dbus_method_invocation_return_value,
    gdk_content_formats_union; 29 calls) got the handle's own reference,
    and the value was freed twice. They get one of their own now.
  - Tested in tapi.array-test, it.gtk-structs, and the stress application's
    arrays section.
- Named errors (2026-12-12): a thrown GError has :error, its C constant as
  a keyword (`:g-io-error/wrong-etag`). `<lib>.errors`, generated from the
  GIR files' glib:error-domain, ties each domain (35) to its enum table,
  and every generated namespace that can throw requires its library's. All
  35 domain strings were compared with what the libraries report. The
  domain is part of the name, as :failed and :not-found are in many; it is
  the constant's prefix, not the domain string, which can differ
  (G_SPAWN_ERROR is "g-exec-error-quark"). Where two constants share a
  code, the first names it (:g-io-error/broken-pipe, not
  connection-closed). Not named: g-spawn-exit-error-quark, whose codes are
  exit statuses. Tested in tapi.error-test.
- Templates (`tapi.template`, 2026-12-12): `defclass` takes :template (a
  resource path), :children {id type} and :callbacks {name f}.
  - `(:greeting self)` is a child: handles answer keyword lookup
    (`ILookup`), and a name that is no child throws, so typos show.
  - Handlers: a GtkBuilderScope derived from GtkBuilderCScope, one per
    class, answers GClosures with one generic marshaller, which reads each
    GValue by its type. Nothing is looked up by name at run time, so
    --closed-world works. Callbacks are found at each call, so reloading a
    namespace replaces them in live widgets.
  - GTK only warns about a template it cannot build, so the UI file is
    checked against the class in class_init and `new` throws. What only
    GTK can tell (a wrong property) shows as missing children; a class
    without :children gets GTK's warning alone.
  - In a parent's instance_init an object is still of the parent's type;
    a handle made then is given the type being made (`obj/initializing`).
  - `tapi.resource/register!` builds the GResource into the binary, but
    reads the file when run from source: Jolt caches compiled code, and a
    UI file that changed would not be noticed.
  - Rejected: a macro that makes children bare symbols (linters see
    undefined names) and `defcallback` (which class is it for?).
  - Tested in it.gtk-templates (42 checks), it.editor, and the stress
    application's templates section.
- Arrays of objects and strings in signals arrive as vectors, without their
  length: `gio.application/connect-open!` (the files of the command line or
  a file manager). Found missing by examples/editor.clj, whose it.editor
  (29 checks now) drives the application step by step.
- String arrays in generated code: a `utf8[]`/`filename[]` argument takes a
  collection of strings (nil where GIR allows NULL), passed as a
  NULL-terminated `char**` that C borrows; a length argument of its own
  (`argc`) is hidden and passed as the count. A returned NULL-terminated
  array comes back as a vector, freed by its transfer (`g_strfreev` for
  full). The conversion lives in `tapi.core` and `tapi.property` uses it for
  GStrv properties. This brings `gio.application/run`,
  `gtk.application/set-accels-for-action!` and its getters, and
  `widget/css-classes`/`set-css-classes!`. Arrays C would keep
  (transfer=full arguments), arrays returned with a length, fixed-size
  arrays and arrays of anything but strings are still skipped.
- GLib lists returned as vectors. A returned GList or GSList of objects,
  strings, boxed records or variants becomes a vector (`tapi/take-list`:
  one walk reads both, as each starts with `data` then `next`), freed by
  its transfer: the list with `container`, the elements too with `full`.
  NULL is `[]`. Objects come back as the handles Clojure already holds.
  New: `gtk.application/windows`, `list-box/selected-rows`,
  `text-iter/tags`, `marks`, `get-toggled-tags`,
  `widget/list-mnemonic-labels`, `window/list-toplevels`, and across the
  GIR files Gio's volume monitor, app infos, resolver and file enumerator
  results, Gdk's seats and devices, Pango's attributes and lines.
  Docstrings name the element type (`GLib.List<Window>`). GLib's own
  GHashTable API (46 callables) is withheld as C-only, by name prefix.
  Tested: `it.gtk-containers` (both kinds, borrowed and container
  transfer, empty lists, the same handles back, rows reached only
  through a list still freed) and `gtk.application/windows` in
  `it.gtk-callbacks`. SUPPORT.md:
  Gtk 97.6% -> 98.2%, Gio 92.0% -> 93.7%, Gdk 91.6% -> 92.5%, Pango
  88.6% -> 90.1%.
- GLib lists as arguments C borrows (transfer=none), of strings or of
  objects: a collection becomes a GList or GSList for the call and is freed
  after it (`tapi/call-with-string-list`, `call-with-object-list`); nil and
  an empty collection are NULL, GLib's empty list. Each object is checked
  against the element type as the list is built, so a wrong element is
  refused before C sees it. New: `gio.app-info` (`launch-uris`, `launch`,
  `all`, ...) and `gdk.file-list` (`new-from-list`, `files`, for
  dragging files). Tested in `it.gtk-containers`: a file list there and
  back, a wrong element refused, `touch %F` launched with two URIs makes
  both files, and `app-info/all` (elements with transfer=full).

## Classes and actions

- GObject classes defined in Clojure (`tapi.class`), with their state in an
  atom. `defclass` registers a GType derived from GObject; each property
  is a view onto a key of the instance's atom: GTK reading it reads the
  key, setting it (prop/set!, a binding) swap!s. A watch on the atom emits
  notify once per property whose key changed (properties are declared
  with G_PARAM_EXPLICIT_NOTIFY, so GObject does not announce sets again),
  and a validator refuses a value that does not suit its property at the
  swap!. The atom may hold more keys than the properties. It lives in the
  handle (a new mutable field, made on first use), as signal handlers do,
  so a state that refers back to its object is collected with it; while C
  holds the object the toggle reference keeps the handle, and so the
  state, alive. Types: :string :boolean :int :uint :int64 :double :object
  (with :of). Instances made by C work too: set_property during
  construction finds no handle yet and makes it. Registering again with
  the same properties (a namespace reload) answers the class; with others
  it throws, since GLib cannot change a type. tapi.abi gains GObjectClass
  and GTypeQuery layouts (checked against the typelib); tapi.property gains
  read-value and write-value!. examples/todo.clj is now a ListStore of
  Todo objects, with no side table of ids. Tested: tapi.class-test (no
  display), it.gtk-classes (bind-property, a list store keeping an
  instance whose state refers back to it, freed once removed, an instance
  made by C), and a `classes` stress section (four instances a tick, the
  ownership tables and object count flat).
- Classes with a parent other than GObject (`tapi.class`): `:parent` takes
  a GType (`(box/gtype)`) or a class made here; abstract parents work,
  final types and non-GObject types are refused at `defclass`. Final
  means GLib's flag or, since most of GTK's final widgets are not flagged,
  no public class structure in the GIR: the generator marks those classes
  (`gen/final-class?`) and their namespaces record themselves when loaded
  (`obj/final-type!`; 11 committed ones, GtkLabel, GtkListBox,
  AdwHeaderBar among them), so `{:parent (label/gtype)}` is refused. Class and
  instance sizes come from `g_type_query` of the parent. A generic
  `:class-init (fn [klass] ...)` runs once, inside class_init, after the
  properties are installed: the place for anything set on a class
  (class actions, templates, CSS names). A property the parent has
  already, or a `:class-init` that throws, makes every `new` throw (GLib
  has made the class by then; the error is kept on the class). `new`
  puts the class's own keys into the state and sets any other through
  `prop/set!`, so a Box subclass takes `:spacing`. A class derived from a
  class made here has both classes' properties in one atom. Tested in
  it.gtk-classes (a GtkBox subclass appended to a box and found as its
  parent, class_init once, a two-level subclass, a refused clash, a
  throwing class_init, a widget subclass whose state refers back to it
  freed once removed from its parent, GtkLabel refused; 26 checks).
- Virtual functions (`tapi.vfunc`). The generator gives each class that can
  be derived from an `override-x!` and a `parent-x` per virtual function
  (268 of them), with the offset in the class structure that tapi.layout
  computes (layout-check compares those with gcc). Plain functions called
  in `:class-init`, as install-class! is: they complete in an editor and an
  unused one is dropped from a build. An `:overrides` map was rejected, as
  finding the function by name at run time would stop the tree-shake.
  - C passes no user_data, so there is one C pointer per virtual function
    and the Clojure function is found from the instance's GType upwards.
  - `parent-x` takes the class that calls. When the parent was made here
    too, the C pointer is the same one, so a dynamic var tells it which
    class to start from; otherwise a subclass would find itself again.
  - An instance whose handle was collected gets the C function the class
    had. C still calls such objects: a closed window unparents its child
    only when it is freed (plain C too), so unroot came after both handles
    were gone and saw the default state. Instances are marked with qdata
    on the C object, and one that had a handle and has none is left to C.
  - `class/new` takes a floating object with `acquire`: adopt would drop
    the reference if a function C called during construction had already
    made its handle.
  - Tested in it.gtk-vfuncs (20 checks), in the stress application's widgets
    section, and by examples/gauge.clj.
- Widget children, unparented on dispose. A GtkWidget subclass must
  unparent its children in dispose, or GTK warns at finalize and they are
  never freed. Tapi does it for every widget class made with `defclass`:
  the topmost class made here sets dispose, which calls the dispose it
  replaced (a GtkBox lets go of its own children there) and then unparents
  what is left, on raw pointers. Rejected: a dispose of the program's own.
  The widget is usually disposed because its handle was collected, so its
  state is gone (a handler saw the defaults), and a handle made there
  revives the object: it was disposed again at every collection and never
  freed. Tested in it.gtk-classes (33 checks), with G_DEBUG=fatal-warnings
  too, and in the stress application's widgets section.
- Class actions (`tapi.action/install-class!`, gtk_widget_class_install_action
  and install_property_action), called from `:class-init`, or given as
  `:actions {prefix actions}` in `defclass`, which tapi.class turns into
  that call. (At first tapi.class loaded tapi.action by name, through
  requiring-resolve, only for a class with actions; that stopped
  `jolt build --closed-world` from dropping any unused code, so tapi.class
  now requires it.)
  Every instance has them, nothing is made per instance, subclasses
  inherit them. A handler gets the widget: `(f widget)`, or
  `(f widget value)`; `{:property :done}` sets a property (a boolean
  toggles), and cannot be combined with :on-activate or :parameter;
  :state, :enabled and :accels are refused with a reason. GTK's activate
  function has no user_data: one C function finds the handler by the
  widget's type, or the nearest ancestor that installed it, and the
  action's name. The parameter type is GTK's own, read back with
  gtk_widget_class_query_action (an int property action takes "i").
  `qualify`, `set-action!` and `set-enabled!` find class actions as they
  find a widget's group (`(set-enabled! row :todo :delete false)` is
  gtk_widget_action_set_enabled: that widget only); a group action with a
  class action's name is refused. Fixed on the way: a widget's groups were
  forgotten on `destroy`, through a handler owned by the widget's handle,
  so a widget freed after its handle left its entry behind, and a new
  widget at the same address answered with the old one's actions. They
  are forgotten at finalize now (g_object_weak_ref). Tested:
  it.gtk-actions (handlers get the widget and the value, property actions
  for a boolean and an int, per-widget enabling, a subclass inheriting,
  a group beside class actions, eight refused mistakes, the stale-group
  regression; 71 checks), and a `widgets` stress section (four cards a
  tick, removed through their class action).
- Actions declared as data (`tapi.action`). `install!` adds one GSimpleAction
  per entry of a map (name -> function, or a spec: :on-activate,
  :parameter, :state, :state-type, :on-change, :enabled, :accels) to an
  application (app.), an application window (win.) or, with a prefix,
  any widget, through a GSimpleActionGroup of its own
  (gtk_widget_insert_action_group). A handler gets the parameter's Clojure
  value. A state given as an atom stays in step both ways: a watch sets
  the action's state, and GTK's change requests are reset! into the atom
  unless its validator refuses (the watch holds the action weakly).
  Stateful actions keep GLib's defaults (a boolean toggles, a radio takes
  its parameter). `set-action!` connects a GtkActionable to an action,
  making its target with the action's own parameter type (150 is an int32
  for a :int action, where inference would give int64); `set-enabled!`;
  `qualify` gives the name as a string. All three check the action
  exists, a widget's through its groups, which tapi.action keeps by widget
  pointer until the widget is destroyed (GTK cannot answer them). Every
  entry is checked and made before any is added.
  Action names with dots are refused (they read as prefixes). Uses its
  own C bindings, no generated namespace. examples/todo.clj uses it.
  Tested: it.gtk-actions (app, window and widget targets, parameters,
  boolean and radio state through an atom, a validator refusing, accels,
  a button bound by name, radio check buttons, enabling, switching and
  clearing a button's action, sixteen refused mistakes; 49 checks).
- Groups another object owns, and actions rooted where C holds them
  (`tapi.action`, `tapi.ownership/hold-by!`). `gio.simple-action-group`
  is generated; `install!` fills a GSimpleActionGroup like any action map,
  and its actions are named by the group, the prefix it is inserted under
  and the name, as a widget's are: `(set-action! btn group :doc :save)`
  (the prefix cannot be checked: a group does not know where it is
  inserted). A plain GObject class can keep the group in its state and
  insert it into whichever widget shows it. Found on the way: every
  action `install!` made was rooted globally, since C held it, so a
  handler capturing a window (`win.` actions) or the widget whose own group
  held it (`install! row :todo {...}`) kept that widget alive for good.
  `own/hold-by!` roots a handle C holds in another's handle instead of
  globally, as a widget is rooted in its parent's (`hosts`, a new stats
  key); tapi.action roots each action in its map's handle and a widget's
  group in the widget's, so the cycle is garbage once C lets the widget
  go. hold-by! must come after the C call that makes the holder hold the
  object: a first version called it before, and about one card in 200
  leaked in the stress application, because the group's handle could be
  collected before the insert, and the handle made for the group after
  had no host. Tested: it.gtk-actions (a doc's group inserted into a
  widget: a button, qualify, a parameter, a state atom, enabling; the doc
  freed once the widget lets the group go; a row whose own group's
  handler captures it freed once removed through that handler; three
  refused mistakes; 87 checks), and the `widgets` stress section (each
  card's own group captures the card, and each card owns a group
  inserted into it). Not covered: a group inserted with
  `widget/insert-action-group!`, or an event controller added with
  `add-controller!`, is held by the widget without Tapi knowing, so a
  handler of it that captures the widget keeps the widget (since
  covered: see Objects a widget holds).
- Signals of a class's own (`tapi.signal/new!`, `:signals` in `defclass`).
  `new!` is g_signal_newv, called in `:class-init` with the class
  structure as C calls g_signal_new in class_init; `:signals` is a
  shortcut that calls it before `:actions` and `:class-init`, as
  `:actions` is for `install-class!`. Argument and result types are the
  property keywords (:boolean :int :uint :int64 :double :string :object),
  or a GType (enums and boxed types included) or a defclass class.
  G_SIGNAL_RUN_LAST; a :boolean result gets
  g_signal_accumulator_true_handled (the first true stops the emission,
  as GTK's own boolean signals do). `connect!` with three arguments and
  `emit!` (g_signal_emitv) work by name on any signal, a detailed one
  included: the handler is a GClosure whose one marshaller reads the
  GValues (`prop/read-value`) and checks the result against the return
  type, so nothing about the signal is needed at compile time, unlike the
  generated `connect-x!` functions and their per-signature callables. The
  closure carries the handler id, as connect_data's user_data does, and
  its finalize notifier is the same destroy notify, so these handlers are
  owned by the handle like the rest. `emit!` checks the argument count and
  each value against the signal's types before C (`prop/check-type!`, the
  property checks split from their ParamSpec). Tested: it.gtk-signals
  (both ways of declaring, objects, numbers, an enum, a defclass type, the
  true-handled and last-answer results, refused arguments and unknown
  names, inheritance, a throwing handler and a bad result, a library's
  signal and a detailed one, three refused declarations, a handler
  capturing its instance freed with it, disconnect; 27 checks), a UI file
  connecting to one (it.gtk-templates), and a `signals` stress section.
- Constructors are `new` (`button/new`, `button/new-from-icon-name`), and
  so are `class/new` and `variant/new`; they were `make`, because `new` is
  a special form. It is one only unqualified: `button/new` is an ordinary
  call, and nothing in a generated namespace calls its own constructor.
- Interfaces (`:implements` in `defclass`). A map of interface GType to a
  function run once with the interface's structure, or nil: C's
  G_IMPLEMENT_INTERFACE and its iface_init. The generator gives each
  interface namespace an `override-x!` for each of its functions
  (`list-model/override-get-item!`), and `vfunc/override!` takes an
  interface structure as well as a class structure; the parent's version
  (g_type_interface_peek_parent) is not generated yet. `defclass` refuses
  a type that is not an interface, one whose prerequisite the class is
  not (GtkEditable needs a GtkWidget), and an interface property also
  declared in `:properties`. An interface's properties become keys of the
  state, of the interface's type (g_object_class_override_property;
  property ids are global across a class and its interfaces), and a
  parent that has the property already keeps it. `new` refuses a
  GListModel missing one of its three functions, which C would call
  without checking (`required-functions`, GListModel only so far).
  `prop/check-type!` now checks enums and flags against their members, so
  an interface's enum property (GtkOrientable's orientation) refuses a
  bad keyword at the `swap!`. The README's example keeps the notes in a
  vector the view reads directly. Tested: it.gtk-interfaces (C calling
  the functions, an interface property notifying once each way, a
  subclass, a list view showing the model and freeing it with its items,
  seven refusals; 22 checks, 23 with the floating row, see
  "A borrowed floating object is not sunk"), and a
  `models` stress section.

## Applications and libraries

- Gio.Application and Gtk.Application are generated (`gio.application`,
  `gtk.application`). Checked against real GTK: an application with
  `:non-unique` runs, `startup`, `activate` and `shutdown` fire once each,
  the `activate` handler gets the application's own handle, a window added
  in it knows its application, and `run` returns the exit status. `run`
  takes argv as C does, program name first:
  `(gio-app/run app (cons "hello" args))`. `examples/hello.clj` runs as one.
- Gtk.Application examples, each checked against real GTK: actions with
  shortcuts (`examples/app_actions.clj`: `gio.simple-action`,
  `gio.action-map/add-action!`, a button tied to an action by name),
  several windows with the application quitting after the last
  (`app_windows.clj`), and a command line handled by the application,
  also when a second run hands it to the first (`app_command_line.clj`,
  `gio.application-command-line`). `notify_bindings.clj` and `hello.clj`
  run as applications too.
- libadwaita: `adw.application`, `application-window`, `toolbar-view`,
  `header-bar`, `status-page`, `toast` and `toast-overlay` are generated
  with nothing skipped, and `examples/adw_toast.clj` runs on them (a
  header bar, a status page, toasts with an Undo button). Checked against
  real GTK: an Adw.Application runs, content and child getters answer the
  same handles, a toast's `button-clicked` and `dismissed` reach their
  handlers, and `add-toast!` hands the overlay its own reference: a toast
  stays alive in the overlay without handles and is freed once dismissed,
  with a handler that captured it.
- Cairo. tapi.types knows cairo's types without cairo's GIR file (often
  not installed, and it declares types only): Context, Surface, Pattern,
  Region, Device, FontOptions, FontFace and ScaledFont are boxed types of
  libcairo-gobject, whose copy and free are cairo's reference counting.
  A generated file that uses one names libcairo-gobject.so.2 in its
  header. `tapi.cairo` is written by hand, as pycairo is for PyGObject:
  paths, fills and strokes, source colours and gradients, transforms,
  save and restore, clipping, dashes, line caps and joins, operators,
  cairo's toy text, image surfaces (`pixel`, `write-png!`) and `status`.
  It follows the generated conventions (commands answer the context,
  keyword enums, checked arguments). New: `gtk.drawing-area` with
  `set-draw-func!`, `gdk.functions.cairo`, and `examples/drawing.clj`, a
  bar chart a slider redraws. Tested: `it.gtk-cairo` (fills, translucency,
  gradient, save/restore, dashes, text extents, a PNG, cairo's sticky
  error, four refusals, a GDK function on the same context, a drawing
  area's draw function in a shown window with its allocated size, and
  `queue-draw!`). SUPPORT.md: Gtk and Gdk have no unsupported items left;
  Gdk 92.9% -> 94.8%, Gsk 85.9% -> 87.8%.
- PangoCairo. Generated: `pangocairo.functions.pangocairo` (create-layout,
  show-layout!, update-layout!, layout-path!, the context's resolution and
  font options), `pangocairo.font-map`, `pangocairo.font`, and Pango's
  `pango.layout`, `pango.font-description` and `pango.context`. cairo's
  GIR file is still not needed: `tapi.types/cairo-namespace` stands in for
  it with the cairo enums other GIR files name (FontType for PangoCairo's
  font maps, Content), shaped like a parsed GIR namespace, so the
  generator writes their tables to `cairo.enums` as usual
  (`with-cairo`; a cairo GIR that is installed replaces it). deps.edn
  declares libpango and libpangocairo. `examples/drawing.clj` labels its
  bars with Pango and has a markup title. Tested: `it.gtk-cairo` (21 new
  checks: a layout's font description, pixel size and extents, its ink on
  an image surface and nowhere else, markup, a length in bytes, a
  context's resolution, font
  maps by cairo.FontType, three refusals, `widget/create-pango-layout` in
  a draw function). SUPPORT.md: PangoCairo 30 / 30.
- Slow growth under load explained: GTK's, not Tapi's. The stress
  application now splits its memory at each sample (Jolt's heap, what
  malloc has in use of what it holds, resident memory by kind of mapping)
  and reports malloc in use at the end. Jolt's heap stayed flat; malloc
  in use grew 10 -> 29 MB in 10 minutes, from the widgets and windows
  sections. Cause: GTK 4.24.2's GtkSettings answers the transfer-none
  `get_color` for `accent_color` with a new reference, so every style
  computed while the desktop sets an accent colour leaks 80 bytes; a C
  program that creates, measures and frees a label leaks the same, and
  none when the setting is reset. Fixed upstream in GTK commit 0cc3f783
  (MR 10635, 4.25.0 on), not on the gtk-4-24 branch. With
  `GDK_DEBUG=no-portals` malloc in use stays at 10.4-10.5 MB for 10
  minutes. Resident memory still rises for a few minutes (416 -> 450 MB)
  while malloc keeps freed memory: with `malloc_trim` at each sample it
  wanders 421-444 MB, with one arena it stops at 441-445 MB after two
  minutes.
- The one-hour stress run with every section passes (2026-12-14, e7b8053),
  the first since parent rooting went: 37 checks, every count flat and
  back to the baseline after teardown, malloc in use 10.6 MB after
  warm-up and 10.7 MB at the end (flat from minute 6), Jolt's heap 259 MB
  throughout, resident memory 436 -> 449 MB by minute 13 and flat after
  (malloc keeping freed memory). Run under Xvfb with
  `GDK_DEBUG=no-portals` (GTK 4.24's accent-colour leak, above), on two
  cores at nice 19: about 220,000 ticks.

- GIR parsing moved to Giran (2026-12-15), a library of its own, so that
  Rasma, a UI language that checks GTK types, properties and signals, can
  share it. `tapi.xml` and `tapi.gir` became `giran.xml` and `giran.gir`,
  unchanged except for their names, `:kind :giran/bad-xml` on XML errors,
  and `parse-long`. Their tests moved too. Giran adds `giran.repo`:
  - It loads namespaces through their includes, from GObject
    Introspection's search path.
  - It indexes types by qualified name and answers `is-a?`, parent
    chains and interfaces.
  - It finds properties and signals inherited from parents and
    interfaces.

  Tapi's generator uses only `giran.gir`. Regenerating every namespace
  changed no file, and SUPPORT.md did not change. Giran's tests pass on
  Jolt and on the JVM.
