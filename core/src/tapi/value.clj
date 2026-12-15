(ns tapi.value
  "GValues: the Clojure value of one, and a Clojure value stored in one.
  Properties (tapi.property), signals defined in Clojure and connected by
  name (tapi.signal), classes' properties (tapi.class), template callbacks
  (tapi.template) and callbacks given GValues (tapi.callback) all convert
  through here.

      (value/read v)        ; => the value GValue v holds, by its type
      (value/write! v x)    ; x stored in initialised GValue v
      (value/check! t x bad) ; throws through bad unless x suits GType t

  Values convert as they do in generated functions: booleans, numbers,
  strings (nil for NULL), enums as keywords, flags as sets of keywords,
  objects as handles, string arrays (GStrv) as vectors of strings, other
  boxed values as tapi.boxed handles that own a copy, a raw gpointer as a raw
  pointer, a GVariant as a tapi.variant handle. A ParamSpec reads as its
  property's name, a keyword (notify's argument), and is not written.

  Enum and flags keywords come from GObject's own type data at run time (the
  value nicks), so any enum works whether or not its `<lib>.enums`
  namespace is loaded.

  Needs libgobject-2.0 declared under :jolt/native in deps.edn."
  (:refer-clojure :exclude [read])
  (:require [jolt.ffi :as ffi]
            [tapi.abi :as abi]
            [tapi.boxed :as boxed]
            [tapi.core :as tapi]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.variant :as variant]))

;; ---------------------------------------------------------------------------
;; C functions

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

;; ---------------------------------------------------------------------------
;; Types

;; Fundamental type ids are fixed by GLib's ABI: G_TYPE_MAKE_FUNDAMENTAL(n) = n << 2.
(def ^:private fundamental
  {20 :boolean, 12 :char, 16 :uchar, 24 :int, 28 :uint, 32 :long, 36 :ulong,
   40 :int64, 44 :uint64, 48 :enum, 52 :flags, 56 :float, 60 :double,
   64 :string, 68 :pointer, 72 :boxed, 76 :param, 80 :object, 84 :variant})

(def ^:private g-type-object 80)

(def ^:private strv-type (delay (strv-get-type)))

(defn kind
  "How values of GType `t` are marshalled: a keyword from `fundamental`,
  :strv, :object for anything that is a GObject (interfaces included), or
  :unknown."
  [t]
  (cond
    (= t @strv-type)                            :strv
    (not (zero? (type-is-a t g-type-object)))   :object
    :else (get fundamental (type-fundamental t) :unknown)))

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
  "The tapi.core table for enum or flags GType `t`, built once from the
  type's class."
  [t]
  (or (get @tables t)
      (let [tbl (build-table t (kind t))]
        (swap! tables assoc t tbl)
        tbl)))

;; ---------------------------------------------------------------------------
;; GValue <-> Clojure

(defn value->clj
  "Reads GValue `v` of type `t`, marshalled as `k` (see `kind`)."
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

(defn clj->value!
  "Stores `x` in GValue `v` of type `t`, marshalled as `k` (see `kind`). A
  GVariant is made of the type the value itself says; see
  `write-variant!` for one of a declared type."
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

(defn write-variant!
  "Stores Clojure value or tapi.variant handle `x` in GVariant GValue `v`,
  as a GVariant of type string `vtype` (\"*\" for any), as a GVariant
  property declares it."
  [v vtype x]
  (set-variant v (if (nil? x) 0 (variant/floating vtype x))))

(defn read
  "The Clojure value of initialised GValue `v`, by the type it holds."
  [v]
  (let [t (ffi/read v :size_t abi/value-type)]
    (value->clj v t (kind t))))

(defn write!
  "Stores `x` in initialised GValue `v`, converted for the type it holds.
  `x` must suit that type; nothing is checked here (see `check!`)."
  [v x]
  (let [t (ffi/read v :size_t abi/value-type)]
    (clj->value! v t (kind t) x)))

(defn with-value
  "Calls (f v) with a GValue initialised to type `t`, and unsets it after."
  [t f]
  (let [v (ffi/alloc abi/value)]   ; zeroed, as g_value_init requires
    (try
      (value-init v t)
      (try (f v) (finally (value-unset v)))
      (finally (ffi/free v)))))

;; ---------------------------------------------------------------------------
;; Checks, before anything is stored

(def ^:private type-ranges
  "The range of each integer kind."
  {:char  [-128 127]                   :uchar  [0 255]
   :int   [-2147483648 2147483647]     :uint   [0 4294967295]
   :long  [-9223372036854775808 9223372036854775807]
   :int64 [-9223372036854775808 9223372036854775807]
   :ulong [0 18446744073709551615]     :uint64 [0 18446744073709551615]})

(defn type-range
  "[min max] of integer kind `k` (see `kind`), nil for any other."
  [k]
  (get type-ranges k))

(defn check-kind
  "Throws through `bad`, (bad expected & [data got]), when `x` cannot be a
  value of GType `t`, marshalled as `k`, `range` being [min max] for a
  number. Enums and flags are not checked here (see `check!`), and any
  value is a boolean (truthiness, as in generated functions)."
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
                 (let [it (ffi/read (ffi/read (obj/ptr x) :pointer abi/instance-class)
                                    :size_t abi/class-type)]
                   (when (zero? (type-is-a it t))
                     (bad (str "a " tn) nil (str "a " (type-name it))))))
      :boxed   (cond
                 (or (nil? x) (integer? x)) nil
                 (not (boxed/boxed? x))
                 (bad (str "a " tn " (boxed handle) or nil"))
                 (zero? (type-is-a (boxed/gtype x) t))
                 (bad (str "a " tn) nil (str "a " (boxed/type-name x))))
      nil)))

(defn convertible?
  "Whether values of GType `t` convert to and from Clojure (`read`,
  `write!`)."
  [t]
  (not (#{:param :unknown} (kind t))))

(defn check!
  "Throws through `bad`, (bad expected & [data got]), when `x` cannot be
  stored in a GValue of GType `t`; numbers are checked against the range of
  their C type, enums and flags against their members."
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
      (check-kind t k (type-range k) x bad))))
