(ns adw-toast
  "Example: a libadwaita application that shows toasts.

      jolt -A:dev run -m adw-toast

  An Adw.ApplicationWindow holds a ToolbarView: a HeaderBar on top, and a
  StatusPage inside a ToastOverlay as content. \"Send\" shows a toast with an
  Undo button; Undo brings the message back with a toast of its own. Toasts
  dismiss themselves after a few seconds, which the terminal reports.

  Adw.Application sets libadwaita up in its own startup, so there is
  nothing to initialise by hand."
  (:require [tapi.ownership :as own]
            [adw.application :as adw-app]
            [adw.application-window :as adw-app-window]
            [adw.header-bar :as header-bar]
            [adw.status-page :as status-page]
            [adw.toast :as toast]
            [adw.toast-overlay :as toast-overlay]
            [adw.toolbar-view :as toolbar-view]
            [gio.application :as gio-app]
            [gtk.button :as button]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(def ^:private sent (atom 0))   ; messages sent and not undone

(defn- show-toast!
  "Shows `title` on `overlay`. With `undo`, the toast gets an Undo button
  that calls it."
  [overlay title & [undo]]
  (let [t (doto (toast/new title)
            (toast/set-timeout! 3)                          ; seconds
            (toast/connect-dismissed! (fn [self] (println "dismissed:" (toast/title self)))))]
    (when undo
      (doto t
        (toast/set-button-label! "Undo")
        (toast/connect-button-clicked! (fn [_] (undo)))))
    (toast-overlay/add-toast! overlay t)))

(defn- status-text []
  (str @sent " message" (when (not= 1 @sent) "s") " sent"))

(defn- activate [app]
  (let [page    (doto (status-page/new)
                  (status-page/set-icon-name! "mail-send-symbolic")
                  (status-page/set-title! "Toasts")
                  (status-page/set-description! (status-text)))
        overlay (doto (toast-overlay/new)
                  (toast-overlay/set-child! page))
        send    (doto (button/new-with-label "Send")
                  (widget/add-css-class! "pill")
                  (widget/add-css-class! "suggested-action")
                  (widget/set-halign! :center))
        refresh #(status-page/set-description! page (status-text))]
    (button/connect-clicked!
     send
     (fn [_]
       (swap! sent inc)
       (refresh)
       (show-toast! overlay "Message sent"
                    (fn []
                      (swap! sent dec)
                      (refresh)
                      (show-toast! overlay "Message restored to drafts")))))
    (status-page/set-child! page send)
    (doto (adw-app-window/new app)
      (adw-app-window/set-content! (doto (toolbar-view/new)
                                 (toolbar-view/add-top-bar! (header-bar/new))
                                 (toolbar-view/set-content! overlay)))
      (window/set-title! "Toasts")
      (window/set-default-size! 420 480)
      (window/present!))))

(defn -main [& args]
  (let [app    (doto (adw-app/new "org.cljgi.AdwToast" #{})
                 (gio-app/connect-activate! activate))
        status (gio-app/run app (cons "adw-toast" args))]
    (own/shutdown!)
    (System/exit status)))
