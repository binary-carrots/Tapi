(ns it.gtk-vfuncs
  "Virtual functions overridden from Clojure (tapi.vfunc) with real GTK.
  Needs a display:

      xvfb-run -a jolt -A:dev run -m it.gtk-vfuncs"
  (:require [jolt.ffi :as ffi]
            [tapi.callback :as callback]
            [tapi.class :as class]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [gtk.box :as box]
            [gtk.label :as label]
            [gtk.layout-manager :as layout-manager]
            [gtk.snapshot :as snapshot]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn iteration "g_main_context_iteration" [:pointer :int] :int)
(ffi/defcfn g-weak "g_object_add_weak_pointer" [:pointer :pointer] :void)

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
    (when (and (< n 400) (not (pred))) (iteration 0 0) (Thread/sleep 5) (recur (inc n))))
  (pred))

(def calls (atom []))
(defn called [& xs] (swap! calls conj (vec xs)))
(defn calls-of [k] (filterv #(= k (first %)) @calls))
(def errors (atom []))
(reset! callback/on-error (fn [what e] (swap! errors conj [what (ex-message e)])))

(declare Gauge BigGauge)

(class/defclass Gauge
  {:parent     (widget/gtype)
   :properties {:size {:type :int :default 40}}
   :class-init
   (fn [klass]
     (doto klass
       (widget/override-measure!
        (fn [self orientation for-size]
          (called :measure orientation for-size)
          (let [n (:size @(class/state self))] [n (* 2 n) -1 -1])))
       (widget/override-size-allocate!
        (fn [self w h baseline]
          (called :allocate w h baseline)
          (when-let [c (widget/first-child self)] (widget/allocate! c w h baseline nil))))
       (widget/override-snapshot!
        (fn [self s]
          (called :snapshot (obj/type-name self))
          (snapshot/append-color! s {:red 1 :green 0 :blue 0 :alpha 1}
                                  {:origin {:x 0 :y 0} :size {:width 5 :height 5}})
          (widget/parent-snapshot! Gauge self s)))
       (widget/override-contains!
        (fn [_ x y] (and (< x 10) (< y 10))))
       (widget/override-unrealize!
        (fn [self]
          (called :unrealize (:size @(class/state self)))
          (widget/parent-unrealize! Gauge self)))
       (widget/override-unroot!
        (fn [self]
          (called :unroot (:size @(class/state self)))
          (widget/parent-unroot! Gauge self)))))})

(class/defclass BigGauge
  {:parent     Gauge
   :class-init (fn [klass]
                 (widget/override-measure!
                  klass (fn [self orientation for-size]
                          (called :big-measure)
                          (mapv #(if (pos? %) (+ 100 %) %)
                                (widget/parent-measure BigGauge self orientation for-size)))))})

(class/defclass Plain {:parent Gauge})

(class/defclass Bad
  {:parent     (widget/gtype)
   :class-init (fn [klass]
                 (doto klass
                   (widget/override-measure! (fn [_ o _] (if (= o :horizontal) (throw (ex-info "oops" {})) [1 2])))
                   (widget/override-contains! (fn [& _] (throw (ex-info "no" {}))))))})

(class/defclass Halves
  {:parent     (layout-manager/gtype)
   :class-init (fn [klass]
                 (doto klass
                   (layout-manager/override-measure! (fn [_ w o _] (called :lm-measure (obj/type-name w) o) [70 80 -1 -1]))
                   (layout-manager/override-allocate! (fn [_ w width h b]
                                                        (called :lm-allocate width h)
                                                        (when-let [c (widget/first-child w)]
                                                          (widget/allocate! c (quot width 2) h b nil))))))})

(class/defclass Laid {:parent (widget/gtype)})

(gtk-init)
(own/claim-main-thread!)

;; ---------------------------------------------------------------------------
;; Measuring: out parameters, state, calling the parent's version

(let [g (class/new Gauge {:size 30})]
  (check "measure: the vector reaches C's out parameters" (= [30 60 -1 -1] (widget/measure g :horizontal -1))
         (widget/measure g :horizontal -1))
  (check "its enum arrives as a keyword" (= [:measure :horizontal -1] (first @calls)) (first @calls)))

(reset! calls [])
(let [b (class/new BigGauge {:size 30})]
  (check "a subclass's override calls its parent's, made here too, once"
         (= [[130 160 -1 -1] 1 1] [(widget/measure b :horizontal -1)
                                   (count (calls-of :big-measure)) (count (calls-of :measure))])
         @calls))
(check "a subclass without an override has its parent's"
       (= [7 14 -1 -1] (widget/measure (class/new Plain {:size 7}) :vertical -1)))

(let [b (class/new Bad)]
  (check "one that throws: C gets zeros, on-error the exception"
         (and (= [0 0] (subvec (widget/measure b :horizontal -1) 0 2))
              (= ["Gtk.Widget.measure" "oops"] (first @errors)))
         @errors)
  (reset! errors [])
  (widget/measure b :vertical -1)
  (check "too few results: the message says how many"
         (re-find #"must return a vector of 4 values, got \[1 2\]" (str (second (first @errors)))) @errors)
  (check "a boolean one that throws is false" (false? (widget/contains b 1.0 1.0))))
(reset! errors [])

(check "override! refuses anything but a class structure of the type"
       (every? (fn [k] (try (widget/override-unroot! k identity) false
                            (catch Exception e (= :tapi/bad-class (:type (ex-data e))))))
               [nil 12 (widget/gtype)]))

;; ---------------------------------------------------------------------------
;; Shown: allocate, snapshot, and cleaning up while the state is there

(reset! calls [])
(let [slots (atom nil)]
  ((fn []
     (let [w (window/new)
           g (class/new Gauge {:size 33})
           l (label/new "inside")]
       (widget/set-parent! l g)
       (window/set-child! w g)
       (window/present! w)
       (check "shown: allocated and drawn" (spin! #(seq (calls-of :snapshot))) @calls)
       (check "size_allocate places the child" (pos? (widget/width l)) (widget/width l))
       (check "contains: a boolean result (GTK asks only a shown widget)"
              (= [true false] [(widget/contains g 5.0 5.0) (widget/contains g 50.0 5.0)]))
       (reset! slots (mapv (comp track obj/ptr) [w g l]))
       (window/destroy! w))))
  (check "unrealize runs as the window closes, with the widget's state"
         (= [[:unrealize 33]] (calls-of :unrealize)) (calls-of :unrealize))
  (settle!)
  (check "unroot, called as the window is freed, never sees fresh state"
         (empty? (remove #{[:unroot 33]} (calls-of :unroot))) (calls-of :unroot))
  (check "then all of it is freed" (= [false false false] (mapv alive? @slots)) (mapv alive? @slots)))

(reset! calls [])
(let [w (window/new) g (class/new Gauge {:size 21})]
  (window/set-child! w g)
  (window/set-child! w nil)
  (check "taken out of its window, unroot runs with its state" (= [[:unroot 21]] (calls-of :unroot))
         (calls-of :unroot))
  (window/destroy! w))

;; Disposed after its handle was collected: no function may make a new one
(let [slots (atom nil)]
  ((fn []
     (let [o (class/new Gauge) i (class/new Gauge)]
       (widget/set-parent! i o)
       (reset! slots (mapv (comp track obj/ptr) [o i])))))
  (settle!)
  (check "never shown, one inside another: freed" (= [false false] (mapv alive? @slots)) (mapv alive? @slots)))

;; ---------------------------------------------------------------------------
;; A layout manager of one's own

(reset! calls [])
(let [slots (atom nil)]
  ((fn []
     (let [w (window/new) a (class/new Laid) l (label/new "x") m (class/new Halves)]
       (widget/set-layout-manager! a m)
       (widget/set-parent! l a)
       (window/set-child! w a)
       (window/set-default-size! w 200 100)
       (check "a layout manager measures its widget" (= [70 80 -1 -1] (widget/measure a :horizontal -1))
              (widget/measure a :horizontal -1))
       (window/present! w)
       (check "and allocates its children"
              (and (spin! #(seq (calls-of :lm-allocate)))
                   (= (widget/width l) (quot (second (last (calls-of :lm-allocate))) 2)))
              @calls)
       (reset! slots (mapv (comp track obj/ptr) [a l m]))
       (window/destroy! w))))
  (settle!)
  (check "freed with its widget" (= [false false false] (mapv alive? @slots)) (mapv alive? @slots)))

(check "nothing was reported to on-error" (empty? @errors) @errors)

(let [n (count @results) bad (count (remove true? @results))]
  (println (format "\n%d checks, %d failed" n bad))
  (System/exit (if (zero? bad) 0 1)))
