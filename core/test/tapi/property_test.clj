(ns tapi.property-test
  "tapi.property against Gio types, which need no display: GSocketClient (enum,
  flags, uint, boolean and interface-typed object properties), GApplication
  (nullable string, flags, read-only), GSimpleAction (construct-only, and a
  boxed GVariantType) and GBytesIcon (a boxed GBytes). Writing a boxed
  property is checked against real GTK (it.gtk-smoke): Gio's are all
  construct-only."
  (:require [clojure.test :refer [deftest is testing]]
            [jolt.ffi :as ffi]
            [tapi.boxed :as boxed]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.property :as p]
            [tapi.value :as value]
            [tapi.variant :as variant]
            [gobject.enums]))

(ffi/defcfn ^:private socket-client-new "g_socket_client_new" [] :pointer)
(ffi/defcfn ^:private application-new "g_application_new" [:pointer :int] :pointer)
(ffi/defcfn ^:private simple-action-new "g_simple_action_new" [:string :pointer] :pointer)
(ffi/defcfn ^:private simple-action-new-typed "g_simple_action_new" [:string :pointer] :pointer)
(ffi/defcfn ^:private simple-action-new-stateful "g_simple_action_new_stateful" [:string :pointer :pointer] :pointer)
(ffi/defcfn ^:private resolver-get-default "g_proxy_resolver_get_default" [] :pointer)
(ffi/defcfn ^:private binding-flags-type "g_binding_flags_get_type" [] :size_t)
(ffi/defcfn ^:private variant-type-new "g_variant_type_new" [:string] :pointer)
(ffi/defcfn ^:private variant-type-free "g_variant_type_free" [:pointer] :void)
(ffi/defcfn ^:private variant-type-dup-string "g_variant_type_dup_string" [:pointer] :pointer)
(ffi/defcfn ^:private bytes-new "g_bytes_new" [:string :size_t] :pointer)
(ffi/defcfn ^:private bytes-unref "g_bytes_unref" [:pointer] :void)
(ffi/defcfn ^:private bytes-get-size "g_bytes_get_size" [:pointer] :size_t)
(ffi/defcfn ^:private g-object-unref "g_object_unref" [:pointer] :void)
(ffi/defcfn ^:private bytes-icon-new "g_bytes_icon_new" [:pointer] :pointer)

(defn- thrown-data [f]
  (try (f) nil (catch Exception e (ex-data e))))


;; No main loop runs here, so this thread is GTK's by declaration: releases
;; and flush! run on it (see tapi.ownership/main-thread?).
(own/claim-main-thread!)

(deftest scalars
  (let [c (own/adopt (socket-client-new))]
    (testing "uint"
      (is (= 0 (p/get c :timeout)))
      (p/set! c :timeout 30)
      (is (= 30 (p/get c :timeout))))
    (testing "boolean, both ways"
      (is (true? (p/get c :enable-proxy)))
      (p/set! c :enable-proxy false)
      (is (false? (p/get c :enable-proxy))))
    (testing "names are keywords or strings"
      (is (= 30 (p/get c "timeout"))))
    (testing "set! takes several pairs and answers its object"
      (is (identical? c (p/set! c :timeout 5 :enable-proxy true)))
      (is (= [5 true] [(p/get c :timeout) (p/get c :enable-proxy)])))))

(deftest enums-and-flags
  (let [c (own/adopt (socket-client-new))]
    (testing "an enum is a keyword"
      (is (= :invalid (p/get c :family)))
      (p/set! c :family :ipv6)
      (is (= :ipv6 (p/get c :family)))
      (p/set! c :protocol :tcp)
      (is (= :tcp (p/get c :protocol))))
    (testing "an integer goes in too"
      (p/set! c :family 2)
      (is (= :ipv4 (p/get c :family))))
    (testing "an unknown keyword says what was expected"
      (is (= {:type :tapi/unknown-enum :enum "GSocketFamily" :value :ipv5
              :expected [:invalid :ipv4 :ipv6 :unix] :did-you-mean :ipv4
              :property :family :object "GSocketClient"}
             (thrown-data #(p/set! c :family :ipv5)))))
    (testing "the message names the object, the property and the guess"
      (is (re-find #"^Cannot set GSocketClient:family: No GSocketFamily value :ipv5; did you mean :ipv4\?"
                   (try (p/set! c :timeout 1 :family :ipv5) "" (catch Exception e (ex-message e))))))
    (testing "a string is not an enum value, and the error has the same keys"
      (is (= [:tapi/unknown-enum [:invalid :ipv4 :ipv6 :unix]]
             ((juxt :type :expected) (thrown-data #(p/set! c :family "ipv4")))))))
  (let [a (own/adopt (application-new 0 0))]
    (testing "flags are a set of keywords"
      (is (= #{} (p/get a :flags)))
      (p/set! a :flags #{:handles-open :non-unique})
      (is (= #{:handles-open :non-unique} (p/get a :flags))))))

(deftest strings
  (let [a (own/adopt (application-new 0 0))]
    (is (nil? (p/get a :application-id)) "NULL is nil")
    (p/set! a :application-id "org.example.Test")
    (is (= "org.example.Test" (p/get a :application-id)))
    (p/set! a :application-id nil)
    (is (nil? (p/get a :application-id)))))

(deftest objects
  (let [c (own/adopt (socket-client-new))
        r (own/acquire (resolver-get-default))]
    (testing "an interface-typed property holds the canonical handle"
      ;; unset, GSocketClient answers the default resolver
      (is (identical? r (p/get c :proxy-resolver)))
      (p/set! c :proxy-resolver r)
      (is (identical? r (p/get c :proxy-resolver))))
    (testing "nil and a raw pointer go in as well"
      (p/set! c :proxy-resolver nil)
      (p/set! c :proxy-resolver (obj/ptr r))
      (is (identical? r (p/get c :proxy-resolver))))))

(defn- variant-type-string [p]
  (let [s (variant-type-dup-string p)]
    (try (ffi/ptr->string s) (finally (ffi/free s)))))

;; GBytes is { gconstpointer data; gsize size; gatomicrefcount ref_count; ... }.
;; Private, but stable for over a decade; only this test reads it.
(defn- bytes-refcount [p] (ffi/read p :int32 16))

;; Runs in its own frame so the handle is unreachable afterwards.
(defn- get-and-drop [o n] (p/get o n) nil)

(deftest boxed-values
  (testing "a boxed property is a handle that owns a copy"
    (let [vt (variant-type-new "s")
          s  (own/adopt (simple-action-new-typed "go" vt))
          b  (p/get s :parameter-type)]
      (variant-type-free vt)                 ; the action has its own copy
      (is (boxed/boxed? b))
      (is (= "GVariantType" (boxed/type-name b)))
      (is (= "s" (variant-type-string (boxed/ptr b))))
      (is (re-find #"^#GIBoxed\[GVariantType 0x" (str b)))
      (is (not= (boxed/ptr b) (boxed/ptr (p/get s :parameter-type)))
          "each read is a copy of its own")))
  (testing "NULL is nil"
    (is (nil? (p/get (own/adopt (simple-action-new "go" 0)) :parameter-type))))
  (testing "a collected handle frees its copy"
    ;; The test owns the icon (a plain reference, not a handle), so the icon's
    ;; own reference to the bytes does not depend on when a handle is collected.
    (let [bs     (bytes-new "hello" 5)
          ip     (bytes-icon-new bs)
          before (bytes-refcount bs)]            ; ours and the icon's
      (is (= 2 before))
      (let [b (p/get ip :bytes)]
        (is (= 5 (bytes-get-size (boxed/ptr b))))
        (is (= 3 (bytes-refcount bs)) "a GBytes copy is a reference")
        (get-and-drop ip :bytes)
        (own/collect!)
        (is (= 3 (bytes-refcount bs)) "only the dropped handle's reference went")
        ;; b's last use: once this returns, b is garbage
        (is (= 5 (bytes-get-size (boxed/ptr b)))))
      (own/collect!)
      (is (= 2 (bytes-refcount bs)) "every handle has let go")
      (g-object-unref ip)
      (is (= 1 (bytes-refcount bs)))
      (bytes-unref bs))))

(deftest variant-values
  (let [s (own/adopt (simple-action-new-stateful "go" 0 (variant/floating "i" 1)))]
    (testing "a GVariant property reads as a handle"
      (let [v (p/get s :state)]
        (is (variant/variant? v))
        (is (= "i" (variant/type-string v)))
        (is (= 1 @v))))
    (testing "and takes a handle"
      (p/set! s :state (variant/new "i" 5))
      (is (= (variant/new "i" 5) (p/get s :state))))
    (testing "or a Clojure value, whose type is inferred when the property says \"*\""
      ;; GSimpleAction:state takes any type, then refuses one that is not
      ;; the action's: an int64 would be refused, so ask for a string action
      (let [t (own/adopt (simple-action-new-stateful "say" 0 (variant/floating "s" "hi")))]
        (p/set! t :state "there")
        (is (= "there" @(p/get t :state)))))
    (testing "a value that makes no GVariant: tapi.variant's error, naming the property"
      (is (= {:type :tapi/bad-variant-value :property :state :object "GSimpleAction" :value []}
             (select-keys (thrown-data #(p/set! s :state [])) [:type :property :object :value])))))
  (is (nil? (p/get (own/adopt (simple-action-new "go" 0)) :state)) "NULL is nil"))

(deftest errors
  (let [c (own/adopt (socket-client-new))
        a (own/adopt (application-new 0 0))
        s (own/adopt (simple-action-new "go" 0))]
    (testing "an unknown name suggests a near miss"
      (is (= {:type :tapi/unknown-property :property :timeot :object "GSocketClient"
              :did-you-mean :timeout}
             (thrown-data #(p/get c :timeot))))
      (is (= "GSocketClient has no property :timeot; did you mean :timeout?"
             (try (p/set! c "timeot" 1) "" (catch Exception e (ex-message e)))))
      (is (= {:type :tapi/unknown-property :property :nope :object "GSocketClient"}
             (thrown-data #(p/get c :nope)))
          "no guess when half the name would change"))
    (is (= :tapi/property-not-writable
           (:type (thrown-data #(p/set! a :is-registered true))))
        "read-only")
    (is (re-find #"construction"
                 (try (p/set! s :name "stop") "" (catch Exception e (ex-message e))))
        "construct-only")
    (is (= "go" (p/get s :name)) "construct-only properties still read")
    (is (= {:type :tapi/odd-arguments :property :family}
           (thrown-data #(p/set! c :timeout 1 :family))))
    (is (re-find #":family has no value"
                 (try (p/set! c :timeout 1 :family) "" (catch Exception e (ex-message e)))))
    (is (= {:type :tapi/odd-arguments :property :family}
           (thrown-data #(p/set! c :timeout 1 "family")))
        "the dangling name is a keyword even when written as a string")
    (is (= :tapi/not-an-object (:type (thrown-data #(p/get nil :timeout)))))))

(deftest bad-values
  (let [c (own/adopt (socket-client-new))
        a (own/adopt (application-new 0 0))]
    (testing "the wrong type says what was expected"
      (is (= {:type :tapi/bad-property-value :value "soon" :value-type "guint"
              :property :timeout :object "GSocketClient"}
             (thrown-data #(p/set! c :timeout "soon"))))
      (is (= "Cannot set GSocketClient:timeout: expected an integer (guint), got \"soon\""
             (try (p/set! c :timeout "soon") "" (catch Exception e (ex-message e))))))
    (testing "out of range, from the C type when the ParamSpec has the full range"
      (is (= {:type :tapi/bad-property-value :value -1 :value-type "guint" :min 0 :max 4294967295
              :property :timeout :object "GSocketClient"}
             (thrown-data #(p/set! c :timeout -1)))))
    (testing "strings and string arrays"
      (is (= :tapi/bad-property-value (:type (thrown-data #(p/set! a :application-id 42)))))
      (is (nil? (p/get a :application-id)) "nothing was set"))
    (testing "an object of the wrong type names both types"
      (is (= "Cannot set GSocketClient:proxy-resolver: expected a GProxyResolver, got a GApplication"
             (try (p/set! c :proxy-resolver a) "" (catch Exception e (ex-message e)))))
      (is (= :tapi/bad-property-value (:type (thrown-data #(p/set! c :proxy-resolver :default))))))
    (testing "the pairs before a bad one are set, the ones after are not"
      (p/set! c :timeout 1 :enable-proxy true)
      (is (thrown? Exception (p/set! c :timeout 7 :family :nope :enable-proxy false)))
      (is (= [7 true] [(p/get c :timeout) (p/get c :enable-proxy)])))))

(deftest names-and-pspecs
  (let [c (own/adopt (socket-client-new))
        ns (p/names c)]
    (is (vector? ns))
    (is (= ns (sort ns)))
    (is (every? (set ns) [:family :timeout :proxy-resolver :enable-proxy]))))

(deftest runtime-tables-match-generated-ones
  (let [t (value/table (binding-flags-type))]
    (is (= "GBindingFlags" (:c-type t)))
    (is (= (:->c gobject.enums/binding-flags) (:->c t)))
    (is (= (:bits gobject.enums/binding-flags) (:bits t)))))
