(ns gauge
  "A widget that measures, lays out and draws itself: a GtkWidget subclass
  with its virtual functions overridden, and a label of its own inside.

      jolt -A:dev run -m gauge

  In C this is `widget_class->snapshot = gauge_snapshot` in class_init;
  here it is `(widget/override-snapshot! klass snapshot)` in `:class-init`.
  GTK calls the functions with the gauge, and everything they need is in
  its state.

  The label is a child of the gauge (`widget/set-parent!`), so the gauge
  measures it and gives it its place. It is unparented for us when the
  gauge is disposed."
  (:require [tapi.cairo :as cr]
            [tapi.class :as class]
            [gio.application :as gio-app]
            [gobject.object :as gobject]
            [gtk.application :as gtk-app]
            [gtk.box :as box]
            [gtk.label :as label]
            [gtk.range :as range]
            [gtk.scale :as scale]
            [gtk.snapshot :as snapshot]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(def ^:private thickness 14)

(defn- measure
  "The label's size and room for the arc around it, in either direction."
  [self orientation _for-size]
  (let [[minimum natural] (widget/measure (widget/first-child self) orientation -1)
        around            (* 4 thickness)]
    [(max 80 (+ minimum around)) (max 180 (+ natural around)) -1 -1]))

(defn- size-allocate
  "The label fills the gauge, and centres its text itself."
  [self width height baseline]
  (widget/allocate! (widget/first-child self) width height baseline nil))

(defn- arc!
  "Strokes the part of the dial from its start to `fraction` of it."
  [c width height fraction]
  (let [r     (- (/ (min width height) 2) thickness)
        start (* 0.75 Math/PI)]
    (doto c
      (cr/arc! (/ width 2) (/ height 2) r start (+ start (* 1.5 Math/PI fraction)))
      (cr/stroke!))))

(declare Gauge)

(defn- snapshot [self snap]
  (let [w       (widget/width self)
        h       (widget/height self)
        {:keys [value]} @(class/state self)]
    (doto (snapshot/append-cairo snap {:origin {:x 0 :y 0} :size {:width w :height h}})
      (cr/set-line-width! thickness)
      (cr/set-line-cap! :round)
      (cr/set-source-rgba! 0.5 0.5 0.5 0.25)
      (arc! w h 1)
      (cr/set-source-rgb! 0.21 0.52 0.89)
      (arc! w h value))
    ;; GtkWidget's own draws the children: the label
    (widget/parent-snapshot! Gauge self snap)))

(class/defclass Gauge
  "A dial from 0 to 1 with the percentage inside."
  {:parent     (widget/gtype)
   :properties {:value {:type :double :min 0 :max 1}}
   :class-init (fn [klass]
                 (doto klass
                   (widget/override-measure! measure)
                   (widget/override-size-allocate! size-allocate)
                   (widget/override-snapshot! snapshot)))})

(defn- percent [value]
  (str (Math/round (* 100.0 value)) "%"))

(defn gauge
  "A new gauge showing `value`."
  [value]
  (let [self     (class/new Gauge {:value value})
        text     (label/new (percent value))
        refresh! (fn [_self _property]
                   (label/set-label! text (percent (:value @(class/state self))))
                   (widget/queue-draw! self))]
    (widget/add-css-class! text "title-1")
    (widget/set-parent! text self)                    ; the label goes inside the gauge
    (gobject/connect-notify! self :value refresh!)    ; whenever :value changes
    self))

(defn- activate [app]
  (let [dial   (doto (gauge 0.4) (widget/set-vexpand! true))
        slider (doto (scale/new-with-range :horizontal 0 1 0.01)
                 (range/set-value! 0.4)
                 (range/connect-value-changed!
                  (fn [self] (swap! (class/state dial) assoc :value (range/value self)))))]
    (doto (window/new)
      (window/set-application! app)
      (window/set-title! "Gauge")
      (window/set-child! (doto (box/new :vertical 6)
                           (box/append! dial)
                           (box/append! slider)))
      (window/present!))))

(defn -main [& args]
  (let [app (doto (gtk-app/new "org.cljgi.Gauge" #{})
              (gio-app/connect-activate! activate))]
    (System/exit (gio-app/run app (cons "gauge" args)))))
