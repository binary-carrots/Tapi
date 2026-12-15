(ns optional-check
  "Checks tapi.optional's table against the system's GIR files: runs the
  rules of tapi.optional-rules over every callable and reports where they
  and the table differ.

      jolt -A:dev run -m optional-check            # differences; exit 1 if any
      jolt -A:dev run -m optional-check --print    # the rules' entries, in the table's syntax

  A rule's entry missing from the table is a parameter to read through
  (its doc, what C does with it) before adding it. A table entry no rule
  gives is one whose function changed or went away; the hand-written
  entries (tapi.optional/by-hand) are not compared."
  (:require [giran.gir :as gir]
            [tapi.optional :as optional]
            [tapi.optional-rules :as rules]
            [tapi.types :as types]
            [clojure.string :as str]))

(def dirs ["/usr/share/gir-1.0/" "/usr/lib/x86_64-linux-gnu/gir-1.0/"])

(def dependencies
  ["GLib-2.0" "GObject-2.0" "Gio-2.0" "GModule-2.0" "cairo-1.0" "Graphene-1.0"
   "HarfBuzz-0.0" "Pango-1.0" "GdkPixbuf-2.0" "PangoCairo-1.0" "Gdk-4.0" "Gsk-4.0" "Gtk-4.0" "Adw-1" "Soup-3.0" "JavaScriptCore-6.0" "WebKit-6.0"])

(defn- load-gir [n]
  (some (fn [d] (try (gir/parse-file (str d n ".gir")) (catch Exception _ nil))) dirs))

(defn- callables
  "Every usable callable of namespace `g`, deprecated ones too: a
  generator option can emit those."
  [g]
  (filter gir/usable?
          (concat (:functions g)
                  (mapcat #(concat (:constructors %) (:methods %) (:functions %))
                          (gir/all-types g)))))

(defn rule-tables
  "{:io {c-name entries}} from the rules, and :namespace {c-name
  gir-namespace}."
  [girs]
  (let [reg (types/registry girs)]
    (reduce (fn [acc [ns c]]
              (let [found (rules/candidates reg ns c)]
                (reduce (fn [acc [group entries]]
                          (if (seq entries)
                            (-> acc
                                (assoc-in [group (:c-name c)] entries)
                                (assoc-in [:namespace (:c-name c)] ns))
                            acc))
                        acc found)))
            {:io {}}
            (for [g girs, c (callables g)] [(:name g) c]))))

(defn- entry-source [[p v what]]
  (str "[" (pr-str p) " " (pr-str v) " " (pr-str what) "]"))

(defn- print-group [table namespace]
  (doseq [[ns names] (sort-by key (group-by namespace (keys table)))]
    (println (str "   ;; " ns))
    (doseq [n (sort names)]
      (println (str "   " (pr-str n) " [" (str/join " " (map entry-source (table n))) "]")))))

(defn -main [& args]
  (let [girs  (types/with-cairo (keep load-gir dependencies))
        found (rule-tables girs)]
    (if (some #{"--print"} args)
      (doseq [group [:io]]
        (println (str "\n;; " (name group) ": " (count (found group)) " functions"))
        (print-group (found group) (:namespace found)))
      (let [diffs (for [[group table] [[:io optional/io]]
                        :let [rules (found group)]
                        n (sort (distinct (concat (keys rules) (keys table))))
                        :let [r (set (rules n)) t (set (table n))]
                        :when (not= r t)]
                    (str (name group) "  " n
                         (when-let [m (seq (remove t r))]
                           (str "\n    rules give, table lacks: " (str/join " " (map entry-source m))))
                         (when-let [m (seq (remove r t))]
                           (str "\n    table has, rules do not give: " (str/join " " (map entry-source m))))))]
        (doseq [d diffs] (println d))
        (println (str "\n" (count diffs) " differences; table: "
                      (count optional/io) " io, " (count optional/by-hand) " by-hand functions"))
        (System/exit (if (seq diffs) 1 0))))))
