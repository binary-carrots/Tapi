(ns support
  "Writes SUPPORT.md, the support matrix (see tapi.support), from the system's
  GIR files and the generated namespaces (see tapi.output).

      jolt -A:dev run -m support                  # Gtk Gdk Gsk Gio GObject GLib Adw Pango PangoCairo Soup JavaScriptCore WebKit
      jolt -A:dev run -m support Gtk Adw          # only these
      jolt -A:dev run -m support --stdout         # print instead of writing SUPPORT.md

  Rerun it after generating new namespaces or implementing a construct."
  (:require [giran.gir :as gir]
            [tapi.output :as output]
            [tapi.support :as support]
            [tapi.types :as types]
            [clojure.java.io :as io]
            [clojure.java.shell :as sh]
            [clojure.string :as str]))

(def dirs ["/usr/share/gir-1.0/" "/usr/lib/x86_64-linux-gnu/gir-1.0/"])

(def dependencies
  ["GLib-2.0" "GObject-2.0" "Gio-2.0" "GModule-2.0" "cairo-1.0" "Graphene-1.0"
   "HarfBuzz-0.0" "Pango-1.0" "GdkPixbuf-2.0" "PangoCairo-1.0" "Gdk-4.0" "Gsk-4.0" "Gtk-4.0" "Adw-1" "Soup-3.0" "JavaScriptCore-6.0" "WebKit-6.0"])

(def default-targets ["Gtk" "Gdk" "Gsk" "Gio" "GObject" "GLib" "Adw" "Pango" "PangoCairo" "Soup" "JavaScriptCore" "WebKit"])

(defn- load-gir [n]
  (some (fn [d] (try (gir/parse-file (str d n ".gir")) (catch Exception _ nil))) dirs))

(defn- package-version [pkg]
  (try
    (let [{:keys [exit out]} (sh/sh "pkg-config" "--modversion" pkg)]
      (when (zero? exit) (str/trim out)))
    (catch Exception _ nil)))

(defn- generated-types
  "{\"Gtk\" #{\"Button\" ...}}: the GIR types with a generated
  namespace, read from each file's docstring (\"Gtk.Button (GtkButton)\")."
  []
  (reduce (fn [m f]
            (if-let [[_ ns t] (re-find #"\n  \"(\w+)\.(\w+) \(" (slurp f))]
              (update m ns (fnil conj #{}) t)
              m))
          {}
          (filter #(and (.isFile %) (str/ends-with? (.getName %) ".clj")
                        (not= "enums.clj" (.getName %)))
                  (mapcat #(file-seq (io/file %))
                          (filter #(.exists (io/file %))
                                  (output/all-folders (output/folders)))))))

(defn -main [& args]
  (let [stdout?  (some #{"--stdout"} args)
        targets  (or (seq (remove #{"--stdout"} args)) default-targets)
        girs     (keep load-gir dependencies)
        reg      (types/registry girs)
        by-name  (into {} (map (juxt :name identity)) girs)
        gen      (generated-types)
        reports  (for [t targets :let [g (by-name t)] :when g]
                   (support/namespace-report reg g (gen t #{})))
        versions (for [g (map by-name targets) :when g
                       :let [pkg (first (:packages g)) v (some-> pkg package-version)]
                       :when v]
                   (str pkg " " v))
        text     (support/markdown
                  (vec reports)
                  [(str "Made by `jolt -A:dev run -m support` (generator/dev/support.clj) from the GIR files of "
                        (str/join ", " (distinct versions)) ".")])]
    (if stdout?
      (println text)
      (do (spit "SUPPORT.md" text)
          (println "wrote SUPPORT.md")))
    ;; sh leaves a thread pool that would keep the process for a minute
    (shutdown-agents)))
