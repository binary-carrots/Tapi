(ns load-check
  "Loads every generated namespace and looks up every C function they name
  in the installed libraries.

      jolt -A:dev run -m load-check

  Exits 1 if a namespace does not load or a function is missing. Run it
  after `generate all`. A function missing here but present in the GIR
  files is usually inline in C, or belongs to another library version."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [jolt.ffi :as ffi]))

(defn- generated-files
  "The source of every generated namespace, in the folders deps.edn's
  :tapi/generated names."
  []
  (for [d (distinct (vals (:tapi/generated (edn/read-string (slurp "deps.edn")))))
        f (file-seq (io/file d))
        :when (str/ends-with? (str f) ".clj")]
    (slurp f)))

(defn- load-ns! [src]
  (let [n (symbol (second (re-find #"(?m)^\(ns (?:\^\{[^}]*\} )?([^\s)]+)" src)))]
    (try (require n) nil
         (catch Throwable e [(str n ": " (ex-message e))]))))

(defn- c-names [src]
  (map second (re-seq #"\(ffi/defcfn \^:private \S+ \"([^\"]+)\"" src)))

(defn -main [& _]
  (let [srcs    (vec (generated-files))
        failed  (vec (mapcat load-ns! srcs))
        cs      (into (sorted-set) (mapcat c-names) srcs)
        missing (remove ffi/find-symbol cs)]
    (doseq [f failed] (println "does not load:" f))
    (doseq [c missing] (println "no such C function:" c))
    (println (count srcs) "namespaces," (count cs) "C functions;"
             (count failed) "do not load," (count missing) "missing")
    (System/exit (if (or (seq failed) (seq missing)) 1 0))))
