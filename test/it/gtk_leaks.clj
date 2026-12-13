(ns it.gtk-leaks
  "Object lifetime with real GTK widgets. Needs a display:

      xvfb-run -a jolt -A:dev run -m it.gtk-leaks

  Each scenario runs in its own frame, so every handle is unreachable
  afterwards, then forces a collection and checks with a weak pointer whether
  the widget was really finalized.

  The scenarios run twice: after a bare gtk_init, and again inside a running
  Gtk.Application (from its `activate` handler, so collections happen inside
  a C callback with the main loop running). Then a window the application
  holds, and an Adw toast handed to a ToastOverlay."
  (:require [jolt.ffi :as ffi]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.signal :as signal]
            [adw.application :as adw-app]
            [adw.toast :as toast]
            [adw.toast-overlay :as toast-overlay]
            [gio.application :as gio-app]
            [gtk.application :as gtk-app]
            [gtk.box :as box]
            [gtk.button :as button]
            [gtk.list-box :as list-box]
            [gtk.list-box-row :as list-box-row]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn gtk-window-destroy "gtk_window_destroy" [:pointer] :void)
(ffi/defcfn g-weak "g_object_add_weak_pointer" [:pointer :pointer] :void)
(ffi/defcfn emit-by-name "g_signal_emit_by_name" [:pointer :string] :void)

(def clicked (signal/sig {:args [] :ret {:ffi :void :marshal :none}}))

(def results (atom []))
(def ^:dynamic *where* nil)   ; a prefix naming the run: nil, or "in app"
(defn check [label ok? & [detail]]
  (swap! results conj ok?)
  (println (if ok? "PASS" "FAIL") (str (when *where* (str "[" *where* "] ")) label)
           (if (and (not ok?) detail) (pr-str detail) "")))

(defn track [p]
  (let [s (ffi/alloc :pointer)] (ffi/write s :pointer p) (g-weak p s) s))
(defn alive? [s] (not (ffi/null? (ffi/read s :pointer))))
;; a freed tree goes one level per collection (a widget's handle is
;; released once its parent is finalized), so collect until nothing goes
(defn settle! [] (loop [i 0] (when (and (< i 20) (pos? (own/collect!))) (recur (inc i)))))
(defn new-button [label] (button/new-with-label label))
(defn new-window [] (window/new))

(defn scenarios!
  "Scenarios 1-5; `baseline` is the handler count they must return to."
  [baseline]
;; 1. an unparented floating widget
(let [slot (atom nil)]
  ((fn [] (reset! slot (track (obj/ptr (new-button "floating"))))))
  (settle!)
  (check "unparented floating button is freed" (not (alive? @slot))))

;; 2. a handler that captures its own widget
(let [slot (atom nil)]
  ((fn []
     (let [b (new-button "self")]
       (reset! slot (track (obj/ptr b)))
       (signal/connect! b "clicked" clicked (fn [self] (obj/ptr b))))))
  (settle!)
  (check "button whose handler captures itself is freed" (not (alive? @slot))))

;; 3. a window keeps its child alive, and the child's handlers keep working
(let [fired (atom 0) wslot (atom nil) bslot (atom nil) w-ptr (atom nil) b-ptr (atom nil)]
  ((fn []
     (let [b (new-button "child") w (new-window)]
       (reset! wslot (track (obj/ptr w))) (reset! bslot (track (obj/ptr b)))
       (reset! w-ptr (obj/ptr w))        (reset! b-ptr (obj/ptr b))
       (signal/connect! b "clicked" clicked (fn [self] (swap! fired inc) (obj/ptr b)))
       (window/set-child! w b))))
  (settle!)
  (check "child stays alive while its window does" (alive? @bslot))
  (emit-by-name @b-ptr "clicked")
  (check "its handler still fires after the Clojure handles are dropped" (= 1 @fired) @fired)
  ;; 3b. drop the window too
  (gtk-window-destroy @w-ptr)
  (settle!)
  (check "destroying the window frees window and child (handler captured only the child)"
         (and (not (alive? @wslot)) (not (alive? @bslot)))
         [(alive? @wslot) (alive? @bslot)]))

;; 4. a child that captures its own handle, removed from a live window
(let [bslot (atom nil) w (new-window)]
  ((fn []
     (let [b (new-button "removed")]
       (reset! bslot (track (obj/ptr b)))
       (signal/connect! b "clicked" clicked (fn [self] (obj/ptr b)))
       (window/set-child! w b)
       (window/set-child! w nil))))
  (settle!)
  (check "child removed from a live window is freed" (not (alive? @bslot)))
  (check "and so are its handlers" (= baseline (signal/handler-count))
         [baseline (signal/handler-count)])
  (gtk-window-destroy (obj/ptr w)))
(settle!)

;; 5. a descendant's handler reaches an ancestor. Capturing the ancestor's
;; handle would make a cycle through C (window -> child -> handler -> window
;; handle) that no binding frees, Tapi included (README, "Cycles through
;; C"); the handler reaches it through its argument instead.
(let [wslot (atom nil) bslot (atom nil)]
  ((fn []
     (let [b (new-button "ancestor") w (new-window)]
       (reset! wslot (track (obj/ptr w))) (reset! bslot (track (obj/ptr b)))
       (signal/connect! b "clicked" clicked (fn [self] (widget/root self)))   ; reaches the window
       (window/set-child! w b)
       (gtk-window-destroy (obj/ptr w)))))
  (settle!)
  (check "a child reaching its window through its argument: both are freed after destroy"
         (and (not (alive? @wslot)) (not (alive? @bslot)))
         [(alive? @wslot) (alive? @bslot)]))

;; 5b. the same two levels down: window > box > button, the button reaches the window
(let [fired (atom 0) slots (atom {}) b-ptr (atom nil) w-ptr (atom nil)]
  ((fn []
     (let [b (new-button "deep") bx (box/new :vertical 0) w (new-window)]
       (reset! slots {:w (track (obj/ptr w)) :bx (track (obj/ptr bx)) :b (track (obj/ptr b))})
       (reset! b-ptr (obj/ptr b)) (reset! w-ptr (obj/ptr w))
       (signal/connect! b "clicked" clicked (fn [self] (swap! fired inc) (widget/root self)))
       (box/append! bx b)
       (window/set-child! w bx))))
  (settle!)
  (emit-by-name @b-ptr "clicked")
  (check "a grandchild's handler keeps working without handles" (= 1 @fired) @fired)
  (gtk-window-destroy @w-ptr)
  (settle!)
  (check "a grandchild reaching its window: all three are freed after destroy"
         (not-any? alive? (vals @slots)) (update-vals @slots alive?)))

;; 5c. a subtree removed from a live window by its own button, which reaches
;; the subtree's root (a list row's delete button) through its argument
(let [w (new-window) outer (box/new :vertical 0) slots (atom {})]
  (window/set-child! w outer)
  ((fn []
     (let [row (box/new :horizontal 0) del (new-button "delete")]
       (reset! slots {:row (track (obj/ptr row)) :del (track (obj/ptr del))})
       (signal/connect! del "clicked" clicked (fn [self] (box/remove! outer (widget/parent self))))
       (box/append! row del)
       (box/append! outer row))))
  (settle!)
  (check "a row stays alive while it is in the window" (alive? (:row @slots)))
  (emit-by-name (ffi/read (:del @slots) :pointer) "clicked")   ; removes the row
  (settle!)
  (check "a removed row whose button reached it is freed, button too"
         (not-any? alive? (vals @slots)) (update-vals @slots alive?))
  (gtk-window-destroy (obj/ptr w)))

;; 5d. reparenting: a child moved to another container keeps its handlers
;; after the first container is dropped
(let [fired (atom 0) w (new-window) b-ptr (atom nil) oslot (atom nil)]
  ((fn []
     (let [b (new-button "moved") old (box/new :vertical 0)]
       (reset! b-ptr (obj/ptr b)) (reset! oslot (track (obj/ptr old)))
       (signal/connect! b "clicked" clicked (fn [self] (swap! fired inc) nil))
       (box/append! old b)
       (box/remove! old b)
       (window/set-child! w b))))
  (settle!)
  (check "the first container is freed" (not (alive? @oslot)))
  (emit-by-name @b-ptr "clicked")
  (check "the moved child's handler still fires" (= 1 @fired) @fired)
  (gtk-window-destroy (obj/ptr w)))
(settle!)

(check "handler registry back to baseline" (= baseline (signal/handler-count))
       [baseline (signal/handler-count)]))

(gtk-init)
(own/claim-main-thread!)   ; gtk_init ran here, and no loop runs yet
(settle!)
(def baseline (signal/handler-count))
(scenarios! baseline)

;; An argument whose handle nothing uses after the call. set-child! passes
;; the box to C as a raw pointer, and the row's reference on it runs the
;; toggle notification, where a collection may run: it must find the box's
;; handle still alive, or the box and the button rooted in it lose their
;; handles while GTK holds them (the stress application's lost click).
;; A full collection runs at every toggle notification here.
(let [n 50 clicks (atom 0) lst (list-box/new)]
  (reset! own/on-toggle (fn [] (own/collect!)))
  (let [dels (try
               (vec (repeatedly n
                                (fn []
                                  (let [del (new-button "Delete") row (list-box-row/new)]
                                    (signal/connect! del "clicked" clicked
                                                     ;; reaches its row through its argument:
                                                     ;; capturing it would leak the row
                                                     (fn [self] (swap! clicks inc) (widget/parent self)))
                                    (list-box-row/set-child! row (doto (box/new :horizontal 6)
                                                                   (box/append! del)))
                                    (list-box/append! lst row)
                                    (obj/ptr del)))))
               (finally (reset! own/on-toggle nil)))]
    (settle!)
    (doseq [p dels] (emit-by-name p "clicked"))
    (check "an argument collected during the C call keeps its handle (each row's Delete fires)"
           (= n @clicks) @clicks)
    (list-box/remove-all! lst)))
(settle!)

;; Again, inside a running Gtk.Application
(let [slots  (atom {})
      status (atom nil)]
  ((fn []
     (let [app (gtk-app/new "org.cljgi.Leaks" #{:non-unique})]
       (reset! slots {:app (track (obj/ptr app))})
       (gio-app/connect-activate!
        app
        (fn [a]
          (binding [*where* "in app"]
            (scenarios! (signal/handler-count))
            ;; 6. a window the application holds: the Clojure handles go,
            ;; the window stays, and its handlers keep working
            (let [fired (atom 0) w-ptr (atom nil)]
              ((fn []
                 (let [b (new-button "held") w (new-window)]
                   (swap! slots assoc :window (track (obj/ptr w)) :button (track (obj/ptr b)))
                   (reset! w-ptr (obj/ptr w))
                   (signal/connect! b "clicked" clicked (fn [self] (swap! fired inc) (obj/ptr b)))
                   (window/set-child! w b)
                   (gtk-app/add-window! a w))))
              (settle!)
              (check "a window the application holds stays alive without handles"
                     (alive? (:window @slots)))
              (emit-by-name (ffi/read (:button @slots) :pointer) "clicked")
              (check "and its child's handler still fires" (= 1 @fired) @fired)
              (gtk-window-destroy @w-ptr)
              (settle!)
              (check "destroying it frees window and child"
                     (and (not (alive? (:window @slots))) (not (alive? (:button @slots))))
                     [(alive? (:window @slots)) (alive? (:button @slots))])))
          (gio-app/quit! a)))
       (reset! status (gio-app/run app ["gtk-leaks"])))))
  (check "the application ran and exited with 0" (= 0 @status) @status)
  (settle!)
  (check "the application itself is freed once its handles are gone"
         (not (alive? (:app @slots))))
  (check "handler registry back to baseline after the application"
         (= baseline (signal/handler-count)) [baseline (signal/handler-count)]))

;; 7. An Adw toast: the overlay keeps it until it is dismissed, then it goes,
;; with a handler that captures the toast's own handle
(let [slots (atom {}) fired (atom 0) status (atom nil)]
  ((fn []
     (let [app (adw-app/new "org.cljgi.LeaksAdw" #{:non-unique})]
       (gio-app/connect-activate!
        app
        (fn [a]
          (binding [*where* "adw"]
            (let [overlay (toast-overlay/new) t-ptr (atom nil)]
              ((fn []
                 (let [t (toast/new "hello")]
                   (swap! slots assoc :toast (track (obj/ptr t)))
                   (reset! t-ptr (obj/ptr t))
                   (toast/set-button-label! t "Undo")
                   (toast/connect-button-clicked! t (fn [self] (swap! fired inc) (toast/title t)))
                   (toast-overlay/add-toast! overlay t))))
              (settle!)
              (check "a toast the overlay holds stays alive without handles" (alive? (:toast @slots)))
              (emit-by-name @t-ptr "button-clicked")
              (check "and its handler still fires" (= 1 @fired) @fired)
              (toast/dismiss! @t-ptr)
              (settle!)
              (check "a dismissed toast is freed, with the handler that captured it"
                     (not (alive? (:toast @slots))))
              ;; the overlay is unparented here (in an app it sits in a
              ;; window): keep it in use, or it is collected, toast and all
              (toast-overlay/set-child! overlay nil)))
          (gio-app/quit! a)))
       (reset! status (gio-app/run app ["gtk-leaks"])))))
  (check "the Adw application ran and exited with 0" (= 0 @status) @status)
  (settle!)
  (check "handler registry back to baseline after the Adw application"
         (= baseline (signal/handler-count)) [baseline (signal/handler-count)]))

(let [n (count @results) bad (count (remove true? @results))]
  (println (format "\n%d checks, %d failed" n bad))
  (System/exit (if (zero? bad) 0 1)))
