(ns hello
  "Testing ground: a window for trying generated bindings against real GTK.
  What it shows changes with each experiment; the README is the
  documentation. Close the window to quit.

      jolt -A:dev run -m hello

  Runs as a Gtk.Application: GTK starts in `startup`, the window is built
  in `activate`, and the application quits when its last window closes."
  (:require [tapi.ownership :as own]
            [gio.application :as gio-app]
            [gobject.object :as gobject]
            [tapi.property :as prop]
            [gtk.application :as gtk-app]
            [gtk.box :as box]
            [gtk.button :as button]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(defn- make-button []
  (let [clicks (atom 0)]
    (doto (button/new-with-label "Click me")
      (widget/add-css-class! "suggested-action")
      (widget/add-css-class! "flat")
      ;; enums are keywords: GTK_ALIGN_CENTER
      (prop/set! :halign :center :valign :center :tooltip-text "Counts your clicks")
      ;; `self` is this button's own handle
      (button/connect-clicked!
       (fn [self]
         (let [n (swap! clicks inc)]
           (prop/set! self :label (str "Clicked " n (if (= 1 n) " time" " times")))))))))

(defn- activate
  "Builds the window. Runs on each activation: a second `jolt -A:dev run -m hello`
  activates this instance instead of starting another."
  [app]
  (let [b         (make-button)
        rss       (doto (button/new-from-icon-name "application-rss+xml-symbolic")
                    (widget/add-css-class! "destructive-action")
                    (button/connect-clicked!
                     (fn [self] (println "I am destructive:" (prop/get self :icon-name)))))
        container (doto (box/new :horizontal 6)
                    (box/append! b)
                    (box/append! rss)
                    (prop/set! :valign :center :halign :center))
        ;; The window handle is not kept. The application holds the window
        ;; until it is closed, so its handle (and the handlers it owns) stays
        ;; alive until then.
        w         (doto (window/new)
                    (window/set-application! app)
                    (window/set-default-size! 360 200)
                    (window/set-child! container))]
    ;; GObject functions work on any handle. Property names are keywords,
    ;; flags a set: sync-create copies the label into the title right away.
    (gobject/bind-property b :label w :title #{:sync-create})
    (gobject/connect-notify! w :title (fn [self _] (println "title:" (prop/get self :title))))
    (window/present! w)))

(defn -main [& args]
  (let [app    (doto (gtk-app/new "org.cljgi.Hello" #{})
                 (gio-app/connect-activate! activate))
        ;; argv as C wants it: the program name first
        status (gio-app/run app (cons "hello" args))]
    ;;(own/shutdown!)
    (System/exit status)))
