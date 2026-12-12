(ns size-probe
  (:require [jolt.ffi :as ffi] [gtk.button :as button] [gtk.box :as box]))
(ffi/defcfn gtk-init "gtk_init" [] :void)
(defn -main [& _]
  (gtk-init)
  (let [b (button/new-with-label "x")]
    (button/connect-clicked! b (fn [_] (println "clicked")))
    (box/append! (box/new :vertical 0) b)))
