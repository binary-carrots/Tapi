(ns tapi.types-test
  (:require [clojure.test :refer [deftest is testing]]
            [giran.gir :as gir]
            [tapi.types :as t]))

(def sample
  "<repository xmlns=\"x\" xmlns:c=\"y\" xmlns:glib=\"z\">
  <namespace name=\"Demo\" version=\"1.0\">
    <alias name=\"Id\" c:type=\"DemoId\"><type name=\"guint32\"/></alias>
    <alias name=\"Area\" c:type=\"DemoArea\"><type name=\"Rect\" c:type=\"DemoRect\"/></alias>
    <enumeration name=\"Mode\" c:type=\"DemoMode\"><member name=\"a\" value=\"0\"/></enumeration>
    <bitfield name=\"Flags\" c:type=\"DemoFlags\"><member name=\"a\" value=\"1\"/></bitfield>
    <record name=\"Rect\" c:type=\"DemoRect\"/>
    <record name=\"Color\" c:type=\"DemoColor\" glib:get-type=\"demo_color_get_type\"/>
    <record name=\"Variant\" c:type=\"DemoVariant\" glib:get-type=\"intern\"/>
    <callback name=\"Func\" c:type=\"DemoFunc\"><return-value><type name=\"none\"/></return-value></callback>
    <class name=\"Node\" c:type=\"DemoNode\" glib:fundamental=\"1\"/>
    <class name=\"TextNode\" c:type=\"DemoTextNode\" parent=\"Node\"/>
    <class name=\"Thing\" c:type=\"DemoThing\" parent=\"GObject.Object\">
      <method name=\"get_label\" c:identifier=\"demo_thing_get_label\">
        <return-value transfer-ownership=\"none\"><type name=\"utf8\" c:type=\"const char*\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\" c:type=\"DemoThing*\"/></instance-parameter></parameters>
      </method>
      <method name=\"dup_label\" c:identifier=\"demo_thing_dup_label\">
        <return-value transfer-ownership=\"full\"><type name=\"utf8\" c:type=\"char*\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"is_ok\" c:identifier=\"demo_thing_is_ok\">
        <return-value><type name=\"gboolean\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"load\" c:identifier=\"demo_thing_load\" throws=\"1\">
        <return-value><type name=\"gboolean\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"id\"><type name=\"Id\" c:type=\"DemoId\"/></parameter>
          <parameter name=\"mode\"><type name=\"Mode\" c:type=\"DemoMode\"/></parameter>
          <parameter name=\"flags\"><type name=\"Flags\" c:type=\"DemoFlags\"/></parameter>
          <parameter name=\"parent\" nullable=\"1\"><type name=\"Thing\" c:type=\"DemoThing*\"/></parameter>
        </parameters>
      </method>
      <method name=\"watch\" c:identifier=\"demo_thing_watch\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"cb\" closure=\"1\" destroy=\"2\" scope=\"notified\"><type name=\"Func\" c:type=\"DemoFunc\"/></parameter>
          <parameter name=\"user_data\"><type name=\"gpointer\" c:type=\"gpointer\"/></parameter>
          <parameter name=\"notify\"><type name=\"GLib.DestroyNotify\" c:type=\"GDestroyNotify\"/></parameter>
        </parameters>
      </method>
      <method name=\"set_names\" c:identifier=\"demo_thing_set_names\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"names\"><array length=\"1\" c:type=\"char**\"><type name=\"utf8\"/></array></parameter>
          <parameter name=\"n\"><type name=\"gint\"/></parameter>
        </parameters>
      </method>
      <method name=\"size\" c:identifier=\"demo_thing_size\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"w\" direction=\"out\" caller-allocates=\"0\"><type name=\"gint\"/></parameter>
        </parameters>
      </method>
      <method name=\"bounds\" c:identifier=\"demo_thing_bounds\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"r\"><type name=\"Rect\" c:type=\"DemoRect\"/></parameter>
        </parameters>
      </method>
      <method name=\"log\" c:identifier=\"demo_thing_log\">
        <return-value><type name=\"none\"/></return-value>
        <parameters><parameter name=\"fmt\"><varargs/></parameter></parameters>
      </method>
    </class>
  </namespace>
</repository>")

(def g   (gir/parse-string sample))
(def reg (t/registry [g]))

(defn- sig [method-name]
  (let [m (first (filter #(= method-name (:name %)) (:methods (gir/find-type g "Thing"))))]
    (t/signature reg "Demo" m)))

(deftest basics
  (is (= {:ffi :int :marshal :boolean}
         (select-keys (t/describe-type reg "Demo" {:name "gboolean"}) [:ffi :marshal])))
  (is (= :uint8  (:ffi (t/describe-type reg "Demo" {:name "guint8"}))))
  (is (= :size_t (:ffi (t/describe-type reg "Demo" {:name "GType"}))))
  (is (= :double (:ffi (t/describe-type reg "Demo" {:name "gdouble"}))))
  (is (= :string (:ffi (t/describe-type reg "Demo" {:name "utf8"}))))
  (is (= :pointer (:ffi (t/describe-type reg "Demo" {:name "gpointer"})))))

(deftest named-types
  (testing "alias resolves to its target"
    (is (= :uint32 (:ffi (t/describe-type reg "Demo" {:name "Id"})))))
  (testing "enum and flags"
    (is (= [:int :enum "Demo.Mode"]
           ((juxt :ffi :marshal :type) (t/describe-type reg "Demo" {:name "Mode"}))))
    (is (= [:uint :flags] ((juxt :ffi :marshal) (t/describe-type reg "Demo" {:name "Flags"})))))
  (testing "objects and records are pointers"
    (is (= [:pointer :object "Demo.Thing"]
           ((juxt :ffi :marshal :type) (t/describe-type reg "Demo" {:name "Thing"}))))
    (is (= :record (:marshal (t/describe-type reg "Demo" {:name "Rect" :c-type "DemoRect*"})))))
  (testing "a boxed record carries its get_type function; a plain struct and \"intern\" do not"
    (is (= "demo_color_get_type" (:get-type (t/describe-type reg "Demo" {:name "Color" :c-type "DemoColor*"}))))
    (is (not (contains? (t/describe-type reg "Demo" {:name "Rect" :c-type "DemoRect*"}) :get-type)))
    (is (not (contains? (t/describe-type reg "Demo" {:name "Variant" :c-type "DemoVariant*"}) :get-type))))
  (testing "gconstpointer and gpointer are pointers, not structs by value"
    (is (= :record (:marshal (t/describe-type reg "Demo" {:name "Color" :c-type "gconstpointer"})))))
  (testing "classes rooted at another fundamental type are not GObjects"
    (is (t/gobject-class? reg "Demo.Thing"))
    (is (not (t/gobject-class? reg "Demo.Node")))
    (is (not (t/gobject-class? reg "Demo.TextNode")))
    (is (= :fundamental (:marshal (t/describe-type reg "Demo" {:name "TextNode"})))))
  (testing "a struct by value is a record marked :by-value? (tapi.gen needs its layout)"
    (let [d (t/describe-type reg "Demo" {:name "Rect" :c-type "DemoRect"})]
      (is (= [:record true] [(:marshal d) (:by-value? d)]))))
  (testing "an alias keeps the C type it is used with: a pointer stays a pointer"
    (is (not (:by-value? (t/describe-type reg "Demo" {:name "Area" :c-type "const DemoArea*"}))))
    (is (:by-value? (t/describe-type reg "Demo" {:name "Area" :c-type "DemoArea"}))))
  (testing "unknown types say so"
    (is (re-find #"unknown type Other.Widget"
                 (:reason (t/describe-type reg "Demo" {:name "Other.Widget"}))))))

(deftest return-values
  (is (= {:ffi :string :marshal :string} (select-keys (:ret (sig "get_label")) [:ffi :marshal])))
  (testing "transfer=full strings come back as pointers so they can be freed"
    (is (= {:ffi :pointer :marshal :string-owned}
           (select-keys (:ret (sig "dup_label")) [:ffi :marshal]))))
  (is (= {:ffi :int :marshal :boolean} (select-keys (:ret (sig "is_ok")) [:ffi :marshal]))))

(deftest argument-lists
  (testing "instance first, GError** last"
    (is (= [:pointer :uint32 :int :uint :pointer :pointer] (t/ffi-arg-types (sig "load"))))
    (is (= :gerror (:marshal (last (:args (sig "load")))))))
  (testing "no throws, no error arg"
    (is (= [:pointer] (t/ffi-arg-types (sig "is_ok")))))
  (testing "callback + user_data + destroy"
    (let [s (sig "watch")
          [self cb ud dn] (:args s)]
      (is (= :callback (:marshal cb)))
      (is (= :notified (:scope cb)))
      (is (= {:hidden :user-data :for 0} (select-keys ud [:hidden :for])))
      (is (= {:hidden :destroy-notify :for 0} (select-keys dn [:hidden :for])))
      (is (= [:pointer :pointer :pointer :pointer] (t/ffi-arg-types s)))))
  (testing "array length parameter is hidden"
    (let [[_ names n] (:args (sig "set_names"))]
      (is (= :array (:marshal names)))
      (is (= {:hidden :array-length :for 0} (select-keys n [:hidden :for])))))
  (testing "out parameters are pointers to storage"
    (let [[_ w] (:args (sig "size"))]
      (is (= [:pointer :out :out] [(:ffi w) (:marshal w) (:direction w)]))
      (is (= :int (get-in w [:inner :ffi]))))))

(deftest unsupported-signatures
  (is (nil? (:unsupported (sig "load"))))
  (is (re-find #"unknown type Other.Widget"
               (:unsupported (t/signature reg "Demo"
                                          {:kind :function :params [{:name "w" :direction :in
                                                                     :type {:name "Other.Widget"}}]
                                           :return {:type {:name "none"}}}))))
  (is (nil? (:unsupported (sig "bounds"))) "a struct by value: see tapi.gen")
  (is (= "varargs" (:unsupported (sig "log")))))

(deftest cairo-without-its-gir
  (let [reg (t/registry [])]
    (testing "cairo's boxed types and its enums are known without cairo-1.0.gir"
      (is (= :record (:kind (reg "cairo.Context"))))
      (is (= {:kind :enum :c-type "cairo_font_type_t"} (reg "cairo.FontType")))
      (is (= {:ffi :int :marshal :enum :type "cairo.FontType"}
             (select-keys (t/describe-type reg "PangoCairo" {:name "cairo.FontType"}) [:ffi :marshal :type])))))
  (testing "with-cairo adds the stand-in only when no cairo GIR is given"
    (is (= ["cairo"] (map :name (t/with-cairo []))))
    (let [real {:name "cairo" :enums []}]
      (is (= [real] (t/with-cairo [real])))
      (is (nil? ((t/registry [real]) "cairo.FontType"))))))

(def hooks-gir
  "<repository xmlns=\"x\" xmlns:c=\"y\" xmlns:glib=\"z\">
  <namespace name=\"Hk\" version=\"1.0\" shared-library=\"libhk.so.1\">
    <callback name=\"Hook\" c:type=\"HkHook\">
      <return-value><type name=\"gboolean\"/></return-value>
      <parameters>
        <parameter name=\"n\"><type name=\"guint\"/></parameter>
        <parameter name=\"data\" closure=\"1\"><type name=\"gpointer\"/></parameter>
      </parameters>
    </callback>
    <record name=\"Thing\" c:type=\"HkThing\" glib:get-type=\"hk_thing_get_type\"/>
    <function name=\"add_hook\" c:identifier=\"hk_add_hook\">
      <return-value><type name=\"gulong\"/></return-value>
      <parameters>
        <parameter name=\"id\"><type name=\"guint\"/></parameter>
        <parameter name=\"hook_func\" scope=\"notified\" closure=\"2\" destroy=\"3\"><type name=\"Hook\"/></parameter>
        <parameter name=\"hook_data\" scope=\"notified\"><type name=\"gpointer\"/></parameter>
        <parameter name=\"data_destroy\" scope=\"async\" destroy=\"2\"><type name=\"GLib.DestroyNotify\"/></parameter>
      </parameters>
    </function>
  </namespace>
</repository>")

(deftest hidden-parameters
  (testing "a destroy notify's own destroy= names nothing (g_signal_add_emission_hook)"
    (let [g   (gir/parse-string hooks-gir)
          reg (t/registry [g])
          sig (t/signature reg "Hk" (first (:functions g)))]
      (is (= [nil nil :user-data :destroy-notify] (mapv :hidden (:args sig))))
      (is (= [1 1] (mapv :for (drop 2 (:args sig)))) "both for hook_func"))))

(deftest pointer-gtype-records
  (testing "a record whose GType is a pointer type is a plain struct"
    (let [g   (gir/parse-string (clojure.string/replace hooks-gir "\"Thing\"" "\"RenderReplay\""))
          reg (t/registry [(assoc g :name "Gsk")])]
      (is (nil? (:get-type (get reg "Gsk.RenderReplay")))))
    (let [g   (gir/parse-string hooks-gir)
          reg (t/registry [g])]
      (is (= "hk_thing_get_type" (:get-type (get reg "Hk.Thing")))))))
