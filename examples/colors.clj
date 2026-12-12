(ns colors
  "Example: a colour picker and the colour scheme around it, with GdkRGBA.

      jolt -A:dev run -m colors

  A GdkRGBA is a struct of four floats. Tapi reads its fields like a map's
  (`(:red c)`) and builds one from a map (`rgba/from-map`), and generated
  functions take a map wherever they take a GdkRGBA.

  Pick a colour with the colour button, type one (\"orchid\", \"#336699\",
  \"rgb(10,200,80)\": gdk_rgba_parse fills in a GdkRGBA built here), or move
  the red, green, blue and alpha sliders. The three stay in step. Below,
  the colour's scheme (complement, analogous colours, lighter and darker)
  comes from the colour's hue, through gtk_rgb_to_hsv and gtk_hsv_to_rgb.
  Swatches are labels with Pango markup."
  (:require [clojure.string :as str]
            [tapi.boxed :as boxed]
            [tapi.ownership :as own]
            [tapi.property :as prop]
            [gdk.rgba :as rgba]
            [gio.application :as gio-app]
            [gobject.object :as gobject]
            [gtk.application :as gtk-app]
            [gtk.box :as box]
            [gtk.color-dialog :as color-dialog]
            [gtk.color-dialog-button :as color-button]
            [gtk.editable :as editable]
            [gtk.entry :as entry]
            [gtk.functions.colorutils :as colorutils]
            [gtk.label :as label]
            [gtk.range :as range]
            [gtk.scale :as scale]
            [gtk.widget :as widget]
            [gtk.window :as window]))

;; ---------------------------------------------------------------------------
;; Colours as maps

(def ^:private channels [:red :green :blue :alpha])

(defn parse-color
  "The colour `spec` names, as a map, or nil when GDK cannot read it.
  gdk_rgba_parse fills in the GdkRGBA it is given: this one is built from a
  map, so it is ours and outlives the call."
  [spec]
  (let [c (rgba/from-map {:red 0 :green 0 :blue 0 :alpha 0})]
    (when (rgba/parse c (str/trim spec))
      (boxed/fields c))))

(defn hex
  "#rrggbb for the colour map `c` (alpha left out)."
  [c]
  (apply format "#%02x%02x%02x"
         (map #(Math/round (* 255.0 (double (c %)))) [:red :green :blue])))

(defn- clamp [x] (max 0.0 (min 1.0 (double x))))

(defn- with-hsv
  "`c` with its hue, saturation and value changed by `f` ([h s v] -> [h s v])."
  [c f]
  (let [[h s v]  (f (colorutils/rgb-to-hsv (:red c) (:green c) (:blue c)))
        [r g b]  (colorutils/hsv-to-rgb (mod h 1.0) (clamp s) (clamp v))]
    (assoc c :red r :green g :blue b)))

(defn scheme
  "The colours around `c`, as [name colour-map] pairs."
  [c]
  [["complement"  (with-hsv c (fn [[h s v]] [(+ h 0.5) s v]))]
   ["analogous −" (with-hsv c (fn [[h s v]] [(- h (/ 1.0 12)) s v]))]
   ["analogous +" (with-hsv c (fn [[h s v]] [(+ h (/ 1.0 12)) s v]))]
   ["lighter"     (with-hsv c (fn [[h s v]] [h (* s 0.6) (+ v (* 0.4 (- 1 v)))]))]
   ["darker"      (with-hsv c (fn [[h s v]] [h s (* v 0.6)]))]])

(defn swatch-markup
  "Pango markup for a block of colour `c`, `width` spaces wide."
  [c width]
  (format "<span background=\"%s\" bgalpha=\"%d%%\" size=\"xx-large\">%s</span>"
          (hex c) (max 1 (Math/round (* 100.0 (double (:alpha c)))))
          (apply str (repeat width " "))))

(defn describe
  "One line about colour `c`: its CSS form, hex and HSV."
  [c]
  (let [[h s v] (colorutils/rgb-to-hsv (:red c) (:green c) (:blue c))]
    (format "%s · %s · hue %.0f° saturation %.0f%% value %.0f%%"
            (rgba/to-string c)                    ; a map, passed as a GdkRGBA
            (hex c) (* 360 h) (* 100 s) (* 100 v))))

;; ---------------------------------------------------------------------------
;; The window

(defn- slider [name]
  (doto (scale/new-with-range :horizontal 0 1 0.01)
    (scale/set-digits! 2)
    (scale/set-draw-value! true)
    (scale/set-value-pos! :right)
    (widget/set-hexpand! true)
    (widget/set-tooltip-text! name)))

(defn- build [app]
  (let [color    (atom nil)
        button   (color-button/new (doto (color-dialog/new)
                                      (color-dialog/set-with-alpha! true)))
        input    (doto (entry/new)
                   (entry/set-placeholder-text! "A colour: orchid, #336699, rgb(10,200,80)")
                   (widget/set-hexpand! true))
        sliders  (into {} (map (juxt identity (comp slider name))) channels)
        swatch   (label/new "")
        info     (doto (label/new "") (label/set-selectable! true)
                   (widget/add-css-class! "dim-label"))
        family   (doto (box/new :horizontal 12) (widget/set-halign! :center))
        ;; Every control writes the colour through show!; show! sets the
        ;; others. Setting a slider or the button emits their change signals
        ;; again, so show! ignores a colour it already shows.
        show!    (fn [c]
                   (when (not= c @color)
                     (reset! color c)
                     (doseq [k channels] (range/set-value! (sliders k) (c k)))
                     (when (not= c (boxed/fields (color-button/rgba button)))
                       (color-button/set-rgba! button c))   ; a map as a GdkRGBA
                     (label/set-markup! swatch (swatch-markup c 24))
                     (label/set-label! info (describe c))
                     (doseq [w (vec (take-while some? (iterate widget/next-sibling
                                                               (widget/first-child family))))]
                       (box/remove! family w))
                     (doseq [[n sc] (scheme c)]
                       (box/append! family
                                    (doto (box/new :vertical 2)
                                      (box/append! (doto (label/new "")
                                                     (label/set-markup! (swatch-markup sc 6))))
                                      (box/append! (doto (label/new n)
                                                     (widget/add-css-class! "caption")))
                                      (box/append! (doto (label/new (hex sc))
                                                     (label/set-selectable! true)
                                                     (widget/add-css-class! "dim-label"))))))))]
    (gobject/connect-notify! button :rgba
                             (fn [b _] (show! (boxed/fields (color-button/rgba b)))))
    (doseq [k channels]
      (range/connect-value-changed! (sliders k)
                                    (fn [r] (show! (assoc @color k (range/value r))))))
    (entry/connect-activate! input
                             (fn [e]
                               (if-let [c (parse-color (editable/text e))]
                                 (do (widget/remove-css-class! e "error") (show! c))
                                 (widget/add-css-class! e "error"))))
    (show! (parse-color "rebeccapurple"))
    (doto (window/new)
      (window/set-application! app)
      (window/set-title! "Colours")
      (window/set-default-size! 560 0)
      (window/set-child!
       (doto (box/new :vertical 12)
         (widget/set-margin-start! 18) (widget/set-margin-end! 18)
         (widget/set-margin-top! 18) (widget/set-margin-bottom! 18)
         (box/append! (doto (box/new :horizontal 6)
                        (box/append! button)
                        (box/append! input)))
         (box/append! swatch)
         (box/append! info)
         (box/append! (reduce (fn [b k]
                                (doto b
                                  (box/append! (doto (box/new :horizontal 6)
                                                 (box/append! (doto (label/new (str/capitalize (name k)))
                                                                (label/set-width-chars! 6)
                                                                (label/set-xalign! 0)))
                                                 (box/append! (sliders k))))))
                              (box/new :vertical 0)
                              channels))
         (box/append! family)))
      (window/present!))))

(defn -main [& args]
  (let [app (gtk-app/new "org.tapi.Colors" #{})]
    (gio-app/connect-activate! app build)
    (let [code (gio-app/run app (cons "colors" args))]
      (own/shutdown!)
      (System/exit code))))
