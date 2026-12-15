(ns inspect
  "Print what the parser sees. Usage:

      jolt -A:dev run -m inspect /usr/share/gir-1.0/Gtk-4.0.gir
      jolt -A:dev run -m inspect /usr/share/gir-1.0/Gtk-4.0.gir Window"
  (:require [giran.gir :as gir]
            [tapi.names :as names]
            [clojure.string :as str]))

(defn- type-str [t]
  (cond
    (nil? t)          "?"
    (:varargs? t)     "..."
    (:array? t)       (str (type-str (:elem t)) "[]")
    (:params t)       (str (:name t) "<" (str/join "," (map type-str (:params t))) ">")
    :else             (:name t)))

(defn- param-str [p]
  (str (when (not= :in (:direction p)) (str (name (:direction p)) " "))
       (:name p) ": " (type-str (:type p))
       (when (:nullable? p) "?")))

(defn- print-callable [c clj-name]
  (println (format "  %-34s %s(%s) -> %s%s"
                   clj-name
                   (if (:instance c) "self, " "")
                   (str/join ", " (map param-str (:params c)))
                   (type-str (get-in c [:return :type]))
                   (if (:throws? c) "  throws" ""))))

(defn- print-type [t]
  (println (str "\n" (name (:kind t)) " " (:name t)
                (when (:parent t) (str " : " (:parent t)))
                (when (seq (:implements t))
                  (str "  implements " (str/join ", " (:implements t))))))
  (let [callables (concat (:constructors t) (:methods t) (:functions t))
        nm        (names/assign-names callables)]
    (doseq [c callables :when (gir/usable? c)]
      (print-callable c (get nm (:c-name c)))))
  (doseq [p (:properties t)]
    (println (format "  property %-24s %s%s" (:name p) (type-str (:type p))
                     (if (:writable? p) " (rw)" " (ro)"))))
  (doseq [s (:signals t)]
    (println (format "  signal   %-24s (%s)" (:name s)
                     (str/join ", " (map param-str (:params s)))))))

(defn -main [& [path type-name]]
  (let [g (gir/parse-file path)]
    (if type-name
      (print-type (gir/find-type g type-name))
      (do
        (println (:name g) (:version g) (:shared-libraries g))
        (doseq [k [:classes :interfaces :records :enums :bitfields
                   :functions :callbacks :constants :aliases]]
          (println (format "  %-11s %d" (name k) (count (get g k)))))
        (println "  includes   " (map :name (:includes g)))))))
