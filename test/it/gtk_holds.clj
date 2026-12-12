(ns it.gtk-holds
  "Objects a widget holds in C (tapi.holds), with handlers that capture the
  widget, against real GTK. Needs a display:

      xvfb-run -a jolt -A:dev run -m it.gtk-holds

  Each scenario builds the cycle in its own frame (widget -> held object
  in C -> handler -> widget), checks that the held object's handler still
  runs while the widget lives, though no handle to the held object is
  kept, then removes the widget and checks that both are finalized.
  Without tapi.holds every one of them leaks: the held object's handle
  is a global root while C holds it, and its handler keeps the widget.

  Runs inside an Adw.Application, for the toast."
  (:require [jolt.ffi :as ffi]
            [tapi.action :as action]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.property :as prop]
            [adw.application :as adw-app]
            [adw.toast :as toast]
            [adw.toast-overlay :as toast-overlay]
            [gio.application :as gio-app]
            [gio.list-store :as list-store]
            [gio.simple-action-group :as simple-action-group]
            [gobject.object :as gobject]
            [gtk.box :as box]
            [gtk.gesture-click :as gesture-click]
            [gtk.list-view :as list-view]
            [gtk.no-selection :as no-selection]
            [gtk.signal-list-item-factory :as factory]
            [gtk.string-object :as string-object]
            [gtk.text-buffer :as text-buffer]
            [gtk.text-view :as text-view]
            [gtk.widget :as widget]))

(ffi/defcfn g-weak "g_object_add_weak_pointer" [:pointer :pointer] :void)

(def results (atom []))
(defn check [label ok? & [detail]]
  (swap! results conj (boolean ok?))
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(defn track [p]
  (let [s (ffi/alloc :pointer)] (ffi/write s :pointer p) (g-weak p s) s))
(defn alive? [s] (not (ffi/null? (ffi/read s :pointer))))
(defn settle! [] (dotimes [_ 4] (own/collect!)))
(defn clear! [b]
  (when-let [c (widget/first-child b)]
    (box/remove! b c)
    (recur b)))

(defn- controllers! [outer]
  (let [fired (atom 0) slots (atom []) ctrls (atom [])]
    ((fn []
       (dotimes [_ 50]
         (let [row  (box/new :vertical 0)
               ctrl (gesture-click/new)]
           (gobject/connect-notify! ctrl :button (fn [& _] (swap! fired inc) (obj/ptr row)))
           (widget/add-controller! row ctrl)
           (box/append! outer row)
           (swap! slots conj [(track (obj/ptr row)) (track (obj/ptr ctrl))])
           (swap! ctrls conj (obj/ptr ctrl))))))
    (settle!)
    (check "rows keep their click gestures, though no handle to a gesture is kept"
           (every? (fn [[_ c]] (alive? c)) @slots))
    (doseq [c @ctrls] (prop/set! c :button 3))
    (check "and each gesture's handler, which captures its row, still runs"
           (= 50 @fired) @fired)
    (clear! outer)
    (settle!)
    (check "once removed, every row is freed with its gesture"
           (not-any? (fn [[r c]] (or (alive? r) (alive? c))) @slots)
           (count (filter (fn [[r _]] (alive? r)) @slots)))))

(defn- list-factory! [outer]
  (let [slots (atom {})]
    ((fn []
       (let [store (list-store/new (string-object/gtype))
             f     (factory/new)
             view  (atom nil)]
         (list-store/append! store (string-object/new "one"))
         ;; the factory's handler captures the view, through the atom
         (factory/connect-setup! f (fn [& _] (obj/ptr @view)))
         (reset! view (list-view/new (no-selection/new store) f))
         (box/append! outer @view)
         (reset! slots {:view (track (obj/ptr @view)) :factory (track (obj/ptr f))}))))
    (settle!)
    (check "a list view keeps the factory it was made with"
           (alive? (:factory @slots)))
    (clear! outer)
    (settle!)
    (check "once removed, the view is freed with its factory, whose handler captured it"
           (not (or (alive? (:view @slots)) (alive? (:factory @slots))))
           [(alive? (:view @slots)) (alive? (:factory @slots))])))

(defn- shared-group! [outer]
  (let [fired (atom 0) slots (atom {}) w2-ptr (atom nil)]
    ((fn []
       (let [w1    (box/new :vertical 0)
             w2    (box/new :vertical 0)
             group (action/install! (simple-action-group/new)
                     {:ping #(do (swap! fired inc) (obj/ptr w2))})]
         ;; w2 first: a group remembering only its last holder (w1) would
         ;; be lost once w1 goes
         (widget/insert-action-group! w2 "g" group)
         (widget/insert-action-group! w1 "g" group)
         (box/append! outer w1)
         (box/append! outer w2)
         (reset! w2-ptr (obj/ptr w2))
         (reset! slots {:w1 (track (obj/ptr w1)) :w2 (track (obj/ptr w2))
                        :group (track (obj/ptr group))}))))
    (box/remove! outer (widget/first-child outer))
    (settle!)
    (check "a group inserted into two widgets: one removed is freed"
           (not (alive? (:w1 @slots))))
    (widget/activate-action @w2-ptr "g.ping" nil)
    (check "and the other still runs the group's action, whose handler captures it"
           (= 1 @fired) @fired)
    (clear! outer)
    (settle!)
    (check "once the other is removed too, it is freed with the group"
           (not (or (alive? (:w2 @slots)) (alive? (:group @slots))))
           [(alive? (:w2 @slots)) (alive? (:group @slots))])))

(defn- text-buffer! [outer]
  (let [fired (atom 0) slots (atom {}) buf-ptr (atom nil)]
    ((fn []
       (let [view (text-view/new)
             buf  (text-buffer/new nil)]
         (text-buffer/connect-changed! buf (fn [& _] (swap! fired inc) (obj/ptr view)))
         (text-view/set-buffer! view buf)
         (box/append! outer view)
         (reset! buf-ptr (obj/ptr buf))
         (reset! slots {:view (track (obj/ptr view)) :buffer (track (obj/ptr buf))}))))
    (settle!)
    (prop/set! @buf-ptr :text "hello")
    (check "a text view's buffer keeps its changed handler, which captures the view"
           (= 1 @fired) @fired)
    (clear! outer)
    (settle!)
    (check "once removed, the view is freed with its buffer"
           (not (or (alive? (:view @slots)) (alive? (:buffer @slots))))
           [(alive? (:view @slots)) (alive? (:buffer @slots))])))

(defn- toasts! [outer]
  (let [slots (atom {})]
    ((fn []
       (let [overlay (toast-overlay/new)
             t       (toast/new "hello")]
         (toast/connect-dismissed! t (fn [& _] (obj/ptr overlay)))
         (toast-overlay/add-toast! overlay t)
         (box/append! outer overlay)
         (reset! slots {:overlay (track (obj/ptr overlay)) :toast (track (obj/ptr t))}))))
    (settle!)
    (check "an overlay keeps its toast" (alive? (:toast @slots)))
    (clear! outer)
    (settle!)
    (check "once removed, the overlay is freed with its toast, whose handler captured it"
           (not (or (alive? (:overlay @slots)) (alive? (:toast @slots))))
           [(alive? (:overlay @slots)) (alive? (:toast @slots))])))

(defn- refusals! []
  (let [view (list-view/new nil nil)]
    (check "a nil factory holds nothing, and is no error"
           (identical? view (list-view/set-factory! view nil)))))

(defn -main [& _]
  (let [status (atom nil)
        app    (adw-app/new "org.cljgi.Holds" #{:non-unique})]
    (gio-app/connect-activate!
     app
     (fn [a]
       (let [outer (box/new :vertical 0)]
         (controllers! outer)
         (list-factory! outer)
         (shared-group! outer)
         (text-buffer! outer)
         (toasts! outer)
         (refusals!))
       (gio-app/quit! a)))
    (reset! status (gio-app/run app ["gtk-holds"]))
    (check "the application ran and exited with 0" (= 0 @status) @status)
    (let [n (count @results) bad (count (remove true? @results))]
      (println (format "\n%d checks, %d failed" n bad))
      (System/exit (if (zero? bad) 0 1)))))
