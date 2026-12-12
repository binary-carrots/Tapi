(ns hello-repl
  "Experiment: hello.clj, live-reloadable from a REPL. Opens a window with a
  button, using only the generated bindings (gtk.window, gtk.button,
  gtk.widget). Click the button to count clicks; close the window to quit.

      jolt -A:dev run -m hello-repl

  From a REPL (`jolt nrepl-server`), load this file and the window opens.
  Edit `make-button` or `build!`, load the file again, and the open window
  is rebuilt with the change. Closing it there does not quit; the next load
  opens a new one.

  GTK's main loop runs on its own thread so the REPL stays free. GTK calls
  must happen on that thread, so `on-gtk` hands it a function to run
  (g_idle_add). There is no tapi.main or generated Gtk.Application yet, so
  this calls gtk_init and runs the main loop by hand."
  (:require [jolt.ffi :as ffi]
            [gtk.button :as button]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(ffi/defcfn ^:private gtk-init "gtk_init" [] :void)
(ffi/defcfn ^:private main-iteration "g_main_context_iteration" [:pointer :int] :int
  :blocking)   ; it waits for events while the REPL thread runs
(ffi/defcfn ^:private idle-add "g_idle_add" [:pointer :pointer] :uint)

;; ---------------------------------------------------------------------------
;; The UI: edit these and reload

(defn- make-button []
  (let [clicks (atom 0)]
    (doto (button/new-with-label "Click me")
      ;; Widget functions, called on the button's handle
      (widget/add-css-class! "suggested-action")
      (widget/add-css-class! "pill")
      (widget/set-margin-top! 48)
      (widget/set-margin-bottom! 48)
      (widget/set-margin-start! 48)
      (widget/set-margin-end! 48)
      (widget/set-tooltip-text! "Counts your clicks")
      ;; `self` is this button's own handle
      (button/connect-clicked!
       (fn [self]
         (let [n (swap! clicks inc)]
           (button/set-label! self (str "Clicked " n (if (= 1 n) " time" " times")))))))))

(defn- build! [win]
  (doto win
    (window/set-title! "Hello from reloaded window")
    (window/set-child! (make-button))))

;; ---------------------------------------------------------------------------
;; Plumbing: GTK on its own thread, the window kept across reloads

(defonce ^:private queue (atom []))   ; functions waiting for the GTK thread

(defonce ^:private run-queue
  ;; GSourceFunc: returning 0 removes the idle source. Exceptions must not reach C.
  (ffi/foreign-callable
   (fn [_]
     (let [[fs _] (swap-vals! queue empty)]
       (doseq [f fs]
         (try (f) (catch Exception e (println "hello-repl:" (ex-message e))))))
     0)
   [:pointer] :int :collect-safe))

(defn- on-gtk [f]
  (swap! queue conj f)
  (idle-add run-queue 0))

(defonce ^:private gtk-thread
  (future
    (gtk-init)
    (while true
      (main-iteration 0 1))))   ; 0 = default main context; 1 = block until something happens

(defonce ^:private win (atom nil))
(defonce ^:private closed (promise))

(defn- show! []
  (when-not @win
    (reset! win (doto (window/new)
                  (window/set-default-size! 360 300)
                  (window/connect-close-request!
                   ;; false lets GTK go on and destroy the window
                   (fn [_] (reset! win nil) (deliver closed true) false)))))
  (window/present! (build! @win)))

(on-gtk show!)   ; on every load: open the window, or rebuild it

(defn -main [& _]
  @closed
  (System/exit 0))
