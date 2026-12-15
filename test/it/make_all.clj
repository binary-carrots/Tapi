(ns it.make-all
  "Makes and frees one object of every Gtk and Adw type whose `new` takes
  no arguments: wrong ownership or a wrong signature shows as a GLib
  warning or a crash. Needs a display:

      xvfb-run -a jolt -A:dev run -m it.make-all"
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [jolt.ffi :as ffi]
            [tapi.boxed :as boxed]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [adw.toast]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn adw-init "adw_init" [] :void)
(ffi/defcfn instance-type-name "g_type_name_from_instance" [:pointer] :string)
(ffi/defcfn instance-is-a "g_type_check_instance_is_a" [:pointer :size_t] :int)

(defn- type-namespaces []
  (for [[d lib] [["gtk" "gtk"] ["adw" "adw"]]
        f (sort-by str (file-seq (io/file d "generated" lib)))
        :when (and (str/ends-with? (str f) ".clj")
                   (not (str/includes? (str f) "/functions/"))
                   (str/includes? (slurp f) "\n(defn new\n"))]
    (slurp f)))

(defn- no-arg-make [src]
  (when (re-find #"(?s)\n\(defn new\n  \"[^\"]*\"\n  \[\]" src)
    (let [n (symbol (second (re-find #"(?m)^\(ns (?:\^\{[^}]*\} )?([^\s)]+)" src)))]
      (require n)
      [n (some-> (ns-resolve n 'gtype) deref) (ns-resolve n 'new)])))

(defn- check! [[n gtype make]]
  (print (str n " ")) (flush)           ; names the culprit of a crash
  (try
    (let [x (make)]
      (cond
        (boxed/boxed? x) nil
        (nil? gtype) "has no gtype"
        (zero? (instance-is-a (obj/ptr x) (gtype)))
        (str "made a " (instance-type-name (obj/ptr x)))))
    (catch Throwable e (ex-message e))))

(defn -main [& _]
  (gtk-init)
  (adw-init)
  (own/claim-main-thread!)
  (let [makes (vec (keep no-arg-make (type-namespaces)))
        bad   (vec (keep (fn [m] (when-let [why (check! m)] [(first m) why])) makes))]
    (own/collect!)
    (own/collect!)
    (println)
    (doseq [[n why] bad] (println "FAIL" n why))
    (println (format "\n%d checks, %d failed" (count makes) (count bad)))
    (System/exit (if (seq bad) 1 0))))
