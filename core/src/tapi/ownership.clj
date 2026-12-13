(ns tapi.ownership
  "Reference ownership for GObjects, using toggle references as PyGObject and
  gjs do.

  Every object that has a Clojure handle gets exactly one *toggle reference*,
  held by its canonical handle. GObject calls our notify function when that
  toggle reference becomes the only reference left (`last`) and when another
  reference appears again:

      C owns the object too   the handle is strongly held, so it and its
                              signal handlers live as long as the object does
      only we own it          the handle is plain garbage once the program
                              stops using it, and so are the closures that
                              capture it; its arena cleanup then drops the
                              toggle reference and the object is freed

  A plain strong reference could not do this: a handler that captures its own
  handle would keep the object alive forever, because the closure registry is
  a GC root and the handle holds a reference to the object.

  Where a strongly held handle is held matters. A widget with a parent is
  held by its parent's handle (`tapi.object/kids`); anything else C owns is
  held globally (in `strong`). So the handles mirror the widget tree, rooted
  at objects C owns without a parent, such as windows in GTK's toplevel
  list. A widget's handle follows its parent through `notify::parent`.

  This is what frees a widget tree whose handlers capture an ancestor. If a
  button's handler captures its window, the cycle window -> button ->
  handler -> window handle runs through C, where the collector cannot see
  it. With a global root for every widget C owns, the button would be held
  forever, and through the handler, the window too. Rooted through the tree,
  once the window is destroyed (GTK drops its toplevel reference) nothing
  outside the tree holds any of it, and the whole tree is ordinary garbage.
  The same goes for a subtree removed from a live window.

  The cost: a widget that some other C owner keeps alive after its ancestors
  are freed loses its handlers, unless Clojure still holds its handle. Its
  handle was rooted only through the freed tree.

  Objects that are not widgets are rooted the same way when Tapi knows who
  holds them in C (`hold-by!`, which records one or more holders). The
  generated functions that tapi.holds lists call it after the C call (an
  event controller in its widget, a list item factory in its view, an
  action in its map, ...), and so does tapi.action for what it installs.
  A handler on such an object that captures its holder then frees with
  it. Objects shared with holders Tapi cannot see (list models,
  adjustments) stay global roots: a cycle through one is not freed, but
  nothing that works breaks. Programs never call hold-by! themselves.

  GTK is found at run time (`gtk_widget_get_type`); without it every handle
  C owns is held globally.

  How a handle is obtained depends on what C promised (GIR's
  transfer-ownership):

      transfer=full   `adopt`    the reference is ours already; a floating one
                                 is sunk first
      transfer=none   `acquire`  the object is borrowed; take a reference with
                                 g_object_ref_sink (right for floating and
                                 non-floating objects alike)

  Both answer the canonical handle for the object, which is the same handle
  every time while one exists.

  An object is therefore finalized when its handle is collected, not when
  the program is done with it. For the few objects whose finalization does
  visible work, GLib provides an explicit method for garbage-collected
  languages, and that is the one to call: `g_application_command_line_done`
  (`gio.application-command-line/done!`) answers a remote caller, and
  `close` functions release file descriptors, as with any Clojure resource. Handles are never released
  behind the program's back (for example when a signal handler returns),
  because a closure may still hold them. See the README, \"Objects that do
  something when finalized\".

  Release runs when `ffi/drain-auto-arenas!` runs, and Jolt runs that
  whenever FFI memory is allocated: on whichever thread, and in the middle
  of whatever C called into Clojure. GTK objects must be finalized on GTK's
  thread (`main-thread?`: recorded the first time a thread is seen owning
  the default main context, or with `claim-main-thread!`), and not while C
  is half-way through a call that reached Clojure: a list model's get_item
  runs while GTK rearranges its rows, and a row freed there, through a
  handle the collector had just reclaimed, left GTK with a pointer to
  freed memory. So the default dispatcher never drops a reference where
  the drain happens: it queues the release and schedules an idle source on
  the main loop, at default priority so that a timer always due cannot
  starve it. The loop runs it between events, where nothing is half-done.
  With no loop running, nothing queued is freed until GTK's thread calls
  `flush!` (or `collect!`, `shutdown!`); those refuse to run queued
  releases on any other thread.

  Needs libglib-2.0 and libgobject-2.0 declared under :jolt/native."
  (:require [jolt.ffi :as ffi]
            [jolt.host :as host]
            [tapi.object :as obj]))

;; ---------------------------------------------------------------------------
;; C functions

(ffi/defcfn ^:private g-object-ref "g_object_ref" [:pointer] :pointer)
(ffi/defcfn ^:private g-object-ref-sink "g_object_ref_sink" [:pointer] :pointer)
(ffi/defcfn ^:private g-object-unref "g_object_unref" [:pointer] :void)
(ffi/defcfn ^:private g-object-is-floating "g_object_is_floating" [:pointer] :int)
(ffi/defcfn ^:private g-object-add-toggle-ref "g_object_add_toggle_ref" [:pointer :pointer :pointer] :void)
(ffi/defcfn ^:private g-object-remove-toggle-ref "g_object_remove_toggle_ref" [:pointer :pointer :pointer] :void)
(ffi/defcfn ^:private g-main-context-default "g_main_context_default" [] :pointer)
(ffi/defcfn ^:private g-main-context-is-owner "g_main_context_is_owner" [:pointer] :int)
(ffi/defcfn ^:private g-idle-add-full "g_idle_add_full" [:int :pointer :pointer :pointer] :uint)
(ffi/defcfn ^:private g-thread-self "g_thread_self" [] :pointer)
(ffi/defcfn ^:private g-type-check-instance-is-a "g_type_check_instance_is_a" [:pointer :ulong] :int)
(ffi/defcfn ^:private g-signal-connect-data "g_signal_connect_data"
  [:pointer :string :pointer :pointer :pointer :int] :ulong)
(ffi/defcfn ^:private g-signal-handler-find "g_signal_handler_find"
  [:pointer :int :uint :uint :pointer :pointer :pointer] :ulong)

;; GTK is optional: found at run time, so this namespace works without it.
(def ^:private call-get-type (ffi/pointer-fn [] :ulong))
(def ^:private call-get-parent (ffi/pointer-fn [:pointer] :pointer))
(defonce ^:private gtk-found (atom nil))
(defn- gtk
  "{:widget-type :get-parent} once GTK is loaded, else nil. Only a success
  is remembered: GTK is loaded by the first require of a tapi/gtk
  namespace, which can come after the first GObject."
  []
  (or @gtk-found
      (when-let [t (ffi/find-symbol "gtk_widget_get_type")]
        (reset! gtk-found {:widget-type (call-get-type t)
                           :get-parent  (ffi/find-symbol "gtk_widget_get_parent")}))))

;; ---------------------------------------------------------------------------
;; State

(defonce ^:private cache (atom {}))     ; ptr -> WeakReference<GIObject>: the canonical handle
(defonce ^:private held (atom {}))      ; ptr -> handle id, while C holds other references
(defonce ^:private strong (atom {}))    ; ptr -> GIObject: held, and rooted here (no parent)
(defonce ^:private holders (atom {}))   ; ptr -> ptr, or #{ptr} for several: the handles whose kids root it
(defonce ^:private hosts (atom {}))     ; ptr -> {host ptr, its handle's id}: from hold-by!
(defonce ^:private pinned (atom #{}))   ; handles that are never collected
(defonce ^:private toggles (atom {}))   ; ptr -> id of the handle whose toggle reference is installed
(defonce ^:private next-id (atom 0))

(defn live
  "The canonical handle for `p` if there is one that has not been garbage
  collected, else nil. Makes none, unlike `acquire`."
  [p]
  (some-> (get @cache p) (.get)))

(defn- unroot!
  "Stops rooting handle `id` of `p`, globally or through its parent's or
  hosts' handles."
  [p id]
  (swap! strong (fn [m]
                  (let [h (get m p)]
                    (if (and h (= id (obj/id h))) (dissoc m p) m))))
  ;; reduce, not doseq or keep: this runs at every parent change and toggle,
  ;; and lazy sequences cost there (see dev/BENCH_NOTES.md, 2026-12-13)
  (let [[old _] (swap-vals! holders dissoc p)]
    (when-let [qs (get old p)]
      (if (set? qs)
        (reduce (fn [_ q]
                  (when-let [hq (live q)]
                    (swap! (obj/kids hq) dissoc id))
                  nil)
                nil qs)
        (when-let [hq (live qs)]
          (swap! (obj/kids hq) dissoc id))))))

(defn- forget!
  "Drops the cache and strong entries for `p` that belong to handle `id`. A
  cache entry whose handle was already collected belongs to nobody, so it goes
  too."
  [p id]
  (swap! cache (fn [m]
                 (let [r (get m p)]
                   (if (and r (let [h (.get r)] (or (nil? h) (= id (obj/id h)))))
                     (dissoc m p)
                     m))))
  (swap! held (fn [m] (if (= id (get m p)) (dissoc m p) m)))
  (swap! hosts dissoc p)
  (unroot! p id))

(defn- hosts-of
  "The live handles hold-by! named for `p`. Checked by id: another object
  may have the address of a host that was freed."
  [p]
  (if-let [m (get @hosts p)]
    (reduce-kv (fn [acc q id]
                 (let [hq (live q)]
                   (if (and hq (= id (obj/id hq))) (conj acc hq) acc)))
               [] m)
    []))

(defn- root!
  "Roots handle `h` of `p`, which C holds: in the kids of each handle of
  `hqs` when there are any (its parent's, or its hosts'), otherwise
  globally. Any one of them keeps it."
  [p h hqs]
  (case (count hqs)
    0 (swap! strong assoc p h)
    1 (let [hq (nth hqs 0)]
        (swap! (obj/kids hq) assoc (obj/id h) h)
        (swap! holders assoc p (obj/ptr hq)))
    (let [id (obj/id h)]
      (reduce (fn [_ hq] (swap! (obj/kids hq) assoc id h) nil) nil hqs)
      (swap! holders assoc p (into #{} (map obj/ptr) hqs)))))

;; ---------------------------------------------------------------------------
;; Toggle notifications

(defonce ^:no-doc on-toggle
  ;; For tests: a no-argument function run as each toggle notification
  ;; starts, before anything is looked up. A collection is possible exactly
  ;; there (the callback is the first Scheme code GTK runs inside a call
  ;; that takes a reference), so the tests run one there on purpose.
  (atom nil))

(defonce ^:private toggle-notify
  ;; void (*GToggleNotify)(gpointer data, GObject *object, gboolean is_last_ref)
  ;; `data` is the id of the handle that installed the toggle reference. May be
  ;; called from any thread.
  (ffi/foreign-callable
   (fn [id p last?]
     (when-let [f @on-toggle] (f))
     (if (zero? last?)
       ;; In its host's handle (hold-by!), else globally for now; a widget's
       ;; notify::parent moves it under its parent's handle (see reroot!).
       (when-let [h (live p)]
         (when (= id (obj/id h))
           (swap! held assoc p id)
           (root! p h (hosts-of p))))
       (do (swap! held (fn [m] (if (= id (get m p)) (dissoc m p) m)))
           (unroot! p id)))
     nil)
   [:pointer :pointer :int] :void :collect-safe))

;; ---------------------------------------------------------------------------
;; Release dispatching

(defonce ^:private pending (atom []))          ; release thunks waiting for the main thread
(defonce ^:private idle-scheduled? (atom false))
(defonce ^:private gtk-thread (atom nil))      ; GThread* of GTK's thread, once known

(defn main-thread?
  "True on GTK's thread, the one where GTK objects may be finalized.

  GTK's thread is recorded the first time a thread is seen owning the
  default GLib main context: while it runs `g_application_run` or a main
  loop iteration, or inside the idle callback that drains the release
  queue. From then on only that thread is the main thread, even if another
  thread later acquires the context. A program that calls gtk_init itself
  and runs no loop yet records it with `claim-main-thread!`. Threads are
  compared by GLib's identity (`g_thread_self`), the OS thread."
  []
  (let [self (g-thread-self)]
    (if-let [t @gtk-thread]
      (= t self)
      (boolean
       (when-not (zero? (g-main-context-is-owner (g-main-context-default)))
         (compare-and-set! gtk-thread nil self)
         (= self @gtk-thread))))))

(defn claim-main-thread!
  "Records the calling thread as GTK's thread. Needed only by a program that
  calls gtk_init and works with GTK before any main loop runs (tests, a
  script, a REPL setup); an application's `run` records it on its own.
  Throws `:tapi/wrong-thread` if another thread was recorded already.
  Answers true."
  []
  (let [self (g-thread-self)]
    (compare-and-set! gtk-thread nil self)
    (when-not (= self @gtk-thread)
      (throw (ex-info "claim-main-thread!: GTK's thread is already another thread"
                      {:type :tapi/wrong-thread})))
    true))

(defn- wrong-thread! [f]
  (throw (ex-info (str f ": releases must run on GTK's thread, and this is not it"
                       (when-not @gtk-thread
                         " (no thread is known as GTK's yet: run the main loop, or call claim-main-thread! on GTK's thread)"))
                  {:type :tapi/wrong-thread :function f :pending (count @pending)})))

(defn pending-count
  "Number of releases queued for the main thread."
  []
  (count @pending))

(defn stats
  "Counts of the ownership tables, for diagnostics and the stress
  application. After `collect!` each should track what the program really
  keeps alive:

      :handles   canonical handles not yet released
      :toggles   toggle references installed (one per handle)
      :held      handles C holds other references to
      :global    held handles rooted globally (no parent: windows, the app)
      :in-parent held handles rooted through their parent's handle, or
                 their host's (hold-by!)
      :hosts     handles hold-by! has named a host for
      :pinned    immortal handles (raw pointers given to connect!)
      :pending   releases queued for the main thread"
  []
  {:handles   (count @cache)
   :toggles   (count @toggles)
   :held      (count @held)
   :global    (count @strong)
   :in-parent (count @holders)
   :hosts     (count @hosts)
   :pinned    (count @pinned)
   :pending   (count @pending)})

(defn flush!
  "Runs every queued release now. Must be called on GTK's thread (see
  `main-thread?`): with releases pending, any other thread gets
  `:tapi/wrong-thread` and the queue is left as it is. Answers how many ran."
  []
  (cond
    (empty? @pending) 0
    (main-thread?)    (let [[old _] (swap-vals! pending (constantly []))]
                        (doseq [release old] (release))
                        (count old))
    :else             (wrong-thread! "tapi.ownership/flush!")))

(defonce ^:private idle-callback
  ;; GSourceFunc: gboolean (*)(gpointer). Returning 0 removes the source.
  (ffi/foreign-callable
   (fn [_]
     (reset! idle-scheduled? false)
     (flush!)
     0)
   [:pointer] :int :collect-safe))

(defn- schedule! []
  (when (compare-and-set! idle-scheduled? false true)
    ;; G_PRIORITY_DEFAULT, not G_PRIORITY_DEFAULT_IDLE: a timer that is
    ;; always due would hold the queue back
    (g-idle-add-full 0 idle-callback 0 0)))

(defn default-dispatch!
  "Queues the release and wakes the main loop, which runs it on GTK's
  thread between events: never where the collector's drain happened to
  run, which may be inside a call C made into Clojure (see the namespace
  doc)."
  [release]
  (swap! pending conj release)
  (schedule!))

(defonce ^:private dispatcher (atom default-dispatch!))

(defn set-dispatcher!
  "Replaces the function that performs a release. It is called with a no-argument
  function that drops an object's toggle reference or frees a boxed value
  (tapi.boxed), once per released handle, and decides when and where to call it. Pass default-dispatch! to restore the
  default."
  [f]
  (reset! dispatcher f))

(defn dispatch!
  "Hands `release`, a no-argument function, to the current dispatcher. For
  other kinds of handle (tapi.boxed) whose release must also run on the main
  thread."
  [release]
  (@dispatcher release))

(defn- release-toggle!
  "Drops handle `id`'s toggle reference on `p`, once. Safe to call twice."
  [p id]
  (let [[old _] (swap-vals! toggles (fn [m] (if (= id (get m p)) (dissoc m p) m)))]
    (when (= id (get old p))
      (forget! p id)
      (g-object-remove-toggle-ref p toggle-notify id))))

;; ---------------------------------------------------------------------------
;; Rooting widgets through their parents

(declare acquire)

(defn- widget-parent
  "The parent of `p` if it is a GtkWidget that has one, else nil."
  [p]
  (when-let [{:keys [widget-type get-parent]} (gtk)]
    (when-not (zero? (g-type-check-instance-is-a p widget-type))
      (let [q (call-get-parent get-parent p)]
        (when-not (ffi/null? q) q)))))

(defn- reroot!
  "Roots `p`'s handle where it belongs, if C holds `p`: in its parent's
  handle when `p` is a widget with a parent, else in its hosts' (hold-by!),
  otherwise globally."
  [p]
  (when-let [h (live p)]
    (let [id (obj/id h)]
      (when (= id (get @held p))
        ;; `h` is a local here, so it stays reachable between the two steps
        (unroot! p id)
        (root! p h (if-let [hq (some-> (widget-parent p) acquire)]
                     [hq]
                     (hosts-of p)))))))

(defonce ^:private parent-notify
  ;; notify::parent: void (*)(GObject *object, GParamSpec *pspec, gpointer data)
  (ffi/foreign-callable
   (fn [p _pspec _data]
     (try (reroot! p) (catch Exception _ nil))
     nil)
   [:pointer :pointer :pointer] :void :collect-safe))

(defn- watch-parent!
  "For a GtkWidget: follows its parent from now on, and roots it now."
  [p]
  (when-let [{:keys [widget-type]} (gtk)]
    (when-not (zero? (g-type-check-instance-is-a p widget-type))
      ;; once per object; GSignalMatchType FUNC is 1 << 3
      (when (zero? (g-signal-handler-find p 8 0 0 0 parent-notify 0))
        (g-signal-connect-data p "notify::parent" parent-notify 0 0 0))
      (reroot! p))))

;; ---------------------------------------------------------------------------
;; Handles

(defn- install-handle!
  "Builds the canonical handle for `p`. Precondition: we own one plain
  reference to `p`, which this converts into the toggle reference."
  [p]
  ;; A handle for this object may have been collected without its cleanup
  ;; having run yet. GObject allows one toggle reference per object, so finish
  ;; that release now. It is safe from any thread because our plain reference
  ;; keeps the object from being finalized.
  (when-let [stale (get @toggles p)]
    (release-toggle! p stale))
  (let [id    (swap! next-id inc)
        arena (ffi/auto-arena)
        h     (obj/->GIObject p arena id (atom []) (atom {}) (obj/instance-gtype p) nil)]
    (swap! cache assoc p (java.lang.ref.WeakReference. h))
    (swap! toggles assoc p id)
    ;; Start out strong. If nobody else owns the object, dropping our plain
    ;; reference below makes GObject call notify(last), which lets go again.
    (swap! held assoc p id)
    (swap! strong assoc p h)
    ;; The cleanup captures the raw pointer and id, never the handle.
    (ffi/reinterpret arena p 8 (fn [q] (@dispatcher (fn [] (release-toggle! q id)))))
    (g-object-add-toggle-ref p toggle-notify id)
    (g-object-unref p)
    (watch-parent! p)
    h))

(defn adopt
  "The canonical handle for a pointer returned with transfer=full: the
  reference is ours already. A floating reference is sunk so the object is
  owned like any other. NULL answers nil."
  [p]
  (when-not (ffi/null? p)
    (when-not (zero? (g-object-is-floating p))
      (g-object-ref-sink p))
    (if-let [h (live p)]
      (do (g-object-unref p) h)      ; the handle's toggle reference already covers it
      (install-handle! p))))

(defn acquire
  "The canonical handle for a borrowed pointer (transfer=none): takes a plain
  reference of our own with g_object_ref when a new handle is needed. A
  floating reference is left where it is: it belongs to whoever made the
  object, and the widget that will parent it sinks it. (Sinking it here
  took it over: a list view's row is still floating while the factory's
  setup runs, and its handle, made there as the parent of the row's child,
  held the row's only reference.) NULL answers nil."
  [p]
  (when-not (ffi/null? p)
    (or (live p)
        (do (g-object-ref p)
            (install-handle! p)))))

(defn sink
  "The canonical handle for what a constructor returns with transfer=none: a
  floating object is the caller's to own, as g_object_ref_sink says, so it
  is adopted; any other object is borrowed (`acquire`). Generated
  constructors and `tapi.class/new` use it. NULL answers nil."
  [p]
  (when-not (ffi/null? p)
    (if (zero? (g-object-is-floating p))
      (acquire p)
      (adopt p))))

(defn hold-by!
  "Records that `holder` holds `child` in C, and answers `child`: while C
  holds the object, its handle is rooted in `holder`'s handle instead of
  globally. Generated code calls this (through `hold-after!`) for the C
  functions listed in tapi.holds, and tapi.action for its actions and
  groups; programs need not.

  Then a handler on `child` that captures `holder` does not keep `holder`
  alive: once C lets `holder` go, both are garbage together. A widget is
  rooted in its parent's handle the same way, without this.

  An object can have several holders (a factory given to a drop-down for
  its button and its popup, a group inserted into two widgets): any one
  of them keeps it. What only these holders hold is safe; if a C owner
  Tapi does not know kept `child` after every holder is freed, and
  Clojure held no handle to it, the handle would be collected and its
  handlers lost, as for a widget kept outside its tree. So tapi.holds
  lists only objects nothing else holds in practice. Lasts as long as
  `child`'s handle.

  Call it after the C call that gives `holder` its reference, with the
  handle, not a pointer: until C holds `child`, only the use of its handle
  keeps it from being collected, and a handle collected in between leaves
  the object to a new handle with no host."
  [child holder]
  (let [p (obj/ptr child)
        q (obj/ptr holder)
        hq (live q)]
    (when-not (and (live p) hq)
      (throw (ex-info "hold-by! needs two handles" {:type :tapi/bad-argument
                                                    :child child :holder holder})))
    (swap! hosts update p assoc q (obj/id hq))
    (reroot! p)
    child))

(defn hold-after!
  "Answers `ret`, the result of a C call that made `holder` hold `child`,
  after `(hold-by! child holder)`. For generated code: does nothing when
  `child` is nil or either has no handle (a raw pointer). Taking `ret`
  first means `child` is used after the call, so its handle cannot be
  collected before C holds the object."
  [ret child holder]
  (when (and (some? child) (some? holder))
    (let [p (obj/ptr child)
          q (obj/ptr holder)]
      (when (and p q (live p) (live q))
        (hold-by! child holder))))
  ret)

(defn pin!
  "Makes `h` immortal: it is never collected, so its object and handlers live
  for the life of the process. Answers `h`. This is what a raw pointer gets
  when something needs a handle for it, since a raw pointer carries no
  lifetime information."
  [h]
  (swap! pinned conj h)
  h)

(defn handle-of
  "A handle for `x`: `x` itself if it is one, otherwise the canonical handle
  for the raw pointer, pinned."
  [x]
  (cond
    (obj/object? x) x
    (integer? x)    (pin! (acquire x))
    :else           (throw (ex-info (str "Not a GObject handle or pointer: " (pr-str x))
                                    {:type :tapi/not-an-object :value x}))))

(defn ref!
  "Takes an additional reference to `x` (a handle or a raw pointer) and answers
  the raw pointer. Use it to pass an object to C as a transfer=full argument: C
  consumes that reference, and the handle keeps its own."
  [x]
  ;; g_object_ref runs the toggle notification when C had no reference
  ;; yet: `x` must still be reachable there to be rooted
  (obj/keep-alive (g-object-ref (obj/ptr x)) x))

;; ---------------------------------------------------------------------------
;; Forcing collection (tests, shutdown)

(defn collect!
  "Forces a full collection, runs the cleanups of reclaimed handles and flushes
  the queue. For tests and diagnostics; normal code never needs it. Call it on
  GTK's thread: elsewhere the releases are queued and `flush!` throws
  `:tapi/wrong-thread`. Answers the number of handles released: those the
  queue ran, which is every release, including handles Jolt drained on its
  own before this call. A release can queue another (it allocates, and Jolt
  drains then), so the queue is flushed until it stays empty."
  []
  (host/gc-full!)
  (ffi/drain-auto-arenas!)
  (loop [total 0]
    (let [n (flush!)]
      (if (pos? n) (recur (+ total n)) total))))

(defn shutdown!
  "Releases what is already reclaimed and flushes the queue, on GTK's thread
  (typically after `run` returns; elsewhere it throws `:tapi/wrong-thread` if
  anything is pending). Handles still reachable keep their references, which
  is fine: the process is exiting."
  []
  (ffi/drain-auto-arenas!)
  (flush!))
