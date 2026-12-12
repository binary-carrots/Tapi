(ns it.background
  "A future works while the application runs: g_application_run is declared
  :blocking, so Jolt can collect garbage on the future's thread while GTK
  waits for events. Without that this test hangs. Needs a display:

      xvfb-run -a jolt -A:dev run -m it.background"
  (:require [gio.application :as gio-app]
            [glib.functions.main :as glib]
            [gtk.application :as gtk-app]
            [gtk.window :as window]))

(defn- work
  "Allocates enough to need several collections."
  []
  (reduce + (map #(count (str % "xxxxxxxx")) (range 3000000))))

(defn -main [& _]
  (let [result (atom nil)
        app    (doto (gtk-app/new "org.cljgi.Background" #{})
                 (gio-app/connect-activate!
                  (fn [app]
                    (doto (window/new)
                      (window/set-application! app)
                      (window/present!))
                    (glib/timeout-add-seconds
                     20 (fn [] (println "timed out") (gio-app/quit! app) false))
                    (future
                      (let [n (work)]
                        (glib/idle-add
                         (fn []
                           (reset! result n)
                           (gio-app/quit! app)
                           false)))))))
        _      (gio-app/run app ["background"])
        ok?    (= 43888890 @result)]
    (println (if ok? "PASS" "FAIL") "a future finishes and hands its result to the main loop")
    (println (format "\n1 checks, %d failed" (if ok? 0 1)))
    (System/exit (if ok? 0 1))))
