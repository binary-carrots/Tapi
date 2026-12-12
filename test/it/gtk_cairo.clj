(ns it.gtk-cairo
  "Drawing with cairo: tapi.cairo on an image surface, read back pixel by
  pixel; a generated GDK function on the same context; text laid out by
  Pango and drawn by PangoCairo; a GtkDrawingArea's draw function in a
  shown window. Needs a display:

      xvfb-run -a jolt -A:dev run -m it.gtk-cairo"
  (:require [clojure.java.io :as io]
            [jolt.ffi :as ffi]
            [tapi.boxed :as boxed]
            [tapi.cairo :as cr]
            [tapi.callback :as callback]
            [tapi.ownership :as own]
            [gdk.functions.cairo :as gdk-cairo]
            [pango.context :as pango-context]
            [pango.font-description :as font]
            [pango.layout :as layout]
            [pangocairo.font-map :as font-map]
            [pangocairo.functions.pangocairo :as pc]
            [gtk.drawing-area :as area]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn main-iteration "g_main_context_iteration" [:pointer :int] :int)

(defn spin-until
  "Runs the default main context without blocking until (pred) or ~3 s pass."
  [pred]
  (loop [n 0]
    (cond (pred) true
          (> n 300) false
          :else (do (while (pos? (main-iteration 0 0)))
                    (Thread/sleep 10)
                    (recur (inc n))))))

(def results (atom []))
(defn check [label ok? & [detail]]
  (swap! results conj (boolean ok?))
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(defn thrown [f] (try (f) nil (catch Exception e {:type (:type (ex-data e)) :message (ex-message e)})))

(gtk-init)
(own/claim-main-thread!)

;; ---------------------------------------------------------------------------
;; tapi.cairo on an image surface

(let [s (cr/image-surface 80 20)
      c (cr/context s)]
  (check "a context is a boxed handle" (boxed/boxed? c))
  (check "commands answer the context, for doto"
         (identical? c (doto c (cr/set-source-rgb! 1 0 0) (cr/rectangle! 0 0 20 20) (cr/fill!))))
  (check "an opaque fill" (= [255 0 0 255] (cr/pixel s 10 10)) (cr/pixel s 10 10))
  (doto c (cr/set-source-rgba! 0 0 1 0.5) (cr/rectangle! 20 0 20 20) (cr/fill!))
  (check "a translucent fill, premultiplied" (= [0 0 128 128] (cr/pixel s 30 10)) (cr/pixel s 30 10))
  (check "nothing drawn: transparent" (= [0 0 0 0] (cr/pixel s 70 10)))
  ;; save and restore, transforms, a gradient
  (doto c
    (cr/save!) (cr/translate! 40 0)
    (cr/set-source! (-> (cr/linear-gradient 0 0 20 0)
                        (cr/add-color-stop! 0 0 0 0)
                        (cr/add-color-stop! 1 0 1 0)))
    (cr/rectangle! 0 0 20 20) (cr/fill!)
    (cr/restore!))
  (let [[_ g0] (cr/pixel s 41 10) [_ g1] (cr/pixel s 58 10)]
    (check "a gradient, through a translation" (< g0 40 200 g1) [g0 g1]))
  (check "restore! brought back the source" (do (doto c (cr/rectangle! 70 0 1 1) (cr/fill!))
                                                (= [0 0 128 128] (cr/pixel s 70 0)))
         (cr/pixel s 70 0))
  (check "line width read back" (= 3.0 (cr/line-width (cr/set-line-width! c 3))))
  (doto c (cr/set-dash! [2 2]) (cr/set-line-cap! :round) (cr/set-line-join! :bevel)
        (cr/move-to! 0 18) (cr/line-to! 60 18) (cr/stroke!))
  (check "no error after all that" (nil? (cr/status c)) (cr/status c))
  (let [e (cr/text-extents (cr/select-font-face! c "Sans" :normal :bold) "Hello")]
    (check "text extents" (and (pos? (:width e)) (pos? (:x-advance e))) e))
  (let [f (io/file (System/getProperty "java.io.tmpdir") (str "tapi-cairo-" (System/nanoTime) ".png"))]
    (cr/write-png! s (str f))
    (check "a PNG written" (and (.exists f) (pos? (.length f))))
    (io/delete-file f true))
  ;; cairo keeps its first error in the context
  (let [bad (cr/context (cr/image-surface 4 4))]
    (cr/restore! bad)                    ; nothing saved
    (check "status names cairo's first error" (string? (cr/status bad)) (cr/status bad))))

(doseq [[label f pred]
        [["a number as a string" #(cr/move-to! (cr/context (cr/image-surface 4 4)) "1" 2)
          #(= :tapi/bad-argument (:type %))]
         ["a surface where a context goes" #(cr/fill! (cr/image-surface 4 4))
          #(re-find #"must be a cairo.Context" (:message %))]
         ["a misspelt keyword" #(cr/set-line-cap! (cr/context (cr/image-surface 4 4)) :rond)
          #(re-find #"did you mean :round" (:message %))]
         ["a size out of range" #(cr/image-surface -1 4)
          #(= :tapi/bad-argument (:type %))]]]
  (let [e (thrown f)]
    (check (str "refused: " label) (and e (pred e)) e)))

;; ---------------------------------------------------------------------------
;; A generated GDK function takes the same handle

(let [s (cr/image-surface 4 4)
      c (cr/context s)]
  (gdk-cairo/cairo-set-source-rgba! c {:red 0.0 :green 1.0 :blue 0.0 :alpha 1.0})
  (cr/paint! c)
  (check "gdk-cairo/cairo-set-source-rgba! then paint!" (= [0 255 0 255] (cr/pixel s 1 1))
         (cr/pixel s 1 1)))

;; ---------------------------------------------------------------------------
;; Text: a Pango layout drawn by PangoCairo

(defn ink
  "How many pixels of surface `s` (w x h) have any alpha."
  [s w h]
  (count (for [x (range w) y (range h) :when (pos? (nth (cr/pixel s x y) 3))] x)))

(let [s (cr/image-surface 200 60)
      c (cr/context s)
      l (pc/create-layout c)]
  (check "create-layout answers a Pango.Layout" (some? (layout/context l)))
  (check "layout commands answer the layout, for doto"
         (identical? l (doto l
                         (layout/set-text! "Hello, Pango" -1)
                         (layout/set-font-description! (font/from-string "Sans Bold 16")))))
  (check "the font description is copied in and read back"
         (= "Sans Bold 16" (font/to-string (layout/font-description l)))
         (font/to-string (layout/font-description l)))
  (let [[w h] (layout/get-pixel-size l)]
    (check "a pixel size, as a vector" (and (< 40 w 200) (< 10 h 60)) [w h])
    (let [[ink-rect logical] (map boxed/fields (layout/get-pixel-extents l))]
      (check "pixel extents as Pango.Rectangle handles"
             (and (= [w h] [(:width logical) (:height logical)]) (pos? (:width ink-rect)))
             [ink-rect logical])))
  (check "nothing drawn yet" (zero? (ink s 200 60)))
  (doto c (cr/set-source-rgb! 0 0 0) (cr/move-to! 4 4))
  (pc/show-layout! c l)
  (check "show-layout! draws the text" (< 100 (ink s 200 60)) (ink s 200 60))
  (check "inside the layout's box only"
         (let [[w h] (layout/get-pixel-size l)]
           (every? #(zero? (nth % 3)) (for [x (range (+ 6 w) 200) y (range 60)] (cr/pixel s x y)))))
  (check "no cairo error" (nil? (cr/status c)) (cr/status c))
  (let [[w0] (layout/get-pixel-size l)
        [w1] (layout/get-pixel-size (layout/set-markup! l "<span size='xx-large'>Hello, Pango</span>" -1))]
    (check "markup: a larger span is wider" (> w1 w0) [w0 w1])
    (check "markup is not in the text" (= "Hello, Pango" (layout/text l)) (layout/text l))
    (check "a length: only that many bytes"
           (= "Hello" (layout/text (layout/set-text! l "Hello, Pango" 5))) (layout/text l)))
  (let [pctx (pc/create-context c)]
    (check "create-context: no resolution of its own yet (-1)" (= -1.0 (pc/context-get-resolution pctx))
           (pc/context-get-resolution pctx))
    (pc/context-set-resolution! pctx 144)
    (check "a resolution set and read back" (= 144.0 (pc/context-get-resolution pctx))
           (pc/context-get-resolution pctx))
    (check "a layout made from that context" (some? (layout/new pctx)))
    (pc/update-context! c pctx)))

(check "the default font map is cairo's FreeType one" (= :ft (font-map/font-type (font-map/default)))
       (font-map/font-type (font-map/default)))
(let [m (font-map/new-for-font-type :ft)]
  (check "new-for-font-type, a cairo.FontType keyword" (= :ft (font-map/font-type m)))
  (check "a Pango context from that font map" (= m (pango-context/font-map (pango-context/set-font-map! (pango-context/new) m)))))

(doseq [[label f pred]
        [["a misspelt font type" #(font-map/new-for-font-type :fft)
          #(re-find #"did you mean :ft" (:message %))]
         ["a surface where a layout goes" #(pc/show-layout! (cr/context (cr/image-surface 4 4))
                                                            (cr/image-surface 4 4))
          #(= :tapi/bad-argument (:type %))]
         ["no length for set-text!" #(layout/set-text! (pc/create-layout (cr/context (cr/image-surface 4 4)))
                                                       "x" nil)
          #(= :tapi/bad-argument (:type %))]]]
  (let [e (thrown f)]
    (check (str "refused: " label) (and e (pred e)) e)))

;; ---------------------------------------------------------------------------
;; A drawing area in a shown window

(let [baseline (callback/callback-count)
      calls    (atom [])
      a        (doto (area/new) (area/set-content-width! 120) (area/set-content-height! 80))
      w        (doto (window/new) (window/set-child! a) (window/present!))]
  (area/set-draw-func! a (fn [self c width height]
                           (swap! calls conj {:self self :boxed (boxed/boxed? c) :w width :h height
                                              :allocated [(widget/width self) (widget/height self)]})
                           (doto c
                             (cr/set-source-rgb! 0.2 0.4 0.8)
                             (cr/rectangle! 0 0 width height)
                             (cr/fill!)
                             (cr/set-source-rgb! 1 1 1)
                             (cr/move-to! 4 4))
                           ;; the widget's own layout: its font and the screen's resolution
                           (pc/show-layout! c (widget/create-pango-layout self "Drawn by Pango"))
                           (swap! calls conj {:status (cr/status c)})))
  (check "the draw function ran" (spin-until #(seq @calls)))
  (let [{:keys [self boxed w h allocated]} (first @calls)]
    (check "with the area, a context handle and its allocated size"
           (and (identical? self a) boxed (= allocated [w h]) (>= w 120) (>= h 80)) (first @calls)))
  (check "drawing in it raised no cairo error" (nil? (:status (second @calls))) (second @calls))
  (let [n (count @calls)]
    (widget/queue-draw! a)
    (check "queue-draw! draws again" (spin-until #(> (count @calls) n))))
  (check "one callback registered while the area lives" (= (inc baseline) (callback/callback-count)))
  (window/destroy! w))

(own/shutdown!)

(let [n (count @results) bad (count (remove true? @results))]
  (println (format "\n%d checks, %d failed" n bad))
  (System/exit (if (zero? bad) 0 1)))
