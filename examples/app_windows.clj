(ns app-windows
  "Example: several windows in one application.

      jolt -A:dev run -m app-windows

  Each window has \"New window\" and \"Close\". The application prints the
  number of open windows as they come and go (its `window-added` and
  `window-removed` signals), and quits by itself when the last one closes:
  each window holds the application while it is open. Running the command
  again while it is open activates this instance, which opens one more
  window, instead of starting a second process."
  (:require [tapi.ownership :as own]
            [gio.application :as gio-app]
            [gtk.application :as gtk-app]
            [gtk.box :as box]
            [gtk.button :as button]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(def ^:private opened (atom 0))   ; windows opened so far, for their titles

(defn- open-window!
  "Opens a new window belonging to `app`."
  [app]
  (let [n     (swap! opened inc)
        new   (doto (button/new-with-label "New window")
                (button/connect-clicked! (fn [_] (open-window! app))))
        close (button/new-with-label "Close")
        ;; no window handle is kept: the application holds each window
        w     (doto (window/new)
                (window/set-title! (str "Window " n))
                (window/set-default-size! 300 160)
                (window/set-child! (doto (box/new :vertical 6)
                                     (box/append! new)
                                     (box/append! close)))
                ;; last: this emits window-added, which prints the title
                (window/set-application! app))]
    ;; close! asks the window to close, as its title bar's button does
    (button/connect-clicked! close (fn [self] (window/close! (widget/root self))))
    (window/present! w)))

(defn -main [& args]
  (let [open (atom 0)                                       ; windows open now
        app  (doto (gtk-app/new "org.cljgi.AppWindows" #{})
               (gtk-app/connect-window-added!
                (fn [_ w] (println "opened" (window/title w) "-" (swap! open inc) "open")))
               (gtk-app/connect-window-removed!
                (fn [_ w] (println "closed" (window/title w) "-" (swap! open dec) "open")))
               (gio-app/connect-activate! open-window!))
        status (gio-app/run app (cons "app-windows" args))]
    (println "last window closed; the application has quit")
    (own/shutdown!)
    (System/exit status)))
