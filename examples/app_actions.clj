(ns app-actions
  "Example: application actions with keyboard shortcuts.

      jolt -A:dev run -m app-actions

  Two actions live on the application: `app.say-hello` and `app.quit`.
  Each has a shortcut (Ctrl+H, Ctrl+Q). The \"Say hello\" button is tied to
  app.say-hello by name, so clicking it and pressing Ctrl+H run the same
  code. \"Disable hello\" turns the action off, which greys out its button
  and silences its shortcut too: the action owns that state, not the button."
  (:require [tapi.ownership :as own]
            [gio.action-map :as action-map]
            [gio.application :as gio-app]
            [gio.simple-action :as action]
            [gtk.actionable :as actionable]
            [gtk.application :as gtk-app]
            [gtk.box :as box]
            [gtk.button :as button]
            [gtk.window :as window]))

(defn- add-action!
  "Adds a parameterless action `name` to `app`, running (f) when activated,
  with `accels` as its shortcuts. Returns the action."
  [app name accels f]
  (let [a (doto (action/new name nil)                     ; nil: no parameter
            (action/connect-activate! (fn [_ _param] (f))))]
    (action-map/add-action! app a)                          ; Gtk.Application is a GActionMap
    (gtk-app/set-accels-for-action! app (str "app." name) accels)
    a))

(defn -main [& args]
  (let [hello (atom nil)                                    ; the say-hello action
        app   (gtk-app/new "org.cljgi.AppActions" #{})]
    ;; startup runs once, before the first activation: the place for actions
    (gio-app/connect-startup!
     app
     (fn [app]
       (reset! hello (add-action! app "say-hello" ["<Control>h"]
                                  #(println "Hello from app.say-hello")))
       (add-action! app "quit" ["<Control>q"] #(gio-app/quit! app))
       (println "shortcuts:")
       (doseq [a (gtk-app/list-action-descriptions app)]
         (println " " a "=>" (gtk-app/get-accels-for-action app a)))))
    (gio-app/connect-activate!
     app
     (fn [app]
       (let [say     (doto (button/new-with-label "Say hello")
                       (actionable/set-action-name! "app.say-hello"))
             disable (button/new-with-label "Disable hello")
             quit    (doto (button/new-with-label "Quit")
                       (actionable/set-action-name! "app.quit"))]
         (button/connect-clicked!
          disable
          (fn [self]
            (let [on? (= "Enable hello" (button/label self))]
              (action/set-enabled! @hello on?)
              (button/set-label! self (if on? "Disable hello" "Enable hello")))))
         (doto (window/new)
           (window/set-application! app)
           (window/set-title! "Actions")
           (window/set-default-size! 320 200)
           (window/set-child! (doto (box/new :vertical 6)
                                (box/append! say)
                                (box/append! disable)
                                (box/append! quit)))
           (window/present!)))))
    (let [status (gio-app/run app (cons "app-actions" args))]
      (own/shutdown!)
      (System/exit status))))
