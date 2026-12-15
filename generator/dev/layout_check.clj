(ns layout-check
  "Checks every layout tapi.layout computes against the C compiler.

      jolt -A:dev run -m layout-check            ; needs gcc and the -dev headers

  Writes a C program that prints sizeof and offsetof for each record and
  union with a layout (top-level named fields; bitfields have no offset),
  compiles it with the flags pkg-config gives for gtk4 and libadwaita, and
  compares. The unit test (generator/test/tapi/layout_test.clj) checks against the
  typelibs instead, which need no compiler but are wrong for bitfields and
  cannot size anonymous unions; this is the check for those."
  (:require [clojure.java.shell :as sh]
            [clojure.string :as str]
            [jolt.ffi :as ffi]
            [giran.gir :as gir]
            [tapi.layout :as layout]
            [tapi.types :as types]))

(def namespaces
  [["GLib" "2.0"] ["GObject" "2.0"] ["Gio" "2.0"] ["GModule" "2.0"]
   ["Pango" "1.0"] ["HarfBuzz" "0.0"] ["cairo" "1.0"] ["Graphene" "1.0"]
   ["GdkPixbuf" "2.0"] ["Gdk" "4.0"] ["Gsk" "4.0"] ["Gtk" "4.0"] ["Adw" "1"]])

(defn- girs []
  (for [[n v] namespaces
        :let [f (str "/usr/share/gir-1.0/" n "-" v ".gir")]
        :when (.exists (java.io.File. f))]
    (gir/parse-file f)))

(defn- checked
  "[qn c-type layout fields] for every record and union with a layout."
  [reg gs]
  (for [g gs
        t (concat (:records g) (:unions g))
        :let [qn (str (:name g) "." (:name t))
              d  (layout/describe reg qn)]
        :when (and (:c-type t) (not (:unsupported d)))]
    [qn (:c-type t) (eval (list 'jolt.ffi/layout (:descriptor d)))
     (for [[k _] (second (:descriptor d))
           :let [f (first (filter #(= k (layout/field-key (:name %) 0))
                                  (:fields (get reg qn))))]
           :when (and f (:name f) (not (:bits f)) (not (:nested f)))]
       [k (:name f)])]))

(def ^:private header
  ["#define GLIB_DISABLE_DEPRECATION_WARNINGS"
   "#define GDK_PIXBUF_ENABLE_BACKEND"
   "#include <gtk/gtk.h>" "#include <adwaita.h>" "#include <gmodule.h>"
   "#include <hb-ot.h>" "#include <gdk-pixbuf/gdk-pixbuf-io.h>"
   "#include <stddef.h>" "#include <stdio.h>"
   "int main(void) {"])

(defn- c-program
  "The C source, and the [type key] each line prints, by line number
  (1-based, as gcc reports them). Leaves out the pairs in `skip`."
  [rows skip]
  (let [body (for [[qn c _ fs] rows
                   line (cons [[qn ::sizeof] (str "  printf(\"" qn " #sizeof %zu\\n\", sizeof(" c "));")]
                              (for [[k n] fs]
                                [[qn k] (str "  printf(\"" qn " " k " %zu\\n\", offsetof(" c ", " n "));")]))]
               line)
        body  (remove (comp skip first) body)
        lines (concat header (map second body) ["  return 0;" "}"])]
    {:source  (str (str/join "\n" lines) "\n")
     :line->qn (into {} (map-indexed (fn [i [qn _]] [(+ 1 (count header) i) qn]) body))}))

(defn- sh! [& args]
  (let [r (apply sh/sh args)]
    (when-not (zero? (:exit r))
      (throw (ex-info (str (first args) " failed:\n" (:err r)) {})))
    (:out r)))

(defn- compile!
  "Compiles the program for `rows`, dropping each size or offset gcc
  rejects (a type not complete in the public headers, a field private
  there) until it compiles. Answers the [type key] pairs dropped."
  [rows c exe flags]
  (loop [skip #{}]
    (let [{:keys [source line->qn]} (c-program rows skip)
          _   (spit c source)
          r   (apply sh/sh (concat ["gcc" "-o" exe c] flags))
          bad (set (keep #(some-> (re-find #"check\.c:(\d+):\d+: error" %) second parse-long line->qn)
                         (str/split-lines (:err r))))]
      (cond
        (zero? (:exit r)) skip
        (empty? bad)      (throw (ex-info (str "gcc failed:\n" (:err r)) {}))
        :else (recur (into skip bad))))))

(defn -main [& _]
  (let [gs    (girs)
        reg   (types/registry gs)
        dir   (doto (java.io.File/createTempFile "layout-check" "") (.delete) (.mkdirs))
        c     (str dir "/check.c")
        exe   (str dir "/check")
        flags (str/split (str/trim (sh! "pkg-config" "--cflags" "gtk4" "libadwaita-1" "harfbuzz")) #"\s+")
        rows  (vec (checked reg gs))
        skip  (compile! rows c exe flags)]
    (when (seq skip)
      (println "Not in the public headers, not checked:"
               (str/join " " (sort (map (fn [[qn k]] (str qn (when (not= ::sizeof k) (str "." (name k))))) skip)))))
    (let [measured (into {} (for [l (str/split-lines (sh! exe))
                                  :let [[qn k v] (str/split l #" ")]]
                              [[qn (if (= "#sizeof" k) ::sizeof (keyword (subs k 1)))] (parse-long v)]))
          bad      (for [[qn _ l fs] rows
                         [k v] (cons [::sizeof (ffi/layout-size l)]
                                     (for [[k _] fs] [k (ffi/field-offset l k)]))
                         :when (not (skip [qn k]))
                         :let [m (measured [qn k])]
                         :when (not= m v)]
                     [qn k :c m :layout v])]
      (doseq [b bad] (println "MISMATCH" b))
      (println (count rows) "layouts," (count measured) "sizes and offsets checked,"
               (count bad) "mismatches")
      (System/exit (if (seq bad) 1 0)))))
