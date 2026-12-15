(ns generate
  "Generate binding namespaces into ./generated, or the folders the
  project's deps.edn names (see tapi.output).

      jolt -A:dev run -m generate Gtk Button Window

  First argument is the GIR namespace, the rest are type names, or groups
  of the namespace's free functions (those of no type), grouped by C
  header: `functions.main` for one group, `functions` for all of them.

      jolt -A:dev run -m generate GLib functions.main   ; -> glib.functions.main

  `all` stands for everything Tapi ships of a namespace (see tapi.scope),
  or of every namespace:

      jolt -A:dev run -m generate Gtk all
      jolt -A:dev run -m generate all

  `all` also lists the files it did not write: types a newer library no
  longer has, to delete by hand."
  (:require [giran.gir :as gir]
            [tapi.gen :as gen]
            [tapi.names :as names]
            [tapi.output :as output]
            [tapi.types :as types]
            [clojure.java.io :as io]
            [clojure.java.shell :as sh]
            [clojure.string :as str]
            [jolt.ffi :as ffi]))

(def dirs ["/usr/share/gir-1.0/" "/usr/lib/x86_64-linux-gnu/gir-1.0/"])

(def dependencies
  ["GLib-2.0" "GObject-2.0" "Gio-2.0" "GModule-2.0" "cairo-1.0" "Graphene-1.0"
   "HarfBuzz-0.0" "Pango-1.0" "GdkPixbuf-2.0" "PangoCairo-1.0" "Gdk-4.0" "Gsk-4.0" "Gtk-4.0" "Adw-1" "Soup-3.0" "JavaScriptCore-6.0" "WebKit-6.0"])

(defn- load-gir [n]
  (some (fn [d] (try (gir/parse-file (str d n ".gir")) (catch Exception _ nil))) dirs))

(ffi/defcfn ^:private c-mkdir "mkdir" [:string :int] :int)

(defn- mkdir-p!
  "Creates each directory along `dir`; existing ones are fine."
  [dir]
  (reduce (fn [acc seg]
            (let [p (if acc (str acc "/" seg) seg)]
              (c-mkdir p 0755)
              p))
          nil
          (remove str/blank? (str/split dir #"/"))))

(defn- write-file! [path text]
  (mkdir-p! (subs path 0 (str/last-index-of path "/")))
  (spit path text))

(defn- package-version
  "The installed release of a pkg-config package, or nil."
  [pkg]
  (when pkg
    (try
      (let [{:keys [exit out]} (sh/sh "pkg-config" "--modversion" pkg)]
        (when (zero? exit) (str/trim out)))
      (catch Exception _ nil))))

(def shipped
  "The GIR namespaces `all` covers."
  ["GLib" "GObject" "Gio" "Graphene" "Pango" "PangoCairo" "Gdk" "Gsk" "Gtk" "Adw" "Soup" "JavaScriptCore" "WebKit"])

(defn- unit
  "[clj-ns source] of `n`, a type or a `functions.group`, of namespace `g`."
  [g reg opts n]
  (if-let [group (second (re-matches #"functions\.(.+)" n))]
    [(gen/functions-ns (:name g) group) (gen/functions-source g reg group opts)]
    [(names/type-ns (:name g) n) (gen/type-source g reg n opts)]))

(defn- library-version [g]
  (or (package-version (first (:packages g)))
      (println "warning: no pkg-config version for" (:packages g))))

(defn- left-over
  "Generated files of namespace `g` that are not in `written`."
  [folders g written]
  (let [dir (str/replace (output/path folders (str (names/ns-prefix (:name g)) ".x")) #"/x\.clj$" "")]
    (sort (remove (set written)
                  (filter #(str/ends-with? % ".clj") (map str (file-seq (io/file dir))))))))

(defn- errors-unit
  "[clj-ns source] naming the errors of namespace `g` (`<lib>.errors`), or
  nil if it has none."
  [girs g]
  (when (seq (gen/error-enums g))
    (let [by-name  (into {} (map (juxt :name identity)) girs)
          included (loop [seen #{} [n & more] (map :name (:includes g))]
                     (cond (nil? n)  seen
                           (seen n)  (recur seen more)
                           :else     (recur (conj seen n) (concat more (map :name (:includes (by-name n)))))))]
      [(gen/errors-ns (:name g))
       (gen/errors-source g
                          (filter #(and (included %) (seq (gen/error-enums (by-name %)))) shipped)
                          {:library-version (library-version g)})])))

(defn- generate!
  "Writes the units `names` of namespace `g`, then the enum tables
  (`<lib>.enums`) of every GIR namespace they refer to."
  [girs reg g names]
  (let [folders (output/folders)
        all?    (= ["all"] names)
        names   (if all?
                  (concat (gen/bindable-types g) (map #(str "functions." %) (gen/bindable-groups g)))
                  (mapcat #(if (= "functions" %)
                             (map (partial str "functions.") (gen/function-groups g))
                             [%])
                          names))
        opts    {:library-version (library-version g)}
        units   (doall (cond->> (map #(unit g reg opts %) names)
                         all? (filter (comp gen/binds-something? second))))
        used    (cond-> (set (mapcat #(map second (re-seq #"\[([a-z0-9-]+\.enums)\]" (second %))) units))
                  all? (conj (gen/enums-ns (:name g))))
        enums   (for [eg girs :when (used (gen/enums-ns (:name eg)))]
                  [(gen/enums-ns (:name eg))
                   (gen/enums-source eg {:library-version (package-version (first (:packages eg)))})])
        errors  (when all? (errors-unit girs g))
        written (doall (for [[clj-ns src] (concat units enums (when errors [errors]))
                             :let [target (output/path folders clj-ns)]]
                         (do (write-file! target (str src "\n"))
                             target)))]
    (if all?
      (do (println (:name g) "-" (count written) "files")
          (doseq [f (left-over folders g written)] (println "not generated:" f)))
      (doseq [t written] (println "wrote" t)))))

(defn -main [ns-name & names]
  (let [girs    (types/with-cairo (keep load-gir dependencies))
        reg     (types/registry girs)
        ;; Tapi's names in deprecation notes (see gen/name-index)
        reg     (assoc reg ::gen/names (gen/name-index girs reg))
        by-name (into {} (map (juxt :name identity)) girs)
        targets (if (= "all" ns-name) shipped [ns-name])]
    (doseq [n targets]
      (if-let [g (by-name n)]
        (generate! girs reg g (if (= "all" ns-name) ["all"] names))
        (do (println "No GIR file for" n) (System/exit 1))))
    (println "\nDeclare in deps.edn :jolt/native:"
             (vec (distinct (mapcat (comp :shared-libraries by-name) targets))))
    ;; sh leaves a thread pool that would keep the process for a minute
    (shutdown-agents)))
