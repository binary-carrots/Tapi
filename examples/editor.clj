(ns editor
  "A small text editor: opens, edits and saves UTF-8 text files.

      glib-compile-resources --sourcedir=examples/editor-data examples/editor-data/editor.gresource.xml
      jolt -A:dev run -m editor [file ...]

  What the window looks like is in editor-data/window.ui; the class
  EditorWindow below says what it does. The first command compiles the UI
  file, again after each change to it.

  Each window has one text. Ctrl+N opens a new window, Ctrl+O a file,
  Ctrl+S saves, Ctrl+Shift+S saves under a new name, Ctrl+W closes the
  window and Ctrl+Q all of them. A window with unsaved changes asks before
  it closes. Undo and redo are GtkTextView's own (Ctrl+Z, Ctrl+Shift+Z).

  A file that is open already gets its window shown, not a second one, and
  one that another program changed is not overwritten without asking.

  Files are read and written without blocking the window. GTK's
  asynchronous functions come in pairs: `load-contents-async!` takes a
  function to call when it is done, and that calls `load-contents-finish`
  for the result, or the exception.

  The size of the last window is kept in a key file (GKeyFile) in the
  user's configuration folder."
  (:require [tapi.action :as action]
            [tapi.class :as class]
            [tapi.ownership :as own]
            [tapi.resource :as resource]
            [adw.alert-dialog :as alert]
            [adw.application :as adw-app]
            [adw.application-window :as adw-app-window]
            [adw.toast :as toast]
            [adw.toast-overlay :as toast-overlay]
            [adw.window-title :as window-title]
            [gio.application :as gio-app]
            [gio.file :as file]
            [gio.file-info :as file-info]
            [glib.functions.utils :as utils]
            [glib.key-file :as key-file]
            [gtk.application :as gtk-app]
            [gtk.file-dialog :as file-dialog]
            [gtk.text-buffer :as buffer]
            [gtk.text-view :as view]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(resource/register! "examples/editor-data/editor.gresource")

;; ---------------------------------------------------------------------------
;; Text and files

(defn decode
  "The text of UTF-8 `contents` (a byte-array). Throws for anything else:
  shown with replacement characters, it would be saved damaged."
  [contents]
  (let [text (String. ^bytes contents "UTF-8")]
    (when-not (java.util.Arrays/equals ^bytes contents (.getBytes text "UTF-8"))
      (throw (ex-info "This is not a UTF-8 text file" {:type ::not-text})))
    (when (some zero? contents)
      (throw (ex-info "This is not a text file" {:type ::not-text})))
    text))

(defn load-text!
  "Reads `f`, then calls (done text etag) or (failed exception). The etag
  stands for this version of the file; see `save-text!`."
  [f done failed]
  (file/load-contents-async! f
    (fn [f result]
      (when-let [[text etag] (try
                               (let [[_ contents etag] (file/load-contents-finish f result)]
                                 [(decode contents) etag])
                               (catch Exception e (failed e) nil))]
        (done text etag)))))

(defn save-text!
  "Writes `text` to `f`, then calls (done etag) or (failed exception). With
  the `etag` of the version it replaces, it fails with
  :g-io-error/wrong-etag if the file has changed since; with nil it overwrites whatever is there."
  [f text etag done failed]
  (file/replace-contents-async! f text etag false #{}
    (fn [f result]
      (when-let [[_ etag] (try (file/replace-contents-finish f result)
                               (catch Exception e (failed e) nil))]
        (done etag)))))

(defn- error
  "Which C error exception `e` is: G_IO_ERROR_WRONG_ETAG is
  :g-io-error/wrong-etag."
  [e]
  (:error (ex-data e)))

;; ---------------------------------------------------------------------------
;; The window's size, in a key file

(defn- settings-file []
  (str (utils/user-config-dir) "/tapi-editor.ini"))

(defn- saved-size []
  (let [k (key-file/new)]
    (try
      (key-file/load-from-file k (settings-file) #{})
      [(key-file/get-integer k "window" "width") (key-file/get-integer k "window" "height")]
      (catch Exception _ [720 560]))))      ; none yet

(defn- save-size! [win]
  (let [[width height] (window/get-default-size win)]
    (try
      (doto (key-file/new)
        (key-file/set-integer! "window" "width" width)
        (key-file/set-integer! "window" "height" height)
        (key-file/save-to-file (settings-file)))
      (catch Exception e (println "The window's size was not saved:" (ex-message e))))))

;; ---------------------------------------------------------------------------
;; An EditorWindow. `self` is one; its children come from the UI file, and
;; its state has:
;;   :file    where the text is saved, nil until it is
;;   :etag    the version of that file the text was read from or saved as
;;   :opening the file being read
;;   :saving  nil, or while a save runs :saving, or :then-close when the
;;            window was closed meanwhile

(declare new-window!)

(defn file-of [self] (:file @(class/state self)))

(defn text [self]
  (let [[start end] (buffer/get-bounds (:buffer self))]
    (buffer/get-text (:buffer self) start end true)))

(defn- document-name [self]
  (if-let [f (file-of self)] (file/basename f) "Untitled"))

(defn- show-title! [{:keys [title buffer] :as self}]
  (let [shown (str (when (buffer/modified? buffer) "• ") (document-name self))]
    (window-title/set-title! title shown)
    (window-title/set-subtitle! title (or (some-> (file-of self) file/parent file/path) ""))
    (window/set-title! self shown)))          ; for the task switcher

(defn- tell! [self message]
  (toast-overlay/add-toast! (:toasts self) (toast/new message)))

(defn open-in!
  "Shows `f` in window `self`, replacing what it has."
  [{:keys [buffer] :as self} f]
  (swap! (class/state self) assoc :opening f)
  (load-text! f
    (fn [text etag]
      (swap! (class/state self) assoc :file f :etag etag :opening nil)
      ;; not something Ctrl+Z may take back
      (doto buffer
        (buffer/begin-irreversible-action!)
        (buffer/set-text! text -1)
        (buffer/end-irreversible-action!)
        (buffer/place-cursor! (buffer/get-start-iter buffer))
        (buffer/set-modified! false))
      (show-title! self))
    (fn [e]
      (swap! (class/state self) assoc :opening nil)
      (tell! self (str "Could not open " (file/basename f) ": " (ex-message e))))))

(declare ask-before-overwriting!)

(defn save-as!
  "Saves the text of `self` to `f`, then calls `saved`. `etag` as for
  `save-text!`."
  [{:keys [buffer] :as self} f etag saved]
  ;; before the write, not after: what is typed meanwhile is unsaved
  (let [state    (class/state self)
        contents (text self)]
    (buffer/set-modified! buffer false)
    (swap! state assoc :saving :saving)
    (save-text! f contents etag
      (fn [etag]
        (let [[was] (swap-vals! state assoc :saving nil :file f :etag etag)]
          (show-title! self)
          (saved)
          (when (= :then-close (:saving was)) (window/close! self))))
      (fn [e]
        (swap! state assoc :saving nil)
        (buffer/set-modified! buffer true)
        (if (= :g-io-error/wrong-etag (error e))
          (ask-before-overwriting! self f saved)
          (tell! self (str "Could not save: " (ex-message e))))))))

;; ---------------------------------------------------------------------------
;; Dialogs

(defn- chosen
  "The file a dialog answered, or nil when it was dismissed, which GTK
  reports as an error."
  [finish dialog result]
  (try (finish dialog result)
       (catch Exception e
         (when-not (#{:gtk-dialog-error/dismissed :gtk-dialog-error/cancelled} (error e))
           (throw e)))))

(defn- ask-where-to-save! [self saved]
  (doto (file-dialog/new)
    (file-dialog/set-initial-name! (if (file-of self) (document-name self) "Untitled.txt"))
    (file-dialog/save! self (fn [dialog result]
                              (when-let [f (chosen file-dialog/save-finish dialog result)]
                                (save-as! self f nil saved))))))

(defn- save! [self saved]
  (if-let [f (file-of self)]
    (save-as! self f (:etag @(class/state self)) saved)
    (ask-where-to-save! self saved)))

(defn- ask-before-overwriting! [self f saved]
  (doto (alert/new "File Changed on Disk"
                    (str "“" (file/basename f) "” was changed by another program since you opened it."
                         " Overwriting it loses those changes."))
    (alert/add-response! "cancel" "Cancel")
    (alert/add-response! "overwrite" "Overwrite")
    (alert/set-response-appearance! "overwrite" :destructive)
    (alert/set-default-response! "cancel")
    (alert/set-close-response! "cancel")
    (alert/choose! self (fn [dialog result]
                          (when (= "overwrite" (alert/choose-finish dialog result))
                            (save-as! self f nil saved))))))

(defn- ask-before-closing! [self]
  (doto (alert/new "Save Changes?"
                    (str "“" (document-name self) "” has changes that will be lost if you do not save them."))
    (alert/add-response! "cancel" "Cancel")
    (alert/add-response! "discard" "Discard")
    (alert/add-response! "save" "Save")
    (alert/set-response-appearance! "discard" :destructive)
    (alert/set-response-appearance! "save" :suggested)
    (alert/set-default-response! "save")
    (alert/set-close-response! "cancel")      ; Escape
    (alert/choose! self (fn [dialog result]
                          (case (alert/choose-finish dialog result)
                            "save"    (save! self #(window/destroy! self))
                            "discard" (window/destroy! self)
                            nil)))))

(defn- untouched? [self]
  (and (nil? (file-of self))
       (nil? (:opening @(class/state self)))
       (not (buffer/modified? (:buffer self)))))

(declare EditorWindow)

(defn- file-id
  "What identifies `f` on disk, whichever path leads to it (a symbolic
  link); nil if it does not exist."
  [f]
  (try (file-info/get-attribute-string (file/query-info f "id::file" #{}) "id::file")
       (catch Exception _ nil)))

(defn- same-file? [a b]
  (or (file/equal a b)
      (let [id (file-id a)] (and (some? id) (= id (file-id b))))))

(defn- window-with
  "The window that has file `f`, or is opening it; nil if none."
  [app f]
  (first (for [w (gtk-app/windows app)
               :when (class/instance? EditorWindow w)
               :let [{:keys [file opening]} @(class/state w)]
               :when (some #(same-file? f %) (remove nil? [file opening]))]
           w)))

(defn open!
  "Shows `f`: in the window that has it, else in `self` if that is empty
  (it may be nil), else in a new one."
  [app self f]
  (if-let [w (window-with app f)]
    (window/present! w)
    (open-in! (if (and self (untouched? self)) self (new-window! app)) f)))

(defn- ask-what-to-open! [self]
  (doto (file-dialog/new)
    (file-dialog/open! self (fn [dialog result]
                              (when-let [f (chosen file-dialog/open-finish dialog result)]
                                (open! (window/application self) self f))))))

;; ---------------------------------------------------------------------------
;; The class. The UI file names the two handlers; like C's, they get the
;; object that emitted the signal, then the window

(defn- on-close-request
  "Whether the window must stay open for now: GTK asks before it closes one."
  [self _]
  (save-size! self)
  (cond
    (:saving @(class/state self))      (do (swap! (class/state self) assoc :saving :then-close) true)
    (buffer/modified? (:buffer self))  (do (ask-before-closing! self) true)
    :else                              false))

(defn- on-modified-changed [_buffer self]
  (show-title! self))

(class/defclass EditorWindow
  "A window with one text, and the file it is saved in."
  {:parent    (adw-app-window/gtype)
   :type-name "EditorWindow"
   :template  "/org/cljgi/Editor/window.ui"
   :children  {:title     (window-title/gtype)
               :toasts    (toast-overlay/gtype)
               :text-view (view/gtype)
               :buffer    (buffer/gtype)}
   :callbacks {:on-close-request    on-close-request
               :on-modified-changed on-modified-changed}
   ;; class actions: each gets the window it runs for. Actions installed
   ;; on the window itself, capturing it, would keep every closed window
   ;; alive (README, "Cycles through C").
   :actions   {:win {:open    ask-what-to-open!
                     :save    #(save! % (fn []))
                     :save-as #(ask-where-to-save! % (fn []))
                     :close   window/close!}}})

(defn new-window!
  "Opens an empty window, and answers it."
  [app]
  (let [[width height] (saved-size)
        self (doto (class/new EditorWindow)
               (window/set-application! app)
               (window/set-default-size! width height))]
    (show-title! self)
    (window/present! self)
    (widget/grab-focus (:text-view self))
    self))

;; ---------------------------------------------------------------------------
;; The application

(defn- start-up! [app]
  (action/install! app
    {:new  {:accels ["<Control>n"] :on-activate #(new-window! app)}
     ;; each window asks for its own changes; the last one closed ends the application
     :quit {:accels ["<Control>q"] :on-activate #(run! window/close! (gtk-app/windows app))}})
  ;; shortcuts for the windows' class actions
  (doseq [[nm accels] {"win.open" ["<Control>o"] "win.save" ["<Control>s"]
                       "win.save-as" ["<Control><Shift>s"] "win.close" ["<Control>w"]}]
    (gtk-app/set-accels-for-action! app nm accels)))

(defn make-app
  "`flags` besides :handles-open, with which GApplication hands the files
  of the command line, or a file manager, to the `open` signal."
  [flags]
  (doto (adw-app/new "org.cljgi.Editor" (conj flags :handles-open))
    (gio-app/connect-startup! start-up!)
    (gio-app/connect-activate! (fn [app] (new-window! app)))
    (gio-app/connect-open! (fn [app files _hint]
                             (doseq [f files] (open! app nil f))))))

(defn -main [& args]
  (let [status (gio-app/run (make-app #{}) (cons "editor" args))]
    (own/shutdown!)
    (System/exit status)))
