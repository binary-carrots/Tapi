(ns profile-append
  "Where append + remove's time goes, layer by layer. Run: jolt -A:dev run -m profile-append"
  (:require [jolt.ffi :as ffi]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [gtk.button :as button]
            [gtk.box :as box]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn c-append "gtk_box_append" [:pointer :pointer] :void)
(ffi/defcfn c-remove "gtk_box_remove" [:pointer :pointer] :void)
(ffi/defcfn c-button-new "gtk_button_new_with_label" [:string] :pointer)
(ffi/defcfn c-ref-sink "g_object_ref_sink" [:pointer] :pointer)
(ffi/defcfn c-ref "g_object_ref" [:pointer] :pointer)
(ffi/defcfn c-unref "g_object_unref" [:pointer] :void)
(ffi/defcfn c-connect "g_signal_connect_data" [:pointer :string :pointer :pointer :pointer :int] :ulong)
(def noop-notify (ffi/foreign-callable (fn [_ _ _] nil) [:pointer :pointer :pointer] :void :collect-safe))

(defmacro T [label n & body]
  `(do (dotimes [_# 1000] ~@body)
       (let [best# (apply min (for [_# (range 3)]
                                (let [t0# (System/nanoTime)]
                                  (dotimes [_# ~n] ~@body)
                                  (/ (double (- (System/nanoTime) t0#)) ~n))))]
         (println (format "%-52s %8.1f ns" ~label best#)))))

(defn -main [& _]
  (gtk-init)
  (own/claim-main-thread!)
  (let [bx   (box/new :vertical 0)
        bxp  (obj/ptr bx)
        raw  (c-ref-sink (c-button-new "raw"))          ; no handle: no callbacks
        b    (button/new-with-label "x")
        bp   (obj/ptr b)
        reroot! @#'tapi.ownership/reroot!
        live own/live]
    (T "raw FFI, widget without a handle" 200000 (do (c-append bxp raw) (c-remove bxp raw)))
    (let [raw2 (c-ref-sink (c-button-new "raw2"))]
      (c-connect raw2 "notify::parent" noop-notify ffi/null ffi/null 0)
      (T "raw FFI, no handle, empty notify::parent handler" 200000 (do (c-append bxp raw2) (c-remove bxp raw2))))
    (T "generated append!/remove!, raw pointer child" 200000 (do (box/append! bx raw) (box/remove! bx raw)))
    (T "raw FFI, widget with a handle (4 callbacks)" 200000 (do (c-append bxp bp) (c-remove bxp bp)))
    (c-ref bp)                                          ; an extra C reference: no toggle transitions
    (T "raw FFI, handle, extra ref (2 notify::parent)" 200000 (do (c-append bxp bp) (c-remove bxp bp)))
    (c-unref bp)
    (T "generated, widget with a handle (full)" 200000 (do (box/append! bx b) (box/remove! bx b)))
    (box/append! bx b)
    (T "reroot! alone, in a parent" 200000 (reroot! bp))
    (box/remove! bx b)
    (T "live alone" 2000000 (live bp))
    (let [widget-parent @#'tapi.ownership/widget-parent
          unroot! @#'tapi.ownership/unroot!
          root!   @#'tapi.ownership/root!
          gtk     @#'tapi.ownership/gtk
          held    @#'tapi.ownership/held
          bh      (live bp)
          id      (obj/id bh)]
      (box/append! bx b)
      (T "widget-parent (2 FFI calls)" 2000000 (widget-parent bp))
      (T "(gtk) lookup" 2000000 (gtk))
      (T "acquire of the parent (live)" 2000000 (own/acquire bxp))
      (T "get @held" 2000000 (get @held bp))
      (T "unroot! + root! in the parent" 2000000 (do (unroot! bp id) (root! bp bh [bx])))
      (T "try/catch around nil" 2000000 (try nil (catch Exception _ nil)))
      (box/remove! bx b))))
