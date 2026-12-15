(ns it.gtk-callbacks
  "Callbacks with real GTK and Gio, inside a running Gtk.Application. Needs a
  display:

      xvfb-run -a jolt -A:dev run -m it.gtk-callbacks

  One scenario per GIR scope (call, async, notified), a callback whose GIR
  type is the untyped GCallback (g_cancellable_connect), several callbacks
  in one call (g_vfs_register_uri_scheme), plus what a callback
  can hand back, errors, nil callbacks, and that the callback registry and
  the widgets are freed afterwards."
  (:require [clojure.string :as str]
            [jolt.ffi :as ffi]
            [tapi.boxed :as boxed]
            [tapi.callback :as callback]
            [tapi.signal :as signal]
            [tapi.variant :as variant]
            [glib.functions.messages :as messages]
            [glib.option-context :as option-context]
            [gobject.functions.signal :as gsignal]
            [gsk.color-node :as color-node]
            [gsk.path :as path]
            [gsk.render-replay :as render-replay]
            [gtk.button :as button]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [glib.functions.main :as main]
            [gio.application :as gio-app]
            [gio.cancellable :as cancellable]
            [gio.file :as file]
            [gio.file-info :as file-info]
            [gio.list-model :as list-model]
            [gio.list-store :as list-store]
            [gio.vfs :as vfs]
            [gtk.application :as gtk-app]
            [gtk.label :as label]
            [gtk.list-box :as list-box]
            [gtk.list-box-row :as list-box-row]
            [gtk.string-object :as string-object]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(ffi/defcfn g-weak "g_object_add_weak_pointer" [:pointer :pointer] :void)
;; not introspectable, so not generated: an option context comes from C
(ffi/defcfn g-option-context-new "g_option_context_new" [:string] :pointer)

(def results (atom []))
(defn check [label ok? & [detail]]
  (swap! results conj ok?)
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(defn track [p]
  (let [s (ffi/alloc :pointer)] (ffi/write s :pointer p) (g-weak p s) s))
(defn alive? [s] (not (ffi/null? (ffi/read s :pointer))))
(defn settle! [] (loop [i 0] (when (and (< i 20) (pos? (own/collect!))) (recur (inc i)))))

(defn- strings-store [& ss]
  (let [store (list-store/new (string-object/gtype))]
    (doseq [s ss] (list-store/append! store (string-object/new s)))
    store))

(defn- store-strings [store]
  ;; items as raw pointers, read back as strings
  (vec (for [i (range (list-model/n-items store))]
         (string-object/string (list-model/get-item store i)))))

(defn call-scope! [baseline]
  ;; g_list_store_sort: the compare function gets two raw item pointers
  (let [store (strings-store "pear" "apple" "fig")
        calls (atom 0)]
    (list-store/sort! store (fn [a b]
                              (swap! calls inc)
                              (compare (string-object/string a) (string-object/string b))))
    (check "call: the list is sorted by the Clojure function" (= ["apple" "fig" "pear"] (store-strings store))
           (store-strings store))
    (check "call: it was called" (pos? @calls))
    (check "call: unregistered when the call returns" (= baseline (callback/callback-count))
           [baseline (callback/callback-count)])))

(defn errors! [baseline]
  (let [seen  (atom nil)
        store (strings-store "b" "a")]
    (let [old @callback/on-error]
      (reset! callback/on-error (fn [t e] (reset! seen [t (ex-message e)])))
      (try (list-store/sort! store (fn [_ _] (throw (ex-info "boom" {}))))
           (finally (reset! callback/on-error old))))
    (check "errors: an exception goes to on-error with the callback type, not into C"
           (= ["GLib.CompareDataFunc" "boom"] @seen) @seen)
    (check "errors: unregistered all the same" (= baseline (callback/callback-count))))
  (let [e (try (list-store/sort! (strings-store "a") "not a function") nil
               (catch Exception e (ex-data e)))]
    (check "a non-function is refused before C sees it"
           (and (= :tapi/bad-argument (:type e)) (= :compare-func (:param e))) e)))

(defn notified! [w baseline]
  ;; gtk_list_box_bind_model: the factory hands back a new widget
  ;; (transfer=full) and is owned by the list box's handle
  (let [store  (strings-store "one" "two")
        made   (atom 0)
        slot   (atom nil)]
    ((fn []
       (let [lst (list-box/new)]
         (reset! slot (track (obj/ptr lst)))
         (list-box/bind-model! lst store (fn [item]
                                           (swap! made inc)
                                           ;; captures the list box: a cycle through C
                                           (widget/set-tooltip-text! lst "bound")
                                           (label/new (string-object/string item))))
         (window/set-child! w lst))))
    (settle!)
    (check "notified: the factory made a row per item" (= 2 @made) @made)
    (let [lst (window/child w)
          row (list-box/get-row-at-index lst 1)]
      (check "notified: its widgets are in the rows" (= "two" (label/label (list-box-row/child row))))
      (list-store/append! store (string-object/new "three"))
      (check "notified: still registered after collections, called for new items" (= 3 @made) @made)
      (check "notified: one registry entry while bound" (= (inc baseline) (callback/callback-count))))
    (window/set-child! w nil)
    (settle!)
    (check "notified: a list box whose factory captured it is freed with it" (not (alive? @slot)))
    (check "notified: and its registry entry is gone (destroy notify)" (= baseline (callback/callback-count))
           [baseline (callback/callback-count)])))

(defn cancelled! [baseline]
  ;; g_cancellable_connect: GIR says GObject.Callback; Tapi gives it the
  ;; real signature, void (*)(GCancellable*, gpointer)
  (let [c    (cancellable/new)
        seen (atom [])
        id   (cancellable/connect c (fn [x] (swap! seen conj x)))]
    (check "cancelled: connect answers a handler id" (pos? id) id)
    (check "cancelled: registered while connected" (= (inc baseline) (callback/callback-count)))
    (check "cancelled: not called before cancel" (empty? @seen))
    (cancellable/cancel! c)
    (check "cancelled: called once, with the cancellable"
           (and (= 1 (count @seen)) (= (obj/ptr c) (obj/ptr (first @seen)))) @seen)
    (cancellable/disconnect! c id)
    (check "cancelled: unregistered by disconnect" (= baseline (callback/callback-count))
           [baseline (callback/callback-count)]))
  ;; on a cancellable already cancelled, C calls it at once and answers 0
  (let [c    (doto (cancellable/new) (cancellable/cancel!))
        seen (atom 0)
        id   (cancellable/connect c (fn [_] (swap! seen inc)))]
    (check "cancelled: already cancelled -> called at once, id 0" (and (= 1 @seen) (zero? id)) [@seen id])
    (check "cancelled: and unregistered at once" (= baseline (callback/callback-count))
           [baseline (callback/callback-count)])))

(defn several! [baseline]
  ;; g_vfs_register_uri_scheme: two callbacks, each with its own user_data
  ;; and destroy notify
  (let [v      (vfs/default)
        seen   (atom [])
        lookup (fn [tag] (fn [_ s] (swap! seen conj [tag s]) (file/new-for-path "/tmp")))]
    (check "several: both registered"
           (and (vfs/register-uri-scheme v "tapi" (lookup :uri) (lookup :parse))
                (= (+ baseline 2) (callback/callback-count)))
           [baseline (callback/callback-count)])
    (let [a (file/new-for-uri "tapi://a")
          b (file/parse-name "tapi://b")]
      (check "several: each C call reaches its own function"
             (= [[:uri "tapi://a"] [:parse "tapi://b"]] @seen) @seen)
      (check "several: the files they answer arrive"
             (= ["/tmp" "/tmp"] [(file/path a) (file/path b)]) [(file/path a) (file/path b)]))
    (vfs/unregister-uri-scheme v "tapi")
    (check "several: both unregistered by their destroy notifies"
           (= baseline (callback/callback-count)) [baseline (callback/callback-count)])
    ;; nil for one of them: only the other is registered
    (vfs/register-uri-scheme v "tapi" (lookup :uri) nil)
    (check "several: nil for one, one registered" (= (inc baseline) (callback/callback-count))
           [baseline (callback/callback-count)])
    (vfs/unregister-uri-scheme v "tapi")
    (check "several: and unregistered" (= baseline (callback/callback-count))
           [baseline (callback/callback-count)])))

(defn nil-callback! [baseline]
  (let [lst (list-box/new)]
    (list-box/bind-model! lst (strings-store "x") (fn [item] (label/new "x")))
    (list-box/bind-model! lst nil nil)
    (check "nil: binding nil drops the previous factory" (= baseline (callback/callback-count))
           [baseline (callback/callback-count)])))

(defn ticks! [w then]
  ;; gtk_widget_add_tick_callback: return false to stop, which runs the
  ;; destroy notify
  (let [baseline (callback/callback-count)
        n        (atom 0)]
    (widget/add-tick-callback w (fn [widget clock]
                                  (swap! n inc)
                                  (if (< @n 3)
                                    true
                                    (do (check "tick: the widget and frame clock arrive as handles"
                                               (and (obj/object? widget) (obj/object? clock)))
                                        (check "tick: called each frame until it returns false" (= 3 @n))
                                        ;; after this frame GTK removes it
                                        (then baseline)
                                        false))))))

;; GLib's free functions (glib.functions.main): the callback is held until
;; GLib's destroy notify, owned by no handle

(defn timeouts! [app]
  (let [baseline (callback/callback-count)
        n        (atom 0)
        idled    (atom false)
        removed  (main/timeout-add 60000 (fn [] (check "timeout: a removed timeout never runs" false) false)
                                   {:priority 0})
        bad-opt  (try (main/timeout-add 10 (fn [] false) {:prio 1}) nil
                      (catch Exception e (ex-data e)))]
    (check "timeout: an unknown option is refused before C sees it"
           (and (= :tapi/bad-argument (:type bad-opt)) (= {:prio 1} (:value bad-opt))) bad-opt)
    (check "timeout: registered while pending" (= (+ 1 baseline) (callback/callback-count)))
    (check "timeout: source-remove removes it" (true? (main/source-remove removed)))
    (check "timeout: and its destroy notify unregisters it" (= baseline (callback/callback-count)))
    (main/idle-add (fn [] (reset! idled true) false))
    (main/timeout-add 10
                           (fn []
                             (swap! n inc)
                             (if (< @n 3)
                               true
                               (do (check "timeout: called until it returns false" (= 3 @n))
                                   (check "idle: ran before" @idled)
                                   ;; GLib drops it after this call; check later. The
                                   ;; baseline counts the async callback that called
                                   ;; timeouts!, gone by then; this idle replaces it.
                                   (main/idle-add (fn []
                                                           (check "timeout and idle: unregistered once they stop"
                                                                  (= baseline (callback/callback-count))
                                                                  [baseline (callback/callback-count)])
                                                           (gio-app/quit! app)
                                                           false))
                                   false))))))

(defn async! [app]
  ;; g_file_query_info_async: called once, later, from the main loop
  (let [baseline (callback/callback-count)
        f        (file/new-for-path "/")]
    (file/query-info-async! f "standard::name" #{}
                            (fn [source result]
                              (let [info (file/query-info-finish source result)]
                                (check "async: the source object and result arrive; finish works"
                                       (= "/" (file-info/name info)) (file-info/name info)))
                              ;; after the callback returns it is unregistered
                              (timeouts! app)))
    (check "async: registered until it runs" (= (inc baseline) (callback/callback-count)))))

(defn- lent-and-kept!
  "Callbacks C lends arrays to, and whose results C keeps or takes."
  [baseline]
  (let [seen (atom [])
        pts  (fn [ps] (mapv #(mapv (boxed/fields %) [:x :y]) ps))]
    ;; graphene_point_t structs stored in an array, copied into handles
    (path/foreach (path/parse "M 0 0 L 10 0 L 10 10 Z") #{}
                  (fn [op points _weight] (swap! seen conj [op (pts points)]) true))
    (check "an array of structs: a path's points, one handle each"
           (= [[:move [[0.0 0.0]]] [:line [[0.0 0.0] [10.0 0.0]]]
               [:line [[10.0 0.0] [10.0 10.0]]] [:close [[10.0 10.0] [0.0 0.0]]]]
              @seen)
           @seen))
  ;; an array of GValues: the emission's instance and arguments
  (let [b    (button/new-with-label "hooked")
        seen (atom [])
        id   (gsignal/signal-lookup "clicked" (button/gtype))
        hook (gsignal/signal-add-emission-hook id 0 (fn [_ihint values] (swap! seen conj values) true))]
    (signal/emit! b :clicked)
    (gsignal/signal-remove-emission-hook! id hook)
    (signal/emit! b :clicked)
    (check "an array of GValues: an emission hook gets the instance as its handle"
           (= [[b]] @seen) @seen))
  ;; a string result C neither frees nor copies
  (let [ctx (g-option-context-new "FILES")]
    (option-context/set-summary! ctx "Opens files.")
    (option-context/set-translate-func! ctx #(str "[" (str/upper-case %) "]"))
    (let [help (option-context/get-help ctx true nil)]
      (check "a string result C keeps: --help in the translate function's words"
             (str/includes? help "[OPENS FILES.]") help))
    (option-context/free! ctx))
  ;; a fundamental-type instance C takes: a reference of its own
  (let [node   (color-node/new {:red 1.0 :green 0.0 :blue 0.0 :alpha 1.0}
                               {:origin {:x 0 :y 0} :size {:width 10 :height 10}})
        replay (render-replay/new)
        seen   (atom 0)]
    (render-replay/set-node-filter! replay (fn [_replay n] (swap! seen inc) n))
    (check "a fundamental result: the node filter's node, referenced for C"
           (= node (render-replay/filter-node replay node)) node)
    (render-replay/set-node-filter! replay (fn [_ _] nil))
    (check "a fundamental result: nil drops the node"
           (nil? (render-replay/filter-node replay node)))
    (check "the node filter ran" (= 1 @seen) @seen))
  ;; structs without a GType: the log writer's fields. Set once per process;
  ;; it hands the rest back to GLib. A field's value is a gconstpointer,
  ;; which handles do not read: here a string (its length is -1), read at
  ;; its offset
  (let [seen  (atom nil)
        value (fn [f] (ffi/ptr->string (ffi/read (boxed/ptr f) :pointer 8)))]
    (messages/log-set-writer-func!
     (fn [level fields]
       (let [fs (into {} (map (juxt (comp :key boxed/fields) value)) fields)]
         (if (= "tapi-test" (fs "GLIB_DOMAIN"))
           (do (reset! seen [level (fs "MESSAGE")]) :handled)
           :unhandled))))
    (messages/log-variant! "tapi-test" #{:level-message}
                           (variant/new "a{sv}" {"MESSAGE" (variant/new "s" "hello")}))
    (check "an array of structs without a GType: the log writer's fields"
           (= [#{:level-message} "hello"] @seen) @seen))
  (check "lent and kept: callbacks of :call scope unregistered"
         (<= (callback/callback-count) (+ baseline 3)) [baseline (callback/callback-count)]))

(defn -main [& _]
  (let [status (atom nil)
        after  (atom nil)]
    ((fn []
       (let [app (gtk-app/new "org.cljgi.Callbacks" #{:non-unique})]
         (gio-app/connect-activate!
          app
          (fn [a]
            (settle!)
            (let [baseline (callback/callback-count)
                  w        (doto (window/new) (window/set-application! a) (window/present!))]
              ;; a GList borrowed from GTK (transfer=none)
              (check "the application's windows, as a vector of the handles we hold"
                     (= [w] (gtk-app/windows a)) (gtk-app/windows a))
              (call-scope! baseline)
              (errors! baseline)
              (notified! w baseline)
              (cancelled! baseline)
              (several! baseline)
              (nil-callback! baseline)
              (lent-and-kept! (callback/callback-count))
              (ticks! w (fn [base]
                          ;; the tick callback is removed after this frame;
                          ;; check from an async callback, a later iteration
                          (async! a)
                          (reset! after base))))))
         (reset! status (gio-app/run app ["gtk-callbacks"])))))
    (settle!)
    (check "the application ran and exited with 0" (= 0 @status) @status)
    (check "after the run: tick and async callbacks are unregistered"
           (= @after (callback/callback-count)) [@after (callback/callback-count)])
    (let [n (count @results) bad (count (remove true? @results))]
      (println (format "\n%d checks, %d failed" n bad))
      (System/exit (if (zero? bad) 0 1)))))
