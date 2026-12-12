(ns bench
  "The five operations of dev/bench_c.c through Tapi, plus connecting a
  handler. Best of 3. Run: jolt -A:dev run -m bench"
  (:require [jolt.ffi :as ffi]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [gtk.widget :as widget]
            [gtk.button :as button]
            [gtk.box :as box]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn g-signal-emit-by-name "g_signal_emit_by_name" [:pointer :string] :void)

(defmacro T [label n & body]
  `(do (dotimes [_# 1000] ~@body)
       (let [best# (apply min (for [_# (range 3)]
                                (let [t0# (System/nanoTime)]
                                  (dotimes [_# ~n] ~@body)
                                  (/ (double (- (System/nanoTime) t0#)) ~n))))]
         (println (format "%-28s %10.1f ns" ~label best#)))))

(defn -main [& _]
  (gtk-init)
  (own/claim-main-thread!)
  (let [b  (button/new-with-label "x")
        bx (box/new :vertical 0)
        counter (atom 0)
        p (obj/ptr b)]
    (T "setter (set_margin_top)" 2000000 (widget/set-margin-top! b 3))
    (T "getter (get_margin_top)" 2000000 (widget/margin-top b))
    (T "new button + free" 200000 (button/new-with-label "y"))
    (own/collect!)
    ;; handles are freed by the collector: count that too, as for gjs
    (let [t0 (System/nanoTime)]
      (dotimes [_ 200000] (button/new-with-label "y"))
      (own/collect!) (own/collect!)
      (println (format "%-28s %10.1f ns" "  (incl. collection)"
                       (/ (double (- (System/nanoTime) t0)) 200000))))
    (button/connect-clicked! b (fn [_] (swap! counter inc)))
    (T "emit clicked -> handler" 1000000 (g-signal-emit-by-name p "clicked"))
    (T "append + remove child" 200000 (do (box/append! bx b) (box/remove! bx b)))
    (let [x (button/new-with-label "z")]
      (T "connect clicked" 20000 (button/connect-clicked! x (fn [_] nil))))))
