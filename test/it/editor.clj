(ns it.editor
  "The editor example driven through a running application: open from the
  command line, edit, save, errors, closing with unsaved changes. Needs a
  display:

      xvfb-run -a jolt -A:dev run -m it.editor"
  (:require [editor :as editor]
            [jolt.ffi :as ffi]
            [clojure.string :as str]
            [tapi.callback :as callback]
            [tapi.class :as class]
            [tapi.object :as obj]
            [tapi.ownership]
            [tapi.signal :as signal]
            [adw.application-window :as adw-app-window]
            [adw.alert-dialog :as alert]
            [adw.dialog]
            [gio.application :as gio-app]
            [gio.file :as file]
            [glib.functions.main :as main]
            [gtk.application :as gtk-app]
            [gtk.button :as button]
            [gtk.text-buffer :as buffer]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(ffi/defcfn emit "g_signal_emit_by_name" [:pointer :string] :void)
(ffi/defcfn set-env "g_setenv" [:string :string :int] :int)

(def results (atom []))
(defn check [label ok? & [detail]]
  (swap! results conj (boolean ok?))
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(def errors (atom []))
(reset! callback/on-error (fn [what e] (swap! errors conj [what (ex-message e)])))
(reset! signal/on-error (fn [what e] (swap! errors conj [what (ex-message e)])))

(def dir (str (System/getProperty "java.io.tmpdir") "/tapi-editor-test"))
(defn path [n] (file/new-for-path (str dir "-" n)))
(defn write! [n contents] (file/replace-contents (path n) contents nil false #{}) (path n))
(defn contents [n] (String. (second (file/load-contents (path n))) "UTF-8"))

(ffi/defcfn g-weak "g_object_add_weak_pointer" [:pointer :pointer] :void)
(defn track [p] (let [s (ffi/alloc :pointer)] (ffi/write s :pointer p) (g-weak p s) s))

(def docs (atom []))          ; every window the editor opens
(def weak (atom []))          ; each one's weak pointer: nulled once finalized
(alter-var-root #'editor/new-window!
                (fn [f] (fn [app] (let [d (f app)]
                                    (swap! docs conj d) (swap! weak conj (track (obj/ptr d)))
                                    d))))

(def mine (atom nil))         ; the text of the first window
(defn title [d] (window/title d))
(defn type! [d s] (buffer/insert-at-cursor! (:buffer d) s -1))
(defn act! [d n] (widget/activate-action d (str "win." n) nil))
(defn dialog [d] (adw-app-window/visible-dialog d))
(defn answer!
  "Clicks the button labelled `label` in the dialog of window `d`."
  [d label]
  (let [below (fn below [w] (cons w (mapcat below (take-while some? (iterate widget/next-sibling (widget/first-child w))))))
        b     (first (filter #(and (= "GtkButton" (obj/type-name %)) (= label (button/label %))) (below (dialog d))))]
    (if b (emit (obj/ptr b) "clicked") (check (str "the dialog has a button " label) false))))
(defn open? [app d] (some #(identical? d %) (gtk-app/windows app)))

;; [what ready? then]: each step waits for the one before to show its effect
(defn steps [app]
  (let [d #(first @docs)
        e #(second @docs)]
    [["the file on the command line is opened" #(= "Zażółć\nline 2" (editor/text (d)))
      (fn [] (check "the title is the file's name, unmarked" (= "tapi-editor-test-a.txt" (title (d))) (title (d)))
             (type! (d) "new "))]
     ["an edit marks the title" #(str/starts-with? (title (d)) "• ")
      (fn [] (act! (d) "save") (type! (d) "during "))]
     ["saved, as it was when Save was chosen" #(= "new Zażółć\nline 2" (contents "a.txt"))
      (fn [] (check "what was typed meanwhile is unsaved" (buffer/modified? (:buffer (d))))
             (act! (d) "save"))]
     ["saved again" #(and (not (buffer/modified? (:buffer (d)))) (= "new during Zażółć\nline 2" (contents "a.txt")))
      (fn [] (editor/open-in! (d) (write! "b.bin" (byte-array [72 -1 0 105]))))]
     ["a file that is not text is refused" #(some? (widget/last-child (:toasts (d))))
      (fn [] (check "and the document stays" (= "new during Zażółć\nline 2" (editor/text (d))))
             (editor/open! app (d) (path "a.txt"))
             (check "a file open already gets no second window" (= 1 (count (gtk-app/windows app))))
             (java.nio.file.Files/createSymbolicLink (java.nio.file.Paths/get (str dir "-link.txt") (into-array String []))
                                                     (java.nio.file.Paths/get (str dir "-a.txt") (into-array String []))
                                                     (into-array java.nio.file.attribute.FileAttribute []))
             (editor/open! app nil (path "link.txt"))
             (check "nor through a symbolic link" (= 1 (count (gtk-app/windows app))))
             (write! "a.txt" "from elsewhere")
             (type! (d) "mine ")
             (act! (d) "save"))]
     ["saving a file changed on disk asks" #(some? (dialog (d)))
      (fn [] (check "and writes nothing" (= "from elsewhere" (contents "a.txt")))
             (check "the text is still unsaved" (buffer/modified? (:buffer (d))))
             (reset! mine (editor/text (d)))
             (answer! (d) "Overwrite"))]
     ["told to overwrite, it does" #(= @mine (contents "a.txt"))
      (fn [] (type! (d) "more ") (act! (d) "save"))]
     ["and the next save does not ask" #(and (not (buffer/modified? (:buffer (d)))) (= (editor/text (d)) (contents "a.txt")))
      (fn [] (editor/new-window! app))]
     ["a second window" #(= 2 (count (gtk-app/windows app)))
      (fn [] (type! (e) "draft") (window/close! (e)))]
     ["closing it with unsaved changes asks" #(some? (dialog (e)))
      (fn [] (check "and it stays open" (open? app (e)))
             (alert/connect-response! (dialog (e)) (fn [& _] nil))
             (adw.dialog/close (dialog (e))))]
     ["cancelled: still open, still unsaved" #(and (nil? (dialog (e))) (open? app (e)))
      (fn [] (editor/save-as! (e) (file/new-for-path "/nonexistent/x.txt") nil #(check "never saved" false)))]
     ["a save that fails leaves it unsaved" #(and (nil? (:saving @(class/state (e)))) (buffer/modified? (:buffer (e))))
      (fn [] (editor/save-as! (e) (path "c.txt") nil (fn []))
             (window/close! (e)))]
     ["closed while saving: written, then closed" #(not (open? app (e)))
      (fn [] (check "the file is complete" (= "draft" (contents "c.txt")))
             (editor/new-window! app))]
     ["a third window" #(= 3 (count @docs))
      (fn [] (type! (last @docs) "thrown away") (window/close! (last @docs)))]
     ["asked about it" #(some? (dialog (last @docs)))
      (fn [] (answer! (last @docs) "Discard"))]
     ["Discard closes it" #(not (open? app (last @docs)))
      (fn [] (type! (d) "last ") (reset! mine (editor/text (d))) (window/close! (d)))]
     ["asked about the first one" #(some? (dialog (d)))
      ;; the application ends with its last window, so keep one to look from
      (fn [] (editor/new-window! app) (answer! (d) "Save"))]
     ["Save writes it, then closes" #(and (= @mine (contents "a.txt")) (not (open? app (d))))
      (fn [] (widget/activate-action (last @docs) "app.quit" nil))]]))

(defn run-steps! [app]
  (let [todo (atom (steps app)) since (atom 0)]
    (main/timeout-add 20
      (fn []
        (let [[what ready? then] (first @todo)]
          (cond
            (nil? what) false
            (try (ready?) (catch Exception _ false))
            (do (check what true) (swap! todo rest) (reset! since 0)
                (then) true)
            (> (swap! since inc) 250)
            (do (check what false {:titles (mapv title @docs) :errors @errors}) (gio-app/quit! app) false)
            :else true))))))

(set-env "XDG_CONFIG_HOME" (System/getProperty "java.io.tmpdir") 1)
(write! "a.txt" "Zażółć\nline 2")
(let [app    (editor/make-app #{:non-unique})
      _      (gio-app/connect-open! app (fn [app files hint]
                                          (check "open: the files as a vector of handles" (= ["tapi-editor-test-a.txt"] (mapv file/basename files)))
                                          (run-steps! app)))
      status (gio-app/run app ["editor" (str dir "-a.txt")])]
  (check "quit ends the application" (zero? status))
  ;; the test lets its windows go: each must be freed, its class actions,
  ;; template callbacks and handlers with it
  (reset! docs []) (reset! mine nil)
  (tapi.ownership/claim-main-thread!)     ; the loop is over; this thread is still GTK's
  (loop [i 0] (when (and (< i 20) (pos? (tapi.ownership/collect!))) (recur (inc i))))
  (check "every closed window is freed"
         (every? #(ffi/null? (ffi/read % :pointer)) @weak)
         (mapv #(not (ffi/null? (ffi/read % :pointer))) @weak))
  (check "no handler threw" (empty? @errors) @errors)
  (doseq [n ["link.txt" "a.txt" "b.bin" "c.txt"]] (try (file/delete (path n)) (catch Exception _ nil)))
  (let [n (count @results) bad (count (remove true? @results))]
    (println (format "\n%d checks, %d failed" n bad))
    (System/exit (if (zero? bad) 0 1))))
