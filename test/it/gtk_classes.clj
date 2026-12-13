(ns it.gtk-classes
  "GObject classes defined in Clojure (tapi.class) with real GTK. Needs a
  display:

      xvfb-run -a jolt -A:dev run -m it.gtk-classes"
  (:require [jolt.ffi :as ffi]
            [tapi.class :as class]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.property :as prop]
            [gio.list-model :as list-model]
            [gio.list-store :as list-store]
            [gobject.object :as gobject]
            [gtk.box :as box]
            [gtk.label :as label]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn g-weak "g_object_add_weak_pointer" [:pointer :pointer] :void)
(ffi/defcfn object-new "g_object_new_with_properties" [:size_t :uint :pointer :pointer] :pointer)
(ffi/defcfn value-init "g_value_init" [:pointer :size_t] :pointer)
(ffi/defcfn value-set-string "g_value_set_string" [:pointer :string] :void)
(ffi/defcfn class-gtype "g_type_from_name" [:string] :size_t)

(def results (atom []))
(defn check [label ok? & [detail]]
  (swap! results conj (boolean ok?))
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(defn track [p]
  (let [s (ffi/alloc :pointer)] (ffi/write s :pointer p) (g-weak p s) s))
(defn alive? [s] (not (ffi/null? (ffi/read s :pointer))))
(defn settle! [] (loop [i 0] (when (and (< i 20) (pos? (own/collect!))) (recur (inc i)))))

(class/defclass Todo
  {:properties {:text  :string
                :done  :boolean
                :votes {:type :int :min 0 :max 100}
                :owner {:type :object :of (label/gtype)}}})

(def class-inits (atom []))

(class/defclass Card
  {:parent     (box/gtype)
   :properties {:title :string}
   :class-init (fn [klass]
                 (swap! class-inits conj (ffi/read klass :size_t 0)))})

(class/defclass BigCard
  {:parent     Card
   :properties {:size {:type :int :default 2}}})

(class/defclass Clash
  {:parent     (box/gtype)
   :properties {:spacing :int}})

(class/defclass Broken
  {:parent     (box/gtype)
   :class-init (fn [_] (throw (ex-info "no good" {})))})

;; children of their own, given with set-parent!
(class/defclass Holder {:parent (widget/gtype)})
(class/defclass BigHolder {:parent Holder})

(gtk-init)
(own/claim-main-thread!)

;; ---------------------------------------------------------------------------
;; GTK reads and writes the atom

(let [t     (class/new Todo {:text "Buy milk"})
      shown (label/new "")]
  (gobject/bind-property t :text shown :label #{:sync-create})
  (check "bind-property shows the state (sync-create reads it)" (= "Buy milk" (label/label shown)))
  (swap! (class/state t) assoc :text "Buy bread")
  (check "a swap! reaches a bound label (notify)" (= "Buy bread" (label/label shown)) (label/label shown))
  (prop/set! t :votes 7)
  (check "prop/set! goes into the atom" (= 7 (:votes @(class/state t))))
  (check "objects as properties: the handle comes back"
         (do (swap! (class/state t) assoc :owner shown) (identical? shown (prop/get t :owner))))
  (check "an object of another type is refused"
         (try (swap! (class/state t) assoc :owner t) false
              (catch Exception e (= :tapi/bad-property-value (:type (ex-data e))))))
  (check "the GType answers to its name and is a GObject"
         (= "ItGtkClassesTodo" (obj/type-name t))))

;; ---------------------------------------------------------------------------
;; Lifetime: the store holds it, the state lives; removed, it is freed

(let [store (list-store/new (class/gtype Todo))
      slot  (atom nil)]
  ((fn []
     (let [t (class/new Todo {:text "kept by the store"})]
       (reset! slot (track (obj/ptr t)))
       ;; the state refers back to its own object, and to the store
       (swap! (class/state t) assoc :self t :store store)
       (list-store/append! store t))))
  (settle!)
  (check "held only by the store, the object lives" (alive? @slot))
  (let [t (list-model/get-item store 0)]
    (check "and its state survived the collections"
           (= "kept by the store" (:text @(class/state t))) @(class/state t)))
  (list-store/remove! store 0)
  (settle!)
  (check "removed from the store, an object whose state refers back to it is freed"
         (not (alive? @slot))))

;; ---------------------------------------------------------------------------
;; An instance made by C, a property set at construction: set_property runs
;; before any handle exists

(let [names (ffi/alloc :pointer)
      v     (ffi/alloc 24)]
  (ffi/write names :pointer (ffi/string->ptr "text"))
  (value-init v 64)   ; G_TYPE_STRING
  (value-set-string v "from C")
  (let [p (object-new (class/gtype Todo) 1 names v)
        t (own/adopt p)]
    (check "made by C, the construction value is in the state"
           (= "from C" (:text @(class/state t))) @(class/state t))
    (check "and the other keys have their defaults"
           (= [false 0] [(:done @(class/state t)) (:votes @(class/state t))]))))


;; ---------------------------------------------------------------------------
;; Widget subclasses: a parent other than GObject

(let [c (class/new Card {:title "Hello" :spacing 6})]
  (check "a subclass of GtkBox is a GtkBox, named as defclass says"
         (and (= "ItGtkClassesCard" (obj/type-name c)) (class/instance? Card c))
         (obj/type-name c))
  (check "new: own properties go into the state, the parent's to GTK"
         (and (= "Hello" (:title @(class/state c))) (= 6 (box/spacing c)))
         [@(class/state c) (box/spacing c)])
  (check "the parent's functions take it"
         (let [l (label/new "in a card")]
           (box/append! c l)
           (identical? c (widget/parent l))))
  (check ":class-init ran once, with the class structure"
         (= [(class/gtype Card)] @class-inits) @class-inits)
  (class/new Card)
  (check "and not again for a second instance" (= 1 (count @class-inits))))

(let [b (class/new BigCard {:title "Big" :size 5 :homogeneous true})]
  (check "a class made here as :parent: both classes' properties are in the state"
         (= {:title "Big" :size 5} @(class/state b)) @(class/state b))
  (check "GTK reads both through the properties, and the grandparent's"
         (= ["Big" 5 true] [(prop/get b :title) (prop/get b :size) (box/homogeneous? b)]))
  (check "the parent's class_init did not run again for the subclass"
         (= 1 (count @class-inits)) @class-inits))

(check "a property the parent has already is refused, when the class is made"
       (try (class/new Clash) false
            (catch Exception e
              (boolean (re-find #"property :spacing is a property of GtkBox already"
                                (ex-message e))))))
(check "a :class-init that throws makes every new throw"
       (every? (fn [_]
                 (try (class/new Broken) false
                      (catch Exception e
                        (= "ItGtkClassesBroken could not be initialized: no good" (ex-message e)))))
               (range 2)))
(check "a widget GTK declares final is refused (GtkLabel: no public class structure)"
       (try (class/register! "ItGtkClassesFancyLabel" {:parent (label/gtype)}) false
            (catch Exception e (boolean (re-find #"GtkLabel is a final type" (ex-message e))))))
(check "a parent that is not a GObject is refused"
       (try (class/register! "ItGtkClassesBad" {:parent (class-gtype "gint")}) false
            (catch Exception e (boolean (re-find #"gint is not a GObject type" (ex-message e))))))

(let [outer (box/new :vertical 0)
      slot  (atom nil)]
  ((fn []
     (let [c (class/new Card {:title "kept by its parent widget"})]
       (reset! slot (track (obj/ptr c)))
       (swap! (class/state c) assoc :self c :outer outer)
       (box/append! outer c))))
  (settle!)
  (check "held only by its parent widget, the subclass lives" (alive? @slot))
  (check "and its state survived"
         (= "kept by its parent widget" (:title @(class/state (widget/first-child outer)))))
  (box/remove! outer (widget/first-child outer))
  (settle!)
  (check "removed, a widget whose state refers back to it is freed" (not (alive? @slot))))

;; ---------------------------------------------------------------------------
;; Children given with set-parent!: unparented when the widget is disposed.
;; (GTK warns "still has children left" at finalize otherwise, and the
;; children are never freed.)

(doseq [[label cls] [["a GtkWidget subclass" Holder]
                     ["a subclass of it" BigHolder]
                     ["a GtkBox subclass" Card]]]
  (let [kept  (label/new "held by the program")
        slots (atom nil)]
    ((fn []
       (let [h     (class/new cls)
             inner (class/new Holder)
             leaf  (label/new "a grandchild")]
         (widget/set-parent! leaf inner)
         (widget/set-parent! inner h)
         (widget/set-parent! kept h)
         (reset! slots (mapv (comp track obj/ptr) [h inner leaf])))))
    ;; the program's handle on a child does not hold the parent
    (settle!)
    (check (str label ": freed with its children, and theirs")
           (= [false false false] (mapv alive? @slots)) (mapv alive? @slots))
    (check (str label ": a child the program holds lives on, with no parent")
           (and (nil? (widget/parent kept)) (= "held by the program" (label/label kept))))))

(let [slots (atom nil)]
  ((fn []
     (let [w (window/new)
           h (class/new Holder)
           l (label/new "shown")]
       (widget/set-parent! l h)
       (window/set-child! w h)
       (window/present! w)
       (reset! slots (mapv (comp track obj/ptr) [w h l]))
       (window/destroy! w))))
  (settle!)
  (check "in a window that is destroyed: window, widget and child are freed"
         (= [false false false] (mapv alive? @slots)) (mapv alive? @slots)))

(let [n (count @results) bad (count (remove true? @results))]
  (println (format "\n%d checks, %d failed" n bad))
  (System/exit (if (zero? bad) 0 1)))
