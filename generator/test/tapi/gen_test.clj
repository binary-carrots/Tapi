(ns tapi.gen-test
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [giran.gir :as gir]
            [tapi.gen :as gen]
            [tapi.optional :as optional]
            [tapi.optional-rules :as rules]
            [tapi.types :as types]))

(def sample
  "<repository xmlns=\"x\" xmlns:c=\"y\" xmlns:glib=\"z\">
  <namespace name=\"Demo\" version=\"1.0\" shared-library=\"libdemo.so.1\">
    <class name=\"Thing\" c:type=\"DemoThing\" parent=\"GObject.Object\" glib:get-type=\"demo_thing_get_type\">
      <implements name=\"Shape\"/>
      <implements name=\"Gio.ListModel\"/>
      <constructor name=\"new\" c:identifier=\"demo_thing_new\">
        <return-value><type name=\"Thing\" c:type=\"DemoThing*\"/></return-value>
      </constructor>
      <method name=\"set_title\" c:identifier=\"demo_thing_set_title\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"title\" nullable=\"1\"><type name=\"utf8\" c:type=\"const char*\"/></parameter>
        </parameters>
      </method>
      <method name=\"is_ok\" c:identifier=\"demo_thing_is_ok\">
        <return-value><type name=\"gboolean\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"get_size\" c:identifier=\"demo_thing_get_size\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"w\" direction=\"out\" caller-allocates=\"0\"><type name=\"gint\"/></parameter>
          <parameter name=\"h\" direction=\"out\" caller-allocates=\"0\"><type name=\"gint\"/></parameter>
        </parameters>
      </method>
      <method name=\"load\" c:identifier=\"demo_thing_load\" throws=\"1\">
        <return-value><type name=\"gboolean\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"run\" c:identifier=\"demo_thing_run\">
        <return-value><type name=\"gint\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"argc\"><type name=\"gint\"/></parameter>
          <parameter name=\"argv\" nullable=\"1\"><array length=\"0\" zero-terminated=\"0\" c:type=\"char**\"><type name=\"filename\"/></array></parameter>
        </parameters>
      </method>
      <method name=\"set_tags\" c:identifier=\"demo_thing_set_tags\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"tags\"><array c:type=\"const char* const*\"><type name=\"utf8\"/></array></parameter>
        </parameters>
      </method>
      <method name=\"dup_tags\" c:identifier=\"demo_thing_dup_tags\">
        <return-value transfer-ownership=\"full\"><array c:type=\"char**\"><type name=\"utf8\"/></array></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"peek_tags\" c:identifier=\"demo_thing_peek_tags\">
        <return-value transfer-ownership=\"none\"><array c:type=\"const char* const*\"><type name=\"utf8\"/></array></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"get_args\" c:identifier=\"demo_thing_get_args\">
        <return-value transfer-ownership=\"full\"><array length=\"0\" zero-terminated=\"0\" c:type=\"gchar**\"><type name=\"filename\"/></array></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"argc\" direction=\"out\" caller-allocates=\"0\" transfer-ownership=\"full\" optional=\"1\" allow-none=\"1\"><type name=\"gint\"/></parameter>
        </parameters>
      </method>
      <method name=\"set_children\" c:identifier=\"demo_thing_set_children\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"children\"><array c:type=\"DemoThing**\"><type name=\"Thing\"/></array></parameter>
        </parameters>
      </method>
      <method name=\"give_tags\" c:identifier=\"demo_thing_give_tags\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"tags\" transfer-ownership=\"full\"><array c:type=\"char**\"><type name=\"utf8\"/></array></parameter>
        </parameters>
      </method>
      <method name=\"dup_name\" c:identifier=\"demo_thing_dup_name\">
        <return-value transfer-ownership=\"full\"><type name=\"utf8\" c:type=\"char*\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"each\" c:identifier=\"demo_thing_each\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"cb\" closure=\"1\"><type name=\"Func\" c:type=\"DemoFunc\"/></parameter>
          <parameter name=\"data\"><type name=\"gpointer\"/></parameter>
        </parameters>
      </method>
      <method name=\"watch\" c:identifier=\"demo_thing_watch\">
        <return-value><type name=\"guint\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"cb\" scope=\"notified\" closure=\"1\" destroy=\"2\"><type name=\"ItemFunc\" c:type=\"DemoItemFunc\"/></parameter>
          <parameter name=\"data\"><type name=\"gpointer\"/></parameter>
          <parameter name=\"notify\"><type name=\"GLib.DestroyNotify\"/></parameter>
        </parameters>
      </method>
      <method name=\"load_async\" c:identifier=\"demo_thing_load_async\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"cb\" nullable=\"1\" scope=\"async\" closure=\"1\"><type name=\"ItemFunc\" c:type=\"DemoItemFunc\"/></parameter>
          <parameter name=\"data\"><type name=\"gpointer\"/></parameter>
        </parameters>
      </method>
      <method name=\"sort\" c:identifier=\"demo_thing_sort\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"cmp\" scope=\"call\" closure=\"1\"><type name=\"ItemFunc\" c:type=\"DemoItemFunc\"/></parameter>
          <parameter name=\"data\"><type name=\"gpointer\"/></parameter>
        </parameters>
      </method>
      <method name=\"dup_parent\" c:identifier=\"demo_thing_dup_parent\">
        <return-value transfer-ownership=\"full\" nullable=\"1\"><type name=\"Thing\" c:type=\"DemoThing*\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"set_parent\" c:identifier=\"demo_thing_set_parent\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"parent\" nullable=\"1\"><type name=\"Thing\" c:type=\"DemoThing*\"/></parameter>
        </parameters>
      </method>
      <method name=\"take_child\" c:identifier=\"demo_thing_take_child\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"child\" transfer-ownership=\"full\"><type name=\"Thing\" c:type=\"DemoThing*\"/></parameter>
        </parameters>
      </method>
      <method name=\"get_node\" c:identifier=\"demo_thing_get_node\">
        <return-value nullable=\"1\"><type name=\"Node\" c:type=\"DemoNode*\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"get_bounds\" c:identifier=\"demo_thing_get_bounds\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"bounds\" direction=\"out\" caller-allocates=\"1\"><type name=\"Rect\" c:type=\"DemoRect*\"/></parameter>
        </parameters>
      </method>
      <method name=\"set_mode\" c:identifier=\"demo_thing_set_mode\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"mode\"><type name=\"Mode\" c:type=\"DemoMode\"/></parameter>
          <parameter name=\"opts\"><type name=\"Opts\" c:type=\"DemoOpts\"/></parameter>
        </parameters>
      </method>
      <method name=\"get_opts\" c:identifier=\"demo_thing_get_opts\" glib:get-property=\"opts\">
        <return-value><type name=\"Opts\" c:type=\"DemoOpts\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"resize\" c:identifier=\"demo_thing_resize\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"level\"><type name=\"guint8\" c:type=\"guint8\"/></parameter>
          <parameter name=\"scale\"><type name=\"gdouble\" c:type=\"double\"/></parameter>
          <parameter name=\"ratio\"><type name=\"gfloat\" c:type=\"float\"/></parameter>
        </parameters>
      </method>
      <method name=\"get_color\" c:identifier=\"demo_thing_get_color\">
        <return-value nullable=\"1\"><type name=\"Color\" c:type=\"const DemoColor*\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"dup_color\" c:identifier=\"demo_thing_dup_color\">
        <return-value transfer-ownership=\"full\"><type name=\"Color\" c:type=\"DemoColor*\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"paint\" c:identifier=\"demo_thing_paint\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"color\"><type name=\"Color\" c:type=\"const DemoColor*\"/></parameter>
          <parameter name=\"spare\" nullable=\"1\"><type name=\"Color\" c:type=\"const DemoColor*\"/></parameter>
          <parameter name=\"area\"><type name=\"Rect\" c:type=\"DemoRect*\"/></parameter>
        </parameters>
      </method>
      <method name=\"take_color\" c:identifier=\"demo_thing_take_color\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"color\" transfer-ownership=\"full\"><type name=\"Color\" c:type=\"DemoColor*\"/></parameter>
        </parameters>
      </method>
      <method name=\"fetch\" c:identifier=\"demo_thing_fetch\" throws=\"1\">
        <return-value transfer-ownership=\"full\"><type name=\"utf8\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"io_priority\"><type name=\"gint\"/></parameter>
          <parameter name=\"key\"><type name=\"utf8\"/></parameter>
          <parameter name=\"cancellable\" nullable=\"1\"><type name=\"Gio.Cancellable\"/></parameter>
        </parameters>
      </method>
      <method name=\"read_line\" c:identifier=\"demo_thing_read_line\" throws=\"1\">
        <return-value><type name=\"gboolean\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"line\" direction=\"out\" caller-allocates=\"0\" transfer-ownership=\"full\"><type name=\"utf8\" c:type=\"char**\"/></parameter>
          <parameter name=\"label\" direction=\"out\" caller-allocates=\"0\" transfer-ownership=\"none\" nullable=\"1\"><type name=\"utf8\" c:type=\"const char**\"/></parameter>
        </parameters>
      </method>
      <method name=\"get_mode_out\" c:identifier=\"demo_thing_get_mode_out\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"mode\" direction=\"out\" caller-allocates=\"0\"><type name=\"Mode\" c:type=\"DemoMode*\"/></parameter>
        </parameters>
      </method>
      <method name=\"watch\" c:identifier=\"demo_thing_watch\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"property_name\"><type name=\"utf8\" c:type=\"const char*\"/></parameter>
          <parameter name=\"source_property\" nullable=\"1\"><type name=\"utf8\" c:type=\"const char*\"/></parameter>
          <parameter name=\"note\"><type name=\"utf8\" c:type=\"const char*\"/></parameter>
        </parameters>
      </method>
      <glib:signal name=\"switched\">
        <return-value><type name=\"Opts\"/></return-value>
        <parameters><parameter name=\"mode\"><type name=\"Mode\"/></parameter></parameters>
      </glib:signal>
      <glib:signal name=\"changed\"><return-value><type name=\"none\"/></return-value></glib:signal>
      <glib:signal name=\"recolored\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <parameter name=\"color\"><type name=\"Color\"/></parameter>
          <parameter name=\"area\"><type name=\"Rect\"/></parameter>
        </parameters>
      </glib:signal>
      <glib:signal name=\"poked\" detailed=\"1\">
        <return-value><type name=\"none\"/></return-value>
        <parameters><parameter name=\"n\"><type name=\"gint\"/></parameter></parameters>
      </glib:signal>
      <method name=\"get_state\" c:identifier=\"demo_thing_get_state\">
        <return-value transfer-ownership=\"full\" nullable=\"1\"><type name=\"GLib.Variant\" c:type=\"GVariant*\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"peek_state\" c:identifier=\"demo_thing_peek_state\">
        <return-value transfer-ownership=\"none\" nullable=\"1\"><type name=\"GLib.Variant\" c:type=\"GVariant*\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"set_state\" c:identifier=\"demo_thing_set_state\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"state\"><type name=\"GLib.Variant\" c:type=\"GVariant*\"/></parameter>
          <parameter name=\"hint\" nullable=\"1\"><type name=\"GLib.Variant\" c:type=\"GVariant*\"/></parameter>
        </parameters>
      </method>
      <method name=\"give_state\" c:identifier=\"demo_thing_give_state\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"state\" transfer-ownership=\"full\"><type name=\"GLib.Variant\" c:type=\"GVariant*\"/></parameter>
        </parameters>
      </method>
      <glib:signal name=\"state-set\">
        <return-value><type name=\"none\"/></return-value>
        <parameters><parameter name=\"state\"><type name=\"GLib.Variant\"/></parameter></parameters>
      </glib:signal>
    </class>
    <interface name=\"Shape\" c:type=\"DemoShape\">
      <prerequisite name=\"Thing\"/>
      <method name=\"get_area\" c:identifier=\"demo_shape_get_area\">
        <return-value><type name=\"gint\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Shape\"/></instance-parameter></parameters>
      </method>
      <method name=\"get_owner\" c:identifier=\"demo_shape_get_owner\">
        <return-value><type name=\"Shape\" c:type=\"DemoShape*\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Shape\"/></instance-parameter></parameters>
      </method>
    </interface>
    <interface name=\"Marker\" c:type=\"DemoMarker\"/>
    <class name=\"Node\" c:type=\"DemoNode\" glib:fundamental=\"1\"/>
    <record name=\"Rect\" c:type=\"DemoRect\"/>
    <record name=\"Color\" c:type=\"DemoColor\" glib:type-name=\"DemoColor\" glib:get-type=\"demo_color_get_type\">
      <method name=\"copy\" c:identifier=\"demo_color_copy\">
        <return-value transfer-ownership=\"full\"><type name=\"Color\" c:type=\"DemoColor*\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Color\" c:type=\"const DemoColor*\"/></instance-parameter></parameters>
      </method>
      <method name=\"equal\" c:identifier=\"demo_color_equal\">
        <return-value><type name=\"gboolean\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Color\" c:type=\"gconstpointer\"/></instance-parameter>
          <parameter name=\"other\"><type name=\"Color\" c:type=\"gconstpointer\"/></parameter>
        </parameters>
      </method>
      <method name=\"free\" c:identifier=\"demo_color_free\">
        <return-value><type name=\"none\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Color\" c:type=\"DemoColor*\"/></instance-parameter></parameters>
      </method>
    </record>
    <enumeration name=\"Mode\" c:type=\"DemoMode\">
      <member name=\"off\" value=\"0\" c:identifier=\"DEMO_MODE_OFF\"/>
      <member name=\"on_hold\" value=\"1\" c:identifier=\"DEMO_MODE_ON_HOLD\"/>
      <member name=\"3d\" value=\"-1\" c:identifier=\"DEMO_MODE_3D\"/>
    </enumeration>
    <bitfield name=\"Opts\" c:type=\"DemoOpts\">
      <member name=\"none\" value=\"0\" c:identifier=\"DEMO_OPTS_NONE\"/>
      <member name=\"fast\" value=\"1\" c:identifier=\"DEMO_OPTS_FAST\"/>
      <member name=\"big\" value=\"2147483648\" c:identifier=\"DEMO_OPTS_BIG\"/>
    </bitfield>
    <enumeration name=\"Type\" c:type=\"DemoType\">
      <member name=\"a\" value=\"0\" c:identifier=\"DEMO_TYPE_A\"/>
    </enumeration>
    <function name=\"run_later\" c:identifier=\"demo_run_later\">
      <source-position filename=\"../demo/demomain.h\" line=\"10\"/>
      <return-value><type name=\"guint\"/></return-value>
      <parameters>
        <parameter name=\"delay\"><type name=\"guint\"/></parameter>
        <parameter name=\"func\" scope=\"notified\" closure=\"2\" destroy=\"3\"><type name=\"ItemFunc\"/></parameter>
        <parameter name=\"data\"><type name=\"gpointer\"/></parameter>
        <parameter name=\"notify\" scope=\"async\"><type name=\"GLib.DestroyNotify\"/></parameter>
      </parameters>
    </function>
    <function name=\"cancel\" c:identifier=\"demo_cancel\">
      <source-position filename=\"../demo/demomain.h\" line=\"12\"/>
      <return-value><type name=\"none\"/></return-value>
      <parameters><parameter name=\"id\"><type name=\"guint\"/></parameter></parameters>
    </function>
    <function name=\"version\" c:identifier=\"demo_version\">
      <source-position filename=\"demo-version.h\" line=\"3\"/>
      <return-value><type name=\"guint\"/></return-value>
    </function>
    <function name=\"misc\" c:identifier=\"demo_misc\">
      <return-value><type name=\"none\"/></return-value>
    </function>
    <callback name=\"Func\" c:type=\"DemoFunc\"><return-value><type name=\"none\"/></return-value></callback>
    <callback name=\"ItemFunc\" c:type=\"DemoItemFunc\">
      <return-value transfer-ownership=\"full\"><type name=\"Thing\"/></return-value>
      <parameters>
        <parameter name=\"item\"><type name=\"Thing\"/></parameter>
        <parameter name=\"mode\"><type name=\"Mode\"/></parameter>
        <parameter name=\"user_data\" closure=\"2\"><type name=\"gpointer\"/></parameter>
      </parameters>
    </callback>
  </namespace>
</repository>")

(def g   (gir/parse-string sample))
(def gio-mini
  "<repository xmlns=\"x\" xmlns:c=\"y\" xmlns:glib=\"z\">
  <namespace name=\"Gio\" version=\"2.0\" shared-library=\"libgio-2.0.so.0\">
    <class name=\"Cancellable\" c:type=\"GCancellable\" parent=\"GObject.Object\" glib:type-name=\"GCancellable\"/>
  </namespace>
</repository>")

(def glib-mini
  "<repository xmlns=\"x\" xmlns:c=\"y\" xmlns:glib=\"z\">
  <namespace name=\"GLib\" version=\"2.0\" shared-library=\"libglib-2.0.so.0\">
    <record name=\"Variant\" c:type=\"GVariant\" glib:type-name=\"GVariant\" glib:get-type=\"intern\"/>
  </namespace>
</repository>")

(def reg (types/registry [g (gir/parse-string gio-mini) (gir/parse-string glib-mini)]))
(def demo-optional
  "tapi.optional's table for the sample: what the rules give for its
  fetch (see optional-rules)."
  {"demo_thing_fetch" [["io_priority" "0" "G_PRIORITY_DEFAULT"] ["cancellable" "nil" nil]]})

(def src (with-redefs-fn {#'optional/params demo-optional}
           #(gen/type-source g reg "Thing" {})))

(defn- has? [s] (str/includes? src s))

(defn- read-all [text]
  (let [rdr (java.io.PushbackReader. (java.io.StringReader. text))]
    (loop [forms []]
      (let [f (read {:eof ::eof} rdr)]
        (if (= ::eof f) forms (recur (conj forms f)))))))

(deftest output-is-valid-clojure
  (is (seq (read-all src))))

(deftest header-and-ns
  (is (has? "(ns demo.thing"))
  (is (has? ";; Needs libdemo.so.1 declared under :jolt/native in deps.edn."))
  (is (not (has? "load-library!")))
  (is (has? "GENERATED"))
  (testing "library version in the header"
    (is (has? ";; Generated against Demo (version unknown)."))
    (is (str/includes? (gen/type-source (assoc g :packages ["demo-1"]) reg "Thing"
                                        {:library-version "1.2.3"})
                       ";; Generated against demo-1 1.2.3."))))

(deftest wrappers
  (testing "constructor"
    (is (has? "(defn new\n"))
    (is (has? "(ffi/defcfn ^:private c-demo-thing-new \"demo_thing_new\" [] :pointer)")))
  (testing "command returns self; nullable string goes through call-with-cstring"
    (is (has? "(defn set-title!"))
    (is (has? "(tapi/call-with-cstring title (fn [title-p] (c-demo-thing-set-title self-ptr title-p)))"))
    (is (has? "[:pointer :pointer] :void)")))
  (testing "predicate converts the gboolean"
    (is (has? "(defn is-ok?"))
    (is (has? "(tapi/gboolean->bool (obj/keep-alive (c-demo-thing-is-ok self-ptr) self))")))
  (testing "out-params become a returned vector"
    (is (has? "(defn get-size"))
    (is (has? "[(ffi/read w-out :int) (ffi/read h-out :int)]"))
    (is (has? "(ffi/free w-out)")))
  (testing "GError is checked and its slot freed"
    (is (has? "(tapi/check-error! err)"))
    (is (has? "(ffi/free err)")))
  (testing "owned strings are read then freed"
    (is (has? "(tapi/take-string (obj/keep-alive (c-demo-thing-dup-name self-ptr) self))")))
  (testing "signals"
    (is (has? "(defn connect-changed!"))
    (is (has? "(signal/connect! self \"changed\""))
    (is (not (has? "connects to `changed::detail`"))))
  (testing "a detailed signal also takes a detail: poked::detail"
    (is (has? "(defn connect-poked!"))
    (is (has? "([self f] (connect-poked! self nil f))"))
    (is (has? "With `detail`, connects to `poked::detail` only."))
    (is (has? "(signal/connect! self (cond-> \"poked\" detail (str \"::\" (tapi/->name detail)))"))))

(deftest object-handles
  (testing "requires the ownership namespaces"
    (is (has? "[tapi.object :as obj]"))
    (is (has? "[tapi.ownership :as own]")))
  (testing "constructors (transfer=none, maybe floating) go through sink"
    (is (has? "(own/sink (c-demo-thing-new))")))
  (testing "transfer=full returns are adopted"
    (is (has? "(own/adopt (obj/keep-alive (c-demo-thing-dup-parent self-ptr) self))")))
  (testing "the instance is unwrapped"
    (is (has? "(tapi/gboolean->bool (obj/keep-alive (c-demo-thing-is-ok self-ptr) self))")))
  (testing "nullable object arguments are unwrapped, nil becomes NULL"
    (is (has? "(c-demo-thing-set-parent self-ptr (tapi/->ptr parent-ptr))")))
  (testing "transfer=full arguments get a reference of their own"
    (is (has? "(c-demo-thing-take-child self-ptr (own/ref! child-ptr))")))
  (testing "non-GObject classes stay raw pointers"
    (is (has? "(tapi/ptr->obj (obj/keep-alive (c-demo-thing-get-node self-ptr) self))")))
  (testing "object arguments stay reachable until the call returns; a command's self is its result"
    (is (has? "(obj/keep-alive (c-demo-thing-set-parent self-ptr (tapi/->ptr parent-ptr)) parent)\n    self"))
    (is (has? "(obj/keep-alive (c-demo-thing-take-child self-ptr (own/ref! child-ptr)) child)")))
  (testing "a property getter (glib:get-property) only reads: self is not kept; other methods keep it"
    (is (has? "(tapi/flags-> demo.enums/opts (c-demo-thing-get-opts self-ptr))"))
    (is (has? "(obj/keep-alive (c-demo-thing-is-ok self-ptr) self)"))))

(deftest boxed-records
  (testing "a record with a GType comes back as a tapi.boxed handle"
    (is (has? "[tapi.boxed :as boxed]"))
    (is (has? "(boxed/copy (c-demo-color-get-type) (obj/keep-alive (c-demo-thing-get-color self-ptr) self))")
        "transfer=none: a copy of our own")
    (is (has? "(boxed/adopt (c-demo-color-get-type) (obj/keep-alive (c-demo-thing-dup-color self-ptr) self))")
        "transfer=full: adopted"))
  (testing "the file declares the get_type functions it calls, once"
    (is (= 1 (count (re-seq #"\(ffi/defcfn \^:private c-demo-color-get-type \"demo_color_get_type\" \[\] :size_t\)" src)))))
  (testing "record arguments take a handle or a raw pointer; plain structs too"
    (is (has? "(c-demo-thing-paint self-ptr (boxed/ptr color) (tapi/->ptr (boxed/ptr spare)) (boxed/ptr area))")))
  (testing "a transfer=full argument passes a copy for C to consume"
    (is (has? "(c-demo-thing-take-color self-ptr (boxed/dup (c-demo-color-get-type) color))")))
  (testing "signal descriptors carry the GType, so arguments arrive as handles"
    (is (has? "{:args [{:ffi :pointer :marshal :record :gtype (c-demo-color-get-type)} {:ffi :pointer :marshal :record}]")))
  (let [color (gen/type-source g reg "Color" {})]
    (testing "a record's own namespace takes handles as the instance"
      (is (seq (read-all color)))
      (is (str/includes? color "(boxed/adopt (c-demo-color-get-type) (obj/keep-alive (c-demo-color-copy (boxed/ptr self)) self))"))
      (is (str/includes? color "(tapi/gboolean->bool (obj/keep-alive (c-demo-color-equal (boxed/ptr self) (boxed/ptr other)) self other))")
          "gconstpointer is a pointer, not a struct by value"))
    (testing "its free function is withheld: the handle frees the value"
      (is (str/includes? color ";;   demo_color_free -- the tapi.boxed handle frees its value when collected"))
      (is (not (str/includes? color "(defn free"))))))

(deftest variants
  (testing "GVariant is its own kind, not a boxed record"
    (is (has? "[tapi.variant :as variant]")))
  (testing "returns are handles, owning a reference by transfer"
    (is (has? "(variant/take (obj/keep-alive (c-demo-thing-get-state self-ptr) self))"))
    (is (has? "(variant/borrow (obj/keep-alive (c-demo-thing-peek-state self-ptr) self))")))
  (testing "borrowed arguments are lent for the call; nil is checked unless nullable"
    (is (has? "(tapi/bad-argument! \"demo.thing/set-state!\" \"state\" :not-nil \"GLib.Variant\" state)"))
    (is (not (has? "\"hint\" :not-nil")))
    (is (has? "(variant/call-with state (fn [state-p] (variant/call-with hint (fn [hint-p] (c-demo-thing-set-state self-ptr state-p hint-p)))))")))
  (testing "a transfer=full argument gets a reference of its own"
    (is (has? "(c-demo-thing-give-state self-ptr (variant/dup state))")))
  (testing "signal arguments arrive as handles"
    (is (has? "(signal/sig {:args [{:ffi :pointer :marshal :variant}]"))))

(deftest argument-checks
  (testing "integers are checked against their C type's range; the error is built only on failure"
    (is (has? "    (when-not (and (integer? level) (<= 0 level 255))\n      (tapi/bad-argument! \"demo.thing/resize!\" \"level\" :integer \"guint8\" level 0 255))")))
  (testing "floats and doubles take any number, converted for the FFI"
    (is (has? "(when-not (number? scale)\n      (tapi/bad-argument! \"demo.thing/resize!\" \"scale\" :number \"gdouble\" scale))"))
    (is (has? "(c-demo-thing-resize self-ptr level (double scale) (double ratio))")))
  (testing "self is a Demo.Thing: checked once, then passed as the checked pointer"
    (is (has? "  (let [self-ptr (obj/checked-ptr self tc-demo-thing)]\n    (when (nil? self-ptr)\n      (tapi/bad-argument! \"demo.thing/resize!\" \"self\" :type \"DemoThing\" self))")))
  (testing "strings: nil only where GIR allows NULL; property names are left to tapi/->name"
    (is (has? "(when-not (string? note)"))
    (is (has? "(when-not (or (nil? title) (string? title))"))
    (is (not (has? "(when-not (string? property-name)")))
    (is (not (has? "(when-not (or (nil? source-property)"))))
  (testing "objects are checked by type; nil fails the check unless GIR allows NULL"
    (is (has? "child-ptr (obj/checked-ptr child tc-demo-thing)"))
    (is (has? "(when (nil? child-ptr)\n      (tapi/bad-argument! \"demo.thing/take-child!\" \"child\" :type \"DemoThing\" child))"))
    (is (has? "(when (and (some? parent) (nil? parent-ptr))\n      (tapi/bad-argument! \"demo.thing/set-parent!\" \"parent\" :type \"DemoThing\" parent))")))
  (testing "the file declares one type check per checked type"
    (is (= 1 (count (re-seq #"\(def \^:private tc-demo-thing \(obj/type-check :DemoThing \"Demo.Thing\"\)\)" src)))))
  (testing "records are not nil; nullable ones are not checked"
    (is (has? "(when (nil? color)"))
    (is (has? "(when (nil? area)"))
    (is (not (has? "(when (nil? parent)")))
    (is (not (has? "(when (nil? spare)"))))
  (testing "enums and flags are left to their tables"
    (is (not (has? "(when-not (integer? mode)")))))

(deftest string-arrays
  (testing "argv: a collection of strings or nil; argc is hidden and passed as its count"
    (is (has? "(defn run\n"))
    (is (has? "  [self argv]"))
    (is (has? "(when-not (or (nil? argv) (tapi/strings? argv))\n      (tapi/bad-argument! \"demo.thing/run\" \"argv\" :strings-or-nil \"filename[]\" argv))"))
    (is (has? "(tapi/call-with-strv argv (fn [argv-p] (c-demo-thing-run self-ptr (count argv) argv-p)))"))
    (is (has? "\"demo_thing_run\" [:pointer :int :pointer] :int)")))
  (testing "a NULL-terminated array argument; nil is refused where GIR does not allow NULL"
    (is (has? "(when-not (tapi/strings? tags)\n      (tapi/bad-argument! \"demo.thing/set-tags!\" \"tags\" :strings \"utf8[]\" tags))"))
    (is (has? "(tapi/call-with-strv tags (fn [tags-p] (c-demo-thing-set-tags self-ptr tags-p)))")))
  (testing "returned arrays become vectors, freed according to their transfer"
    (is (has? "(tapi/take-strv (obj/keep-alive (c-demo-thing-dup-tags self-ptr) self))"))
    (is (has? "(tapi/read-strv (obj/keep-alive (c-demo-thing-peek-tags self-ptr) self))")))
  (testing "an array returned with its length: the length is read, not returned"
    (is (has? "(defn args\n"))
    (is (has? "(let [argc-out (ffi/alloc :int)]"))
    (is (has? "(tapi/take-string-array ret (ffi/read argc-out :int) :full))"))
    (is (not (has? "[(tapi/take-string-array"))))
  (testing "other arrays, and arrays C would keep, are still skipped"
    (is (has? ";;   demo_thing_set_children -- marshalling not implemented: array"))
    (is (has? ";;   demo_thing_give_tags -- marshalling not implemented: array passed with transfer"))
    (is (not (has? "(defn set-children!")))))

(deftest skips-are-reported
  (is (has? ";; Skipped (not generated yet):"))
  (is (has? ";;   demo_thing_each -- callback marshalling not implemented: Demo.Func has no user_data argument"))
  (is (not (has? "(defn each")))
  (testing "caller-allocated out parameters are skipped, not given a pointer-sized slot"
    (is (has? ";;   demo_thing_get_bounds -- caller-allocated out parameter not supported: bounds"))
    (is (not (has? "(defn get-bounds")))))

(deftest interfaces
  (let [shape (gen/type-source g reg "Shape" {})]
    (testing "an interface generates like a class: methods on handles"
      (is (seq (read-all shape)))
      (is (str/includes? shape "(ns demo.shape"))
      (is (str/includes? shape "(defn area\n"))
      (is (str/includes? shape "(c-demo-shape-get-area self-ptr)"))
      (is (str/includes? shape "(own/acquire (obj/keep-alive (c-demo-shape-get-owner self-ptr) self))")))
    (testing "its docstring names it an interface and lists prerequisites as namespaces"
      (is (str/includes? shape "Demo.Shape (DemoShape), an interface."))
      (is (str/includes? shape "Implemented only by types that are also:\n  demo.thing"))))
  (testing "a class lists its ancestors and interfaces as namespaces, other GIR namespaces included"
    (is (has? "Demo.Thing (DemoThing).\n\n  Inherits from (their functions also take this type's handles):\n  gobject.object\n"))
    (is (has? "Interfaces (their functions also take this type's handles):\n  demo.shape, gio.list-model\""))))

(deftest ancestors-in-the-docstring
  (let [g   (gir/parse-string
             "<repository xmlns=\"x\" xmlns:c=\"y\" xmlns:glib=\"z\">
               <namespace name=\"Demo\" version=\"1.0\">
                 <class name=\"Base\" c:type=\"DemoBase\" parent=\"GObject.Object\"/>
                 <class name=\"Middle\" c:type=\"DemoMiddle\" parent=\"Base\"/>
                 <class name=\"Leaf\" c:type=\"DemoLeaf\" parent=\"Middle\"/>
               </namespace>
             </repository>")
        src (gen/type-source g (types/registry [g]) "Leaf" {})]
    (testing "every ancestor is listed, nearest first"
      (is (str/includes? src "  demo.middle, demo.base, gobject.object\"")))))

(deftest arrays-of-values
  (let [param (fn [n attrs array] (str "<parameter name=\"" n "\" " attrs ">" array "</parameter>"))
        arr   (fn [attrs t] (str "<array " attrs "><type name=\"" t "\"/></array>"))
        self  "<instance-parameter name=\"self\"><type name=\"Doc\"/></instance-parameter>"
        none  "<return-value><type name=\"none\"/></return-value>"
        size  (param "n" "" "<type name=\"gsize\"/>")
        size-out (param "n" "direction=\"out\" transfer-ownership=\"full\"" "<type name=\"gsize\"/>")
        fun   (fn [n ret & ps] (str "<method name=\"" n "\" c:identifier=\"demo_doc_" n "\">" ret
                                    "<parameters>" self (apply str ps) "</parameters></method>"))
        g (gir/parse-string
           (str "<repository xmlns=\"x\" xmlns:c=\"y\" xmlns:glib=\"z\"><namespace name=\"Demo\" version=\"1.0\">"
                "<class name=\"Doc\" c:type=\"DemoDoc\" parent=\"GObject.Object\" glib:type-name=\"DemoDoc\">"
                (fun "save" none (param "data" "" (arr "length=\"1\" zero-terminated=\"0\"" "guint8")) size)
                (fun "load" none (param "data" "direction=\"out\" transfer-ownership=\"full\""
                                        (arr "length=\"1\" zero-terminated=\"0\"" "guint8")) size-out)
                (fun "set_sizes" none (param "sizes" "" (arr "length=\"1\" zero-terminated=\"0\"" "gint")) size)
                (fun "get_sizes" (str "<return-value transfer-ownership=\"none\">"
                                      (arr "length=\"0\" zero-terminated=\"0\"" "gint") "</return-value>") size-out)
                (fun "set_pairs" none (param "a" "" (arr "length=\"2\" zero-terminated=\"0\"" "gint"))
                     (param "b" "" (arr "length=\"2\" zero-terminated=\"0\"" "gint")) size)
                (fun "take" none (param "data" "transfer-ownership=\"full\"" (arr "length=\"1\" zero-terminated=\"0\"" "guint8")) size)
                (fun "save_async" none (param "data" "" (arr "length=\"1\" zero-terminated=\"0\"" "guint8")) size
                     (param "done" "scope=\"async\" closure=\"3\" nullable=\"1\"" "<type name=\"Gio.AsyncReadyCallback\"/>")
                     (param "user_data" "nullable=\"1\"" "<type name=\"gpointer\"/>"))
                (str "<method name=\"close\" c:identifier=\"demo_doc_close\">" none
                     "<parameters><instance-parameter name=\"self\" transfer-ownership=\"full\"><type name=\"Doc\"/></instance-parameter></parameters></method>")
                "</class></namespace></repository>"))
        gio (gir/parse-string
             "<repository xmlns=\"x\" xmlns:c=\"y\" xmlns:glib=\"z\"><namespace name=\"Gio\" version=\"2.0\">
                <callback name=\"AsyncReadyCallback\" c:type=\"GAsyncReadyCallback\">
                  <return-value><type name=\"none\"/></return-value>
                  <parameters><parameter name=\"data\"><type name=\"gpointer\"/></parameter></parameters>
                </callback></namespace></repository>")
        src (gen/type-source g (types/registry [g gio]) "Doc" {})
        has? #(str/includes? src %)]
    (is (seq (read-all src)))
    (testing "bytes: the length is not a parameter, in or out"
      (is (has? "[self data]\n"))
      (is (has? "(tapi/call-with-bytes data (fn [data-p data-n] (c-demo-doc-save self-ptr data-p data-n)))"))
      (is (has? "(tapi/take-bytes (ffi/read data-out :pointer) (ffi/read n-out :size_t) :full)")))
    (testing "numbers are checked, and come back as a vector"
      (is (has? "(tapi/integers? sizes -2147483648 2147483647)"))
      (is (has? "(tapi/call-with-array :int identity sizes (fn [sizes-p sizes-n] "))
      (is (has? "(tapi/take-array :int identity ret (ffi/read n-out :size_t) :none)")))
    (testing "bytes C reads until a callback are kept for it, around its registration"
      (is (has? "(tapi/call-keeping-bytes data done (fn [data-p data-n done] (callback/with-callback ")))
    (testing "two arrays with one length, and one C would free, are skipped"
      (is (has? ";;   demo_doc_set_pairs -- marshalling not implemented: array length n shared"))
      (is (has? ";;   demo_doc_take -- marshalling not implemented: array passed with transfer")))
    (testing "a method that consumes its instance gets a reference of its own"
      (is (has? "(c-demo-doc-close (own/ref! self-ptr))")))))

(deftest virtual-functions
  (let [thing "<class name=\"Thing\" c:type=\"DemoThing\" parent=\"GObject.Object\"
                      glib:type-name=\"DemoThing\" glib:get-type=\"demo_thing_get_type\" STRUCT>
                 <virtual-method name=\"resize\">
                   <return-value transfer-ownership=\"none\"><type name=\"gboolean\" c:type=\"gboolean\"/></return-value>
                   <parameters>
                     <instance-parameter name=\"self\"><type name=\"Thing\" c:type=\"DemoThing*\"/></instance-parameter>
                     <parameter name=\"width\"><type name=\"gint\" c:type=\"int\"/></parameter>
                     <parameter name=\"used\" direction=\"out\" transfer-ownership=\"full\"><type name=\"gint\" c:type=\"int*\"/></parameter>
                   </parameters>
                 </virtual-method>
                 <virtual-method name=\"load\" throws=\"1\">
                   <return-value transfer-ownership=\"none\"><type name=\"none\" c:type=\"void\"/></return-value>
                   <parameters>
                     <instance-parameter name=\"self\"><type name=\"Thing\" c:type=\"DemoThing*\"/></instance-parameter>
                   </parameters>
                 </virtual-method>
               </class>
               <record name=\"ThingClass\" c:type=\"DemoThingClass\" glib:is-gtype-struct-for=\"Thing\">
                 <field name=\"g_type\"><type name=\"gsize\" c:type=\"gsize\"/></field>
                 <field name=\"flags\"><type name=\"gint\" c:type=\"int\"/></field>
                 <field name=\"resize\"><callback name=\"resize\"/></field>
                 <field name=\"load\"><callback name=\"load\"/></field>
               </record>"
        source (fn [struct]
                 (let [g (gir/parse-string
                          (str "<repository xmlns=\"x\" xmlns:c=\"y\" xmlns:glib=\"z\"><namespace name=\"Demo\" version=\"1.0\">"
                               (str/replace thing "STRUCT" struct) "</namespace></repository>"))]
                   (gen/type-source g (types/registry [g]) "Thing" {})))
        src    (source "glib:type-struct=\"ThingClass\"")]
    (is (seq (read-all src)))
    (testing "override-x! takes the class structure, at the offset its layout gives"
      (is (str/includes? src "(defn override-resize!"))
      (is (str/includes? src "(vfunc/override! klass (c-demo-thing-get-type)"))
      (is (str/includes? src "(vfunc/descr {:name \"Demo.Thing.resize\" :offset 16"))
      (is (str/includes? src "{:ffi :pointer :marshal :out :inner {:ffi :int :marshal :none}}"))
      (is (str/includes? src "f answers [C's result used].")))
    (testing "parent-x takes the calling class first; C's out parameters are results"
      (is (str/includes? src "(defn parent-resize\n"))
      (is (str/includes? src "  [cls self width]"))
      (is (str/includes? src "(vfunc/parent-fn \"Demo.Thing.resize\" 16 [:pointer :int :pointer] :int)")))
    (testing "one that reports a GError is skipped, with the reason"
      (is (str/includes? src ";;   DemoThingClass.load -- virtual function not implemented: it reports a GError")))
    (testing "a final class has none"
      (is (not (str/includes? (source "") "override-"))))))

(deftest type-with-nothing-to-bind
  (let [marker (gen/type-source g reg "Marker" {})
        forms  (read-all marker)]
    (testing "still gets a namespace, with no unused requires"
      (is (= 1 (count forms)))
      (is (= '(ns demo.marker "Demo.Marker (DemoMarker), an interface.") (first forms))))
    (testing "and says why it is empty"
      (is (str/includes? marker ";; This type has no functions or signals of its own to bind.")))))

(def gobject-sample
  "<repository xmlns=\"x\" xmlns:c=\"y\" xmlns:glib=\"z\">
  <namespace name=\"GObject\" version=\"2.0\" shared-library=\"libgobject-2.0.so.0\">
    <class name=\"Object\" c:type=\"GObject\">
      <method name=\"ref\" c:identifier=\"g_object_ref\">
        <return-value><type name=\"Object\" c:type=\"gpointer\"/></return-value>
        <parameters><instance-parameter name=\"object\"><type name=\"Object\"/></instance-parameter></parameters>
      </method>
      <method name=\"get_data\" c:identifier=\"g_object_get_data\">
        <return-value><type name=\"gpointer\"/></return-value>
        <parameters>
          <instance-parameter name=\"object\"><type name=\"Object\"/></instance-parameter>
          <parameter name=\"key\"><type name=\"utf8\" c:type=\"const gchar*\"/></parameter>
        </parameters>
      </method>
      <method name=\"freeze_notify\" c:identifier=\"g_object_freeze_notify\">
        <return-value><type name=\"none\"/></return-value>
        <parameters><instance-parameter name=\"object\"><type name=\"Object\"/></instance-parameter></parameters>
      </method>
      <method name=\"get_source_property\" c:identifier=\"g_object_get_source_property\">
        <return-value><type name=\"utf8\" c:type=\"const gchar*\"/></return-value>
        <parameters><instance-parameter name=\"object\"><type name=\"Object\"/></instance-parameter></parameters>
      </method>
      <method name=\"get_label\" c:identifier=\"g_object_get_label\">
        <return-value><type name=\"utf8\" c:type=\"const gchar*\"/></return-value>
        <parameters><instance-parameter name=\"object\"><type name=\"Object\"/></instance-parameter></parameters>
      </method>
      <glib:signal name=\"notify\" detailed=\"1\">
        <return-value><type name=\"none\"/></return-value>
        <parameters><parameter name=\"pspec\"><type name=\"ParamSpec\"/></parameter></parameters>
      </glib:signal>
    </class>
    <class name=\"ParamSpec\" c:type=\"GParamSpec\" glib:fundamental=\"1\"/>
  </namespace>
</repository>")

(deftest withheld-callables
  (let [g   (gir/parse-string gobject-sample)
        src (gen/type-source g (types/registry [g]) "Object" {})]
    (testing "reference counting and raw data are listed as skipped, with the reason"
      (is (str/includes? src ";;   g_object_ref -- reference counting belongs to tapi.ownership; use handles"))
      (is (str/includes? src ";;   g_object_get_data -- raw gpointer data"))
      (is (not (str/includes? src "(defn ref")))
      (is (not (str/includes? src "(defn get-data"))))
    (testing "the rest of GObject.Object is generated as usual"
      (is (str/includes? src "(defn freeze-notify!"))
      (is (seq (read-all src))))
    (testing "a property name returned by get_source_property is a keyword; other strings are not"
      (is (str/includes? src "(keyword (obj/keep-alive (c-g-object-get-source-property self-ptr) self))"))
      (is (str/includes? src "    (obj/keep-alive (c-g-object-get-label self-ptr) self)))")))
    (testing "notify's ParamSpec reaches the handler as the property's name"
      (is (str/includes? src "{:args [{:ffi :pointer :marshal :param-name}]"))
      (is (str/includes? src "(a ParamSpec\n  arrives as its property's name, a keyword)")))))

(deftest enums-and-flags
  (testing "arguments go through the tables in the namespace's enums file"
    (is (has? "(c-demo-thing-set-mode self-ptr (tapi/->enum demo.enums/mode mode) (tapi/->flags demo.enums/opts opts))"))
    (is (has? "            [demo.enums]")))
  (testing "returns and out-params come back as keywords and sets"
    (is (has? "(tapi/flags-> demo.enums/opts (c-demo-thing-get-opts self-ptr))"))
    (is (has? "(tapi/enum-> demo.enums/mode (ffi/read mode-out :int))")))
  (testing "signal descriptors carry their table"
    (is (has? "{:args [{:ffi :int :marshal :enum :table demo.enums/mode}]"))
    (is (has? ":ret {:ffi :uint :marshal :flags :table demo.enums/opts}}")))
  (testing "property-name strings take keywords; other strings do not"
    (is (has? "(tapi/call-with-cstring (tapi/->name source-property) (fn [source-property-p] (c-demo-thing-watch self-ptr (tapi/->name property-name) source-property-p note)))")))
  (let [esrc  (gen/enums-source g {})
        forms (read-all esrc)]
    (testing "the enums namespace is valid Clojure, one def per type"
      (is (= 4 (count forms)))
      (is (str/includes? esrc "(ns demo.enums"))
      (is (str/includes? esrc "(:refer-clojure :exclude [type])")))
    (testing "members in GIR order, kebab-cased; values as numbers"
      (is (str/includes? esrc "(tapi/enum-table \"DemoMode\"\n    [[:off 0]\n     [:on-hold 1]\n     [:3d -1]]))"))
      (is (str/includes? esrc "(tapi/flags-table \"DemoOpts\""))
      (is (str/includes? esrc "[:big 2147483648]")))
    (testing "the docstring lists the keywords"
      (is (str/includes? esrc "\"DemoOpts flags:\n  :none, :fast, :big\"")))))

(deftest callbacks
  (testing "one descriptor per callback type, its user_data marked, enum tables and transfer kept"
    (is (has? "(def ^:private cb-demo-item-func
  (callback/cb {:type \"Demo.ItemFunc\"
                :args [{:ffi :pointer :marshal :object}
                       {:ffi :int :marshal :enum :table demo.enums/mode}
                       {:ffi :pointer :marshal :user-data}]
                :ret {:ffi :pointer :marshal :object :transfer :full}}))"))
    (is (has? "[tapi.callback :as callback]")))
  (testing "the callback is a Clojure function; user_data and destroy are filled in"
    (is (has? "(defn watch!\n"))
    (is (has? "  [self cb]"))
    (is (has? "(when-not (fn? cb)"))
    (is (has? "(callback/with-callback cb-demo-item-func :notified cb self (fn [cb-id] (c-demo-thing-watch self-ptr (callback/pointer cb-demo-item-func cb) cb-id (callback/destroy cb))))")))
  (testing "async: not owned by the instance; nullable callbacks take nil"
    (is (has? "(when-not (or (nil? cb) (fn? cb))"))
    (is (has? "(callback/with-callback cb-demo-item-func :async cb nil (fn [cb-id] (c-demo-thing-load-async self-ptr (callback/pointer cb-demo-item-func cb) cb-id)))")))
  (testing "call scope"
    (is (has? "(callback/with-callback cb-demo-item-func :call cmp nil (fn [cmp-id]")))
  (is (seq (read-all src))))


(deftest gtype
  (testing "a type with glib:get-type gets a public gtype"
    (is (has? "(ffi/defcfn ^:private c-demo-thing-get-type \"demo_thing_get_type\" [] :size_t)"))
    (is (has? "(defn gtype\n  \"The GType of DemoThing (demo_thing_get_type),"))
    (is (has? "  []\n  (c-demo-thing-get-type))")))
  (testing "a type without one does not"
    (is (not (str/includes? (gen/type-source g reg "Marker" {}) "gtype"))))
  (testing "a class without a public class structure is final, and says so when loaded"
    (is (gen/final-class? {:kind :class :type-name "GtkLabel"}))
    (is (gen/final-class? {:kind :class :type-struct "BoxClass" :final? true}))
    (is (not (gen/final-class? {:kind :class :type-struct "BoxClass"})))
    (is (not (gen/final-class? {:kind :interface})))
    (is (not (gen/final-class? {:kind :class :fundamental? true})))
    (is (not (has? "final-type!")) "no glib:type-name, nothing to record")))

(deftest free-functions
  (testing "grouped by header, without directory, extension and library prefix"
    (is (= ["main" "other" "version"] (gen/function-groups g)))
    (is (= "demo.functions.main" (gen/functions-ns "Demo" "main"))))
  (let [main (gen/functions-source g reg "main" {})]
    (testing "a namespace per group, documented with its header"
      (is (= '(ns demo.functions.main "Functions of Demo that belong to no type, from demomain.h.")
             (take 3 (first (read-all main)))))
      (is (str/includes? main "(defn run-later\n"))
      (is (str/includes? main "(defn cancel!\n"))
      (is (not (str/includes? main "demo_version"))))
    (testing "callbacks of free functions are held until the destroy notify: no owner"
      (is (str/includes? main "(callback/with-callback cb-demo-item-func :notified func nil (fn [func-id] (c-demo-run-later delay (callback/pointer cb-demo-item-func func) func-id (callback/destroy func))))")))
    (is (seq (read-all main))))
  (is (thrown? Exception (gen/functions-source g reg "nope" {}))))

(deftest parameter-defaults
  (with-redefs-fn {#'optional/params {"demo_run_later" [["delay" "0" "DEMO_NOW"]]}}
    (fn []
      (let [main (gen/functions-source g reg "main" {})]
        (testing "a listed parameter leaves the positional ones for a trailing options map"
          (is (str/includes? main "  opts, a map, optional:\n    :delay  default DEMO_NOW (0)\""))
          (is (str/includes? main "  ([func]\n   (run-later func nil))\n  ([func opts]\n"))
          (is (str/includes? main "   (when-not (or (nil? opts) (and (map? opts) (every? #{:delay} (keys opts))))\n     (tapi/bad-argument! \"demo.functions.main/run-later\" \"opts\" :options \":delay\" opts))\n   (let [delay (get opts :delay 0)]\n"))
          (is (str/includes? main "(c-demo-run-later delay "))
          (is (seq (read-all main))))))))

(deftest string-out-parameters
  (testing "a pointer-sized slot, read as a char*; a transfer=full string is freed, a none one only copied"
    (is (has? "(let [line-out (ffi/alloc :pointer)\n"))
    (is (has? "label-out (ffi/alloc :pointer)\n"))
    (is (has? "[(tapi/gboolean->bool ret) (tapi/take-string (ffi/read line-out :pointer)) (tapi/peek-string (ffi/read label-out :pointer))]"))
    (is (has? "(ffi/defcfn ^:private c-demo-thing-read-line \"demo_thing_read_line\" [:pointer :pointer :pointer :pointer] :int)"))))

(deftest optional-from-the-table
  (testing "only what the table lists is optional: none of the sample without it"
    (let [plain (gen/type-source g reg "Thing" {})]
      (is (str/includes? plain "  [self io-priority key cancellable]"))))
  (testing "a table entry naming no parameter is an error, not ignored"
    (is (thrown? Exception
                 (with-redefs-fn {#'optional/params {"demo_thing_fetch" [["nope" "0" nil]]}}
                   #(gen/type-source g reg "Thing" {}))))))

(deftest optional-io
  (testing "an io_priority and a nullable cancellable go to the options map, in parameter order"
    (is (has? "  ([self key]\n   (fetch self key nil))\n  ([self key opts]\n"))
    (is (has? "(every? #{:io-priority :cancellable} (keys opts))"))
    (is (has? "   (let [io-priority (get opts :io-priority 0)\n         cancellable (get opts :cancellable nil)]\n"))
    (is (has? "    :io-priority  default G_PRIORITY_DEFAULT (0)\n    :cancellable  default nil\""))
    (is (has? "(c-demo-thing-fetch self-ptr io-priority key (tapi/->ptr cancellable-ptr) err)"))))

(defn- sample-method [n]
  (first (filter #(= n (:name %)) (:methods (first (:classes g))))))

(deftest optional-rules
  (let [found #(rules/candidates reg "Demo" (sample-method %))]
    (testing "the rules give the sample's table (demo-optional)"
      (is (= {:io (demo-optional "demo_thing_fetch")} (found "fetch"))))
    (testing "and nothing for a method with neither parameter"
      (is (= {:io []} (found "read_line"))))))

(def ^:private geo
  "<repository xmlns=\"x\" xmlns:c=\"y\" xmlns:glib=\"z\">
  <namespace name=\"Geo\" version=\"1.0\" shared-library=\"libgeo.so.1\">
    <record name=\"Point\" c:type=\"GeoPoint\" glib:get-type=\"geo_point_get_type\">
      <field name=\"x\" writable=\"1\"><type name=\"gint\" c:type=\"int\"/></field>
      <field name=\"y\" writable=\"1\"><type name=\"gint\" c:type=\"int\"/></field>
      <method name=\"add\" c:identifier=\"geo_point_add\">
        <return-value transfer-ownership=\"none\"><type name=\"Point\" c:type=\"GeoPoint\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Point\" c:type=\"const GeoPoint*\"/></instance-parameter>
          <parameter name=\"other\"><type name=\"Point\" c:type=\"GeoPoint\"/></parameter>
        </parameters>
      </method>
    </record>
    <record name=\"Opaque\" c:type=\"GeoOpaque\"/>
    <record name=\"Cursor\" c:type=\"GeoCursor\" glib:get-type=\"geo_cursor_get_type\">
      <field name=\"pos\" readable=\"0\" private=\"1\"><type name=\"gint\" c:type=\"int\"/></field>
    </record>
    <function name=\"origin\" c:identifier=\"geo_origin\">
      <return-value><type name=\"none\"/></return-value>
      <parameters>
        <parameter name=\"p\" direction=\"out\" caller-allocates=\"1\" transfer-ownership=\"none\"><type name=\"Point\" c:type=\"GeoPoint*\"/></parameter>
      </parameters>
    </function>
    <function name=\"start\" c:identifier=\"geo_start\">
      <return-value><type name=\"none\"/></return-value>
      <parameters>
        <parameter name=\"c\" direction=\"out\" caller-allocates=\"1\" transfer-ownership=\"none\"><type name=\"Cursor\" c:type=\"GeoCursor*\"/></parameter>
      </parameters>
    </function>
    <function name=\"hide\" c:identifier=\"geo_hide\">
      <return-value><type name=\"none\"/></return-value>
      <parameters><parameter name=\"o\"><type name=\"Opaque\" c:type=\"GeoOpaque\"/></parameter></parameters>
    </function>
    <function name=\"fill\" c:identifier=\"geo_fill\">
      <return-value><type name=\"none\"/></return-value>
      <parameters>
        <parameter name=\"o\" direction=\"out\" caller-allocates=\"1\" transfer-ownership=\"none\"><type name=\"Opaque\" c:type=\"GeoOpaque*\"/></parameter>
      </parameters>
    </function>
  </namespace>
</repository>")

(deftest structs-with-a-layout
  (let [geo-ns (gir/parse-string geo)
        reg    (types/registry [geo-ns])
        point  (gen/type-source geo-ns reg "Point" {})
        fns    (gen/functions-source geo-ns reg "other" {})
        has    (fn [s x] (str/includes? s x))]
    (is (seq (read-all point)))
    (is (seq (read-all fns)))
    (testing "the type's description, with its layout and fields"
      (is (has point "(boxed/record-type \"GeoPoint\" (c-geo-point-get-type)"))
      (is (has point "(ffi/layout [:struct [[:x :int] [:y :int]]])"))
      (is (has point ":x {:kind :number :ffi :int :path :x :writable? true}")))
    (testing "a struct by value: its bytes for the FFI, a new handle for the result"
      (is (has point "[:pointer [:by-value [:struct [[:x :int] [:y :int]]]]] [:by-value [:struct [[:x :int] [:y :int]]]])"))
      (is (has point "(boxed/returning rec-geo-point (fn [ret-p] (c-geo-point-add ret-p self-p other-p)))")))
    (testing "a value struct takes a map, also as self"
      (is (has point "(boxed/call-with rec-geo-point self (fn [self-p] (boxed/call-with rec-geo-point other (fn [other-p]")))
    (testing "from-map builds one"
      (is (has point "(defn from-map"))
      (is (has point "(boxed/from-map rec-geo-point m)")))
    (testing "C fills in a handle of ours, which is the result and is not freed"
      (is (has fns "(let [p-out (boxed/alloc rec-geo-point)]"))
      (is (has fns "(c-geo-origin (boxed/ptr p-out))"))
      (is (not (has fns "(ffi/free p-out)"))))
    (testing "a struct with private fields is filled in too, but takes no map"
      (is (has fns "(boxed/alloc rec-geo-cursor)"))
      (is (not (has fns "(defn from-map"))))
    (testing "without a layout, by value and caller-allocated stay out"
      (is (has fns ";;   geo_hide -- struct by value: Geo.Opaque (no fields (opaque))"))
      (is (has fns ";;   geo_fill -- caller-allocated out parameter not supported: o (Geo.Opaque: no fields (opaque))")))))

(deftest blocking-calls
  (let [blocking? @#'gen/blocking?
        param     (fn [t] {:name "p" :type {:name t}})
        sync-call {:c-name "g_file_delete" :throws? true :params [(param "Gio.Cancellable")]}]
    (testing "calls that run a main loop, so futures can allocate meanwhile"
      (is (blocking? {:c-name "g_application_run" :params []} [:pointer :int :pointer])))
    (testing "synchronous calls, known by their cancellable"
      (is (blocking? sync-call [:pointer :pointer :pointer])))
    (testing "not the async ones, which return at once"
      (is (not (blocking? (update sync-call :params conj (param "AsyncReadyCallback")) [:pointer]))))
    (testing "not with a string argument, which Jolt refuses"
      (is (not (blocking? sync-call [:pointer :string]))))
    (testing "not an ordinary call"
      (is (not (blocking? {:c-name "gtk_button_new" :params []} []))))))

(deftest core-functions-are-not-shadowed
  (let [unshadow @#'gen/unshadow]
    (is (= "(clojure.core/double x)" (unshadow "a.b" ["double"] "(double x)")))
    (is (= "(double x)" (unshadow "a.b" [] "(double x)")))
    (is (= "(defn get" (unshadow "a.b" ["get"] "(defn get")) "defined, not called")
    (is (thrown-with-msg? Exception #"a.b defines get" (unshadow "a.b" ["get"] "(get opts :x)")))))

(deftest what-ships
  (let [g {:name    "GLib"
           :classes [{:kind :class :name "Plain"} {:kind :class :name "Old" :deprecated? true}]
           :records [{:kind :record :name "PlainClass" :class-struct-for "Plain"}
                     {:kind :record :name "Boxed" :get-type "g_boxed_get_type"}
                     {:kind :record :name "Nothing"}
                     {:kind :record :name "Mutex" :get-type "g_mutex_get_type"}]}]
    (is (= ["Boxed" "Old" "Plain"] (gen/bindable-types g)) "deprecated types ship too")))

(deftest errors
  (let [g   (gir/parse-string
             "<repository xmlns=\"http://www.gtk.org/introspection/core/1.0\" xmlns:c=\"http://www.gtk.org/introspection/c/1.0\" xmlns:glib=\"http://www.gtk.org/introspection/glib/1.0\" version=\"1.2\">
               <namespace name=\"Demo\" version=\"1.0\">
                 <enumeration name=\"SpawnError\" c:type=\"DemoSpawnError\" glib:error-domain=\"demo-exec-error-quark\">
                   <member name=\"too_big\" value=\"0\" c:identifier=\"DEMO_SPAWN_ERROR_TOO_BIG\"/>
                   <member name=\"2big\" value=\"0\" c:identifier=\"DEMO_SPAWN_ERROR_2BIG\"/>
                   <member name=\"fork\" value=\"1\" c:identifier=\"DEMO_SPAWN_ERROR_FORK\"/>
                 </enumeration>
                 <enumeration name=\"Plain\" c:type=\"DemoPlain\"><member name=\"a\" value=\"0\" c:identifier=\"DEMO_PLAIN_A\"/></enumeration>
               </namespace></repository>")
        src (gen/errors-source g ["Gio"] {})]
    (is (= 2 (count (read-all src))) "the namespace and one domain; Plain is no error")
    (testing "the prefix is the constants', not the domain's"
      (is (str/includes? src "(tapi/error-domain! \"demo-exec-error-quark\" \"demo-spawn-error\" enums/spawn-error)")))
    (testing "the docstring has one name for a code"
      (is (str/includes? src "  :demo-spawn-error/too-big, :demo-spawn-error/fork"))
      (is (not (str/includes? src "2big"))))
    (is (str/includes? src "[gio.errors]"))))

(def dep-gir
  "<repository xmlns=\"x\" xmlns:c=\"y\" xmlns:glib=\"z\">
  <namespace name=\"Dep\" version=\"1.0\" shared-library=\"libdep.so.1\">
    <class name=\"Widget\" c:type=\"DepWidget\" glib:type-name=\"DepWidget\" glib:get-type=\"dep_widget_get_type\">
      <method name=\"show\" c:identifier=\"dep_widget_show\" deprecated=\"1\" deprecated-version=\"4.10\">
        <doc-deprecated xml:space=\"preserve\">Use [method@Dep.Widget.set_visible]
   instead</doc-deprecated>
        <return-value><type name=\"none\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Widget\"/></instance-parameter></parameters>
      </method>
      <method name=\"set_visible\" c:identifier=\"dep_widget_set_visible\">
        <return-value><type name=\"none\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Widget\"/></instance-parameter>
          <parameter name=\"visible\"><type name=\"gboolean\"/></parameter></parameters>
      </method>
      <glib:signal name=\"poked\" deprecated=\"1\"><return-value><type name=\"none\"/></return-value></glib:signal>
    </class>
    <class name=\"Tree\" c:type=\"DepTree\" glib:type-name=\"DepTree\" glib:get-type=\"dep_tree_get_type\"
           deprecated=\"1\" deprecated-version=\"4.12\">
      <doc-deprecated xml:space=\"preserve\">Use #DepList</doc-deprecated>
      <constructor name=\"new\" c:identifier=\"dep_tree_new\">
        <return-value><type name=\"Tree\" c:type=\"DepTree*\"/></return-value>
      </constructor>
    </class>
  </namespace>
</repository>")

(deftest deprecated
  (let [g   (gir/parse-string dep-gir)
        reg (types/registry [g])
        w   (gen/type-source g reg "Widget" {})
        t   (gen/type-source g reg "Tree" {})]
    (testing "GIR's version and note are read"
      (is (= {:deprecated? true :deprecated-version "4.10"
              :deprecated-doc "Use [method@Dep.Widget.set_visible]\n   instead"}
             (select-keys (first (:methods (gir/find-type g "Widget")))
                          [:deprecated? :deprecated-version :deprecated-doc]))))
    (is (seq (read-all w)))
    (is (seq (read-all t)))
    (testing "a deprecated function is generated, marked for clj-kondo and clojure-lsp"
      (is (str/includes? w "(defn show!\n  \"dep_widget_show\n\n  (self) -> none\n\n  Deprecated since Dep 4.10. Use Dep.Widget.set_visible instead.\"\n  {:deprecated \"4.10\"}\n  [self]\n")))
    (testing "and warns when called"
      (is (str/includes? w "  (tapi/deprecated! \"dep.widget/show! (dep_widget_show) is deprecated since Dep 4.10. Use Dep.Widget.set_visible instead.\")\n")))
    (testing "the rest of the type is not"
      (is (not (str/includes? (re-find #"(?s)\(defn set-visible!.*?\n\n" w) "deprecated"))))
    (testing "a deprecated signal, with no version"
      (is (str/includes? w "  {:deprecated true}\n  [self f]\n  (tapi/deprecated! \"dep.widget/connect-poked! (signal poked) is deprecated in Dep.\")")))
    (testing "a deprecated type: the namespace is marked, and its functions with the type's note"
      (is (str/includes? t "(ns ^{:deprecated \"4.12\"} dep.tree\n"))
      (is (str/includes? t "Deprecated since Dep 4.12. Use DepList.\""))
      (is (str/includes? t "  {:deprecated \"4.12\"}\n  []\n  (tapi/deprecated! \"dep.tree/new (dep_tree_new) is deprecated since Dep 4.12. Dep.Tree is deprecated. Use DepList.\")")))
    (testing "with the registry's name index, Tapi's names; what Tapi lacks keeps GIR's"
      (let [reg (assoc reg ::gen/names (gen/name-index [g] reg))
            w   (gen/type-source g reg "Widget" {})
            t   (gen/type-source g reg "Tree" {})]
        (is (= "dep.widget/set-visible!" (get (::gen/names reg) "Dep.Widget.set_visible")
               (get (::gen/names reg) "dep_widget_set_visible")))
        (is (= "dep.tree" (get (::gen/names reg) "DepTree")))
        (is (= "dep.widget/connect-poked!" (get (::gen/names reg) "Dep.Widget::poked")))
        (is (str/includes? w "Use dep.widget/set-visible! instead.\")"))
        (is (str/includes? t "is deprecated since Dep 4.12. dep.tree is deprecated. Use DepList.\")"))
        (let [plain @#'gen/plain-doc]
          (is (= "Use dep.tree, not DepTreeish, or dep.widget/set-visible! (dep_unknown)"
                 (plain reg "Dep" "Use DepTree, not DepTreeish, or dep_widget_set_visible (dep_unknown)"))
              "bare C names, exact ones only"))))
    (testing "links to the library's documentation become absolute"
      (let [doc-url @#'gen/doc-url]
        (is (= "https://gnome.pages.gitlab.gnome.org/libadwaita/doc/1-latest/migrating.html#x"
               (doc-url "Adw" "migrating.html#x")))
        (is (= "https://docs.gtk.org/gtk4/class.GLArea.html" (doc-url "Gsk" "../gtk4/class.GLArea.html")))
        (is (= "https://example.org/a" (doc-url "Dep" "https://example.org/a")))
        (is (nil? (doc-url "Dep" "guide.html")))))))

(def cb-gir
  "<repository xmlns=\"x\" xmlns:c=\"y\" xmlns:glib=\"z\">
  <namespace name=\"Cb\" version=\"1.0\" shared-library=\"libcb.so.1\">
    <callback name=\"TranslateFunc\" c:type=\"CbTranslateFunc\">
      <return-value transfer-ownership=\"none\"><type name=\"utf8\" c:type=\"const gchar*\"/></return-value>
      <parameters>
        <parameter name=\"str\" transfer-ownership=\"none\"><type name=\"utf8\" c:type=\"const gchar*\"/></parameter>
        <parameter name=\"data\" closure=\"1\"><type name=\"gpointer\"/></parameter>
      </parameters>
    </callback>
    <callback name=\"SizeFunc\" c:type=\"CbSizeFunc\">
      <return-value><type name=\"gboolean\"/></return-value>
      <parameters>
        <parameter name=\"size\"><type name=\"gint\"/></parameter>
        <parameter name=\"width\" direction=\"out\" caller-allocates=\"0\" transfer-ownership=\"full\"><type name=\"gint\" c:type=\"int*\"/></parameter>
        <parameter name=\"names\" transfer-ownership=\"none\">
          <array length=\"3\" c:type=\"char**\"><type name=\"utf8\"/></array>
        </parameter>
        <parameter name=\"n_names\"><type name=\"gsize\"/></parameter>
        <parameter name=\"data\" closure=\"4\"><type name=\"gpointer\"/></parameter>
      </parameters>
    </callback>
    <function name=\"set_translate\" c:identifier=\"cb_set_translate\">
      <return-value><type name=\"none\"/></return-value>
      <parameters>
        <parameter name=\"func\" scope=\"notified\" closure=\"1\" destroy=\"2\"><type name=\"TranslateFunc\"/></parameter>
        <parameter name=\"data\"><type name=\"gpointer\"/></parameter>
        <parameter name=\"notify\" scope=\"async\"><type name=\"GLib.DestroyNotify\"/></parameter>
      </parameters>
    </function>
    <function name=\"measure\" c:identifier=\"cb_measure\">
      <return-value><type name=\"none\"/></return-value>
      <parameters>
        <parameter name=\"func\" scope=\"call\" closure=\"1\"><type name=\"SizeFunc\"/></parameter>
        <parameter name=\"data\"><type name=\"gpointer\"/></parameter>
      </parameters>
    </function>
  </namespace>
</repository>")

(deftest callbacks-with-outs-arrays-and-kept-strings
  (let [g   (gir/parse-string cb-gir)
        reg (types/registry [g])
        src (gen/functions-source g reg "other" {})]
    (is (seq (read-all src)))
    (is (not (str/includes? src ";; Skipped")) "both functions generated")
    (testing "a string result C keeps: a pointer to an interned copy"
      (is (str/includes? src ":ret {:ffi :pointer :marshal :string}")))
    (testing "an out argument, and an array whose length f does not get"
      (is (str/includes? src "{:ffi :pointer :marshal :out :inner {:ffi :int :marshal :none}}"))
      (is (str/includes? src "{:ffi :pointer :marshal :array :elem {:ffi :pointer :marshal :string} :length 3}"))
      (is (str/includes? src "{:ffi :size_t :marshal :hidden}")))
    (testing "a string argument stays a string"
      (is (str/includes? src ":args [{:ffi :string :marshal :string}")))))
