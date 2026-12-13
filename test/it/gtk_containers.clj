(ns it.gtk-containers
  "GLib lists returned by real GTK, as vectors: GList and GSList, borrowed
  (transfer=none) and with the list ours (transfer=container), objects
  answered as the same handles Clojure already holds, NULL as []; GLib's
  own list of installed applications (transfer=full); and lists passed to
  C, of objects and of strings. Needs a
  display:

      xvfb-run -a jolt -A:dev run -m it.gtk-containers"
  (:require [jolt.ffi :as ffi]
            [clojure.java.io :as io]
            [gdk.file-list :as file-list]
            [gio.app-info :as app-info]
            [gio.file :as file]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [gtk.label :as label]
            [gtk.list-box :as list-box]
            [gtk.list-box-row :as list-box-row]
            [gtk.text-buffer :as buffer]
            [gtk.text-iter :as iter]
            [gtk.text-tag :as tag]
            [gtk.text-tag-table :as tag-table]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn g-weak "g_object_add_weak_pointer" [:pointer :pointer] :void)

(def results (atom []))
(defn check [label ok? & [detail]]
  (swap! results conj (boolean ok?))
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(defn track [p]
  (let [s (ffi/alloc :pointer)] (ffi/write s :pointer p) (g-weak p s) s))
(defn alive? [s] (not (ffi/null? (ffi/read s :pointer))))
(defn settle! [] (loop [i 0] (when (and (< i 20) (pos? (own/collect!))) (recur (inc i)))))

(gtk-init)
(own/claim-main-thread!)

;; GList, transfer=container: the selected rows of a list box
(let [lb   (doto (list-box/new) (list-box/set-selection-mode! :multiple))
      rows (vec (for [s ["a" "b" "c"]]
                  (doto (list-box-row/new) (list-box-row/set-child! (label/new s)))))]
  (doseq [r rows] (list-box/append! lb r))
  (check "nothing selected: an empty vector, not nil" (= [] (list-box/selected-rows lb))
         (list-box/selected-rows lb))
  (list-box/select-all! lb)
  (let [sel (list-box/selected-rows lb)]
    (check "a GList comes back as a vector" (vector? sel) (type sel))
    (check "every selected row, as the handles we hold"
           (= (set rows) (set sel)) sel)
    (check "the same handles, not new ones" (every? (fn [r] (some #(identical? r %) sel)) rows)))
  ;; many calls: the list is freed each time, the rows are not
  (dotimes [_ 2000] (list-box/selected-rows lb))
  (check "rows still there after 2000 calls" (= 3 (count (list-box/selected-rows lb)))))

;; GSList, transfer=container: the tags and marks at an iterator
(let [buf  (doto (buffer/new nil) (buffer/set-text! "hello world" -1))
      bold (tag/new "bold")
      red  (tag/new "red")]
  (tag-table/add (buffer/tag-table buf) bold)
  (tag-table/add (buffer/tag-table buf) red)
  (buffer/apply-tag! buf bold (buffer/get-iter-at-offset buf 0) (buffer/get-iter-at-offset buf 5))
  (buffer/apply-tag! buf red (buffer/get-iter-at-offset buf 2) (buffer/get-iter-at-offset buf 8))
  (check "a GSList: the tags at offset 3"
         (= #{bold red} (set (iter/tags (buffer/get-iter-at-offset buf 3))))
         (iter/tags (buffer/get-iter-at-offset buf 3)))
  (check "one tag at offset 6" (= [red] (iter/tags (buffer/get-iter-at-offset buf 6))))
  (check "no tags at offset 9: []" (= [] (iter/tags (buffer/get-iter-at-offset buf 9))))
  (check "tags toggled on at offset 2" (= [red] (iter/get-toggled-tags (buffer/get-iter-at-offset buf 2) true)))
  (let [m (buffer/create-mark buf "here" (buffer/get-iter-at-offset buf 4) true)]
    (check "the marks at an offset" (some #(identical? m %) (iter/marks (buffer/get-iter-at-offset buf 4))))))

;; GList, transfer=container, of widgets: toplevels and mnemonic labels
(let [w   (doto (window/new) (window/set-title! "containers"))
      btn (label/new "x")
      l1  (label/new "first")
      l2  (label/new "second")]
  (widget/add-mnemonic-label! btn l1)
  (widget/add-mnemonic-label! btn l2)
  (check "mnemonic labels" (= #{l1 l2} (set (widget/list-mnemonic-labels btn))))
  (check "a new window is among the toplevels"
         (some #(identical? w %) (window/list-toplevels)))
  (window/destroy! w))

;; Lifetime: widgets only a returned list ever reached are still freed
(let [weak (let [lb (doto (list-box/new) (list-box/set-selection-mode! :multiple))]
             (dotimes [_ 3] (list-box/append! lb (list-box-row/new)))
             (list-box/select-all! lb)
             ;; drop the rows' handles; get them back only through the list
             (let [rows (list-box/selected-rows lb)]
               (check "three rows read back" (= 3 (count rows)))
               (mapv #(track (obj/ptr %)) (conj rows lb))))]
  (settle!)
  (check "the list box and its rows are freed afterwards" (not-any? alive? weak)
         (mapv alive? weak)))

;; GList, transfer=full: every element is ours too
(let [apps (app-info/all)]
  (check "installed applications, as AppInfo handles (transfer=full)"
         (and (vector? apps) (every? #(string? (app-info/name %)) apps)) (count apps)))

;; A GSList of objects passed to C, and read back
(let [a  (file/new-for-path "/tmp/a")
      b  (file/new-for-path "/tmp/b")
      fl (file-list/new-from-list [a b])]
  (check "a list of objects goes to C and comes back"
         (= ["/tmp/a" "/tmp/b"] (mapv file/path (file-list/files fl))) (mapv file/path (file-list/files fl)))
  ;; GDK answers NULL for no files; the call itself must go through
  (check "an empty collection passes as GLib's empty list (NULL)"
         (do (file-list/new-from-list []) (file-list/new-from-list nil) true))
  (check "an element of the wrong type is refused before C sees it"
         (try (file-list/new-from-list [a "b"]) false
              (catch Exception e (= :tapi/bad-argument (:type (ex-data e)))))))

;; A GList of strings passed to C: `touch %F` makes one file per URI
(let [dir   (str (System/getProperty "java.io.tmpdir") "/tapi-containers-" (System/nanoTime))
      _     (.mkdirs (io/file dir))
      paths [(str dir "/one") (str dir "/two")]
      app   (app-info/create-from-commandline "touch %F" "touch" #{:supports-uris})]
  (check "a list of strings goes to C"
         (app-info/launch-uris app (mapv #(str "file://" %) paths) nil))
  (check "and each string arrived"
         (loop [n 0]
           (cond (every? #(.exists (io/file %)) paths) true
                 (> n 200) false
                 :else (do (Thread/sleep 10) (recur (inc n)))))
         paths)
  (doseq [p paths] (io/delete-file p true))
  (io/delete-file dir true))

(own/shutdown!)

(let [n (count @results) bad (count (remove true? @results))]
  (println (format "\n%d checks, %d failed" n bad))
  (System/exit (if (zero? bad) 0 1)))
