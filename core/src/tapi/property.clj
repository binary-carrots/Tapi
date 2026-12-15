(ns tapi.property
  "GObject properties by name, on any handle:

      (prop/get w :title)                             ; => \"Hello\"
      (prop/set! w :title \"Hi\" :default-width 640)  ; => w, so it chains
      (prop/names w)                                  ; => [:accessible-role ... :width-request]

  Meant to be used through an alias, `[tapi.property :as prop]`: `get` and
  `set!` shadow clojure.core's.

  Values convert through tapi.value, as they do in generated functions:
  booleans, numbers, strings (nil for NULL), enums as keywords, flags as
  sets of keywords, objects as handles, string arrays (GStrv) as vectors of
  strings, and other boxed values (GdkRGBA, PangoFontDescription, ...) as tapi.boxed handles that
  own a copy. A boxed property takes a boxed handle of its type or a raw
  pointer, and GLib copies the value. A raw gpointer property is a raw
  pointer. A GVariant property reads as a tapi.variant handle (`@v` is its
  Clojure value) and takes a handle or a Clojure value, made into a GVariant
  of the type the property declares (see tapi.variant). ParamSpec values are
  not converted yet and throw `{:type :tapi/unsupported-property-type}`.

  Enum and flags keywords come from GObject's own type data at run time (the
  value nicks), so any enum works whether or not its `<lib>.enums` namespace
  is loaded. The nicks are the GIR member names that the generated tables
  use, kebab-cased, so both give the same keywords.

  Errors are exceptions thrown before GLib is called, so GLib never prints a
  warning and ignores the call. Each names the object type and the property
  (`:object`, and `:property` as a keyword):

      GtkBox has no property :halin; did you mean :halign?     :tapi/unknown-property
      GtkBox:scale-factor is not writable                      :tapi/property-not-writable
      Cannot set GtkBox:margin-top: expected an integer from
        0 to 32767, got 40000                                  :tapi/bad-property-value
      Cannot set GtkBox:halign: No GtkAlign value :centre;
        did you mean :center? ...                              :tapi/unknown-enum

  Values are checked against the property's type and, for numbers, the
  ParamSpec's own range (`:min`, `:max`). Any value is a boolean
  (truthiness), as in generated functions. Reading a write-only property
  throws `:tapi/property-not-readable`, and a construct-only one cannot be set.

  Needs libgobject-2.0 declared under :jolt/native in deps.edn."
  (:refer-clojure :exclude [get set!])
  (:require [jolt.ffi :as ffi]
            [tapi.abi :as abi]
            [tapi.core :as tapi]
            [tapi.object :as obj]
            [tapi.value :as value]))

;; ---------------------------------------------------------------------------
;; C functions

(ffi/defcfn ^:private g-free "g_free" [:pointer] :void)
(ffi/defcfn ^:private find-property "g_object_class_find_property" [:pointer :string] :pointer)
(ffi/defcfn ^:private list-properties "g_object_class_list_properties" [:pointer :pointer] :pointer)
(ffi/defcfn ^:private get-property "g_object_get_property" [:pointer :string :pointer] :void)
(ffi/defcfn ^:private set-property "g_object_set_property" [:pointer :string :pointer] :void)
(ffi/defcfn ^:private type-name-from-instance "g_type_name_from_instance" [:pointer] :string)
(ffi/defcfn ^:private pspec-get-name "g_param_spec_get_name" [:pointer] :string)
(ffi/defcfn ^:private type-name "g_type_name" [:size_t] :string)
(ffi/defcfn ^:private variant-type-dup-string "g_variant_type_dup_string" [:pointer] :pointer)

;; ---------------------------------------------------------------------------
;; ParamSpecs

(defn- pspec-flags [ps] (ffi/read ps :uint32 abi/param-spec-flags))
(defn- pspec-value-type [ps] (ffi/read ps :size_t abi/param-spec-value-type))

(def ^:private readable 1)
(def ^:private writable 2)
(def ^:private construct-only 8)

(defn- variant-type
  "The type string a GVariant property declares (\"*\" for any)."
  [ps]
  (if (= "GParamVariant" (type-name-from-instance ps))
    (tapi/take-string (variant-type-dup-string (ffi/read ps :pointer abi/param-spec-variant-type)))
    "*"))

(defn- flag? [ps bit] (not (zero? (bit-and (pspec-flags ps) bit))))

(defn- value-range
  "[min max] for a numeric property: the ParamSpec's own range when it is one
  of GLib's numeric ParamSpecs, else the range of the C type (nil for floats)."
  [ps k]
  (if-let [[t lo hi] (abi/param-spec-ranges (type-name-from-instance ps))]
    [(ffi/read ps t lo) (ffi/read ps t hi)]
    (value/type-range k)))

(defn spec-name
  "The name of a raw ParamSpec pointer as a keyword => :title. A `notify`
  handler needs no call: it gets the name as a keyword already."
  [pspec]
  (keyword (pspec-get-name pspec)))

(defn- object-class [p] (ffi/read p :pointer abi/instance-class))

(defn- class-property-names [cls]
  (let [n-out (ffi/alloc :uint32)]
    (try
      (let [arr (list-properties cls n-out)
            n   (ffi/read n-out :uint32)]
        (try
          (vec (sort (for [i (range n)] (spec-name (ffi/read arr :pointer (* abi/pointer-size i))))))
          (finally (g-free arr))))
      (finally (ffi/free n-out)))))

;; ---------------------------------------------------------------------------
;; Errors. Messages name the property as GLib does, GtkBox:halign; ex-data
;; always has :property (a keyword) and :object (the instance's type name).

(defn- error
  ([p n kind msg] (error p n kind msg {}))
  ([p n kind msg data]
   (let [o (type-name-from-instance p)]
     (ex-info (str o ":" n " " msg)
              (merge {:type kind} data {:property (keyword n) :object o})))))

(defn- pspec
  "The ParamSpec of property `n` (a string) on object pointer `p`, or throws,
  suggesting a near miss."
  [p n]
  (let [ps (find-property (object-class p) n)]
    (when (ffi/null? ps)
      (let [o     (type-name-from-instance p)
            guess (tapi/did-you-mean (class-property-names (object-class p)) n)]
        (throw (ex-info (str o " has no property :" n
                             (when guess (str "; did you mean " guess "?")))
                        (cond-> {:type :tapi/unknown-property :property (keyword n) :object o}
                          guess (assoc :did-you-mean guess))))))
    ps))

(defn- marshal-kind
  "The marshalling kind of a ParamSpec's value type, or throws when values of
  that type are not converted yet."
  [p n ps]
  (let [t (pspec-value-type ps)
        k (value/kind t)]
    (when (#{:param :unknown} k)
      (throw (error p n :tapi/unsupported-property-type
                    (str "has type " (type-name t) ", which is not converted yet")
                    {:value-type (type-name t)})))
    k))

(defn- check-value
  "Throws :tapi/bad-property-value, naming what was expected, when `x` cannot
  be a value of property `n` (ParamSpec `ps`, kind `k`); numbers are checked
  against the ParamSpec's own range."
  [p n ps k x]
  (let [t   (pspec-value-type ps)
        bad (fn [expected & [data got]]
              (let [o (type-name-from-instance p)]
                (throw (ex-info (str "Cannot set " o ":" n ": expected " expected
                                     ", got " (or got (pr-str x)))
                                (merge {:type :tapi/bad-property-value :value x
                                        :value-type (type-name t)}
                                       data
                                       {:property (keyword n) :object o})))))]
    (value/check-kind t k (value-range ps k) x bad)))

(defn- pointer-of [x]
  (or (obj/ptr x)
      (throw (ex-info "Not a GObject handle or pointer: nil"
                      {:type :tapi/not-an-object :value nil}))))

;; ---------------------------------------------------------------------------
;; API

(defn get
  "The value of property `name` (a keyword or string) of `obj`, a handle or a
  raw pointer."
  [obj name]
  (let [p  (pointer-of obj)
        n  (tapi/->name name)
        ps (pspec p n)
        _  (when-not (flag? ps readable)
             (throw (error p n :tapi/property-not-readable "is not readable")))
        k  (marshal-kind p n ps)
        t  (pspec-value-type ps)]
    (value/with-value t (fn [v]
                          (get-property p n v)
                          (value/value->clj v t k)))))

(defn- set-one! [p name x]
  (let [n  (tapi/->name name)
        ps (pspec p n)
        _  (cond
             (flag? ps construct-only)
             (throw (error p n :tapi/property-not-writable "can only be set at construction"))
             (not (flag? ps writable))
             (throw (error p n :tapi/property-not-writable "is not writable")))
        k  (marshal-kind p n ps)
        t  (pspec-value-type ps)]
    (check-value p n ps k x)
    (value/with-value t (fn [v]
                        (try
                          (if (= :variant k)
                            (value/write-variant! v (variant-type ps) x)
                            (value/clj->value! v t k x))
                          (catch Exception e
                            ;; an enum or flags table's error, given the property
                            (let [o (type-name-from-instance p)]
                              (throw (ex-info (str "Cannot set " o ":" n ": " (ex-message e))
                                              (merge {:type :tapi/bad-property-value :value x}
                                                     (ex-data e)
                                                     {:property (keyword n) :object o})
                                              e)))))
                        (set-property p n v)))))

(defn set!
  "Sets property `name` (a keyword or string) of `obj` to `value`, and any
  further name/value pairs in order. Answers `obj`, so it chains:

      (-> w (prop/set! :title \"Hi\" :resizable false) (window/present!))"
  [obj name value & more]
  (when (odd? (count more))
    (let [k (last more)
          k (if (string? k) (keyword k) k)]
      (throw (ex-info (str "prop/set! takes name/value pairs, but " (pr-str k) " has no value")
                      {:type :tapi/odd-arguments :property k}))))
  (let [p (pointer-of obj)]
    (doseq [[n x] (cons [name value] (partition 2 more))]
      (set-one! p n x)))
  obj)

(defn names
  "The names of the properties of `obj`, its class's and its interfaces', as
  a sorted vector of keywords."
  [obj]
  (class-property-names (object-class (pointer-of obj))))
