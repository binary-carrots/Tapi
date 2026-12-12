(ns tapi.names-test
  (:require [clojure.test :refer [deftest is testing]]
            [tapi.names :as n]))

(deftest camel->kebab
  (is (= "window" (n/camel->kebab "Window")))
  (is (= "toolbar-view" (n/camel->kebab "ToolbarView")))
  (is (= "gl-area" (n/camel->kebab "GLArea")))
  (is (= "svg-image" (n/camel->kebab "SVGImage")))
  (is (= "css-provider" (n/camel->kebab "CssProvider")))
  (is (= "x11-surface" (n/camel->kebab "X11Surface")))
  ;; as their C functions are spelled
  (is (= "dbus-connection" (n/camel->kebab "DBusConnection")))
  (is (= "debug-controller-dbus" (n/camel->kebab "DebugControllerDBus")))
  (is (= "ipv6-tclass-message" (n/camel->kebab "IPv6TclassMessage")))
  (is (= "point3d" (n/camel->kebab "Point3D")))
  (is (= "builder-cscope" (n/camel->kebab "BuilderCScope"))))

(deftest type-ns
  (is (= "adw.toolbar-view" (n/type-ns "Adw" "ToolbarView")))
  (is (= "gobject.object" (n/type-ns "GObject" "Object"))))

(defn- p [dir] {:name "p" :direction dir})

(defn- c [kind name & [{:keys [params ret] :or {ret "none"}}]]
  {:kind kind :name name :c-name (str "x_" name)
   :params (or params [])
   :return {:type {:name ret}}})

(deftest constructors
  (is (= "new"             (n/base-name (c :constructor "new" {:ret "Widget"}))))
  (is (= "new-with-label"  (n/base-name (c :constructor "new_with_label" {:ret "Widget"}))))
  (is (= "from-string"     (n/base-name (c :constructor "from_string" {:ret "Widget"})))))

(deftest getters
  (is (= "title"  (n/base-name (c :method "get_title" {:ret "utf8"}))))
  (is (= "child"  (n/base-name (c :method "get_child" {:ret "Widget"}))))
  (testing "getters with arguments keep their verb"
    (is (= "get-row-at-index"
           (n/base-name (c :method "get_row_at_index"
                           {:ret "Widget" :params [(p :in)]})))))
  (testing "parameters the caller never sees do not count: a returned array's length"
    (is (= "arguments"
           (n/base-name (assoc-in (c :method "get_arguments" {:params [(p :out)]})
                                  [:return :type] {:array? true :length 0 :elem {:name "utf8"}}))))))

(deftest hidden-parameters
  (testing "an argument's length and a callback's user_data are not parameters of the name"
    (is (= "set-items!"
           (n/base-name (c :method "set_items"
                           {:params [(assoc (p :in) :type {:array? true :length 1})
                                     (p :in)]}))))
    (is (= "watch!"
           (n/base-name (c :method "watch"
                           {:params [(assoc (p :in) :closure 1 :destroy 2) (p :in) (p :in)]}))))))

(deftest predicates
  (is (= "visible?"     (n/base-name (c :method "get_visible" {:ret "gboolean"}))))
  (is (= "is-visible?"  (n/base-name (c :method "is_visible" {:ret "gboolean"}))))
  (is (= "can-shrink?"  (n/base-name (c :method "get_can_shrink" {:ret "gboolean"}))))
  (is (= "has-frame?"   (n/base-name (c :method "get_has_frame" {:ret "gboolean"}))))
  (is (= "has-focus?"   (n/base-name (c :method "has_focus" {:ret "gboolean"}))))
  (is (= "can-focus?"   (n/base-name (c :method "can_focus" {:ret "gboolean"}))))
  (testing "is_x with arguments is still a predicate"
    (is (= "is-ancestor?"
           (n/base-name (c :method "is_ancestor" {:ret "gboolean" :params [(p :in)]}))))))

(deftest commands
  (is (= "set-title!"    (n/base-name (c :method "set_title" {:params [(p :in)]}))))
  (is (= "add-top-bar!"  (n/base-name (c :method "add_top_bar" {:params [(p :in)]}))))
  (is (= "present!"      (n/base-name (c :method "present"))))
  (is (= "init!"         (n/base-name (c :function "init")))))

(deftest undecorated
  (testing "returns a value and has effects: no ! or ?"
    (is (= "grab-focus"  (n/base-name (c :method "grab_focus" {:ret "gboolean"}))))
    (is (= "set-focus-child"
           (n/base-name (c :method "set_focus_child" {:ret "gboolean" :params [(p :in)]})))))
  (testing "returns data through out-params: not a command"
    (is (= "get-size-request"
           (n/base-name (c :method "get_size_request"
                           {:params [(p :out) (p :out)]}))))))

(deftest assign-names-collisions
  (testing "get_foo vs foo"
    (let [m (n/assign-names [(c :method "get_foo" {:ret "utf8"})
                             (c :method "foo" {:ret "utf8"})
                             (c :method "set_bar" {:params [(p :in)]})])]
      (is (= "get-foo"  (m "x_get_foo")))
      (is (= "foo"      (m "x_foo")))
      (is (= "set-bar!" (m "x_set_bar")))))
  (testing "get_visible and is_visible no longer collide"
    (let [m (n/assign-names [(c :method "get_visible" {:ret "gboolean"})
                             (c :method "is_visible" {:ret "gboolean"})])]
      (is (= "visible?"    (m "x_get_visible")))
      (is (= "is-visible?" (m "x_is_visible")))))
  (testing "the one real clash (Gio.File): get_parse_name and parse_name both want parse-name"
    (let [m (n/assign-names [(c :method "get_parse_name" {:ret "utf8"})
                             (c :function "parse_name" {:ret "File" :params [(p :in)]})])]
      (is (= "get-parse-name" (m "x_get_parse_name")))
      (is (= "parse-name"     (m "x_parse_name"))))))

(deftest shadows
  (testing "a callable that shadows another takes its name, as other bindings call it"
    (let [m (n/assign-names [(assoc (c :function "timeout_add_full" {:ret "guint" :params [(p :in)]})
                                    :shadows "timeout_add")
                             (assoc (c :method "get_object" {:ret "GObject.Object" :params [(p :in)]})
                                    :shadows "get_item")
                             (assoc (c :function "idle_add_full" {:ret "guint" :params [(p :in)]})
                                    :shadows "idle_add")])]
      (is (= "timeout-add" (m "x_timeout_add_full")))
      (is (= "get-item"    (m "x_get_object")))
      (is (= "idle-add"    (m "x_idle_add_full"))))))

(deftest core-clash
  (is (n/core-clash? "name"))
  (is (n/core-clash? "type"))
  (is (not (n/core-clash? "label"))))
