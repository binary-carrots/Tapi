(ns it.gtk-structs
  "Structs against real GTK: GtkTextIters C fills in and moves in place,
  GdkRectangle, GdkRGBA, graphene_rect_t and GtkRequisition results, maps
  for struct arguments, the text-view example's functions. Needs a display:

      xvfb-run -a jolt -A:dev run -m it.gtk-structs"
  (:require [clojure.string :as str]
            [jolt.ffi :as ffi]
            [tapi.boxed :as boxed]
            [tapi.ownership :as own]
            [tapi.property :as prop]
            [gdk.content-formats :as content-formats]
            [gdk.rgba :as rgba]
            [gsk.transform :as transform]
            [gtk.box :as box]
            [gtk.label :as label]
            [gtk.text-buffer :as buffer]
            [gtk.text-iter :as iter]
            [gtk.text-tag :as tag]
            [gtk.text-tag-table :as tag-table]
            [gtk.text-view :as view]
            [gtk.widget :as widget]
            [gtk.window :as window]
            [text-view :as example]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn main-iteration "g_main_context_iteration" [:pointer :int] :int)

(defn spin-until
  "Runs the default main context without blocking until (pred) or ~2 s pass."
  [pred]
  (loop [n 0]
    (cond (pred) true
          (> n 200) false
          :else (do (while (pos? (main-iteration 0 0)))
                    (Thread/sleep 10)
                    (recur (inc n))))))

(def results (atom []))
(defn check [label ok? & [detail]]
  (swap! results conj (boolean ok?))
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(defn thrown [f]
  (try (f) nil (catch Exception e (assoc (ex-data e) :message (ex-message e)))))

(gtk-init)
(own/claim-main-thread!)

;; ---------------------------------------------------------------------------
;; Iterators

(let [buf (doto (buffer/new nil) (buffer/set-text! "one two three\nfour five" -1))
      s   (buffer/get-start-iter buf)
      e   (buffer/get-end-iter buf)]
  (check "a caller-allocated iterator is a handle of its own"
         (and (boxed/boxed? s) (= "GtkTextIter" (boxed/type-name s))) (str s))
  (check "C filled it in" (= [0 23] [(iter/offset s) (iter/offset e)]) [(iter/offset s) (iter/offset e)])
  (check "C moves it in place"
         (do (iter/forward-word-end s) (iter/forward-word-end s)
             (= 7 (iter/offset s)))
         (iter/offset s))
  (check "another iterator is not moved" (= 23 (iter/offset e)))
  (let [[found? line] (buffer/get-iter-at-line buf 1)]
    (check "a gboolean result and a filled iterator come back together"
           (and (true? found?) (boxed/boxed? line)) [found? line])
    (check "get-text between two iterators" (= "four five" (buffer/get-text buf line e false))
           (buffer/get-text buf line e false)))
  (check "a line past the end: false, and the iterator at the end"
         (let [[found? it] (buffer/get-iter-at-line buf 9)] (and (false? found?) (iter/is-end? it))))
  (check "the example counts words by moving one iterator" (= 5 (example/word-count buf)) (example/word-count buf))
  (check "no word in an empty buffer" (zero? (example/word-count (buffer/new nil))))
  (buffer/select-range! buf (buffer/get-iter-at-offset buf 4) (buffer/get-iter-at-offset buf 7))
  (let [[sel? a b] (buffer/get-selection-bounds buf)]
    (check "selection bounds: a gboolean and two iterators" (and sel? (= [4 7] [(iter/offset a) (iter/offset b)]))
           [sel? (iter/offset a) (iter/offset b)]))
  (example/uppercase-selection! buf)
  (check "the example's uppercase replaces the selection"
         (= "one TWO three\nfour five" (buffer/get-text buf (buffer/get-start-iter buf) (buffer/get-end-iter buf) false)))
  (let [[sel? a b] (buffer/get-selection-bounds buf)]
    (check "and selects it again" (and sel? (= [4 7] [(iter/offset a) (iter/offset b)])))))

(let [moved (atom [])
      buf   (buffer/new nil)]
  (buffer/connect-mark-set! buf (fn [_ location _mark] (swap! moved conj (iter/offset location))))
  (buffer/set-text! buf "hello" -1)
  (buffer/place-cursor! buf (buffer/get-iter-at-offset buf 3))
  (check "an iterator a signal passes is a handle the iter functions take"
         (some #{3} @moved) @moved))

;; ---------------------------------------------------------------------------
;; A tag whose colour is a struct property, set from a map-built handle

(let [t   (doto (tag/new "highlight")
            (prop/set! :background-rgba (rgba/from-map {:red 1 :green 0.85 :blue 0.3 :alpha 1})))
      buf (doto (buffer/new (doto (tag-table/new) (tag-table/add t)))
            (buffer/set-text! "mark this" -1))]
  (check "the property reads back as an RGBA handle with its fields (C floats)"
         (let [c (boxed/fields (prop/get t :background-rgba))]
           (every? (fn [[k v]] (< (Math/abs (- v (c k))) 1e-6))
                   {:red 1.0 :green 0.85 :blue 0.3 :alpha 1.0}))
         (boxed/fields (prop/get t :background-rgba)))
  (buffer/select-range! buf (buffer/get-iter-at-offset buf 5) (buffer/get-end-iter buf))
  (example/highlight-selection! buf t)
  (check "the example tags the selection"
         (and (iter/has-tag? (buffer/get-iter-at-offset buf 6) t)
              (not (iter/has-tag? (buffer/get-iter-at-offset buf 2) t)))))

;; ---------------------------------------------------------------------------
;; Widgets: structs GTK fills in

(let [v   (doto (view/new-with-buffer (doto (buffer/new nil) (buffer/set-text! "abc\ndef" -1)))
            (widget/set-size-request! 200 100))
      l   (label/new "A label")
      b   (doto (box/new :vertical 0) (box/append! v) (box/append! l))
      w   (doto (window/new) (window/set-child! b) (window/present!))]
  (check "the window is mapped" (spin-until #(and (widget/mapped? v) (pos? (widget/width v))))
         (widget/width v))
  (let [color (widget/get-color l)]
    (check "get-color answers an RGBA handle" (and (= "GdkRGBA" (boxed/type-name color)) (pos? (:alpha color)))
           (boxed/fields color)))
  (let [[minimum natural] (widget/get-preferred-size l)]
    (check "get-preferred-size answers two GtkRequisitions"
           (and (pos? (:width natural)) (<= (:width minimum) (:width natural)))
           [(boxed/fields minimum) (boxed/fields natural)]))
  (let [[ok? bounds] (widget/compute-bounds l w)]
    (check "compute-bounds answers a graphene_rect_t, nested fields and all"
           (and ok? (pos? (get-in (boxed/fields bounds) [:size :width]))
                (<= 100.0 (:y (:origin bounds))))
           [ok? (boxed/fields bounds)]))
  (let [[ok? p] (widget/compute-point l w {:x 1 :y 2})]
    (check "compute-point takes a map for the point"
           (and ok? (= 1.0 (:x p)) (< 2.0 (:y p)))
           [ok? (boxed/fields p)]))
  (let [buf  (view/buffer v)
        line (view/get-iter-location v (second (buffer/get-iter-at-line buf 1)))]
    (check "get-iter-location answers a GdkRectangle, second line below the first"
           (and (= "GdkRectangle" (boxed/type-name line)) (pos? (:y line)) (pos? (:height line)))
           (boxed/fields line)))
  (check "the example's status line"
         ;; set-text! leaves the cursor at the end
         (re-find #"^Line 2, column 4 · 2 words · 7 characters · cursor at \d+,\d+ · text rgba?\(" (example/status v))
         (example/status v))
  (window/destroy! w))

;; ---------------------------------------------------------------------------
;; Mistakes

(doseq [[label f pred]
        [["a struct argument that is a string"
          #(buffer/get-text (buffer/new nil) "start" (buffer/get-end-iter (buffer/new nil)) false)
          #(= :tapi/not-a-boxed (:type %))]
         ["a map where the struct takes none (GtkTextIter's fields are private)"
          #(iter/offset {:offset 3}) #(= :tapi/not-a-boxed (:type %))]
         ["a misspelt field in a map"
          #(widget/compute-point (label/new "") (label/new "") {:x 1 :yy 2})
          #(re-find #"has no writable field :yy" (:message %))]]]
  (let [e (thrown f)]
    (check (str "refused: " label) (and e (pred e)) e)))

;; ---------------------------------------------------------------------------
;; Lifetime: iterators and rectangles collected in bulk

(let [buf (doto (buffer/new nil) (buffer/set-text! (str/join " " (repeat 200 "word")) -1))]
  (dotimes [_ 200] (example/word-count buf))
  (dotimes [_ 20000] (buffer/get-start-iter buf) (buffer/get-selection-bounds buf))
  (System/gc)
  (ffi/drain-auto-arenas!)
  (check "iterators made and dropped in bulk" (= 200 (example/word-count buf))))

;; ---------------------------------------------------------------------------
;; Functions that consume their instance (gsk_transform_translate): C gets a
;; reference of its own. Without one the transform was freed under its handle.

(let [a (transform/translate (transform/new) {:x 1 :y 2})]
  (dotimes [_ 200] (transform/translate a {:x 3 :y 4}))
  (own/collect!)
  (check "a transform built upon 200 times is unchanged" (= "translate(1, 2)" (transform/to-string a))
         (transform/to-string a)))
(let [f (content-formats/new ["text/plain"])]
  (dotimes [_ 200] (content-formats/union-serialize-gtypes f))
  (own/collect!)
  (check "content formats too" (= "text/plain" (content-formats/to-string f)) (content-formats/to-string f)))

(own/shutdown!)

(let [n (count @results) bad (count (remove true? @results))]
  (println (format "\n%d checks, %d failed" n bad))
  (System/exit (if (zero? bad) 0 1)))
