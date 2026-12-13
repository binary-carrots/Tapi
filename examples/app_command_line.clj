(ns app-command-line
  "Example: an application that handles its own command line.

      jolt -A:dev run -m app-command-line hello world     # prints its arguments, exits 0
      jolt -A:dev run -m app-command-line --window        # opens a window and stays
      jolt -A:dev run -m app-command-line fail            # exits with status 3

  With `:handles-command-line`, GApplication calls `command-line` instead of
  `activate`, with the arguments in a Gio.ApplicationCommandLine. The
  handler's return value is the exit status.

  The arguments are handed to the first running instance: run the command
  again while a window is open, and the open instance handles it
  (`is-remote?` is true), printing in the first terminal, and the second
  process exits with the status the handler returned."
  (:require [tapi.ownership :as own]
            [gio.application :as gio-app]
            [gio.application-command-line :as cmdline]
            [gtk.application :as gtk-app]
            [gtk.button :as button]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(defn- open-window! [app]
  (let [b (button/new-with-label "Close")
        w (doto (window/new)
            (window/set-application! app)
            (window/set-title! "Command line")
            (window/set-default-size! 300 120)
            (window/set-child! b))]
    (button/connect-clicked! b (fn [self] (window/close! (widget/root self))))
    (window/present! w)))

(defn- command-line
  "Handles one command line. Returns the exit status."
  [app cl]
  (let [[program & args] (cmdline/arguments cl)           ; argv, program name first
        status           (cond
                           (some #{"fail"} args)     3
                           (some #{"--window"} args) (do (open-window! app) 0)
                           :else                     0)]
    (println "program:" program)
    (println "args:   " (vec args))
    (println "cwd:    " (cmdline/cwd cl))
    (println "remote: " (cmdline/is-remote? cl))
    ;; Answer a remote caller now. GLib replies when the command line object
    ;; is finalized, and our handle keeps it alive until it is collected, so
    ;; without done! the second process would wait for a garbage collection.
    ;; This is what GLib asks of garbage-collected languages: done! "is
    ;; automatically called when the object is disposed — so you can omit
    ;; the call in non-garbage collected languages". See the README,
    ;; "Objects that do something when finalized".
    (doto cl
      (cmdline/set-exit-status! status)
      (cmdline/done!))
    status))

(defn -main [& args]
  (let [app    (doto (gtk-app/new "org.cljgi.AppCommandLine" #{:handles-command-line})
                 (gio-app/connect-command-line! command-line))
        status (gio-app/run app (cons "app-command-line" args))]
    (own/shutdown!)
    (System/exit status)))
