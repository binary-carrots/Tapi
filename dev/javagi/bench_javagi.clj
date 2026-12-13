(ns bench-javagi
  "The operations of dev/bench.clj through java-gi, called from Clojure on the
  JVM. Best of 3, the same counts and warm-up as dev/bench.clj.

      cd dev/javagi && clojure -M:run"
  (:import [org.gnome.gtk Gtk Button Button$ClickedCallback Box Orientation]
           [org.gnome.glib MainContext]))

(set! *warn-on-reflection* true)

(defmacro T [label n & body]
  `(do (dotimes [_# 1000] ~@body)
       (let [best# (apply min (for [_# (range 3)]
                                (let [t0# (System/nanoTime)]
                                  (dotimes [_# ~n] ~@body)
                                  (/ (double (- (System/nanoTime) t0#)) ~n))))]
         (println (format "%-28s %10.1f ns" ~label best#)))))

(defn- collect!
  "Collects, then lets the main context run what java-gi queued (it drops
  GObject references from its cleaner)."
  []
  (dotimes [_ 2]
    (System/gc)
    (Thread/sleep 50)
    (while (.iteration (MainContext/default_) false))))

(defn -main [& _]
  (Gtk/init)
  (let [^Button b (Button/withLabel "x")
        ^Box bx   (Box. Orientation/VERTICAL 0)
        counter   (long-array 1)]
    (T "setter (set_margin_top)" 2000000 (.setMarginTop b 3))
    (T "getter (get_margin_top)" 2000000 (.getMarginTop b))
    (T "new button + free" 200000 (Button/withLabel "y"))
    (collect!)
    (let [t0 (System/nanoTime)]
      (dotimes [_ 200000] (Button/withLabel "y"))
      (collect!)
      (println (format "%-28s %10.1f ns" "  (incl. collection)"
                       (/ (double (- (System/nanoTime) t0)) 200000))))
    (.onClicked b (reify Button$ClickedCallback
                    (run [_] (aset counter 0 (inc (aget counter 0))))))
    (T "emit clicked -> handler" 1000000 (.emitClicked b))
    (T "append + remove child" 200000 (do (.append bx b) (.remove bx b)))
    (let [^Button x (Button/withLabel "z")]
      (T "connect clicked" 20000 (.onClicked x (reify Button$ClickedCallback (run [_] nil)))))
    (println "handler ran" (aget counter 0) "times")
    (shutdown-agents)
    (System/exit 0)))
