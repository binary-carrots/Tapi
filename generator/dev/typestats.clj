(ns typestats
  "How much of a namespace can we express as FFI signatures, and why not the rest?

      jolt -A:dev run -m typestats Gtk Adw Gio"
  (:require [giran.gir :as gir]
            [tapi.types :as types]
            [clojure.string :as str]))

(def dirs ["/usr/share/gir-1.0/" "/usr/lib/x86_64-linux-gnu/gir-1.0/"])

(def all-names
  ["GLib-2.0" "GObject-2.0" "Gio-2.0" "GModule-2.0" "cairo-1.0" "Graphene-1.0"
   "HarfBuzz-0.0" "Pango-1.0" "GdkPixbuf-2.0" "PangoCairo-1.0" "Gdk-4.0" "Gsk-4.0" "Gtk-4.0" "Adw-1" "Soup-3.0" "JavaScriptCore-6.0" "WebKit-6.0"])

(defn- load-gir [n]
  (some (fn [d] (try (gir/parse-file (str d n ".gir")) (catch Exception _ nil))) dirs))

(defn- reason-key [r]
  (cond (nil? r) :ok
        (str/starts-with? r "unknown type") (str "unknown type " (second (re-find #"unknown type (\S+)" r)))
        (str/starts-with? r "struct by value") "struct by value"
        :else r))

(defn -main [& targets]
  (let [girs (keep load-gir all-names)
        reg  (types/registry girs)
        by   (into {} (map (juxt :name identity)) girs)]
    (println "loaded:" (map :name girs))
    (doseq [t targets :let [g (by t)]]
      (let [types (concat (gir/all-types g) [{:name "(ns)" :functions (:functions g)}])
            sigs  (for [ty types
                        c (filter gir/usable? (concat (:constructors ty) (:methods ty) (:functions ty)))]
                    (types/signature reg t c))
            freq  (frequencies (map (comp reason-key :unsupported) sigs))
            ok    (get freq :ok 0)]
        (println (format "\n== %s: %d callables, %d expressible (%.1f%%)"
                         t (count sigs) ok (* 100.0 (/ ok (max 1 (count sigs))))))
        (doseq [[k v] (take 12 (sort-by (comp - val) (dissoc freq :ok)))]
          (println (format "   %5d  %s" v k)))
        (let [marshals (frequencies (for [s sigs :when (nil? (:unsupported s))
                                          a (cons (:ret s) (:args s))]
                                      (:marshal a)))]
          (println "   marshal kinds:" (into (sorted-map) marshals)))))))
