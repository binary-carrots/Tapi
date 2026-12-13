(ns text-view
  "Example: a text view with a status line, through GtkTextIter.

      jolt -A:dev run -m text-view

  A GtkTextIter is a struct the caller allocates: gtk_text_buffer_get_iter_at_mark
  fills one in. Each generated function that fills one answers a handle of
  our own (tapi.boxed), and the iter functions move it in place, as in C:
  the word count walks the text with one iterator.

  The status line shows the cursor's line and column, the counts, the
  cursor's position in pixels (a GdkRectangle GTK fills in) and the text
  colour (a GdkRGBA it fills in). \"Uppercase\" replaces the selection,
  found with two iterators; \"Highlight\" tags it, the tag's background a
  GdkRGBA built from a map."
  (:require [clojure.string :as str]
            [tapi.ownership :as own]
            [tapi.property :as prop]
            [gdk.rgba :as rgba]
            [gio.application :as gio-app]
            [gtk.application :as gtk-app]
            [gtk.box :as box]
            [gtk.button :as button]
            [gtk.label :as label]
            [gtk.scrolled-window :as scrolled-window]
            [gtk.text-buffer :as buffer]
            [gtk.text-iter :as iter]
            [gtk.text-tag :as tag]
            [gtk.text-tag-table :as tag-table]
            [gtk.text-view :as view]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(def ^:private sample
  "Tapi glues Clojure to GTK.\nSelect some words, then press Uppercase or Highlight.\n")

(defn- cursor
  "An iterator at the cursor (the buffer's insert mark)."
  [buf]
  (buffer/get-iter-at-mark buf (buffer/insert buf)))

(defn word-count
  "The words in `buf`, counted by moving one iterator from word end to word
  end. C moves it in place; nothing is allocated per word."
  [buf]
  (let [it (buffer/get-start-iter buf)]
    (loop [n 0]
      (let [before (iter/offset it)]
        (iter/forward-word-end it)
        (if (= before (iter/offset it))
          n
          (recur (if (iter/ends-word it) (inc n) n)))))))

(defn status
  "The status line for the buffer of text view `v`."
  [v]
  (let [buf   (view/buffer v)
        at    (cursor buf)
        place (view/get-iter-location v at)]           ; a GdkRectangle handle
    (format "Line %d, column %d · %d words · %d characters · cursor at %d,%d · text %s"
            (inc (iter/line at)) (inc (iter/line-offset at))
            (word-count buf) (buffer/char-count buf)
            (:x place) (:y place)
            (rgba/to-string (widget/get-color v)))))

(defn uppercase-selection!
  "Replaces the selected text with its upper case, and selects it again."
  [buf]
  (let [[selected? start end] (buffer/get-selection-bounds buf)]
    (when selected?
      (let [text (buffer/get-text buf start end false)
            from (iter/offset start)]
        (buffer/begin-user-action! buf)                ; one step for undo
        (buffer/delete! buf start end)                 ; start now marks the gap
        (buffer/insert! buf start (str/upper-case text) -1)
        (buffer/end-user-action! buf)
        ;; insert! moved start past the new text
        (buffer/select-range! buf (buffer/get-iter-at-offset buf from) start)))))

(defn highlight-selection!
  "Tags the selected text with `t`."
  [buf t]
  (let [[selected? start end] (buffer/get-selection-bounds buf)]
    (when selected?
      (buffer/apply-tag! buf t start end))))

(defn -main [& args]
  (let [app (gtk-app/new "org.tapi.TextView" #{})]
    (gio-app/connect-activate!
     app
     (fn [app]
       (let [highlight (doto (tag/new "highlight")
                         ;; a struct property set from a handle built from a map
                         (prop/set! :background-rgba
                                    (rgba/from-map {:red 1 :green 0.85 :blue 0.3 :alpha 1})))
             buf       (doto (buffer/new (doto (tag-table/new) (tag-table/add highlight)))
                         (buffer/set-text! sample -1))
             v         (doto (view/new-with-buffer buf)
                         (view/set-wrap-mode! :word-char)
                         (view/set-left-margin! 8)
                         (view/set-top-margin! 8)
                         (widget/set-vexpand! true))
             line      (doto (label/new "") (label/set-xalign! 0)
                         (widget/add-css-class! "dim-label"))
             ;; the buffer's handlers must not capture v: v holds the
             ;; buffer, so the pair would never be freed (README, "Cycles
             ;; through C"). The label is safe, and the view is beside it.
             update!   (fn [& _]
                         (let [view (-> line widget/parent widget/prev-sibling scrolled-window/child)]
                           (label/set-label! line (status view))))
             upper     (doto (button/new-with-label "Uppercase")
                         (button/connect-clicked! (fn [_] (uppercase-selection! buf))))
             mark      (doto (button/new-with-label "Highlight")
                         (button/connect-clicked! (fn [_] (highlight-selection! buf highlight))))]
         (buffer/connect-changed! buf update!)
         (buffer/connect-mark-set! buf update!)          ; the cursor moved
         (doto (window/new)
           (window/set-application! app)
           (window/set-title! "Text view")
           (window/set-default-size! 560 360)
           (window/set-child!
            (doto (box/new :vertical 6)
              (box/append! (doto (scrolled-window/new) (scrolled-window/set-child! v)))
              (box/append! (doto (box/new :horizontal 6)
                             (widget/set-margin-start! 6) (widget/set-margin-end! 6)
                             (widget/set-margin-bottom! 6)
                             (box/append! upper) (box/append! mark)
                             (box/append! (doto line (widget/set-hexpand! true)))))))
           (window/present!))
         (update!))))
    (let [code (gio-app/run app (cons "text-view" args))]
      (own/shutdown!)
      (System/exit code))))
