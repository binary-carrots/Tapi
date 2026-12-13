(ns tapi.property
  "GObject properties by name, on any handle:

      (prop/get w :title)                             ; => \"Hello\"
      (prop/set! w :title \"Hi\" :default-width 640)  ; => w, so it chains
      (prop/names w)                                  ; => [:accessible-role ... :width-request]

  Meant to be used through an alias, `[tapi.property :as prop]`: `get` and
  `set!` shadow clojure.core's.

  Values convert as they do in generated functions: booleans, numbers,
  strings (nil for NULL), enums as keywords, flags as sets of keywords,
  objects as handles, string arrays (GStrv) as vectors of strings, and other
  boxed values (GdkRGBA, PangoFontDescription, ...) as tapi.boxed handles that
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
            [tapi.boxed :as boxed]
            [tapi.core :as tapi]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.variant :as variant]))

;; ---------------------------------------------------------------------------
;; C functions

(ffi/defcfn ^:private g-free "g_free" [:pointer] :void)
(ffi/defcfn ^:private find-property "g_object_class_find_property" [:pointer :string] :pointer)
(ffi/defcfn ^:private list-properties "g_object_class_list_properties" [:pointer :pointer] :pointer)
(ffi/defcfn ^:private get-property "g_object_get_property" [:pointer :string :pointer] :void)
(ffi/defcfn ^:private set-property "g_object_set_property" [:pointer :string :pointer] :void)
(ffi/defcfn ^:private type-name-from-instance "g_type_name_from_instance" [:pointer] :string)
(ffi/defcfn ^:private pspec-get-name "g_param_spec_get_name" [:pointer] :string)

(ffi/defcfn ^:private type-fundamental "g_type_fundamental" [:size_t] :size_t)
(ffi/defcfn ^:private type-is-a "g_type_is_a" [:size_t :size_t] :int)
(ffi/defcfn ^:private type-name "g_type_name" [:size_t] :string)
(ffi/defcfn ^:private type-class-ref "g_type_class_ref" [:size_t] :pointer)
(ffi/defcfn ^:private strv-get-type "g_strv_get_type" [] :size_t)

(ffi/defcfn ^:private value-init "g_value_init" [:pointer :size_t] :pointer)
(ffi/defcfn ^:private value-unset "g_value_unset" [:pointer] :void)

(ffi/defcfn ^:private get-boolean "g_value_get_boolean" [:pointer] :int)
(ffi/defcfn ^:private get-schar "g_value_get_schar" [:pointer] :int8)
(ffi/defcfn ^:private get-uchar "g_value_get_uchar" [:pointer] :uint8)
(ffi/defcfn ^:private get-int "g_value_get_int" [:pointer] :int)
(ffi/defcfn ^:private get-uint "g_value_get_uint" [:pointer] :uint)
(ffi/defcfn ^:private get-long "g_value_get_long" [:pointer] :long)
(ffi/defcfn ^:private get-ulong "g_value_get_ulong" [:pointer] :ulong)
(ffi/defcfn ^:private get-int64 "g_value_get_int64" [:pointer] :int64)
(ffi/defcfn ^:private get-uint64 "g_value_get_uint64" [:pointer] :uint64)
(ffi/defcfn ^:private get-float "g_value_get_float" [:pointer] :float)
(ffi/defcfn ^:private get-double "g_value_get_double" [:pointer] :double)
(ffi/defcfn ^:private get-enum "g_value_get_enum" [:pointer] :int)
(ffi/defcfn ^:private get-flags "g_value_get_flags" [:pointer] :uint)
(ffi/defcfn ^:private get-string "g_value_get_string" [:pointer] :pointer)
(ffi/defcfn ^:private get-pointer "g_value_get_pointer" [:pointer] :pointer)
(ffi/defcfn ^:private get-object "g_value_get_object" [:pointer] :pointer)
(ffi/defcfn ^:private get-param "g_value_get_param" [:pointer] :pointer)
(ffi/defcfn ^:private get-boxed "g_value_get_boxed" [:pointer] :pointer)
(ffi/defcfn ^:private dup-boxed "g_value_dup_boxed" [:pointer] :pointer)       ; a copy of our own
(ffi/defcfn ^:private get-variant "g_value_get_variant" [:pointer] :pointer)    ; borrowed

(ffi/defcfn ^:private set-boolean "g_value_set_boolean" [:pointer :int] :void)
(ffi/defcfn ^:private set-schar "g_value_set_schar" [:pointer :int8] :void)
(ffi/defcfn ^:private set-uchar "g_value_set_uchar" [:pointer :uint8] :void)
(ffi/defcfn ^:private set-int "g_value_set_int" [:pointer :int] :void)
(ffi/defcfn ^:private set-uint "g_value_set_uint" [:pointer :uint] :void)
(ffi/defcfn ^:private set-long "g_value_set_long" [:pointer :long] :void)
(ffi/defcfn ^:private set-ulong "g_value_set_ulong" [:pointer :ulong] :void)
(ffi/defcfn ^:private set-int64 "g_value_set_int64" [:pointer :int64] :void)
(ffi/defcfn ^:private set-uint64 "g_value_set_uint64" [:pointer :uint64] :void)
(ffi/defcfn ^:private set-float "g_value_set_float" [:pointer :float] :void)
(ffi/defcfn ^:private set-double "g_value_set_double" [:pointer :double] :void)
(ffi/defcfn ^:private set-enum "g_value_set_enum" [:pointer :int] :void)
(ffi/defcfn ^:private set-flags "g_value_set_flags" [:pointer :uint] :void)
(ffi/defcfn ^:private set-string "g_value_set_string" [:pointer :pointer] :void)   ; copies
(ffi/defcfn ^:private set-pointer "g_value_set_pointer" [:pointer :pointer] :void)
(ffi/defcfn ^:private set-object "g_value_set_object" [:pointer :pointer] :void)   ; takes its own reference
(ffi/defcfn ^:private set-boxed "g_value_set_boxed" [:pointer :pointer] :void)     ; copies
(ffi/defcfn ^:private set-variant "g_value_set_variant" [:pointer :pointer] :void) ; sinks or refs
(ffi/defcfn ^:private variant-type-dup-string "g_variant_type_dup_string" [:pointer] :pointer)

;; ---------------------------------------------------------------------------
;; Types

;; Fundamental type ids are fixed by GLib's ABI: G_TYPE_MAKE_FUNDAMENTAL(n) = n << 2.
(def ^:private fundamental
  {20 :boolean, 12 :char, 16 :uchar, 24 :int, 28 :uint, 32 :long, 36 :ulong,
   40 :int64, 44 :uint64, 48 :enum, 52 :flags, 56 :float, 60 :double,
   64 :string, 68 :pointer, 72 :boxed, 76 :param, 80 :object, 84 :variant})

(def ^:private g-type-object 80)

(def ^:private strv-type (delay (strv-get-type)))

(defn- kind
  "How values of GType `t` are marshalled: a keyword from `fundamental`,
  :strv, or :object for anything that is a GObject (interfaces included)."
  [t]
  (cond
    (= t @strv-type)                            :strv
    (not (zero? (type-is-a t g-type-object)))   :object
    :else (clojure.core/get fundamental (type-fundamental t) :unknown)))

;; ---------------------------------------------------------------------------
;; Enum and flags tables, built from the type's class

(defonce ^:private tables (atom {}))   ; GType -> tapi.core table

(defn- read-members
  "[[:nick value] ...] from a GEnumValue or GFlagsValue array, `layout`
  being abi/enum-value or abi/flags-value."
  [values n layout]
  (vec (for [i (range n)
             :let [{:keys [value value-nick]} (ffi/read values layout (* i (ffi/sizeof layout)))]]
         [(keyword (ffi/ptr->string value-nick)) value])))

(defn- build-table [t k]
  ;; The class is referenced once and never released: a registered enum
  ;; class lives as long as the type does.
  (let [cls (type-class-ref t)]
    (case k
      :enum  (let [{:keys [values n-values]} (ffi/read cls abi/enum-class)]
               (tapi/enum-table (type-name t) (read-members values n-values abi/enum-value)))
      :flags (let [{:keys [values n-values]} (ffi/read cls abi/flags-class)]
               (tapi/flags-table (type-name t) (read-members values n-values abi/flags-value))))))

(defn table
  "The tapi.core table for enum or flags GType `t`, built once from the type's
  class. Public so tests can compare it with a generated table."
  [t]
  (or (clojure.core/get @tables t)
      (let [tbl (build-table t (kind t))]
        (swap! tables assoc t tbl)
        tbl)))

;; ---------------------------------------------------------------------------
;; GValue <-> Clojure

(defn- value->clj
  "Reads GValue `v` of type `t`, marshalled as `k`."
  [v t k]
  (case k
    :boolean (tapi/gboolean->bool (get-boolean v))
    :char    (get-schar v)
    :uchar   (get-uchar v)
    :int     (get-int v)
    :uint    (get-uint v)
    :long    (get-long v)
    :ulong   (get-ulong v)
    :int64   (get-int64 v)
    :uint64  (get-uint64 v)
    :float   (get-float v)
    :double  (get-double v)
    :enum    (tapi/enum-> (table t) (get-enum v))
    :flags   (tapi/flags-> (table t) (get-flags v))
    :string  (let [p (get-string v)] (when-not (ffi/null? p) (ffi/ptr->string p)))
    :pointer (tapi/ptr->obj (get-pointer v))
    :strv    (tapi/read-strv (get-boxed v))
    :boxed   (boxed/adopt t (dup-boxed v))
    :variant (variant/borrow (get-variant v))
    ;; a ParamSpec, notify's argument: the property's name
    :param   (let [p (get-param v)] (when-not (ffi/null? p) (keyword (pspec-get-name p))))
    ;; the GValue holds a reference until it is unset; acquire takes our own
    :object  (own/acquire (get-object v))))

(defn- clj->value!
  "Stores `x` in GValue `v` of type `t`, marshalled as `k`."
  [v t k x]
  (case k
    :boolean (set-boolean v (tapi/->gboolean x))
    :char    (set-schar v x)
    :uchar   (set-uchar v x)
    :int     (set-int v x)
    :uint    (set-uint v x)
    :long    (set-long v x)
    :ulong   (set-ulong v x)
    :int64   (set-int64 v x)
    :uint64  (set-uint64 v x)
    :float   (set-float v (double x))
    :double  (set-double v (double x))
    :enum    (set-enum v (tapi/->enum (table t) x))
    :flags   (set-flags v (tapi/->flags (table t) x))
    :string  (tapi/call-with-cstring x #(set-string v %))
    :pointer (set-pointer v (tapi/->ptr x))
    :strv    (tapi/call-with-strv x #(set-boxed v %))
    :boxed   (set-boxed v (tapi/->ptr (boxed/ptr x)))
    ;; a GValue says only GVariant, not which type: the value says
    :variant (set-variant v (if (nil? x) 0 (variant/floating nil x)))
    :object  (set-object v (tapi/->ptr (obj/ptr x)))))

(defn read-value
  "The Clojure value of initialised GValue `v`, by the type it holds."
  [v]
  (let [t (ffi/read v :size_t abi/value-type)]
    (value->clj v t (kind t))))

(defn write-value!
  "Stores `x` in initialised GValue `v`, converted for the type it holds.
  `x` must suit that type; nothing is checked here."
  [v x]
  (let [t (ffi/read v :size_t abi/value-type)]
    (clj->value! v t (kind t) x)))

(defn- with-gvalue
  "Calls (f v) with a GValue initialised to type `t`, and unsets it after."
  [t f]
  (let [v (ffi/alloc abi/value)]   ; zeroed, as g_value_init requires
    (try
      (value-init v t)
      (try (f v) (finally (value-unset v)))
      (finally (ffi/free v)))))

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

(def ^:private type-ranges
  "The range of each integer kind, for a ParamSpec whose own range is unknown."
  {:char  [-128 127]                   :uchar  [0 255]
   :int   [-2147483648 2147483647]     :uint   [0 4294967295]
   :long  [-9223372036854775808 9223372036854775807]
   :int64 [-9223372036854775808 9223372036854775807]
   :ulong [0 18446744073709551615]     :uint64 [0 18446744073709551615]})

(defn- value-range
  "[min max] for a numeric property: the ParamSpec's own range when it is one
  of GLib's numeric ParamSpecs, else the range of the C type (nil for floats)."
  [ps k]
  (if-let [[t lo hi] (abi/param-spec-ranges (type-name-from-instance ps))]
    [(ffi/read ps t lo) (ffi/read ps t hi)]
    (type-ranges k)))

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
        k (kind t)]
    (when (#{:param :unknown} k)
      (throw (error p n :tapi/unsupported-property-type
                    (str "has type " (type-name t) ", which is not converted yet")
                    {:value-type (type-name t)})))
    k))

(defn- instance-type [q] (ffi/read (object-class q) :size_t abi/class-type))

(defn- check-kind
  "Throws through `bad`, (bad expected & [data got]), when `x` cannot be a
  value of GType `t`, marshalled as `k`, `range` being [min max] for a
  number. Enums and flags are checked by their tables, and any value is a
  boolean (truthiness, as in generated functions)."
  [t k [lo hi] x bad]
  (let [tn (type-name t)]
    (case k
      (:char :uchar :int :uint :long :ulong :int64 :uint64)
      (cond (not (integer? x)) (bad (str "an integer (" tn ")"))
            (not (<= lo x hi)) (bad (str "an integer from " lo " to " hi) {:min lo :max hi}))

      (:float :double)
      (cond (not (number? x)) (bad (str "a number (" tn ")"))
            (and lo (not (<= lo x hi))) (bad (str "a number from " lo " to " hi) {:min lo :max hi}))

      :string  (when-not (or (nil? x) (string? x)) (bad "a string or nil"))
      :pointer (when-not (or (nil? x) (integer? x)) (bad "a raw pointer or nil"))
      :strv    (when-not (or (nil? x) (tapi/strings? x))
                 (bad "a collection of strings or nil (GStrv)"))
      :object  (when-not (nil? x)
                 (when-not (or (obj/object? x) (integer? x))
                   (bad (str "a " tn " handle or nil")))
                 (let [it (instance-type (obj/ptr x))]
                   (when (zero? (type-is-a it t))
                     (bad (str "a " tn) nil (str "a " (type-name it))))))
      :boxed   (cond
                 (or (nil? x) (integer? x)) nil
                 (not (boxed/boxed? x))
                 (bad (str "a " tn " (boxed handle) or nil"))
                 (zero? (type-is-a (boxed/gtype x) t))
                 (bad (str "a " tn) nil (str "a " (boxed/type-name x))))
      nil)))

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
    (check-kind t k (value-range ps k) x bad)))

(defn convertible?
  "Whether values of GType `t` convert to and from Clojure (read-value,
  write-value!). Public for tapi.signal."
  [t]
  (not (#{:param :unknown} (kind t))))

(defn check-type!
  "Throws through `bad`, (bad expected & [data got]), when `x` cannot be
  stored in a GValue of GType `t`; numbers are checked against the range of
  their C type, enums and flags against their members. Public for
  tapi.signal and tapi.class, which check before anything is stored."
  [t x bad]
  (let [k (kind t)]
    (case k
      (:enum :flags)
      (try ((if (= :enum k) tapi/->enum tapi/->flags) (table t) x)
           (catch Exception e
             (let [{:keys [expected did-you-mean]} (ex-data e)]
               (bad (str (if (= :flags k) "a set of " "one of ") (pr-str (seq expected))
                         (when did-you-mean (str " (did you mean " did-you-mean "?)")))
                    (cond-> {:expected expected} did-you-mean (assoc :did-you-mean did-you-mean))))))
      (check-kind t k (type-ranges k) x bad))))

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
    (with-gvalue t (fn [v]
                     (get-property p n v)
                     (value->clj v t k)))))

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
    (with-gvalue t (fn [v]
                     (try
                       (if (and (= :variant k) (some? x))
                         (set-variant v (variant/floating (variant-type ps) x))
                         (clj->value! v t k x))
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
