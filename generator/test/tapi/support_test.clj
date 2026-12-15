(ns tapi.support-test
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [tapi.gen :as gen]
            [giran.gir :as gir]
            [tapi.support :as support]
            [tapi.types :as types]))

(def demo
  "<repository xmlns=\"x\" xmlns:c=\"y\" xmlns:glib=\"z\">
  <namespace name=\"Demo\" version=\"1.0\" shared-library=\"libdemo.so.1\">
    <class name=\"Thing\" c:type=\"DemoThing\" parent=\"GObject.Object\"
           glib:type-name=\"DemoThing\" glib:get-type=\"demo_thing_get_type\">
      <method name=\"is_ok\" c:identifier=\"demo_thing_is_ok\">
        <return-value><type name=\"gboolean\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"old\" c:identifier=\"demo_thing_old\" deprecated=\"1\">
        <return-value><type name=\"none\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"load_async\" c:identifier=\"demo_thing_load_async\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"cb\" scope=\"async\" closure=\"1\"><type name=\"Func\" c:type=\"DemoFunc\"/></parameter>
          <parameter name=\"data\"><type name=\"gpointer\"/></parameter>
        </parameters>
      </method>
      <method name=\"each\" c:identifier=\"demo_thing_each\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"cb\" closure=\"1\"><type name=\"BareFunc\" c:type=\"DemoBareFunc\"/></parameter>
          <parameter name=\"data\"><type name=\"gpointer\"/></parameter>
        </parameters>
      </method>
      <method name=\"list_children\" c:identifier=\"demo_thing_list_children\">
        <return-value transfer-ownership=\"container\">
          <type name=\"GLib.HashTable\" c:type=\"GHashTable*\"><type name=\"utf8\"/><type name=\"Thing\"/></type>
        </return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"get_bounds\" c:identifier=\"demo_thing_get_bounds\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"bounds\" direction=\"out\" caller-allocates=\"1\"><type name=\"Rect\" c:type=\"DemoRect*\"/></parameter>
        </parameters>
      </method>
      <method name=\"get_name_out\" c:identifier=\"demo_thing_get_name_out\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"name\" direction=\"out\" caller-allocates=\"0\" transfer-ownership=\"full\"><type name=\"utf8\" c:type=\"char**\"/></parameter>
        </parameters>
      </method>
      <method name=\"move_to\" c:identifier=\"demo_thing_move_to\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"where\"><type name=\"Rect\" c:type=\"DemoRect\"/></parameter>
        </parameters>
      </method>
      <property name=\"visible\" writable=\"1\"><type name=\"gboolean\"/></property>
      <property name=\"state\" writable=\"1\"><type name=\"GLib.Variant\"/></property>
      <property name=\"surface\"><type name=\"Elsewhere.Surface\"/></property>
      <property name=\"hidden\" introspectable=\"0\"/>
      <property name=\"legacy\" deprecated=\"1\"><type name=\"gboolean\"/></property>
      <glib:signal name=\"changed\"><return-value><type name=\"none\"/></return-value></glib:signal>
      <glib:signal name=\"got-ids\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <parameter name=\"ids\"><array c:type=\"gint*\"><type name=\"gint\"/></array></parameter>
        </parameters>
      </glib:signal>
    </class>
    <record name=\"Rect\" c:type=\"DemoRect\"/>
    <callback name=\"Func\" c:type=\"DemoFunc\">
      <return-value><type name=\"none\"/></return-value>
      <parameters><parameter name=\"user_data\"><type name=\"gpointer\"/></parameter></parameters>
    </callback>
    <callback name=\"BareFunc\" c:type=\"DemoBareFunc\"><return-value><type name=\"none\"/></return-value></callback>
  </namespace>
</repository>")

(def glib
  "<repository xmlns=\"x\" xmlns:c=\"y\" xmlns:glib=\"z\">
  <namespace name=\"GLib\" version=\"2.0\" shared-library=\"libglib-2.0.so.0\">
    <record name=\"Variant\" c:type=\"GVariant\" glib:type-name=\"GVariant\" glib:get-type=\"intern\"/>
  </namespace>
</repository>")

(def g (gir/parse-string demo))
(def reg (types/registry [g (gir/parse-string glib)]))
(def report (support/namespace-report reg g #{"Thing"}))

(defn- item [kind n]
  (first (filter #(and (= kind (:kind %)) (= n (:name %))) (:items report))))

(deftest statuses-and-constructs
  (testing "callables: the generator's own decision, grouped by construct"
    (is (= {:status :implemented :construct nil}
           (select-keys (item :callable "demo_thing_is_ok") [:status :construct])))
    (is (= :implemented (:status (item :callable "demo_thing_load_async")))
        "a callback with user_data is generated")
    (is (= [:understood "callback type without user_data"]
           ((juxt :status :construct) (item :callable "demo_thing_each"))))
    (is (= [:understood "GLib container (HashTable)"]
           ((juxt :status :construct) (item :callable "demo_thing_list_children"))))
    (is (= [:understood "caller-allocated out parameter"]
           ((juxt :status :construct) (item :callable "demo_thing_get_bounds"))))
    (is (= :implemented (:status (item :callable "demo_thing_get_name_out")))
        "an out parameter holding a string is generated")
    (is (= [:unsupported "struct by value" "Demo.Rect"]
           ((juxt :status :construct :example) (item :callable "demo_thing_move_to")))))
  (testing "deprecated callables are counted, as the generator emits them"
    (is (= :implemented (:status (item :callable "demo_thing_old")))))
  (testing "signals"
    (is (= :implemented (:status (item :signal "Thing::changed"))))
    (is (= [:understood "signal argument: array of numbers or pointers"]
           ((juxt :status :construct) (item :signal "Thing::got-ids")))))
  (testing "properties, by GIR type; non-introspectable ones are left out"
    (is (= :implemented (:status (item :property "Thing:visible"))))
    (is (= :implemented (:status (item :property "Thing:state"))))
    (is (= [:unsupported "property: type unknown to Tapi" "Elsewhere.Surface"]
           ((juxt :status :construct :example) (item :property "Thing:surface"))))
    (is (nil? (item :property "Thing:hidden")))
    (is (= :implemented (:status (item :property "Thing:legacy"))))))

(deftest agrees-with-the-generated-file
  ;; every callable the matrix calls implemented is defined in the generated
  ;; source, and every other one is in its skip list
  (let [src (gen/type-source g reg "Thing" {})]
    (doseq [{:keys [kind name status]} (:items report) :when (= :callable kind)]
      (if (= :implemented status)
        (is (not (str/includes? src (str ";;   " name " --"))) name)
        (is (str/includes? src (str ";;   " name " --")) name)))))

(deftest counts-types
  (is (= 1 (:types report)) "Thing; Rect has no GType")
  (is (= 1 (:generated report))))

(deftest markdown-tables
  (let [md (support/markdown [report] ["header line"])]
    (testing "one row per namespace, with implemented / total"
      (is (str/includes? md "| Demo-1.0 | 4 / 8 (50.0%) | 3 | 1 | 0 | 87.5% |"))
      (is (str/includes? md "| 1 / 2 (50.0%) | 3 / 4 (75.0%) | 1 / 1 |")))
    (testing "one row per construct, with where it is on the roadmap"
      (is (str/includes? md "| callback type without user_data | understood | 1 | 1 |  | Backlog: callbacks"))
      (is (str/includes? md "| struct by value | unsupported | 1 | 1 | Demo.Rect | Known limitations: Graphene's SIMD types, opaque structs |")))
    (is (str/includes? md "header line"))))
