(ns stress
  "The stress application: churns widgets inside a running Gtk.Application
  and checks that what the ownership core keeps alive stays flat.

      xvfb-run -a jolt -A:dev run -m stress            # 10 minutes
      xvfb-run -a jolt -A:dev run -m stress 30         # 30 seconds
      jolt -A:dev run -m stress 3600                   # an hour, on a real display
      xvfb-run -a jolt -A:dev run -m stress 120 rows   # only some sections

  Sections are named after the seconds: windows, rows, boxes, callbacks,
  classes, widgets, variants, structs, arrays, templates, signals, models,
  or none (the tick loop and the samples alone, a control). Default: all.

  Work runs in ticks on GTK's thread (a g_timeout_add every 2 ms), in
  cycles of 20 ticks. Each tick runs every section:

    windows  opens a window (box, label, Rename and Close buttons whose
             handlers reach the window through the button and capture
             the label: README, \"Cycles through C\"), renames it by
             clicking Rename, and keeps three open, closing the oldest by
             clicking its Close. Only the Close button's raw pointer is
             kept: the windows are held by the application, their widgets
             through the tree.
    rows     appends four list rows (label and a Delete button whose handler
             reaches its row through the button, and captures the label
             and the list), and past 40 rows removes the
             four oldest, half through their Delete buttons, half with
             list-box/remove!. The last tick of a cycle calls remove-all!.
    boxes    25 append + remove pairs of one button; eight new buttons with
             handlers capturing a box that outlives them, four clicked, four reparented into
             a second box and left there without a handle, the rest removed.
             Next tick clicks and removes the ones left behind.
    callbacks
             sorts a list store with a Clojure comparator (scope call);
             binds the store to a new list box, replacing the previous one (scope
             notified, owned by the list box); once a cycle, queries a
             file's info asynchronously (scope async). A sample waits until
             no async call is outstanding.
    classes  makes four instances of a class defined in Clojure (tapi.class)
             whose state refers back to them, appends them to a list store,
             changes them through swap! and prop/set!, and past 40 items
             removes the four oldest.
    widgets  makes four instances of a GtkBox subclass defined in Clojure,
             with class actions (one removes the card from its parent,
             one is a property action), a group of its own and a Remove
             button inside it; toggles each one's property through its
             action, disables Remove on one; past 40 cards clicks the
             four oldest's Remove buttons, so the class action removes them.
             The card's own group (install! with a prefix) goes with it.
             Each card also owns a GSimpleActionGroup (in its state,
             inserted into it as doc.), freed with the card, and has a
             click gesture whose handler reaches the card through the
             gesture (capturing it would keep the card). And each
             has a GtkWidget subclass inside with a label of its own, whose
             measure, size_allocate and snapshot are Clojure functions; it
             is measured once, and each call must find the widget's own state.
    variants changes a stateful action's state (a tuple, whose change-state
             handler gets the request as a handle and sets it), activates an
             action with a string parameter given as a Clojure value, sets
             a button's action target from a map and reads it back, through
             its function and its property.
    structs  sets a text buffer's text (one no view shows), counts its words by moving one
             GtkTextIter (examples/text_view.clj), uppercases and tags its
             first two characters through iterators, sets the tag's colour
             from a GdkRGBA built from a map, and reads
             structs GTK fills in: a label's bounds (graphene_rect_t), its
             preferred size (two GtkRequisitions), its colour, a
             GdkRectangle intersection of two maps. Each result is checked.
    arrays   copies 64 KB through a GBytes and back, lists of numbers
             through a GKeyFile, and every 20th tick writes them to a file
             asynchronously (the copy must last until the callback) and
             reads it back. Each result is checked.
    templates
             makes four instances of a class with a template (a UI file it
             compiles itself, with glib-compile-resources), whose state
             refers back to them, clicks a button whose handler the file
             names, and past 40 removes the four oldest. The template's
             closures are counted with the rest.
    signals  makes four instances of a GtkBox subclass with signals of its
             own (tapi.signal/new!), connects two handlers by name to each,
             capturing the instance, and emits with a Note as an argument
             and a boolean result that stops at the first true; connects to
             a button's clicked by name and emits it by name. Past 40
             removes the four oldest. Each emission's result is checked.
    models   adds four notes to a GListModel defined in Clojure (:implements)
             shown in a list view, and past 40 removes the four oldest,
             announcing each change with items-changed!; once a cycle the
             view gets a new model, so the old one and its notes are freed.
             Each tick reads the model back through its selection model
             (C calling the Clojure functions) and checks it.

  Properties change along the way (window titles, label texts, a button's
  label), and notify handlers count the changes.

  At the end of a cycle, every few seconds, it forces collections and takes
  a sample: the ownership tables (`tapi.ownership/stats`), the signal handler
  registry, the live tapi.variant and tapi.boxed handles, the GObjects it
  created that are
  not finalized yet (counted with
  g_object_weak_ref, independent of the handle bookkeeping) and the
  process's resident memory (judge it under Xvfb or a real display: GTK's
  Broadway backend grows by about 6 KB per window opened, C programs too).
  A second line splits the memory: Jolt's heap, what malloc has in use of
  what it holds, and resident memory by kind of mapping. Judge a leak in C
  by malloc in use: resident memory also grows while malloc keeps freed
  memory, up to a plateau after a few minutes. GTK 4.24 leaks 80 bytes per
  style computed while the desktop sets an accent colour (fixed in 4.25,
  GTK commit 0cc3f783); run with GDK_DEBUG=no-portals to leave it out. Samples are taken at the same point of the
  cycle, so after the first (warm-up) one every count must be equal. Then
  everything is torn down and the counts must return to where they were
  before the first widget was made.

  Exits 0 when every check passes, 1 otherwise. A new item on the roadmap
  adds its own section here."
  (:require [clojure.java.shell :as sh]
            [clojure.string :as str]
            [jolt.ffi :as ffi]
            [jolt.host :as host]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.property :as prop]
            [tapi.signal :as signal]
            [tapi.callback :as callback]
            [tapi.resource :as resource]
            [tapi.template :as template]
            [tapi.class :as class]
            [tapi.action :as tapi-action]
            [tapi.boxed :as boxed]
            [tapi.variant :as variant]
            [gio.simple-action-group :as simple-action-group]
            [gtk.event-controller :as event-controller]
            [gtk.gesture-click :as gesture-click]
            [glib.functions.main :as main]
            [gio.action :as action]
            [gio.simple-action :as simple-action]
            [gtk.actionable :as actionable]
            [gio.file :as file]
            [glib.bytes :as bytes]
            [glib.key-file :as key-file]
            [gio.list-model :as list-model]
            [gtk.list-item :as list-item]
            [gtk.list-view :as list-view]
            [gtk.signal-list-item-factory :as item-factory]
            [gtk.single-selection :as single-selection]
            [gio.list-store :as list-store]
            [gtk.string-object :as string-object]
            [gio.application :as gio-app]
            [gobject.object :as gobject]
            [gobject.functions.signal :as gsignal]
            [gsk.path :as gsk-path]
            [gtk.application :as gtk-app]
            [gtk.box :as box]
            [gtk.button :as button]
            [gtk.label :as label]
            [gtk.list-box :as list-box]
            [gtk.list-box-row :as list-box-row]
            [gtk.text-buffer :as buffer]
            [gtk.text-iter :as iter]
            [gtk.text-tag :as tag]
            [gtk.text-tag-table :as tag-table]
            [gtk.text-view :as view]
            [gtk.widget :as widget]
            [gtk.window :as window]
            [gdk.rectangle :as rect]
            [gdk.rgba :as rgba]
            [text-view :as text-view]))

(ffi/defcfn ^:private g-object-weak-ref "g_object_weak_ref" [:pointer :pointer :pointer] :void)
(ffi/defcfn ^:private g-signal-emit-by-name "g_signal_emit_by_name" [:pointer :string] :void)
(ffi/defcfn ^:private variant-type-new "g_variant_type_new" [:string] :pointer)
(ffi/defcfn ^:private variant-type-gtype "g_variant_type_get_gtype" [] :size_t)

(def ^:private tick-ms 2)
(def ^:private cycle-ticks 20)
(def ^:private max-windows 3)
(def ^:private max-rows 40)
(def ^:private rows-per-tick 4)

;; ---------------------------------------------------------------------------
;; Counters

(ffi/defcfn ^:private g-get-pid "getpid" [] :int)

(defonce ^:private counts (atom {}))   ; :clicks, :expected-clicks, :notifies, ...

(defn- count!
  ([k] (count! k 1))
  ([k n] (swap! counts update k (fnil + 0) n)))

(defn- click!
  "Emits clicked on button `b` (a handle or raw pointer) and expects its
  handler to count one click. Not widget/activate: GTK 4 answers that by
  showing the button pressed and emits clicked from a 250 ms timeout."
  [site b]
  (count! :expected-clicks)
  (count! [:expected site])
  (g-signal-emit-by-name (obj/ptr b) "clicked"))

(defn- clicked!
  "Counts a click that reached its handler, at `site` (as click! names it)."
  [site]
  (count! :clicks)
  (count! [:clicked site]))

;; Finalizations of the GObjects this program creates. GWeakNotify:
;; void (*)(gpointer data, GObject *where_the_object_was)
(defonce ^:private unfinalized (atom {}))   ; ptr -> type name, for the final report

(defonce ^:private finalize-notify
  (ffi/foreign-callable
   (fn [_ p] (count! :finalized) (swap! unfinalized dissoc p) nil)
   [:pointer :pointer] :void :collect-safe))

(defn- tracked
  "Counts `h` as created, and counts its finalization when it comes. Answers `h`."
  [h]
  (count! :created)
  (swap! unfinalized assoc (obj/ptr h) (obj/type-name h))
  (g-object-weak-ref (obj/ptr h) finalize-notify 0)
  h)

(defn- rss-mb
  "Resident memory of this process, in MB."
  []
  (some->> (slurp "/proc/self/status")
           (re-find #"VmRSS:\s+(\d+) kB")
           second
           parse-long
           (#(quot % 1024))))

;; Where the resident memory is: Jolt's heap, malloc's, and the process's
;; mappings by kind. Printed with each sample, never checked.

(ffi/defcfn ^:private open-memstream "open_memstream" [:pointer :pointer] :pointer)
(ffi/defcfn ^:private malloc-info "malloc_info" [:int :pointer] :int)
(ffi/defcfn ^:private c-fclose "fclose" [:pointer] :int)
(ffi/defcfn ^:private c-free "free" [:pointer] :void)

(defn- malloc-mb
  "malloc's memory, from malloc_info: what it holds from the system (arenas
  and mmapped chunks) and how much of that is in use, in MB."
  []
  (let [bufp (ffi/alloc 8) sizep (ffi/alloc 8)
        f    (open-memstream bufp sizep)
        _    (malloc-info 0 f)
        _    (c-fclose f)
        buf  (ffi/read bufp :pointer)
        xml  (ffi/ptr->string buf)
        _    (c-free buf)
        ;; the totals follow the last </heap>
        tail (subs xml (str/last-index-of xml "</heap>"))
        num  (fn [re] (or (some-> (re-find re tail) second parse-long) 0))
        free (+ (num #"<total type=\"fast\" count=\"\d+\" size=\"(\d+)\"")
                (num #"<total type=\"rest\" count=\"\d+\" size=\"(\d+)\""))
        mmap (num #"<total type=\"mmap\" count=\"\d+\" size=\"(\d+)\"")
        sys  (+ mmap (num #"<system type=\"current\" size=\"(\d+)\""))]
    {:malloc-held (/ sys 1048576.0) :malloc-used (/ (- sys free) 1048576.0)}))

(defn- mapping-kind [name]
  (cond (str/blank? name)                   :anon
        (= name "[heap]")                   :brk
        (str/starts-with? name "/dev/")     :dev
        (str/starts-with? name "/memfd:")   :memfd
        (str/starts-with? name "[")         :other
        :else                               :file))

(defn- rss-by-kind
  "Resident memory by kind of mapping, in MB, from /proc/self/smaps:
  anonymous, the brk heap, device (the GPU driver's), memfd and files."
  []
  (loop [lines (str/split-lines (slurp "/proc/self/smaps")) kind nil acc {}]
    (if-let [l (first lines)]
      (if-let [[_ kb] (re-find #"^Rss:\s+(\d+) kB" l)]
        (recur (rest lines) kind (update acc kind (fnil + 0) (parse-long kb)))
        (if (re-find #"^[0-9a-f]+-[0-9a-f]+ " l)
          (recur (rest lines) (mapping-kind (str/trim (or (nth (str/split l #"\s+" 6) 5 nil) ""))) acc)
          (recur (rest lines) kind acc)))
      (update-vals acc #(quot % 1024)))))

(defn- memory []
  (merge {:heap (quot (host/current-memory-bytes) 1048576)}
         (malloc-mb)
         (rss-by-kind)))

(defn- seconds-since [t0]
  (/ (- (main/monotonic-time) t0) 1e6))

;; ---------------------------------------------------------------------------
;; State

;; Handles of the main window's containers, kept for the whole run. Windows,
;; rows and the buttons left in :parked are not here: they are held by C
;; (the application, the list, the box) and found again by raw pointer.
(defonce ^:private ui (atom nil))
(defonce ^:private window-closers (atom []))   ; Close buttons' raw pointers, oldest first
(defonce ^:private row-deleters (atom []))     ; Delete buttons' raw pointers, oldest first
(defonce ^:private serial (atom 0))

;; ---------------------------------------------------------------------------
;; Section: windows

(defn- open-window!
  "Opens a window and renames it; answers its Close button's raw pointer."
  [app]
  (let [n      (swap! serial inc)
        text   (tracked (label/new (str "window " n)))
        rename (tracked (button/new-with-label "Rename"))
        close  (tracked (button/new-with-label "Close"))
        w      (tracked (window/new))]
    (gobject/connect-notify! w "title" (fn [_ _] (count! :notifies)))
    ;; the handlers reach the window through their argument: capturing it
    ;; would keep it alive after it closes, as in every binding (README,
    ;; "Cycles through C"). The label beside them is safe to capture.
    (button/connect-clicked!
     rename (fn [self]
              (clicked! :window-rename)
              (count! :expected-notifies)
              (prop/set! (widget/root self) :title (str "renamed " n))
              (label/set-text! text (str "renamed " n))))
    (button/connect-clicked!
     close (fn [self] (clicked! :window-close) (window/destroy! (widget/root self))))
    (window/set-child! w (doto (tracked (box/new :vertical 6))
                           (box/append! text)
                           (box/append! rename)
                           (box/append! close)))
    (window/set-application! w app)
    (window/present! w)
    (click! :window-rename rename)
    (obj/ptr close)))

(defn- windows-tick! [app]
  (swap! window-closers conj (open-window! app))
  (while (> (count @window-closers) max-windows)
    (let [oldest (first @window-closers)]
      (swap! window-closers subvec 1)
      (click! :window-close oldest))))

;; ---------------------------------------------------------------------------
;; Section: list rows

(defn- add-row!
  "Appends a row to `lst`; answers its Delete button's raw pointer."
  [lst]
  (let [n    (swap! serial inc)
        text (tracked (label/new (str "row " n)))
        del  (tracked (button/new-with-label "Delete"))
        row  (tracked (list-box-row/new))]
    (gobject/connect-notify! text "label" (fn [_ _] (count! :notifies)))
    ;; the row is reached through the button, not captured (see open-window!)
    (button/connect-clicked!
     del (fn [self]
           (clicked! :row-delete)
           (count! :expected-notifies)
           (label/set-text! text "deleting")
           (list-box/remove! lst (-> self widget/parent widget/parent))))
    (list-box-row/set-child! row (doto (tracked (box/new :horizontal 6))
                                   (box/append! text)
                                   (box/append! del)))
    (list-box/append! lst row)
    (obj/ptr del)))

(defn- rows-tick! [tick]
  (let [lst (:list @ui)]
    (dotimes [_ rows-per-tick]
      (swap! row-deleters conj (add-row! lst)))
    (when (> (count @row-deleters) max-rows)
      (dotimes [i rows-per-tick]
        (let [oldest (first @row-deleters)]
          (swap! row-deleters subvec 1)
          (if (even? i)
            (click! :row-delete oldest)                       ; its handler removes the row
            (list-box/remove! lst (list-box/get-row-at-index lst 0))))))
    (when (= tick (dec cycle-ticks))
      (list-box/remove-all! lst)
      (reset! row-deleters []))))

;; ---------------------------------------------------------------------------
;; Section: box appends and removes

(defn- children [parent]
  (loop [c (widget/first-child parent) acc []]
    (if c (recur (widget/next-sibling c) (conj acc c)) acc)))

(defn- boxes-tick! [tick]
  (let [{:keys [work parked shuttle]} @ui]
    ;; the buttons parked last tick: still alive through the box, handlers too
    (doseq [c (children parked)]
      (click! :box-parked c)
      (box/remove! parked c))
    ;; plain append + remove pairs
    (prop/set! shuttle :label (str "shuttle " tick))
    (dotimes [_ 25]
      (box/append! work shuttle)
      (box/remove! work shuttle))
    ;; new buttons capturing their first box; half move to the parked box
    (let [bs (vec (for [i (range 8)]
                    (doto (tracked (button/new-with-label (str "b" i)))
                      (button/connect-clicked!
                       (fn [self]
                         (count! :clicks)
                         (count! [:clicked (if (identical? work (widget/parent self)) :box-new :box-parked)])
                         (widget/set-tooltip-text! work (str "clicked " (button/label self))))))))]
      (doseq [b bs] (box/append! work b))
      (doseq [b (take 4 bs)] (click! :box-new b))
      (doseq [[i b] (map-indexed vector bs)]
        (box/remove! work b)
        (when (even? i) (box/append! parked b))))))

;; ---------------------------------------------------------------------------
;; Section: callbacks

(defonce ^:private async-pending (atom 0))   ; async calls not answered yet

(defn- callbacks-tick! [tick]
  (let [{:keys [bound store]} @ui
        n (swap! serial inc)]
    ;; call: a new item at the front, sorted into place, the last one dropped
    (list-store/insert! store 0 (tracked (string-object/new (str "item " (mod (* n 7919) 1000)))))
    (list-store/sort! store (fn [a b]
                              (count! :compares)
                              (compare (string-object/string a) (string-object/string b))))
    (list-store/remove! store (dec (list-model/n-items store)))
    ;; notified: a new list box bound to the store, its factory capturing it
    (let [lst (tracked (list-box/new))]
      ;; the factory does not capture lst, which holds it
      (list-box/bind-model! lst store (fn [item]
                                        (count! :made)
                                        (tracked (label/new (string-object/string item)))))
      ;; unbind before dropping it: between the collection of its handle and
      ;; the release that runs later, GTK would still call the collected
      ;; factory on store changes and get NULL (see tapi.callback)
      (doseq [c (children bound)] (list-box/bind-model! c nil nil) (box/remove! bound c))
      (box/append! bound lst))
    ;; an array of structs C lends: a path's points, a handle each
    (gsk-path/foreach (gsk-path/parse "M 0 0 L 10 0 L 10 10 Z") #{}
                      (fn [_op points _weight]
                        (count! :expected-points (if (seq points) 1 0))
                        (when (every? #(= 2 (count (boxed/fields %))) points)
                          (count! :points))
                        true))
    ;; an array of GValues: an emission hook, added and removed again
    ;; (not notify: GObject's notify takes no emission hooks)
    (let [b    (tracked (button/new))
          id   (gsignal/signal-lookup "clicked" (button/gtype))
          hook (gsignal/signal-add-emission-hook
                id 0 (fn [_ values]
                       (when (= b (first values)) (count! :hooked))
                       true))]
      (count! :expected-hooked)
      (signal/emit! b :clicked)
      (gsignal/signal-remove-emission-hook! id hook))
    ;; async: once a cycle, answered from the main loop later
    (when (zero? tick)
      (swap! async-pending inc)
      (count! :expected-async)
      (file/query-info-async! (file/new-for-path "/") "standard::name" #{}
                              (fn [source result]
                                (file/query-info-finish source result)
                                (count! :async)
                                (swap! async-pending dec))))))

;; ---------------------------------------------------------------------------
;; Section: classes

(class/defclass Note {:properties {:text :string :seen :int}})

(defn- classes-tick! [_]
  (let [{:keys [notes]} @ui]
    (dotimes [_ 4]
      (let [n (tracked (class/new Note {:text (str "note " (swap! serial inc))}))]
        (swap! (class/state n) assoc :self n :store notes)   ; refers back
        (prop/set! n :seen 1)
        (swap! (class/state n) update :seen inc)
        (list-store/append! notes n)))
    (when (> (list-model/n-items notes) 40)
      (dotimes [_ 4] (list-store/remove! notes 0)))))

;; ---------------------------------------------------------------------------
;; Section: widgets

(class/defclass Card
  {:parent     (box/gtype)
   :properties {:on :boolean}
   :actions    {:card {:remove (fn [c]
                                 (count! :class-actions)
                                 (box/remove! (widget/parent c) c))
                       :on     {:property :on}}}})

;; A widget with a child of its own, which only its dispose can unparent,
;; and virtual functions that read its state
(declare Holder)
(class/defclass Holder
  {:parent     (widget/gtype)
   :class-init
   (fn [klass]
     (doto klass
       (widget/override-measure!
        (fn [self orientation for-size]
          (count! :expected-vfuncs)
          (when (identical? self (:self @(class/state self))) (count! :vfuncs))
          (widget/measure (widget/first-child self) orientation for-size)))
       (widget/override-size-allocate!
        (fn [self w h baseline] (widget/allocate! (widget/first-child self) w h baseline nil)))
       (widget/override-snapshot!
        (fn [self snapshot]
          (count! :expected-vfuncs)
          (when (identical? self (:self @(class/state self))) (count! :vfuncs))
          (widget/parent-snapshot! Holder self snapshot)))))})

(def ^:private max-cards 40)

(defn- widgets-tick! [tick]
  (let [{:keys [cards]} @ui]
    (dotimes [i 4]
      (let [c (tracked (class/new Card {:spacing 2}))
            b (tracked (button/new-with-label "Remove"))]
        (swap! (class/state c) assoc :self c :cards cards)   ; refers back
        (box/append! c b)
        (let [h (tracked (class/new Holder))]
          (widget/set-parent! (tracked (label/new "held")) h)
          ;; its own handle is fine in its state; its parent's would keep
          ;; the card alive once removed
          (swap! (class/state h) assoc :self h)
          (box/append! c h)
          ;; asked for here: in this section GTK itself never measures them
          (widget/measure h :horizontal -1)
          (count! :asked-vfuncs))
        (tapi-action/set-action! b c :card :remove)
        ;; deprecated functions (GTK 4.10): they warn once, then run as any
        (widget/hide! c)
        (widget/show! c)
        (count! :deprecated-calls)
        ;; installed on c, so it must not capture c: it counts only
        (tapi-action/install! c :extra {:ping #(count! :class-actions)})
        (let [g (tracked (tapi-action/install! (simple-action-group/new)
                           {:poke #(count! :class-actions)}))]
          (swap! (class/state c) assoc :doc g)
          (widget/insert-action-group! c "doc" g))
        (let [click (tracked (gesture-click/new))]
          ;; c holds the gesture: reach c through it
          (gobject/connect-notify! click :button
                                   (fn [self _]
                                     (when (class/state (event-controller/widget self))
                                       (count! :class-actions))))
          (widget/add-controller! c click)
          (prop/set! click :button 2)
          (count! :expected-class-actions))
        (box/append! cards c)
        (widget/activate-action c "card.on" nil)
        (widget/activate-action c "extra.ping" nil)
        (widget/activate-action c "doc.poke" nil)
        (count! :expected-class-actions)
        (count! :expected-class-actions)
        (count! :expected-toggles)
        (when (true? (:on @(class/state c))) (count! :toggles))
        (when (= i (mod tick 4))
          (tapi-action/set-enabled! c :card :remove false)
          (tapi-action/set-enabled! c :card :remove true))))
    (let [n (count (children cards))]
      (when (> n max-cards)
        (dotimes [_ 4]
          (let [b (widget/first-child (widget/first-child cards))]
            (count! :expected-class-actions)
            (g-signal-emit-by-name (obj/ptr b) "clicked")))))))

;; ---------------------------------------------------------------------------
;; Section: variants

(defn- variants-tick! [_]
  (let [{:keys [counter say target]} @ui
        n (swap! serial inc)]
    (action/change-state! counter (variant/new "(si)" [(str "n" n) (mod n 1000)]))
    (count! :expected-states)
    (count! :expected-activations)
    (action/activate! say (str "hello " n))
    (actionable/set-action-target-value! target {"n" n "tags" ["a" "b"]})
    (let [v (actionable/action-target-value target)]
      (when (and (= {"n" n "tags" ["a" "b"]} @v) (= v (prop/get target :action-target)))
        (count! :targets)))
    (prop/set! target :action-target (variant/new "u" n))
    (count! :expected-targets)))

(defn- variant-actions
  "The stateful and the parameterized action the variants section uses."
  []
  (let [counter (doto (simple-action/new-stateful "counter" nil (variant/new "(si)" ["n0" 0]))
                  (simple-action/connect-change-state!
                   (fn [self v]
                     (when (= "(si)" (variant/type-string v)) (count! :states))
                     (simple-action/set-state! self v))))
        say     (doto (simple-action/new "say" (boxed/adopt (variant-type-gtype) (variant-type-new "s")))
                  (simple-action/connect-activate!
                   (fn [_ p] (when (str/starts-with? @p "hello") (count! :activations)))))]
    [counter say]))

;; ---------------------------------------------------------------------------
;; Section: arrays

(def ^:private block (byte-array (map #(unchecked-byte (* 7 %)) (range 65536))))
(defn- array-file []
  (file/new-for-path (str (System/getProperty "java.io.tmpdir") "/tapi-stress-" (g-get-pid))))

(defn- arrays-tick! [tick]
  (let [n  (swap! serial inc)
        xs [n (- n) 0]
        k  (key-file/new)]
    (key-file/set-integer-list! k "g" "k" xs)
    (count! :expected-arrays)
    (when (and (java.util.Arrays/equals ^bytes block ^bytes (bytes/data (bytes/new block)))
               (= xs (key-file/get-integer-list k "g" "k")))
      (count! :arrays))
    (when (zero? (mod tick 20))
      (count! :expected-arrays)
      (swap! async-pending inc)
      (file/replace-contents-async! (array-file) block nil false #{}
        (fn [f result]
          (file/replace-contents-finish f result)
          (when (java.util.Arrays/equals ^bytes block ^bytes (second (file/load-contents f)))
            (count! :arrays))
          (file/delete f)
          (swap! async-pending dec))))))

;; ---------------------------------------------------------------------------
;; Section: templates

(def ^:private panel-ui
  "<interface><template class=\"StressPanel\" parent=\"GtkBox\">
     <child><object class=\"GtkLabel\" id=\"greeting\"/></child>
     <child><object class=\"GtkButton\" id=\"ok\">
       <signal name=\"clicked\" handler=\"on-ok\"/></object></child>
   </template></interface>")

(defn- register-panel-ui! []
  (let [base (str (System/getProperty "java.io.tmpdir") "/tapi-stress-ui-" (g-get-pid))
        [ui xml out :as files] (map #(str base %) [".ui" ".xml" ".gresource"])]
    (spit ui panel-ui)
    (spit xml (str "<gresources><gresource prefix=\"/org/tapi/stress\"><file alias=\"panel.ui\">"
                   ui "</file></gresource></gresources>"))
    (try
      (let [{:keys [exit err]} (sh/sh "glib-compile-resources" (str "--target=" out) xml)]
        (when-not (zero? exit) (throw (ex-info (str "glib-compile-resources: " err) {}))))
      (with-open [in (java.io.FileInputStream. ^String out)]
        (resource/register-bytes! "stress" (.readAllBytes in)))
      (finally (doseq [f files] (.delete (java.io.File. ^String f)))))))

(class/defclass Panel
  {:parent    (box/gtype)
   :type-name "StressPanel"
   :template  "/org/tapi/stress/panel.ui"
   :children  {:greeting (label/gtype) :ok (button/gtype)}
   :callbacks {:on-ok (fn [_ self]
                        (label/set-label! (:greeting self) (:text @(class/state self)))
                        (count! :panel-clicks))}})

(defn- templates-tick! [_]
  (let [{:keys [panels]} @ui]
    (dotimes [_ 4]
      (let [p    (tracked (class/new Panel))
            text (str "panel " (swap! serial inc))]
        (swap! (class/state p) assoc :self p :text text)
        (box/append! panels p)
        (count! :expected-panels)
        (g-signal-emit-by-name (obj/ptr (:ok p)) "clicked")
        (when (= text (label/label (:greeting p))) (count! :panels))))
    (when (> (count (children panels)) max-cards)
      (dotimes [_ 4] (box/remove! panels (widget/first-child panels))))))

;; ---------------------------------------------------------------------------
;; Section: signals

(class/defclass Pager
  {:parent  (box/gtype)
   :signals {:turned        {:args [Note :int]}
             :close-attempt {:args [:string] :ret :boolean}}})

(defn- signals-tick! [_]
  (let [{:keys [pagers]} @ui]
    (dotimes [_ 4]
      (let [p    (tracked (class/new Pager))
            b    (tracked (button/new-with-label "page"))
            note (tracked (class/new Note {:text "turned"}))
            seen (atom [])]
        (box/append! p b)
        ;; handlers capture their instance: freed with it
        (signal/connect! p :turned (fn [self n page]
                                     (when (identical? self p)
                                       (swap! seen conj [(:text @(class/state n)) page]))))
        (signal/connect! p :close-attempt (fn [self why] (= why (str (count (str self))))))
        (signal/connect! p :close-attempt (fn [_ _] (swap! seen conj :late) false))
        ;; b's handler reaches its pager through b: p holds b
        (signal/connect! b :clicked (fn [self] (swap! seen conj [:clicked (class/instance? Pager (widget/parent self))])))
        (count! :expected-signals)
        (signal/emit! p :turned note 3)
        (signal/emit! b :clicked)
        (let [stopped (signal/emit! p :close-attempt (str (count (str p))))
              carried (signal/emit! p :close-attempt "no")]
          (when (and stopped (not carried)
                     (= [["turned" 3] [:clicked true] :late] @seen))
            (count! :signals)))
        (box/append! pagers p)))
    (when (> (count (children pagers)) max-cards)
      (dotimes [_ 4] (box/remove! pagers (widget/first-child pagers))))))

;; ---------------------------------------------------------------------------
;; Section: models

(defn- shelf-notes [self] (:notes @(class/state self)))

(class/defclass Shelf
  {:implements {(list-model/gtype)
                (fn [iface]
                  (doto iface
                    (list-model/override-get-item-type! (fn [_] (class/gtype Note)))
                    (list-model/override-get-n-items! (fn [self] (count (shelf-notes self))))
                    (list-model/override-get-item! (fn [self i] (get (shelf-notes self) i)))))}})

(defn- new-shelf []
  (let [s (tracked (class/new Shelf))]
    (swap! (class/state s) assoc :notes [])
    s))

(defn- models-tick! [tick]
  (let [{:keys [shelf-view]} @ui]
    (when (zero? tick)
      ;; the old shelf goes with its selection model
      (list-view/set-model! shelf-view (single-selection/new (new-shelf))))
    (let [sel   (list-view/model shelf-view)
          shelf (single-selection/model sel)
          n0    (count (shelf-notes shelf))]
      (swap! (class/state shelf) update :notes into
             (map #(tracked (class/new Note {:text (str "shelved " (swap! serial inc) " " %)})) (range 4)))
      (list-model/items-changed! shelf n0 0 4)
      (when (> (+ n0 4) max-cards)
        (swap! (class/state shelf) update :notes #(subvec % 4))
        (list-model/items-changed! shelf 0 4 0))
      (count! :expected-models)
      (let [ns (shelf-notes shelf)
            n  (count ns)]
        (when (and (= n (list-model/n-items sel))
                   (identical? (peek ns) (list-model/get-item sel (dec n)))
                   (nil? (list-model/get-item sel n)))
          (count! :models))))))

;; ---------------------------------------------------------------------------
;; Section: structs

(defn- structs-tick! [_]
  (let [{:keys [text edits struct-label highlight window]} @ui
        buf   edits
        n     (swap! serial inc)
        words (inc (mod n 7))]
    (buffer/set-text! buf (str/join " " (repeat words (str "w" n))) -1)
    ;; uppercase the first two characters and tag them, with iterators alone:
    ;; GTK 4.24 never finalizes a buffer a range was ever selected in
    (let [s    (buffer/get-iter-at-offset buf 0)
          e    (buffer/get-iter-at-offset buf 2)
          head (buffer/get-text buf s e false)]
      (buffer/delete! buf s e)                         ; s and e now meet
      (buffer/insert! buf s (str/upper-case head) -1)  ; s moves past the text
      (buffer/apply-tag! buf highlight (buffer/get-iter-at-offset buf 0) s))
    (prop/set! highlight :background-rgba (rgba/from-map {:red (/ (mod n 10) 10.0) :alpha 1}))
    (label/set-label! struct-label (str "struct " n))
    (let [all          (buffer/get-text buf (buffer/get-start-iter buf) (buffer/get-end-iter buf) false)
          [sel? s e]   (buffer/get-selection-bounds buf)
          [ok? bounds] (widget/compute-bounds struct-label window)
          [mn nat]     (widget/get-preferred-size struct-label)
          [hit? r]     (rect/intersect {:x 0 :y 0 :width (+ 10 (mod n 5)) :height 10}
                                       {:x 5 :y 5 :width 10 :height 10})
          [_ second]   (buffer/get-iter-at-line buf 0)
          [_ line2]    (buffer/get-iter-at-line (view/buffer text) 1)
          place        (view/get-iter-location text line2)]
      (count! :expected-structs)
      (let [results {:words   (= words (text-view/word-count buf))
                     :upper   (str/starts-with? all (str/upper-case (subs (str "w" n) 0 2)))
                     :cursor  (and (not sel?) (= (iter/offset s) (iter/offset e)))
                     :tag     (and (iter/has-tag? (buffer/get-iter-at-offset buf 1) highlight)
                                   (not (iter/has-tag? (buffer/get-iter-at-offset buf 3) highlight)))
                     :colour  (< (Math/abs (- (/ (mod n 10) 10.0) (:red (prop/get highlight :background-rgba)))) 1e-6)
                     :bounds  (or (not ok?) (zero? (widget/width struct-label))  ; not allocated yet
                                  (pos? (get-in bounds [:size :width])))
                     :place   (or (zero? (widget/width text)) (pos? (:y place)))
                     :line    (iter/starts-line second)
                     :size    (<= (:width mn) (:width nat))
                     :color   (pos? (:alpha (widget/get-color struct-label)))
                     :rect    (and hit? (= {:x 5 :y 5 :width (+ 5 (mod n 5)) :height 5} (boxed/fields r)))}]
        (if (every? val results)
          (count! :structs)
          (println "structs: wrong at" n (vec (keep (fn [[k v]] (when-not v k)) results))))))))

;; ---------------------------------------------------------------------------
;; Samples and checks

(def ^:private flat-keys
  [:handles :toggles :held :pinned :pending :handlers :callbacks :variants
   :boxed :objects :closures])

(defn- settle!
  "Collects until a collection releases nothing. Releases can chain: a
  freed list box drops the last C reference to its model, whose handle
  becomes collectable only on the next collection, and its items on the one
  after."
  []
  (loop [i 0]
    (when (and (< i 10) (pos? (own/collect!)))
      (recur (inc i)))))

(defn- sample []
  (let [{:keys [created finalized] :or {created 0 finalized 0}} @counts]
    (merge (own/stats)
           {:handlers  (signal/handler-count)
            :callbacks (callback/callback-count)
            :variants  (variant/live-count)
            :boxed     (boxed/live-count)
            :closures  (template/closure-count)
            :objects  (- created finalized)
            :rss      (rss-mb)
            :memory   (memory)})))

(defn- print-sample [t ticks s]
  (println (format "%7.1fs %8d ticks  handles %4d  held %4d  handlers %4d  callbacks %d  variants %d  boxed %d  objects %4d  pinned %d  pending %d  rss %d MB"
                   (double t) ticks (:handles s) (:held s)
                   (:handlers s) (:callbacks s) (:variants s) (:boxed s) (:objects s) (:pinned s) (:pending s) (:rss s)))
  (let [m (:memory s)]
    (println (format "          jolt heap %d MB  malloc %.1f of %.1f MB  rss: anon %d brk %d dev %d memfd %d file %d other %d"
                     (:heap m) (:malloc-used m) (:malloc-held m)
                     (:anon m 0) (:brk m 0) (:dev m 0) (:memfd m 0) (:file m 0) (:other m 0)))))

(def ^:private results (atom []))

(defn- check [label ok? & [detail]]
  (swap! results conj ok?)
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(defn- check-flat!
  "Every sample after the first must equal the second in each flat key."
  [samples]
  (let [steady (rest samples)]
    (if (< (count steady) 2)
      (check "enough samples to judge (run longer)" false (count samples))
      (doseq [k flat-keys]
        (let [vs (map k steady)]
          (check (str (name k) " stays flat") (apply = vs)
                 {:min (apply min vs) :max (apply max vs) :values (vec (distinct vs))}))))
    (when (seq steady)
      (let [rs (map :rss steady) first-mb (first rs) last-mb (last rs)]
        (println (format "INFO rss after warm-up %d MB, at the end %d MB, highest %d MB"
                         first-mb last-mb (apply max rs)))
        (when (> last-mb (* 1.1 first-mb))
          (println "WARN rss grew by more than 10% after warm-up")))
      ;; malloc keeps what is freed for a while, so rss grows to a plateau;
      ;; what malloc has in use is the number that shows a leak in C
      (let [us (map (comp :malloc-used :memory) steady) a (first us) b (last us)]
        (println (format "INFO malloc in use after warm-up %.1f MB, at the end %.1f MB" a b))
        (when (> b (* 1.1 a))
          (println "WARN malloc in use grew by more than 10% after warm-up"))))))

(defn- teardown!
  "Closes the windows, empties the list and boxes, destroys the main window."
  []
  (doseq [c @window-closers] (click! :window-close c))
  (reset! window-closers [])
  (list-box/remove-all! (:list @ui))
  (list-store/remove-all! (:notes @ui))
  (reset! row-deleters [])
  (doseq [c (children (:parked @ui))] (box/remove! (:parked @ui) c))
  (doseq [c (children (:bound @ui))] (box/remove! (:bound @ui) c))
  (doseq [c (children (:cards @ui))] (box/remove! (:cards @ui) c))
  (doseq [c (children (:panels @ui))] (box/remove! (:panels @ui) c))
  (doseq [c (children (:pagers @ui))] (box/remove! (:pagers @ui) c))
  (window/destroy! (:window @ui))
  (reset! ui nil))

;; ---------------------------------------------------------------------------
;; The run

(defn- build-ui! [app]
  (let [lst     (tracked (list-box/new))
        work    (tracked (box/new :horizontal 4))
        parked  (tracked (box/new :horizontal 4))
        shuttle (tracked (button/new-with-label "shuttle"))
        bound   (tracked (box/new :vertical 0))
        cards   (tracked (box/new :horizontal 2))
        panels  (tracked (box/new :horizontal 2))
        pagers  (tracked (box/new :horizontal 2))
        shelf   (tracked (list-view/new (single-selection/new (new-shelf))
                                        (doto (tracked (item-factory/new))
                                          (item-factory/connect-setup! (fn [_ li] (list-item/set-child! li (label/new ""))))
                                          (item-factory/connect-bind!
                                           (fn [_ li] (label/set-label! (list-item/child li)
                                                                        (prop/get (list-item/item li) :text)))))))
        store   (tracked (list-store/new (string-object/gtype)))
        notes   (tracked (list-store/new (class/gtype Note)))
        [counter say] (map tracked (variant-actions))
        target  (tracked (button/new-with-label "target"))
        hl      (tracked (tag/new "highlight"))
        ;; the edits go to a buffer no view shows: a shown text view lays
        ;; its text out in idle callbacks, which a tick timer that is always
        ;; due never lets run, so replacing its text each tick grows memory
        ;; (plain C does the same)
        edits   (tracked (buffer/new (doto (tracked (tag-table/new)) (tag-table/add hl))))
        text    (tracked (view/new-with-buffer
                          (doto (tracked (buffer/new nil)) (buffer/set-text! "first line\nsecond line" -1))))
        slabel  (tracked (label/new "struct"))
        w       (tracked (window/new))]
    (dotimes [i 5] (list-store/append! store (tracked (string-object/new (str "item " i)))))
    (gobject/connect-notify! shuttle "label" (fn [_ _] (count! :notifies)))
    (window/set-title! w "Tapi stress")
    (window/set-default-size! w 480 640)
    (window/set-child! w (doto (tracked (box/new :vertical 6))
                           (box/append! work)
                           (box/append! parked)
                           (box/append! bound)
                           (box/append! cards)
                           (box/append! panels)
                           (box/append! pagers)
                           (box/append! shelf)
                           (box/append! target)
                           (box/append! text)
                           (box/append! slabel)
                           (box/append! lst)))
    (window/set-application! w app)
    (window/present! w)
    (reset! ui {:window w :list lst :work work :parked parked :shuttle shuttle
                :bound bound :cards cards :panels panels :pagers pagers :shelf-view shelf :store store :notes notes
                :counter counter :say say :target target
                :text text :edits edits :struct-label slabel :highlight hl})))

(defn- finish!
  "Tears down, settles and runs the final checks, then quits `app`."
  [app baseline samples]
  (teardown!)
  (settle!)
  (let [end (sample)
        {:keys [clicks expected-clicks notifies expected-notifies async expected-async
                states expected-states activations expected-activations
                targets expected-targets structs expected-structs
                class-actions expected-class-actions toggles expected-toggles
                points expected-points hooked expected-hooked]
         :or {clicks 0 expected-clicks 0 notifies 0 expected-notifies 0
              points 0 expected-points 0 hooked 0 expected-hooked 0
              async 0 expected-async 0 states 0 expected-states 0
              activations 0 expected-activations 0 targets 0 expected-targets 0
              structs 0 expected-structs 0 class-actions 0 expected-class-actions 0
              toggles 0 expected-toggles 0}} @counts]
    (println)
    (check-flat! samples)
    (doseq [k flat-keys]
      (check (str (name k) " back to the baseline after teardown")
             (= (k baseline) (k end)) [(k baseline) (k end)]))
    (check "every created object was finalized" (zero? (:objects end))
           {:count (:objects end) :types (frequencies (vals @unfinalized))})
    (check (format "every click reached its handler (%d)" expected-clicks)
           (= clicks expected-clicks)
           {:clicks clicks :expected expected-clicks
            :missing-by-site (into {} (for [[[k site] n] (filter (comp vector? key) @counts)
                                            :when (= :expected k)
                                            :let [got (get @counts [:clicked site] 0)]
                                            :when (not= n got)]
                                        [site (- n got)]))})
    ;; a notify can fire more than once per change (the shuttle's label also
    ;; counts), so at least the ones the handlers expected
    (check (format "property changes were notified (%d)" notifies)
           (>= notifies expected-notifies) [notifies expected-notifies])
    (check (format "every path's points arrived as handles (%d)" expected-points)
           (= points expected-points) [points expected-points])
    (check (format "every emission hook got its instance (%d)" expected-hooked)
           (= hooked expected-hooked) [hooked expected-hooked])
    (check (format "every async call was answered (%d)" expected-async)
           (= async expected-async) [async expected-async])
    (check (format "every state change reached its handler as a tuple (%d)" expected-states)
           (= states expected-states) [states expected-states])
    (check (format "every activation got its string parameter (%d)" expected-activations)
           (= activations expected-activations) [activations expected-activations])
    (check (format "every action target read back as set (%d)" expected-targets)
           (= targets expected-targets) [targets expected-targets])
    (check (format "every struct result was right (%d)" expected-structs)
           (= structs expected-structs) [structs expected-structs])
    (check (format "every class and group action ran (%d)" expected-class-actions)
           (= class-actions expected-class-actions) [class-actions expected-class-actions])
    (check (format "every property action toggled its property (%d)" expected-toggles)
           (= toggles expected-toggles) [toggles expected-toggles])
    (check (format "every template's handler found its children (%d)" (:expected-panels @counts 0))
           (= (:expected-panels @counts 0) (:panels @counts 0) (:panel-clicks @counts 0)))
    (check (format "every signal of our own reached its handlers and answered (%d)" (:expected-signals @counts 0))
           (= (:expected-signals @counts 0) (:signals @counts 0)))
    (check (format "every model of our own answered through C (%d)" (:expected-models @counts 0))
           (= (:expected-models @counts 0) (:models @counts 0)))
    (check (format "every array came back as it went (%d)" (:expected-arrays @counts 0))
           (= (:expected-arrays @counts 0) (:arrays @counts 0)))
    (check (format "every virtual function found its widget's state (%d)" (:expected-vfuncs @counts 0))
           (and (<= (:asked-vfuncs @counts 0) (:expected-vfuncs @counts 0))
                (= (:expected-vfuncs @counts 0) (:vfuncs @counts 0)))))
  (gio-app/quit! app))

(defn- run-ticks!
  "Starts the tick timer. Ticks run until `seconds` have passed, at a cycle
  boundary, then `finish!` runs."
  [app seconds sections]
  (settle!)
  (let [;; the tick timer, started below, is a registered callback while the
        ;; samples (the last one included) are taken
        baseline  (update (sample) :callbacks inc)
        t0        (main/monotonic-time)
        every     (min 10.0 (max 1.0 (/ seconds 12.0)))   ; seconds between samples
        state     (atom {:ticks 0 :last-sample -1e9 :samples []})
        step      (fn []
                    (let [{:keys [ticks]} @state
                          tick (mod ticks cycle-ticks)]
                      (when-not (:stopping @state)
                        (when (sections :windows) (windows-tick! app))
                        (when (sections :rows) (rows-tick! tick))
                        (when (sections :boxes) (boxes-tick! tick))
                        (when (sections :callbacks) (callbacks-tick! tick))
                        (when (sections :classes) (classes-tick! tick))
                        (when (sections :widgets) (widgets-tick! tick))
                        (when (sections :variants) (variants-tick! tick))
                        (when (sections :arrays) (arrays-tick! tick))
                        (when (sections :templates) (templates-tick! tick))
                        (when (sections :signals) (signals-tick! tick))
                        (when (sections :models) (models-tick! tick))
                        (when (sections :structs) (structs-tick! tick)))
                      (swap! state update :ticks inc)
                      (cond
                        ;; time is up: wait for outstanding async calls, then finish
                        (:stopping @state)
                        (if (pos? @async-pending)
                          true
                          (do (finish! app baseline (:samples @state)) false))

                        (= tick (dec cycle-ticks))
                        (let [t (seconds-since t0)]
                          ;; counts are comparable only with no async call outstanding
                          (when (and (>= (- t (:last-sample @state)) every) (zero? @async-pending))
                            (settle!)
                            (let [s (sample)]
                              (print-sample t (inc ticks) s)
                              (swap! state #(-> % (assoc :last-sample t) (update :samples conj s)))))
                          (when (>= t seconds) (swap! state assoc :stopping true))
                          true)

                        :else true)))
        tick      (fn []
                    (try
                      (step)
                      (catch Exception e
                        (check "ticks run without throwing" false (ex-message e))
                        (gio-app/quit! app)
                        false)))]
    (println (format "running for %ss, a sample every %.1fs, sections: %s"
                     seconds every (str/join " " (map name (sort sections)))))
    (print-sample 0 0 baseline)
    ;; runs while tick returns true; GLib then drops it (destroy notify)
    (main/timeout-add tick-ms tick)))

(def ^:private all-sections #{:windows :rows :boxes :callbacks :classes :widgets :variants :structs :arrays :templates :signals :models})

(defn -main [& [seconds & names]]
  (let [seconds  (or (some-> seconds parse-long) 600)
        sections (if (seq names) (disj (set (map keyword names)) :none) all-sections)
        _        (when (sections :templates) (register-panel-ui!))
        _        (when-let [bad (seq (remove (conj all-sections :none) (map keyword names)))]
                   (println "unknown sections:" (str/join " " (map name bad))
                            "- choose from windows rows boxes callbacks classes widgets variants structs arrays templates signals models none")
                   (System/exit 2))
        app     (gtk-app/new "org.cljgi.Stress" #{:non-unique})]
    (gio-app/connect-activate!
     app (fn [a]
           ;; the baseline is taken before the main window exists
           (run-ticks! a seconds sections)
           (build-ui! a)))
    (let [status (gio-app/run app ["stress"])]
      (own/shutdown!)
      (let [n (count @results) bad (count (remove true? @results))]
        (println (format "\n%d checks, %d failed" n bad))
        (System/exit (if (and (zero? status) (pos? n) (zero? bad)) 0 1))))))
