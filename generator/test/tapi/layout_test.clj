(ns tapi.layout-test
  "Checks the layouts tapi.layout computes from GIR against the sizes and
  offsets libgirepository's typelibs record, for every record and union of
  the namespaces Tapi binds.

  The typelibs are wrong for C bitfields (each gets a whole field) and give
  size 0 to a struct with an anonymous union, and GLib.Thread's is 8 bytes
  too large. Those structs are checked here against sizes gcc measured on
  x86-64 instead; generator/dev/layout_check.clj compiles a C program that checks every
  layout against the compiler (jolt -A:dev run -m layout-check)."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [jolt.ffi :as ffi]
            [giran.gir :as gir]
            [tapi.layout :as layout]
            [tapi.typelib :as tl]
            [tapi.types :as types]))

(def ^:private namespaces
  [["GLib" "2.0"] ["GObject" "2.0"] ["Gio" "2.0"] ["GModule" "2.0"]
   ["Pango" "1.0"] ["HarfBuzz" "0.0"] ["cairo" "1.0"] ["Graphene" "1.0"]
   ["GdkPixbuf" "2.0"] ["Gdk" "4.0"] ["Gsk" "4.0"] ["Gtk" "4.0"] ["Adw" "1"]])

(def ^:private girs
  (delay (vec (for [[n v] namespaces
                    :let [f (str "/usr/share/gir-1.0/" n "-" v ".gir")]
                    :when (.exists (java.io.File. f))]
                (gir/parse-file f)))))

(def ^:private reg (delay (types/registry @girs)))

(defn- compile-layout [d]
  (eval (list 'jolt.ffi/layout d)))

(def ^:private measured
  "Sizes and offsets gcc gives on x86-64 (64-bit pointers) for structs the
  typelib cannot check: {type [size {field offset}]}."
  {"GObject.Closure"    [32 {:marshal 8 :data 16 :notifiers 24}]
   "GObject.CClosure"   [40 {:callback 32}]
   "GLib.Date"          [8 {}]
   "GLib.ScannerConfig" [40 {:padding-dummy 36}]
   "GLib.Thread"        [24 {:priority 20}]
   "GLib.VariantBuilder" [128 {}]
   "GLib.VariantDict"   [128 {}]
   "GObject.WeakRef"    [8 {}]
   "Pango.GlyphInfo"    [20 {:attr 16}]
   "Pango.GlyphVisAttr" [4 {}]
   "Pango.LogAttr"      [4 {}]})

(deftest layouts-match-the-typelibs
  (let [checked (atom 0)]
    (doseq [g @girs
            [kind ts] [[:struct (:records g)] [:union (:unions g)]]
            t ts
            :let [qn (str (:name g) "." (:name t))
                  d  (layout/describe @reg qn)
                  i  (when-not (:unsupported d)
                       (tl/info (:name g) (:version g) (:name t)))]
            :when (and i (not (contains? measured qn)))]
      (testing qn
        (let [l    (compile-layout (:descriptor d))
              size (if (= :union kind) (tl/union-size i) (tl/struct-size i))
              offs (tl/offsets kind i)]
          (swap! checked inc)
          (is (= size (ffi/layout-size l)) "size")
          (doseq [[k _] (second (:descriptor d))
                  :let [f (first (filter #(= k (layout/field-key (:name %) 0)) (:fields t)))]
                  :when (and f (contains? offs (:name f)))]
            (is (= (offs (:name f)) (ffi/field-offset l k)) (str (:name f) " offset"))))))
    (is (< 450 @checked) "most records and unions are checked")))

(deftest layouts-the-typelibs-get-wrong
  (when (= 8 (ffi/sizeof :pointer))
    (doseq [[qn [size offsets]] measured]
      (testing qn
        (let [d (layout/describe @reg qn)
              l (compile-layout (:descriptor d))]
          (is (= size (ffi/layout-size l)) "size")
          (doseq [[k off] offsets]
            (is (= off (ffi/field-offset l k)) (name k))))))))

(deftest record-fields
  (let [{:keys [descriptor fields]} (layout/describe @reg "Gdk.RGBA")]
    (is (= [:struct [[:red :float] [:green :float] [:blue :float] [:alpha :float]]]
           descriptor))
    (is (= [:red :green :blue :alpha] (map :key fields)))
    (is (every? :writable? fields)))
  (testing "a struct held by value nests; a pointer stays a pointer"
    (let [{:keys [descriptor]} (layout/describe @reg "Graphene.Rect")]
      (is (= [:struct [[:origin [:struct [[:x :float] [:y :float]]]]
                       [:size [:struct [[:width :float] [:height :float]]]]]]
             descriptor))))
  (testing "private fields give the size but are not shown"
    (let [{:keys [descriptor fields]} (layout/describe @reg "Gtk.TextIter")]
      (is (= 14 (count (second descriptor))))
      (is (empty? fields))))
  (testing "an anonymous union nests among the fields, in C order"
    (let [{:keys [descriptor]} (layout/describe @reg "GObject.WeakRef")]
      (is (= [:struct [[:priv [:union [[:p :pointer]]]]]] descriptor)))))

(deftest bitfields-pack-into-units
  (let [{:keys [descriptor fields]} (layout/describe @reg "GObject.Closure")
        by-key (into {} (map (juxt :key identity)) fields)]
    ;; ref_count:15 meta_marshal_nouse:1 n_guards:1 n_fnotifiers:2
    ;; n_inotifiers:8 in_inotify:1 floating:1 derivative_flag:1 in_marshal:1
    ;; is_invalid:1, all guint: one unit; the private ones are not shown
    (is (= [:bits-ref-count :uint] (first (second descriptor))))
    (is (= [:in-marshal :is-invalid] (map :key fields)))
    (is (= {:unit :bits-ref-count :shift 30 :width 1} (:bits (by-key :in-marshal))))
    (is (= {:unit :bits-ref-count :shift 31 :width 1} (:bits (by-key :is-invalid)))))
  (testing "a field that does not fit starts a new unit"
    (let [{:keys [fields]} (layout/describe @reg "GLib.Date")
          units (into {} (map (juxt :key (comp :unit :bits))) fields)]
      (is (= :bits-julian-days (units :julian-days)))
      (is (= :bits-julian (units :year) (units :day))))))

(deftest no-layout
  (is (str/includes? (:unsupported (layout/describe @reg "GLib.Bytes")) "opaque"))
  (is (str/includes? (:unsupported (layout/describe @reg "Graphene.Vec3")) "SIMD"))
  (is (str/includes? (:unsupported (layout/describe @reg "Graphene.Matrix")) "SIMD"))
  (is (:unsupported (layout/describe @reg "GLib.StaticMutex")))
  (testing "a union that holds a SIMD vector for its alignment"
    (is (str/includes? (:unsupported (layout/describe @reg "Gsk.PathPoint")) "SIMD")))
  (is (:unsupported (layout/describe @reg "Gtk.Orientation"))))
