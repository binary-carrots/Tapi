# Tapi

*GTK Development, Electrified.*

Tapi binds GTK4 and libadwaita to Clojure on [Jolt](https://jolt-lang.net/),
generated from GObject Introspection (GIR) data. The name is Ṭapi,
Chaldean for "attach, glue together".

See [ROADMAP.md](ROADMAP.md) for status and next steps, and
[SUPPORT.md](SUPPORT.md) for what is bound: per GIR namespace, how many
callables, signals and properties work, and what keeps the rest out.

**Platform: Linux, tested on x86-64.** The GLib structures the runtime
reads (GValue, GParamSpec, enum and flags classes, GError) are Jolt
`layout`s in `tapi.abi`, so their sizes and offsets follow the machine, and
`core/test/tapi/abi_test.clj` checks them against what libgirepository reports.
Other Linux architectures should work but are untested. Other systems also
need their library names under `:jolt/native` in each `deps.edn`, which list
Linux ones only.

## Layout

One repository, six folders, each with its own `deps.edn`. `adw` depends on
`gtk`, `gtk` on `core`, `soup` on `core` alone, and `webkit` on `gtk` and
`soup`; a project depends on the ones it needs (see
[Using Tapi from a project](#using-tapi-from-a-project)). `generator` stands
alone: it needs neither the runtime nor any native library. It reads GIR
files with [Giran](https://github.com/binary-carrots/Giran), a library of its
own, which other tools that read GIR use too.

```
core/                     the runtime, and GLib, GObject and Gio
  src/tapi/abi.clj             GLib structures the runtime reads, as Jolt layouts        (done)
  src/tapi/core.clj            runtime: booleans, strings, GError, enums and flags       (done)
  src/tapi/object.clj          GIObject: canonical handle, owns a toggle reference and its handlers (done)
  src/tapi/ownership.clj       adopt/acquire, toggle-ref ownership, main-thread release  (done)
  src/tapi/signal.clj          connect!/emit!/disconnect!, new! for a class's own signals; handlers owned by the handle; exceptions never reach C (done)
  src/tapi/callback.clj        Clojure functions as C callbacks, lifetime by GIR scope    (done)
  src/tapi/class.clj           GObject classes defined in Clojure, state in an atom        (done)
  src/tapi/template.clj        templates: UI files for widget classes                      (done)
  src/tapi/resource.clj        GResource files, built into the binary                      (done)
  src/tapi/property.clj        prop/get, prop/set! on any handle                         (done)
  src/tapi/value.clj           GValues to and from Clojure                               (done)
  src/tapi/boxed.clj           GIBoxed: owns a struct, reads its fields; built from maps   (done)
  src/tapi/variant.clj         GIVariant: GVariant values to and from Clojure            (done)
  src/tapi/action.clj          actions declared as data on an app, a window or a widget  (done)
  src/tapi/main.clj           run-on-main (g_idle_add)                                  (research, after working applications)
  generated/              glib.*, gobject.*, gio.*
gtk/                      GTK, Gdk, Pango, PangoCairo, cairo, Graphene
  src/tapi/cairo.clj          drawing with cairo
  src/tapi/gtk.clj            makes GTK's symbols global, for GtkBuilder and templates
  generated/              gtk.*, gdk.*, pango.*, pangocairo.*, cairo.enums, graphene.*
adw/                      libadwaita
  generated/              adw.*
soup/                     libsoup 3: HTTP, on Gio's main loop; needs no GTK
  generated/              soup.*
webkit/                   WebKitGTK 6 and JavaScriptCore
  generated/              webkit.*, javascriptcore.*
generator/                GIR files -> the generated/ folders above, which are committed
                               (GIR XML -> plain Clojure data is Giran's: giran.xml, giran.gir)
  src/tapi/names.clj           gtk_window_set_title -> set-title!                        (done)
  src/tapi/types.clj           GIR type -> FFI type + marshalling                        (done)
  src/tapi/layout.clj          C layouts of records and unions, computed from GIR fields (done)
  src/tapi/gen.clj             data -> generated .clj namespaces; objects are handles    (done)
  src/tapi/support.clj         the support matrix: status of every callable, signal, property (done)
  src/tapi/scope.clj          what Tapi leaves out of the bindings it ships, by hand
  src/tapi/output.clj         which folder a namespace is written to
  src/tapi/optional.clj       optional parameters, by hand; optional_rules.clj checks it
  gir/                    vendored .gir files (planned; empty, generate reads /usr/share/gir-1.0)
  dev/generate.clj        writes binding namespaces (jolt -A:dev run -m generate)
  dev/inspect.clj         print what the parser sees
  dev/support.clj         writes SUPPORT.md (jolt -A:dev run -m support)
  dev/layout_check.clj    checks every computed struct layout against gcc (jolt -A:dev run -m layout-check)
  dev/optional_check.clj  checks tapi.optional's table against the GIR files (jolt -A:dev run -m optional-check)
deps.edn                  all of it together, for working on Tapi: the :dev alias
dev/                      benchmarks; load_check.clj loads every generated namespace and
                      looks up every C function (jolt -A:dev run -m load-check)
examples/hello.clj    testing ground: try generated bindings against real GTK (not documentation)
examples/hello_repl.clj  experiment: a window rebuilt live on each REPL reload
examples/notify_bindings.clj   notify handlers and binding names as keywords
examples/app_actions.clj       application actions with shortcuts (Ctrl+H, Ctrl+Q)
examples/app_windows.clj       several windows; quits when the last one closes
examples/app_command_line.clj  handles its own command line, also from a second run
examples/adw_toast.clj         libadwaita: header bar, status page, toasts with Undo
examples/todo.clj              a todo list: ListView, a list item factory, a ListStore model
examples/counters.clj          tally counters: GtkBox subclasses with class actions, inherited
                               by a subclass, enabled per widget, a property action
examples/text_view.clj         a text view with a status line; text iterators, tags, colours from maps
examples/colors.clj            a colour picker and its scheme: GdkRGBA as maps, gdk_rgba_parse, HSV
examples/drawing.clj           custom drawing: a drawing area, tapi.cairo, Pango text, a slider that redraws
examples/editor.clj            a text editor, its window a UI file (compile it first, see the file):
                               opens and saves files without blocking, asks about
                               unsaved changes, several windows, files from the command line
examples/gauge.clj             a widget of one's own: measure, size_allocate and snapshot
                               overridden, a label inside
examples/stress.clj            churns windows, list rows and box children; checks the
                               ownership tables stay flat (needs a display)
                               (each runs with jolt -A:dev run -m and its namespace, e.g. app-actions)
test/                 the runner, and test/it/, which needs a display; unit tests are in
                      core/test and generator/test
```

## Try it

```
jolt -A:dev run -m runner                                   # tests
jolt -A:dev run -m inspect /usr/share/gir-1.0/Gtk-4.0.gir   # namespace summary
jolt -A:dev run -m inspect /usr/share/gir-1.0/Adw-1.gir ToolbarView
jolt -A:dev run -m stats /usr/share/gir-1.0/Gtk-4.0.gir        # naming rules over a whole namespace
jolt -A:dev run -m typestats Gtk Adw Gio                       # how much is expressible as FFI signatures
jolt -A:dev run -m support                                     # rewrite SUPPORT.md, the support matrix
```

(`gir1.2-gtk-4.0` and `gir1.2-adw-1` on Debian/Ubuntu.)

## Generate and use

```
jolt -A:dev run -m hello                           # examples/hello.clj, the testing ground
jolt -A:dev run -m generate Gtk Button Window Widget   # writes gtk/generated/gtk/button.clj, ...
jolt -A:dev run -m generate all                    # every namespace Tapi ships, a few seconds
jolt -A:dev run -m generate Gtk all                # one library
jolt -A:dev run -m generate GLib functions.main    # free functions of gmain.h -> glib.functions.main
xvfb-run -a jolt -A:dev run -m it.gtk-smoke        # 158 checks against real GTK
xvfb-run -a jolt -A:dev run -m it.gtk-leaks        # object lifetime with real widgets, also inside an Application (42 checks)
xvfb-run -a jolt -A:dev run -m it.gtk-callbacks    # callbacks: sort, bind-model!, tick, async Gio, timeouts, arrays, outs (48 checks)
xvfb-run -a jolt -A:dev run -m it.gtk-classes      # classes defined in Clojure: binding, list store, lifetime (33 checks)
xvfb-run -a jolt -A:dev run -m it.editor           # the editor example, driven step by step (31 checks)
xvfb-run -a jolt -A:dev run -m it.gtk-templates    # widget classes with a UI file (43 checks)
xvfb-run -a jolt -A:dev run -m it.gtk-signals      # signals of a class's own; connect!/emit! by name (27 checks)
xvfb-run -a jolt -A:dev run -m it.gtk-interfaces   # interfaces: a list model of our own in a list view (23 checks)
xvfb-run -a jolt -A:dev run -m it.gtk-vfuncs       # virtual functions: measuring, drawing, layout managers (20 checks)
xvfb-run -a jolt -A:dev run -m it.gtk-actions      # actions declared as data (87 checks)
xvfb-run -a jolt -A:dev run -m it.gtk-structs      # structs: text iterators, bounds, colours, maps (28 checks)
xvfb-run -a jolt -A:dev run -m it.gtk-cairo        # drawing: cairo, Pango text, a drawing area (43 checks)
jolt -A:dev run -m it.soup                         # libsoup against a local server of Gio's: async GET, status, headers, errors (8 checks)
jolt -A:dev run -m it.webkit                       # a web view: load-changed, JavaScript and its values, decide-policy (10 checks)
xvfb-run -a jolt -A:dev run -m it.late-gtk         # GTK loaded after the first GObjects (6 checks)
xvfb-run -a jolt -A:dev run -m it.make-all         # makes and frees one of each Gtk and Adw type (145 checks)
xvfb-run -a jolt -A:dev run -m it.background       # a future working while the application runs
xvfb-run -a jolt -A:dev run -m stress 30           # the stress application, 30 s (default 10 minutes)
```

Without Xvfb, GTK's Broadway backend works as a headless display too:
`gtk4-broadwayd :7 &`, then prefix the commands with
`GDK_BACKEND=broadway BROADWAY_DISPLAY=:7`. Broadway itself grows by about
6 KB per window opened (C too), so it is fine for checks, not for the
stress application's memory figures.

```clojure
(require '[gtk.button :as button] '[gtk.widget :as widget] '[gtk.window :as window]
         '[tapi.property :as prop])

(def btn (button/new-with-label "Hickey"))
(prop/set! btn :halign :center :tooltip-text "Who made Clojure?")  ; any property, by name
(widget/add-css-class! btn "suggested-action")                     ; a Widget function on a Button
(button/connect-clicked! btn (fn [self] (println "You clicked" (prop/get self :label))))

(def win (window/new))
(window/set-title! win "Hello")
(window/set-child! win btn)
(window/present! win)
```

A widget is a plain value, and every function takes it as its first argument.
That makes `doto` a good fit: it passes one handle to each call and returns it.
The same window, built in one expression:

```clojure
(doto (window/new)
  (window/set-title! "Hello")
  (window/set-child! (doto (button/new-with-label "Hickey")
                       (prop/set! :halign :center :tooltip-text "Who made Clojure?")
                       (widget/add-css-class! "suggested-action")
                       (button/connect-clicked!
                        (fn [self] (println "You clicked" (prop/get self :label))))))
  (window/present!))
```

Prefer `doto` to `->` for building widgets. A generated function whose C
function returns nothing (`set-title!`, `present!`) returns its `self`, so a
`->` chain of them works too:

```clojure
(-> (window/new)
    (window/set-title! "Hello")
    (window/present!))
```

But `->` passes each call's result to the next call, and not every call
returns `self`: `connect-clicked!` returns a handler id, a getter returns its
value. Put one of those in a `->` chain and the next call gets the id instead
of the widget. `doto` passes the same handle to every call and returns it, so
it keeps working whatever the calls return.

Inherited functions are not re-exported: call a parent type's namespace on the
child's handle (`widget/add-css-class!` on a button above). That goes all the
way up to GObject:

```clojure
(require '[gobject.object :as gobject])

(gobject/connect-notify! win :title (fn [w _] (println "title:" (prop/get w :title))))
(gobject/bind-property btn :label win :title #{:sync-create})
```

Enums are keywords and flags are sets of keywords, both ways:

```clojure
(widget/set-halign! btn :center)
(widget/halign btn)                                   ; => :center
(widget/set-state-flags! btn #{:active :selected} false)
(widget/state-flags btn)                              ; => #{:active :selected ...}
```

A GList or GSList comes back as a vector, of the same handles Clojure
already holds for those objects, and an empty list as `[]`. Going in, any
collection of strings or handles will do:

```clojure
(gtk.application/windows app)               ; => [win]
(list-box/selected-rows lb)                 ; => [row1 row3]
(text-iter/tags (buffer/get-iter-at-offset buf 3))   ; => [bold red]
(gdk.file-list/new-from-list [file-a file-b])
```

Bytes are a `byte-array`, and a string is accepted too, written as UTF-8.
Other arrays (numbers, booleans, strings) take any collection and come back
as vectors. C's length argument is left out, as Tapi fills it in:

```clojure
(require '[gio.file :as file] '[glib.bytes :as bytes])

(def f (file/new-for-path "/tmp/note.txt"))
(file/replace-contents f "Buy milk" nil false #{})     ; save: [true etag]
(let [[_ contents _] (file/load-contents f)]           ; load: [true bytes etag]
  (String. contents "UTF-8"))                          ; => "Buy milk"

(file/replace-contents-async! f "Buy bread" nil false #{}  ; without blocking the window
  (fn [f result] (file/replace-contents-finish f result)))

(bytes/data (bytes/new (byte-array [0 1 -1])))        ; a GBytes, and back
(drop-target/set-gtypes! target [(gdk.file-list/gtype) (gdk.texture/gtype)])
```

The keywords of each enum are in its table's docstring (`gtk.enums/align`).
An integer is accepted going in, and a value the table does not know (a
library newer than the bindings) comes back as an integer. Property names
(`bind-property`, `notify!`, a `notify` detail) take a keyword or a string,
and come back as keywords (a `notify` handler's second argument,
`binding/source-property`).

A C function that fails with a GError throws. `:error` in the ex-data is the
C constant as a keyword: G_IO_ERROR_NOT_FOUND is `:g-io-error/not-found`.

```clojure
(try (file/load-contents f)
     (catch Exception e
       (case (:error (ex-data e))
         :g-io-error/not-found         "There is no such file"
         :g-io-error/permission-denied "You may not read it"
         (throw e))))
```

`glib.errors`, `gio.errors`, `gtk.errors` and so on list them. The rest is
there too, for an error Tapi has no name for:
`{:type :tapi/gerror :domain "g-io-error-quark" :code 1}`, and `ex-message`
is GLib's message.

Keyword or string? Names a library defines are keywords: enums, flags and
properties. They are a fixed set, so a wrong one is caught, with a
suggestion. Names you invent are strings, both ways: dialog responses, page
names and tags, CSS classes, icon names, the groups and keys of a key file or
of GSettings. They are often written in a UI, CSS or other file too, and stay
the same text there and in the code:

```clojure
(alert/add-response! dialog "save" "Save")   ; <response id="save"> in a UI file
(alert/choose-finish dialog result)          ; => "save"
```

Actions installed with `tapi.action` are the exception: `:save` on a window
is `win.save` in a UI file.

Any property can be read and written by name, with the same conversions:

```clojure
(require '[tapi.property :as prop])

(prop/get btn :label)                               ; => "Hickey"
(prop/set! win :title "Hi" :default-width 640)     ; pairs; answers win
(prop/set! btn :css-classes ["flat" "pill"])        ; GStrv is a vector
(prop/names btn)                                    ; => [:accessible-role ...]
(gobject/connect-notify! win (fn [_ prop] (println prop)))  ; prints :title
```

Mistakes throw before GLib sees them, naming the object, the property and
what would work: `GtkBox has no property :halin; did you mean :halign?`,
`Cannot set GtkBox:margin-top: expected an integer from 0 to 32767, got
40000`.

Boxed values (C structs with a GType: `GdkRGBA`, `PangoFontDescription`, ...)
are `tapi.boxed` handles that own their value and free it when collected.
Properties, generated functions and signal arguments all answer them, and
take them back; a record's own namespace works on them:

```clojure
(require '[gdk.rgba :as rgba])

(let [c (prop/get tag :foreground-rgba)]   ; a GIBoxed holding a copy
  (rgba/to-string c)                       ; => "rgb(255,0,0)"
  (prop/set! other-tag :foreground-rgba c))
```

Fields read like a map's, by keyword, and a struct whose members are all
plain values is built from a map. A generated function that takes a struct
takes a map too, and one that fills a struct C allocates for you returns it:

```clojure
(require '[gdk.rectangle :as rect] '[gtk.text-buffer :as buffer] '[gtk.text-iter :as iter])

(:red (prop/get tag :foreground-rgba))        ; => 1.0
(prop/set! tag :background-rgba (rgba/from-map {:red 1 :green 0.9 :blue 0 :alpha 1}))
(rect/intersect {:x 0 :y 0 :width 10 :height 10}
                {:x 5 :y 5 :width 10 :height 10})  ; => [true #GIBoxed[GdkRectangle ...]]
(boxed/fields (second *1))                    ; => {:x 5, :y 5, :width 5, :height 5}
(iter/line (buffer/get-iter-at-offset buf 42)) ; a GtkTextIter, allocated for the call
(:rde c)                                      ; throws, naming the fields there are
```

Layouts are computed from the GIR (`tapi.layout`) and checked against gcc
(`generator/dev/layout_check.clj`). Graphene's SIMD types have none yet (see
ROADMAP).

Custom drawing goes through cairo. A drawing area's draw function gets a
cairo context, and `tapi.cairo` draws on it. cairo's functions are in no
GIR file, so that namespace is written by hand, with the same conventions:
commands answer the context, enums are keywords, arguments are checked.
Contexts, surfaces and patterns are boxed handles, so generated functions
that take cairo types (`gdk.functions.cairo`, Pango's cairo functions) take
them too:

```clojure
(require '[tapi.cairo :as cr] '[gtk.drawing-area :as area])

(area/set-draw-func! a (fn [_ c w h]
                         (doto c
                           (cr/set-source-rgb! 0.2 0.4 0.8)
                           (cr/rectangle! 10 10 (- w 20) (- h 20))
                           (cr/fill!))))
(widget/queue-draw! a)                    ; draw again when the state changes
```

`examples/drawing.clj` draws a bar chart that a slider changes. An image
surface (`cr/image-surface`, `cr/context`, `cr/write-png!`, `cr/pixel`)
draws without a window.

Text goes through Pango, as GTK's own text does. `tapi.cairo` also has
cairo's toy text API (`show-text!`), which has no line breaks, markup or
font fallback. A Pango layout lays text out, and PangoCairo draws it at
the current point:

```clojure
(require '[pango.layout :as layout] '[pango.font-description :as font]
         '[pangocairo.functions.pangocairo :as pc])

(let [l (doto (widget/create-pango-layout area nil)         ; the widget's font
          (layout/set-markup! "Total: <b>42</b>" -1)       ; -1: the whole string
          (layout/set-font-description! (font/from-string "Sans 12")))]
  (layout/get-pixel-size l)                                  ; => [width height]
  (doto c (cr/move-to! 10 10))
  (pc/show-layout! c l))
```

Without a widget, `pc/create-layout` makes a layout for a cairo context.
cairo's GIR file is not needed: the two cairo enums that other GIR files
name (`cairo.FontType`, `cairo.Content`) are built into `tapi.types`, and
their tables are in `cairo.enums`.

GVariants (action state and parameters, action targets, GSettings values)
are `tapi.variant` handles: `@v` is the Clojure value, `=` compares type and
value. Generated functions and properties take a handle or a plain Clojure
value, and signal handlers get handles:

```clojure
(require '[tapi.variant :as variant])

(variant/new "i" 5)                      ; int32, as the type string says
(variant/new {"id" 3 "tags" ["a"]})      ; type inferred: a{sv}
@(action/state counter)                   ; => 5
(action/change-state! counter (variant/new "i" 6))
(actionable/set-action-target-value! btn "blue")   ; a plain value: type s
(simple-action/connect-activate! a (fn [_ param] (println @param)))
```

A plain value gets an inferred type, and every integer infers to int64
(`x`). Where C wants one type (an action whose state is `i`), make the
handle with its type string. A property passes its declared type along, so
there a plain value is enough. See `tapi.variant` for how each type converts.

Actions are declared as data with `tapi.action`, on an application (`app.`),
an application window (`win.`), any widget under a prefix of your own, or
a group that some other object owns:

```clojure
(require '[tapi.action :as action])

(def dark? (atom false))

(action/install! app
  {:add-item {:accels ["<Control>n"] :on-activate #(add-todo!)}
   :zoom     {:parameter :int :on-activate (fn [pct] (zoom! pct))}
   :dark     {:state dark?}               ; toggles; the atom follows, and drives it
   :quit     #(gio-app/quit! app)})

(action/set-action! btn app :add-item)          ; checked: the action must exist
(action/set-action! zoom-btn app :zoom 150)     ; 150 made with the action's type, i
(action/set-enabled! app :add-item false)

(action/install! row :todo {:delete #(delete! todo)})   ; todo.delete, inside row
(action/set-action! trash row :todo :delete)

(def group (action/install! (simple-action-group/new) {:save #(save! doc)}))
(widget/insert-action-group! win "doc" group)           ; doc.save, inside win
(action/set-action! save-btn group :doc :save)
```

A stateful action given an atom stays in step with it both ways, and the
atom's validator can refuse a change GTK asks for. See `tapi.action` for
every key.

`tapi.action` is a convenience. The generated layer does the same as C
does, and nothing above needs it:

```clojure
(def quit (simple-action/new "quit" nil))              ; g_simple_action_new
(simple-action/connect-activate! quit (fn [_ _] (gio-app/quit! app)))
(action-map/add-action! app quit)                       ; app.quit

(def save (simple-action/new "save" nil))
(simple-action/connect-activate! save (fn [_ _] (save! doc)))
(def group (simple-action-group/new))                  ; g_simple_action_group_new
(action-map/add-action! group save)
(widget/insert-action-group! win "doc" group)           ; doc.save
(actionable/set-action-name! btn "doc.save")
```

Either way the actions are freed with what holds them, unless a handler
captures that (see "Cycles through C"); `tapi.action` adds checked names,
atoms for state, and shortcuts.

A callback parameter takes a Clojure function, or nil where the C function
allows NULL. user_data and the destroy notify are filled in, and the
function lives as long as C may call it: a sort comparator for the call,
an async callback until it runs, a list box's factory as long as the list
box, a timeout until it returns false or is removed.

```clojure
(list-store/sort! store (fn [a b] (compare (string-object/string a) (string-object/string b))))
(list-box/bind-model! lst store (fn [item] (label/new (string-object/string item))))
(file/query-info-async! f "standard::name" #{}
                        (fn [source result] (file-info/name (file/query-info-finish source result))))
```

Functions of no type are grouped by the C header that declares them,
`glib.functions.main` for gmain.h. Each type's namespace has `gtype`, for
functions that take one:

```clojure
(require '[glib.functions.main :as main])

(main/timeout-add 500 (fn [] (println "tick") true))  ; every 500 ms while true
(main/idle-add (fn [] (println "idle") false))        ; once, when idle
(list-store/new (string-object/gtype))               ; a store of StringObjects
```

Required arguments are positional; optional ones are given by name in a
trailing map, and the docstring lists them with their defaults. Optional
are every `io_priority` (G_PRIORITY_DEFAULT) and nullable `cancellable`
(nil), and the priority of the main-loop functions whose shorter C form
leaves it out. They are a hand-written table, `tapi.optional`: a
parameter is optional only when it is listed there, so a new GIR file
changes nothing by itself; `jolt -A:dev run -m optional-check` lists what it
would add:

```clojure
(file/query-info f "standard::name" #{})                ; no cancellable
(file/query-info f "standard::name" #{} {:cancellable c})
(file/query-info-async! f "standard::name" #{} cb {:io-priority 10})
(main/timeout-add 500 f {:priority 100})
```

A callback that throws reports through `tapi.callback/on-error` and C gets a
zero result (false, NULL): an exception never unwinds into C.

A callback with out arguments answers a vector: C's result first, unless
it is void, then one value per out argument, in order. An array argument
arrives as a vector, and its length is not passed:

```clojure
;; GdkCursorGetTextureCallback: a texture, then width, height and hotspot
(cursor/new-from-callback (fn [_cursor size _scale] [(texture-for size) size size 0 0])
                          nil)
;; GskPathForeachFunc: the points are graphene points, one handle each
(gsk-path/foreach path #{} (fn [op points weight] (count points) true))
```

Tapi writes each answered value through the pointer C passed for it. A
string result that C keeps without
owning, such as a translate function's, is copied once per distinct
string and kept for the rest of the process, as C's own `g_intern_string`
does.

A GObject class can be defined in Clojure, with its state in an atom.
GTK sees real properties it can bind, sort and show; Clojure sees a map:

```clojure
(require '[tapi.class :as class])

(class/defclass Todo
  {:properties {:text :string
                :done :boolean}})

(def t (class/new Todo {:text "Buy milk"}))
(swap! (class/state t) assoc :done true)      ; GTK gets notify::done
(prop/get t :done)                            ; => true, read from the atom
(prop/set! t :text "Buy bread")               ; a swap! on the atom
(list-store/new (class/gtype Todo))          ; a store of Todos
```

Each `swap!` emits `notify` once per property whose value changed, and a
value that does not suit its property is refused at the `swap!`. The atom
can hold more than the properties. It lives in the object's handle, so a
state that refers back to its object is collected with it, and it stays
alive while C holds the object (a list store keeps a todo and its state).
Property types are :string, :boolean, :int, :uint, :int64, :double and
:object (`{:type :object :of (label/gtype)}`). examples/todo.clj uses one.

A class can derive from a widget, and carry actions every instance has
(`gtk_widget_class_install_action`, with nothing made per instance):

```clojure
(class/defclass TodoRow
  {:parent     (box/gtype)                       ; a GtkBox subclass
   :properties {:done :boolean}
   :actions    {:todo {:delete #(remove-row! %)  ; (f row)
                       :done   {:property :done}}}}) ; toggles :done

(def row (class/new TodoRow {:spacing 6}))      ; :spacing is GtkBox's
(box/append! row (doto (button/new-with-label "Delete")
                   (action/set-action! row :todo :delete)))
(action/set-enabled! row :todo :delete false)    ; this row only
```

`:actions` is a shortcut for `(action/install-class! klass :todo {...})`
in `:class-init`, which runs once with the class structure, as C's
class_init does.

A class can have signals of its own, made in `:class-init` as C makes them
in class_init (Vala's `public signal void saved (string path)`):

```clojure
(require '[tapi.signal :as signal])

(class/defclass Editor
  {:parent     (box/gtype)
   :class-init (fn [klass]
                 (signal/new! klass :saved {:args [:string]})           ; g_signal_new
                 (signal/new! klass :close-attempt {:args [:int] :ret :boolean}))})

;; the same, with the shortcut
(class/defclass Editor
  {:parent  (box/gtype)
   :signals {:saved         {:args [:string]}
             :close-attempt {:args [:int] :ret :boolean}}})

(signal/connect! ed :saved (fn [ed path] (println "saved" path)))   ; g_signal_connect
(signal/emit! ed :saved "/tmp/notes.txt")                       ; => nil
(signal/emit! ed :close-attempt 3)                              ; => what the handlers answered
```

A type is :boolean, :int, :uint, :int64, :double, :string or :object, or a
GType (an object's, an enum's, a boxed type's) or a class made here. `:ret`
is the type of what handlers answer the emitter; without it they answer
nothing. With `:ret :boolean` the first handler answering true stops the
emission, as GTK's own boolean signals do. `emit!` checks its arguments
before C sees them. `connect!` and `emit!` by name work on any signal, a
library's too (`(signal/connect! b :clicked f)`, `"notify::label"`); the
generated `connect-x!` functions are the faster way to a library's. A UI
file can connect to the signal like to any other:
`<signal name="saved" handler="on-saved"/>`.

A class can implement interfaces (Vala's `class Notes : Object, ListModel`).
Each interface comes with a function run once with the interface's
structure, as C's `G_IMPLEMENT_INTERFACE` and its `iface_init` do, and
the interface's namespace has an `override-x!` for each of its functions:

```clojure
(class/defclass Notes
  {:implements {(list-model/gtype)
                (fn [iface]                                   ; notes_list_model_init
                  (doto iface
                    (list-model/override-get-item-type! (fn [self] (class/gtype Note)))
                    (list-model/override-get-n-items! (fn [self] (count (:notes @(class/state self)))))
                    (list-model/override-get-item! (fn [self i] (get (:notes @(class/state self)) i)))))
                (orientable/gtype) nil}})                     ; nothing to set

(swap! (class/state notes) update :notes conj (class/new Note {:text "Buy milk"}))
(list-model/items-changed! notes 0 0 1)            ; tell the views
(list-view/new (single-selection/new notes) factory)
```

The view reads the vector itself: nothing is copied into a store. An
interface's properties (GtkOrientable's `orientation`) become keys of the
state, of the interface's type, like the class's own. `defclass` refuses an
interface whose prerequisite the class is not (GtkEditable needs a
GtkWidget), and `new` refuses a list model missing one of its three
functions, which C would call without checking.

A widget can measure, place and draw itself. Each virtual function of a
type has an `override-x!` in its namespace, for `:class-init` (C's
`widget_class->snapshot = my_snapshot`), and a `parent-x` that calls the
parent class's version:

```clojure
(class/defclass Gauge
  {:parent     (widget/gtype)
   :properties {:value :double}
   :class-init
   (fn [klass]
     (doto klass
       (widget/override-measure!                  ; C's out parameters are the result
        (fn [self orientation for-size] [80 180 -1 -1]))
       (widget/override-snapshot!
        (fn [self snapshot]
          (draw-dial! snapshot @(class/state self))
          (widget/parent-snapshot! Gauge self snapshot)))))})  ; draws the children
```

`parent-x` takes the class whose function calls it. A widget with a layout
manager (GtkBox has one) is measured and placed by that, and GTK never calls
its measure and size_allocate: derive from GtkWidget, or override
GtkLayoutManager's (`gtk.layout-manager/override-measure!`). Clean up in
`unrealize`, which runs when a shown widget's window closes; there is no
override of dispose. examples/gauge.clj is a whole widget.

### Templates: the window in a UI file

What is inside a widget can come from a UI file, as GNOME applications do it.
The class names the children it uses, with their types, and the functions
the file calls:

```xml
<interface>
  <template class="HelloWindow" parent="AdwApplicationWindow">
    <property name="content">
      <object class="GtkBox">
        <child><object class="GtkEntry" id="name-entry"/></child>
        <child><object class="GtkLabel" id="greeting"/></child>
        <child>
          <object class="GtkButton">
            <property name="label">Greet</property>
            <signal name="clicked" handler="on-greet"/>
          </object>
        </child>
      </object>
    </property>
  </template>
</interface>
```

```clojure
(resource/register! "data/hello.gresource")          ; tapi.resource

(defn- on-greet [_button self]                       ; C's arguments, then the window
  (label/set-label! (:greeting self)                 ; this window's child
                    (str "Hello " (editable/text (:name-entry self)))))

(class/defclass HelloWindow
  {:parent    (adw-app-window/gtype)
   :type-name "HelloWindow"                          ; the same as in the file
   :template  "/org/example/Hello/window.ui"         ; its path in the GResource
   :children  {:name-entry (entry/gtype)
               :greeting   (label/gtype)}
   :callbacks {:on-greet on-greet}})

(class/new HelloWindow)
```

`{:keys [greeting name-entry]}` in a function's arguments works on `self`
too. A child can be a class of your own (`:sidebar Sidebar`). A typo is an
error that says what would be right: in `(:greting self)`, and in the UI file
(an unknown handler, id or class, a child of another type) when the first
window is made.

The UI file goes into a GResource, listed in `data/hello.gresource.xml` and
compiled after each change:

```
glib-compile-resources --sourcedir=data data/hello.gresource.xml
```

`jolt build` puts the GResource into the binary. A UI file without
a class of its own is loaded with GTK's builder:
`gtk.builder/new-from-resource` and `gtk.builder/get-object`.
examples/editor.clj is a whole application with a template.

GtkBuilder finds a class that is not registered yet by guessing its
`_get_type` function from its name, and for WebKit it guesses wrong
(`WebKitSettings` -> `web_kit_settings_get_type`). Register such a class
first: name it in `:children`, or call its `gtype`, as C code calls
`g_type_ensure`.

Children given to a widget of yours with
`widget/set-parent!` are unparented for you when it is disposed. Widgets GTK declares final (GtkLabel, GtkListBox: no
public class structure) cannot be a `:parent`; wrap one in a box.

Generated functions check their arguments before calling C, and only build
the error when a check fails. Numbers, strings and nil cost about 10 ns on a
call. Objects, `self` included, are checked against their GIR type: a
subclass passes, and so does any type that implements the expected
interface. This works for raw pointers too:

```
gtk.box/new: spacing must be an integer (gint), got the string "6"
gtk.widget/set-margin-top!: margin must be at most 2147483647 (gint), got 2147483648
gtk.widget/set-visible!: self must be a GtkWidget, got nil
gtk.box/append!: self must be a GtkBox, got a GtkWindow handle
gtk.actionable/set-action-name!: self must be a GtkActionable, got a GtkBox handle
gtk.box/append!: child must be a GtkWidget, got a pointer to a GtkWindow
```

A type check costs about 6 ns when a function keeps getting the same
concrete type, and about 30 ns when it alternates between types (one map
lookup). A raw pointer is read to find its type, so it must point at a live
GObject; an integer below 64 KiB is never taken for one.

## Using Tapi from a project

Depend on one package in the project's `deps.edn`: `adw` for a libadwaita
app, `gtk` for a GTK one, `core` for GLib and Gio alone. Each brings the
ones it builds on, from the same checkout, so their versions always match.
Add `soup` for HTTP (libsoup 3), next to any of them, and `webkit` for web
views (WebKitGTK 6, with JavaScriptCore):

```clojure
{:paths ["src"]
 :deps  {tapi/gtk {:local/root "../clj-gi/gtk"}}}
```

or, from git:

```clojure
{:paths ["src"]
 :deps  {tapi/gtk {:git/url "<this repository>" :git/sha "<commit>"
                   :deps/root "gtk"}}}
```

The project needs no `:jolt/native` list for Tapi's libraries: Jolt loads
the libraries a package declares on the first require of one of its
namespaces. Only the packages in use load theirs, so a GTK app runs without
libadwaita installed, and a `core` one without GTK. A missing library fails
that first require with an error naming it.

Tapi ships every type and function of these libraries, deprecated ones
included, except C plumbing a Clojure program has no use for (C's own
collections, locks, memory, test helpers; the list is `tapi.scope`). An app
only loads the namespaces it requires.

For another library, or something left out, run the generator from your
project: add its folder under an alias (it is a tool, not something an app
needs). It writes to `generated/`, which goes on your `:paths`:

```clojure
 :aliases {:gen {:extra-deps {tapi/generator {:local/root "../clj-gi/generator"}}}}
```

```
jolt -A:gen run -m generate GLib Scanner
```

For a library no Tapi package declares, add it to your own `:jolt/native`.

### Deprecated functions

What the C library deprecates is generated like the rest, and marked so
that both the editor and the running program point it out:

- Its var has `{:deprecated "4.10"}` (a deprecated type's namespace too),
  and its docstring says since when and what to use instead. clj-kondo and
  clojure-lsp warn where it is required or called, and strike it through.
- The first call of each one in a process prints a warning on stderr:

  ```
  tapi: warning: gtk.widget/show! (gtk_widget_show) is deprecated since Gtk 4.10. Use gtk.widget/set-visible! instead.
  ```

  What to use instead is the library's own note, with Tapi's names for
  what Tapi ships, and C's for the rest.

The warning goes through the function in the atom
`tapi.core/on-deprecated`, which gets the message; reset it to collect the
messages or to silence them:

```clojure
(reset! tapi.core/on-deprecated (fn [_message]))
```

### Background threads

A `future` can work while the application runs; hand its result to GTK's
thread with `glib.functions.main/idle-add`, as GTK may only be used there.
Synchronous Gio calls are fine in a `future` too, with one limit: a call
taking a string that may not be nil (`g_resolver_lookup_by_name`,
`g_dbus_connection_call_sync`) cannot be declared `:blocking` in Jolt, so
until it returns, other threads stop at their next garbage collection. Use
its async version when it can take long.

## Native libraries

Libraries are declared in each package's `deps.edn` under `:jolt/native`, and Jolt loads them
before the bindings resolve their C symbols (no `load-library!` calls
anywhere). Each generated file says which library it needs in its header
comment, and `jolt -A:dev run -m generate` prints the list.

## Ownership

Generated functions return GObjects as handles (`tapi.object/GIObject`), one
canonical handle per object, so `identical?` works. They accept a handle or a
raw pointer; a raw pointer is borrowed. Boxed values are simpler: each
`tapi.boxed/GIBoxed` owns its own copy (or reference), freed when the handle is
collected.

Each object with a Clojure handle gets one GObject *toggle reference*, held by
its canonical `GIObject`. While C owns the object too (a parent container, say)
the handle is held strongly, so its signal handlers keep working. When Clojure
is the only owner, the handle and any closure that captures it are ordinary
garbage and the object is freed with them. This is what PyGObject and gjs do.

A handler that captures its own object is freed with it: the handlers live
in the handle, not in a global table.

### Cycles through C

A handler must not capture an object that holds the handler's own object:
an ancestor, or a widget that holds it (its controllers, its action
groups and their actions, a list view's factory, a text view's buffer, an
Adw overlay's toasts). Take it from the handler's arguments instead:

```clojure
;; leaks the window, even after it is closed
(button/connect-clicked! close (fn [_] (window/close! w)))

;; the button reaches its window
(button/connect-clicked! close (fn [self] (window/close! (widget/root self))))
```

The first one is a cycle that runs through C: the window holds the
button, the button its handler, the handler the window's handle, and the
handle a reference to the window. Tapi sees only the last link and C only
the first ones, so neither can tell it is garbage. In GTK 4 closing or
destroying a window does not break it: the window stays alive (and so
does everything in it) until the process exits.

Ways to reach what you would have captured:

| From | Reach | With |
| --- | --- | --- |
| a widget's handler | its window | `widget/root` |
| | its parent, a row, a card | `widget/parent` (as often as needed), `widget/get-ancestor` with a GType |
| an event controller's handler | its widget | `event-controller/widget` |
| a defclass action | its widget | the action's first argument |
| a template callback | the instance | the callback's `self` |
| a list item's child's handler | the list item | a `java.lang.ref.WeakReference` to it, made in `setup` (C passes it as `user_data`, which does not own it either) |

What you can capture freely: the object's own handle, a sibling or any
other widget that does not hold the handler's object, an object that
outlives the widget anyway (the application, a list that stays in the
window, an atom), and plain data. A list item factory that captures its
own list view, an action that captures the widget it is installed on, a
gesture's handler that captures the gesture's widget: those are cycles
too. For a window's own actions with shortcuts, make them class actions
(`:actions` in defclass: each gets its window) and set the shortcuts on
the application, `(gtk-app/set-accels-for-action! app "win.save"
["<Control>s"])`, as `examples/editor.clj` does.

The same cycle in Python, JavaScript or Java leaks the same way: PyGObject,
gjs and java-gi keep a wrapper alive while C holds its object, as Tapi
does, and none of them follows the widget tree. `test/it/gtk_leaks.clj`
checks that the patterns above are freed.

### What Tapi guarantees

- **One handle per object.** While a handle for an object exists, every
  function returns that same handle, so `identical?` and `=` work.
- **No use-after-free through a handle.** An object stays alive while your
  code can reach its handle, or while C holds it. Tapi never drops a
  reference behind your back, for example when a signal handler returns.
- **Handlers live as long as their object.** A handler keeps working while
  C holds the object, even after your code has dropped every handle. The
  one documented exception is the collected-handle race (see ROADMAP).
- **A handler capturing its own object is freed with it.** A handler
  capturing an object that holds its own (an ancestor, a widget holding
  its controller) is a cycle through C and is not freed: see "Cycles
  through C".
- **Exceptions in handlers never reach C.** They go to
  `tapi.signal/on-error`, and C gets a zero result.
- **Objects are finalized on GTK's thread**, when the collector reclaims
  their handles, not at a predictable moment. When finalization does
  something you can see, see the next section.
- **Raw pointers are outside all of this.** A raw pointer passed in is
  borrowed and never released, and connecting a signal through one pins its
  handle for the life of the process.

### Threads

GTK objects must be finalized on GTK's thread. Tapi records that thread
the first time it sees one running the main loop: inside an application's
`run`, or a main loop iteration. A program that calls `gtk_init` itself
and works before any loop runs, such as a test or a script, calls
`(tapi.ownership/claim-main-thread!)` once on that thread. After that, only
that thread counts, even if another thread acquires GLib's main context.

A collected handle is never released where the collector finds it, which
can be another thread or the middle of a call C made into Clojure (a list
model's `get_item`, while GTK rearranges its rows). The release is queued
and the main loop runs it between events. With no loop running, queued
releases wait. `tapi.ownership/flush!`, `collect!` and `shutdown!` run them
only on GTK's thread; elsewhere they throw `{:type :tapi/wrong-thread}` and
leave the queue alone.

### Objects that do something when finalized

A handle keeps its object alive until the collector reclaims the handle, so
an object is finalized when the next collection gets to it, not when the
code is done with it. Usually this only delays freeing memory. A few objects do
visible work on finalization, though, and for each of these GLib has an
explicit method for garbage-collected languages. Call it when you are done
with the object; do not wait for the handle to be collected:

| Object | Finalization does | Call |
|---|---|---|
| `Gio.ApplicationCommandLine` | answers a remote caller (the second process exits) | `gio.application-command-line/done!` |
| streams, sockets, `GSubprocessLauncher`, ... | close file descriptors | their `close` function |

GLib documents this on the method itself: `done` "is automatically called
when the object is disposed — so you can omit the call in non-garbage
collected languages". Closing a stream is the same as closing any Clojure
resource. If the docs for a type say something happens when it is finalized
or disposed, look for a method like these.

Tapi does not release handles passed to a signal handler when the handler
returns. A closure can capture a handle without anything noticing (say,
`(swap! state assoc :win w)`), and dropping its reference behind its back
would leave a handle to a freed object. See `examples/app_command_line.clj`.

## License

Copyright (C) 2026 ronniedroid

Tapi is free software: you can redistribute it and/or modify it under the
terms of the GNU Lesser General Public License as published by the Free
Software Foundation, either version 2.1 of the License, or (at your option)
any later version. See [LICENSE](LICENSE).

SPDX-License-Identifier: LGPL-2.1-or-later
