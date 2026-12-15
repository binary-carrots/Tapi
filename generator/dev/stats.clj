(ns stats
  "Run the naming rules over whole GIR files and report what comes out.

      jolt -A:dev run -m stats /usr/share/gir-1.0/Gtk-4.0.gir ..."
  (:require [giran.gir :as gir]
            [tapi.names :as names]
            [clojure.string :as str]))

(defn- kind-of [nm]
  (cond (str/ends-with? nm "?") :predicate
        (str/ends-with? nm "!") :command
        :else :plain))

(defn- stats [path]
  (let [g     (gir/parse-file path)
        types (concat (gir/all-types g) [{:name "(namespace)" :functions (:functions g)}])
        rows  (for [t types
                    :let [cs (filter gir/usable?
                                     (concat (:constructors t) (:methods t) (:functions t)))
                          nm (names/assign-names cs)]
                    c cs]
                {:type (:name t) :c c :name (nm (:c-name c))
                 :fallback? (not= (nm (:c-name c)) (names/base-name c))})
        ;; duplicates that survived collision handling would be a real bug
        dupes (for [[t rs] (group-by :type rows)
                    [nm rs2] (group-by :name rs)
                    :when (> (count rs2) 1)]
                [t nm])]
    {:ns (:name g)
     :total (count rows)
     :by-kind (frequencies (map (comp kind-of :name) rows))
     :constructors (count (filter #(= :constructor (:kind (:c %))) rows))
     :fallbacks (map (juxt :type :name) (filter :fallback? rows))
     :core-clashes (frequencies (map :name (filter #(names/core-clash? (:name %)) rows)))
     :dupes dupes
     ;; gboolean-returning, undecorated: where a human might disagree
     :bool-plain (take 12 (distinct (for [r rows
                                          :when (and (= "gboolean" (get-in r [:c :return :type :name]))
                                                     (= :plain (kind-of (:name r)))
                                                     (not= :constructor (:kind (:c r))))]
                                      (:name r))))}))

(defn -main [& paths]
  (doseq [p paths]
    (let [s (stats p)]
      (println "\n==" (:ns s) "==")
      (println "callables:" (:total s) " constructors:" (:constructors s))
      (println "by kind:" (:by-kind s))
      (println "collision fallbacks:" (count (:fallbacks s)) (take 6 (:fallbacks s)))
      (println "duplicate names after resolution:" (count (:dupes s)) (take 5 (:dupes s)))
      (println "clojure.core clashes:" (reduce + (vals (:core-clashes s)))
               (sort-by (comp - val) (:core-clashes s)))
      (println "undecorated gboolean returners (sample):" (:bool-plain s)))))
