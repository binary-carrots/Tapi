(ns it.late-gtk
  "GTK loaded after the first GObjects were made, as happens at a REPL that
  starts with Gio: Jolt loads libgtk on the first require of a tapi/gtk
  namespace. Core looks GTK up at run time and must not remember that it was
  missing. Needs a display, and a process of its own:

      xvfb-run -a jolt -A:dev run -m it.late-gtk"
  (:require [jolt.ffi :as ffi]
            [gio.simple-action :as simple-action]
            [tapi.class :as class]
            [tapi.object :as obj]
            [tapi.ownership :as own]))

(def results (atom []))
(defn check [label ok?]
  (swap! results conj (boolean ok?))
  (println (if ok? "PASS" "FAIL") label))

(defn- gtk-loaded? [] (some? (ffi/find-symbol "gtk_widget_get_type")))

(defn -main [& _]
  (check "GTK is not loaded by core" (not (gtk-loaded?)))
  (check "a GObject works without it" (some? (simple-action/new "x" nil)))
  (check "nor does tapi.class know widgets yet" (nil? (#'class/widget-type)))
  (require 'gtk.box 'gtk.button)
  (check "requiring gtk.box loads GTK" (gtk-loaded?))
  ((ffi/foreign-fn "gtk_init" [] :void))
  (own/claim-main-thread!)
  (let [box    ((resolve 'gtk.box/new) :vertical 0)
        button ((resolve 'gtk.button/new-with-label) "x")]
    ((resolve 'gtk.box/append!) box button)
    (check "a child its parent holds is a plain global root, as in other bindings"
           (contains? @@#'own/strong (obj/ptr button))))
  (check "tapi.class knows widgets now" (some? (#'class/widget-type)))
  (let [bad (count (remove true? @results))]
    (println (format "\n%d checks, %d failed" (count @results) bad))
    (System/exit (if (zero? bad) 0 1))))
