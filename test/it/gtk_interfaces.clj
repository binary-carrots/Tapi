(ns it.gtk-interfaces
  "Interfaces implemented by classes defined in Clojure (:implements in
  tapi.class/defclass), with real GTK. Needs a display:

      xvfb-run -a jolt -A:dev run -m it.gtk-interfaces"
  (:require [clojure.string :as str]
            [jolt.ffi :as ffi]
            [tapi.callback :as callback]
            [tapi.class :as class]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.property :as prop]
            [tapi.signal :as signal]
            [gio.list-model :as list-model]
            [gobject.object :as gobject]
            [gtk.box :as box]
            [gtk.editable :as editable]
            [gtk.label :as label]
            [gtk.list-item :as list-item]
            [gtk.list-view :as list-view]
            [gtk.orientable :as orientable]
            [gtk.signal-list-item-factory :as factory]
            [gtk.single-selection :as single-selection]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn main-iteration "g_main_context_iteration" [:pointer :int] :int)
(ffi/defcfn g-weak "g_object_add_weak_pointer" [:pointer :pointer] :void)
(ffi/defcfn type-is-a "g_type_is_a" [:size_t :size_t] :int)

(def results (atom []))
(defn check [label ok? & [detail]]
  (swap! results conj (boolean ok?))
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(defn track [p]
  (let [s (ffi/alloc :pointer)] (ffi/write s :pointer p) (g-weak p s) s))
(defn alive? [s] (not (ffi/null? (ffi/read s :pointer))))
(defn settle! [] (loop [i 0] (when (and (< i 20) (pos? (own/collect!))) (recur (inc i)))))
(defn spin! [pred]
  (loop [n 0]
    (when (and (< n 400) (not (pred))) (main-iteration 0 0) (Thread/sleep 5) (recur (inc n))))
  (pred))
(defn thrown [f]
  (try (f) nil (catch Exception e {:message (ex-message e) :data (ex-data e)})))

(def errors (atom []))
(reset! callback/on-error (fn [what e] (swap! errors conj [what (ex-message e)])))

(gtk-init)
(own/claim-main-thread!)

;; ---------------------------------------------------------------------------
;; Classes

(class/defclass Note {:type-name "IfNote" :properties {:text :string}})

(defn notes [self] (:notes @(class/state self)))

(defn list-model-init [iface]
  (doto iface
    (list-model/override-get-item-type! (fn [_] (class/gtype Note)))
    (list-model/override-get-n-items! (fn [self] (count (notes self))))
    (list-model/override-get-item! (fn [self i] (get (notes self) i)))))

;; a model of Notes kept in a vector, and a GtkOrientable as well, which has
;; nothing to set: it only adds the orientation property
(class/defclass Notes
  {:type-name  "IfNotes"
   :implements {(list-model/gtype)  list-model-init
                (orientable/gtype)  nil}})

(defn add! [model & texts]
  (let [at (count (notes model))]
    (swap! (class/state model) update :notes (fnil into []) (map #(class/new Note {:text %}) texts))
    (list-model/items-changed! model at 0 (count texts))))

(class/defclass MoreNotes {:type-name "IfMoreNotes" :parent Notes})

;; ---------------------------------------------------------------------------
;; Called from C

(let [m (class/new Notes)]
  (add! m "one" "two" "three")
  (check "an instance is a GListModel" (not (zero? (type-is-a (obj/instance-gtype (obj/ptr m)) (list-model/gtype)))))
  (check "C calls its functions: n-items, item-type"
         (and (= 3 (list-model/n-items m)) (= (class/gtype Note) (list-model/item-type m))))
  (let [n (list-model/get-item m 1)]
    (check "get-item answers the item's own handle"
           (and (identical? n (get (notes m) 1)) (= "two" (prop/get n :text)))))
  (check "past the end, nil" (nil? (list-model/get-item m 7)))
  (check "and an orientable: its property is there"
         (and (= :horizontal (prop/get m :orientation))
              (do (orientable/set-orientation! m :vertical) (= :vertical (orientable/orientation m)))))
  (check "the interface's property is a key of the state, like the class's own"
         (= :vertical (:orientation @(class/state m))))
  (let [notified (atom [])]
    (gobject/connect-notify! m "orientation" (fn [_ k] (swap! notified conj k)))
    (swap! (class/state m) assoc :orientation :horizontal)
    (prop/set! m :orientation :vertical)
    (check "a swap! notifies, and so does GTK setting it, once each"
           (= [:orientation :orientation] @notified) @notified))
  (check "a value of another type is refused at the swap!"
         (some-> (:message (thrown #(swap! (class/state m) assoc :orientation :diagonal)))
                 (= "Cannot set IfNotes:orientation: expected one of (:horizontal :vertical), got :diagonal")))
  (let [seen (atom nil)]
    (list-model/connect-items-changed! m (fn [_ pos removed added] (reset! seen [pos removed added])))
    (add! m "four")
    (check "items-changed! tells whoever listens" (= [3 0 1] @seen) @seen)))

(let [m (class/new MoreNotes)]
  (add! m "x")
  (check "a subclass has the interface and its functions"
         (and (= 1 (list-model/n-items m)) (= "x" (prop/get (list-model/get-item m 0) :text)))))

;; ---------------------------------------------------------------------------
;; Shown in a list view

(let [m      (class/new Notes)
      bound  (atom [])
      kept   (atom [])
      items  (doto (factory/new)
               (factory/connect-setup!
                (fn [_ li]
                  (let [l (label/new "")]
                    (list-item/set-child! li l)
                    ;; GTK puts the label in its row after setup, while the
                    ;; row is still floating (it is parented later), and the
                    ;; label's handle is rerooted in the row's then. That
                    ;; handle must not hold the row's only reference, or a
                    ;; collection now would free the row under GTK.
                    (signal/connect! l "notify::parent"
                                     (fn [_ _]
                                       ;; only the pointer: no local keeps the row's handle
                                       (when-let [row-p (some-> (widget/parent l) obj/ptr)]
                                         (own/collect!)
                                         (swap! kept conj (some? (own/live row-p)))))))))
               (factory/connect-bind! (fn [_ li]
                                        (let [t (prop/get (list-item/item li) :text)]
                                          (swap! bound conj t)
                                          (label/set-label! (list-item/child li) t)))))
      view   (list-view/new (single-selection/new m) items)
      w      (doto (window/new) (window/set-default-size! 200 300) (window/set-child! view))
      slots  (atom nil)]
  (add! m "alpha" "beta")
  (window/present! w)
  (check "a list view shows the model's items" (spin! #(= #{"alpha" "beta"} (set @bound))) @bound)
  (check "a row still floating when GTK places its child keeps its handle through a collection"
         (and (seq @kept) (every? true? @kept)) @kept)
  (add! m "gamma")
  (check "and the ones items-changed! announces" (spin! #(some #{"gamma"} @bound)) @bound)
  (reset! slots (mapv (comp track obj/ptr) (cons m (notes m))))
  (window/destroy! w)
  (spin! (constantly false))
  (def freed-slots @slots))

(settle!)
(check "the model and its items are freed with the view" (not-any? alive? freed-slots)
       (mapv alive? freed-slots))

;; ---------------------------------------------------------------------------
;; Mistakes

(check "an :implements that is not an interface is refused at once"
       (some-> (:message (thrown #(class/register! "IfNotIface" {:implements {(box/gtype) nil}})))
               (str/includes? "GtkBox, which is not an interface")))
(check "nor one whose prerequisite the class is not"
       (= "defclass IfEditable: GtkEditable can only be implemented by a GtkWidget; :parent GObject is not one"
          (:message (thrown #(class/register! "IfEditable" {:implements {(editable/gtype) nil}})))))
(check "nor a map that is not one of interface -> function"
       (= :tapi/bad-class (:type (:data (thrown #(class/register! "IfShape" {:implements [(list-model/gtype)]}))))))

(check "an interface's property declared in :properties too is refused at once"
       (= "defclass IfTwice: property :orientation is GtkOrientable's, which the class has through :implements; leave it out of :properties"
          (:message (thrown #(class/register! "IfTwice" {:properties {:orientation :int}
                                                        :implements {(orientable/gtype) nil}})))))

(class/defclass Upright
  {:type-name "IfUpright" :parent (box/gtype) :implements {(orientable/gtype) nil}})
(check "a parent that has the property already keeps it"
       (= :vertical (orientable/orientation (doto (class/new Upright) (orientable/set-orientation! :vertical)))))

(class/defclass Half
  {:type-name  "IfHalf"
   :implements {(list-model/gtype)
                (fn [iface] (list-model/override-get-n-items! iface (fn [_] 0)))}})
(check "a list model without all its functions cannot be made, saying which"
       (some-> (:message (thrown #(class/new Half)))
               (str/includes? "a GListModel must have get_item_type, get_n_items, get_item; this one has no get_item_type, get_item"))
       (thrown #(class/new Half)))

(class/defclass Throws
  {:type-name "IfThrows" :implements {(orientable/gtype) (fn [_] (throw (ex-info "no good" {})))}})
(check "an init function that throws makes every new throw"
       (some-> (:message (thrown #(class/new Throws))) (str/includes? "no good")))

(class/defclass WrongStruct
  {:type-name  "IfWrongStruct"
   :class-init (fn [klass] (list-model/override-get-n-items! klass (fn [_] 0)))})
(check "an interface's override given a class structure says what it wants"
       (some-> (:message (thrown #(class/new WrongStruct)))
               (str/includes? "expected the GListModel structure :implements gives its function")))

(check "errors went to on-error, as class_init's do"
       (= 3 (count @errors)) @errors)

(let [n (count @results) bad (count (remove true? @results))]
  (println (format "\n%d checks, %d failed" n bad))
  (System/exit (if (zero? bad) 0 1)))
