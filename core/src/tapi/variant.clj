(ns tapi.variant
  "GVariant values: GLib's typed, immutable values, as action state and
  parameters, GSettings values and D-Bus messages use them.

      (variant/new \"i\" 5)               ; => #GIVariant[int32 5]
      (variant/new [\"a\" \"b\"])           ; => #GIVariant[['a', 'b']]   (type inferred: as)
      @(variant/new \"(si)\" [\"x\" 1])     ; => [\"x\" 1]
      (variant/type-string v)            ; => \"(si)\"
      (variant/parse \"{'a': <1>}\")       ; from GVariant text format

  A handle owns one reference to its value and drops it when the handle is
  garbage collected (g_variant_unref is thread-safe, so this needs no main
  thread). Handles compare with `=` as g_variant_equal does: same type and
  same value. `deref` gives the Clojure value.

  Clojure values from a GVariant, by type:

      b                     true / false
      y n q i u x t h       integers
      d                     a double
      s o g                 strings
      v                     the value inside, converted
      m                     nil, or the value inside
      a{..}                 a map
      a.. (other arrays)    a vector
      (..)                  a vector
      {..} on its own       [key value]

  The other way, a type string decides, and gives the error when the value
  does not fit it. Strings also take keywords (their name), \"b\" takes any
  value by truthiness (as everywhere in Tapi), and a handle fits any type
  string it is of. With no type, or an indefinite one (\"*\", \"?\", \"r\",
  inside \"v\"), the type is inferred:

      true/false  b         a string or keyword   s
      an integer  x         a float               d
      a handle    its own type
      a map       a{sv}, or a{xv} with integer keys
      a non-empty sequential collection
                  a<T> when every element infers to T, else av

  nil and empty collections have no type to infer: give one. Inference
  picks int64 (\"x\") for every integer, so a value meant for a typed slot
  (an action whose state is \"i\") should be made with its type:
  `(variant/new \"i\" 5)`.

  A raw GVariant pointer is never taken for a value, since an integer is
  one: wrap it with `borrow` or `take`.

  Needs libglib-2.0 declared under :jolt/native in deps.edn."
  (:refer-clojure :exclude [print take])
  (:require [clojure.string :as str]
            [jolt.ffi :as ffi]
            [tapi.abi :as abi]
            [tapi.core :as tapi]
            [glib.errors]))

;; ---------------------------------------------------------------------------
;; C functions

(ffi/defcfn ^:private v-ref-sink "g_variant_ref_sink" [:pointer] :pointer)
(ffi/defcfn ^:private v-take-ref "g_variant_take_ref" [:pointer] :pointer)
(ffi/defcfn ^:private v-ref "g_variant_ref" [:pointer] :pointer)
(ffi/defcfn ^:private v-unref "g_variant_unref" [:pointer] :void)
(ffi/defcfn ^:private v-type-string "g_variant_get_type_string" [:pointer] :string)
(ffi/defcfn ^:private v-classify "g_variant_classify" [:pointer] :int)
(ffi/defcfn ^:private v-is-of-type "g_variant_is_of_type" [:pointer :pointer] :int)
(ffi/defcfn ^:private v-equal "g_variant_equal" [:pointer :pointer] :int)
(ffi/defcfn ^:private v-print "g_variant_print" [:pointer :int] :pointer)
(ffi/defcfn ^:private v-parse "g_variant_parse" [:pointer :string :pointer :pointer :pointer] :pointer)

(ffi/defcfn ^:private type-new "g_variant_type_new" [:string] :pointer)
(ffi/defcfn ^:private type-free "g_variant_type_free" [:pointer] :void)
(ffi/defcfn ^:private type-string-valid "g_variant_type_string_is_valid" [:string] :int)
(ffi/defcfn ^:private object-path? "g_variant_is_object_path" [:string] :int)
(ffi/defcfn ^:private signature? "g_variant_is_signature" [:string] :int)

(ffi/defcfn ^:private new-boolean "g_variant_new_boolean" [:int] :pointer)
(ffi/defcfn ^:private new-byte "g_variant_new_byte" [:uint8] :pointer)
(ffi/defcfn ^:private new-int16 "g_variant_new_int16" [:int16] :pointer)
(ffi/defcfn ^:private new-uint16 "g_variant_new_uint16" [:uint16] :pointer)
(ffi/defcfn ^:private new-int32 "g_variant_new_int32" [:int32] :pointer)
(ffi/defcfn ^:private new-uint32 "g_variant_new_uint32" [:uint32] :pointer)
(ffi/defcfn ^:private new-int64 "g_variant_new_int64" [:int64] :pointer)
(ffi/defcfn ^:private new-uint64 "g_variant_new_uint64" [:uint64] :pointer)
(ffi/defcfn ^:private new-handle "g_variant_new_handle" [:int32] :pointer)
(ffi/defcfn ^:private new-double "g_variant_new_double" [:double] :pointer)
(ffi/defcfn ^:private new-string "g_variant_new_string" [:string] :pointer)
(ffi/defcfn ^:private new-object-path "g_variant_new_object_path" [:string] :pointer)
(ffi/defcfn ^:private new-signature "g_variant_new_signature" [:string] :pointer)
(ffi/defcfn ^:private new-variant "g_variant_new_variant" [:pointer] :pointer)
(ffi/defcfn ^:private new-maybe "g_variant_new_maybe" [:pointer :pointer] :pointer)
(ffi/defcfn ^:private new-array "g_variant_new_array" [:pointer :pointer :size_t] :pointer)
(ffi/defcfn ^:private new-tuple "g_variant_new_tuple" [:pointer :size_t] :pointer)
(ffi/defcfn ^:private new-dict-entry "g_variant_new_dict_entry" [:pointer :pointer] :pointer)

(ffi/defcfn ^:private get-boolean "g_variant_get_boolean" [:pointer] :int)
(ffi/defcfn ^:private get-byte "g_variant_get_byte" [:pointer] :uint8)
(ffi/defcfn ^:private get-int16 "g_variant_get_int16" [:pointer] :int16)
(ffi/defcfn ^:private get-uint16 "g_variant_get_uint16" [:pointer] :uint16)
(ffi/defcfn ^:private get-int32 "g_variant_get_int32" [:pointer] :int32)
(ffi/defcfn ^:private get-uint32 "g_variant_get_uint32" [:pointer] :uint32)
(ffi/defcfn ^:private get-int64 "g_variant_get_int64" [:pointer] :int64)
(ffi/defcfn ^:private get-uint64 "g_variant_get_uint64" [:pointer] :uint64)
(ffi/defcfn ^:private get-handle "g_variant_get_handle" [:pointer] :int32)
(ffi/defcfn ^:private get-double "g_variant_get_double" [:pointer] :double)
(ffi/defcfn ^:private get-string "g_variant_get_string" [:pointer :pointer] :string)
(ffi/defcfn ^:private get-variant "g_variant_get_variant" [:pointer] :pointer)
(ffi/defcfn ^:private n-children "g_variant_n_children" [:pointer] :size_t)
(ffi/defcfn ^:private child-value "g_variant_get_child_value" [:pointer :size_t] :pointer)

;; ---------------------------------------------------------------------------
;; Errors

(defn- bad-value!
  "Throws :tapi/bad-variant-value: `x` does not fit type string `t`."
  [t x expected]
  (throw (ex-info (str "Cannot make a GVariant of type " t " from " (pr-str x)
                       ": expected " expected)
                  {:type :tapi/bad-variant-value :variant-type t :value x :expected expected})))

(defn- no-type!
  "Throws :tapi/bad-variant-value: no type can be inferred for `x`."
  [x why]
  (throw (ex-info (str "Cannot infer a GVariant type for " (pr-str x) ": " why)
                  {:type :tapi/bad-variant-value :value x :expected why})))

;; ---------------------------------------------------------------------------
;; The handle

(declare ->clj print-ptr)

(deftype GIVariant [ptr arena]
  clojure.lang.IDeref
  (deref [_] (->clj ptr))
  Object
  (equals [_ o] (and (instance? GIVariant o) (tapi/gboolean->bool (v-equal ptr (.-ptr o)))))
  ;; equal values print alike, and g_variant_hash takes basic types only
  (hashCode [_] (hash (print-ptr ptr true)))
  (toString [_] (str "#GIVariant[" (print-ptr ptr true) "]")))

(defmethod print-method GIVariant [v w] (.write w (str v)))

(defn variant?
  "True for a GIVariant handle."
  [x]
  (instance? GIVariant x))

(defn ptr
  "The raw pointer behind a handle; nil for nil."
  [v]
  (cond
    (nil? v)      nil
    (variant? v)  (.-ptr v)
    :else (throw (ex-info (str "Not a GVariant handle: " (pr-str v))
                          {:type :tapi/not-a-variant :value v}))))

(defonce ^:private live (atom 0))

(defn live-count
  "How many handles hold a reference that is not released yet. For leak
  checks: it falls back once collected handles are freed."
  []
  @live)

(defn- own
  "A handle for `p`, a GVariant pointer we hold a full reference to."
  [p]
  (let [arena (ffi/auto-arena)]
    (swap! live inc)
    ;; the cleanup captures the pointer, never the handle
    (ffi/reinterpret arena p 8 (fn [q] (v-unref q) (swap! live dec)))
    (->GIVariant p arena)))

(defn take
  "A handle for a GVariant C gave us (transfer=full); a floating one is sunk.
  NULL answers nil."
  [p]
  (when-not (ffi/null? p)
    (own (v-take-ref p))))

(defn borrow
  "A handle for a GVariant C lent us (transfer=none), with a reference of its
  own; a floating one is sunk. NULL answers nil."
  [p]
  (when-not (ffi/null? p)
    (own (v-ref-sink p))))

(defn type-string
  "The type of handle `v` as a GVariant type string: \"i\", \"a{sv}\"."
  [v]
  (v-type-string (ptr v)))

(defn- print-ptr [p annotate?]
  (tapi/take-string (v-print p (tapi/->gboolean annotate?))))

(defn print
  "Handle `v` in GVariant text format, as `parse` reads it. With
  `annotate?`, the types that the text would not say are written out
  (\"int32 5\"), so parsing gives the same type back."
  ([v] (print v false))
  ([v annotate?] (print-ptr (ptr v) annotate?)))

;; ---------------------------------------------------------------------------
;; Type strings

(def ^:private basic-types (set "bynqiuxthdsog"))

(defn- parse-type
  "[node end] for the single complete type at index `i` of type string `s`.
  A node is {:c char :s its-type-string}, plus :elem (a, m), :items ((..))
  or :key and :val ({..})."
  [s i]
  (let [c   (nth s i)
        sub #(subs s i %)]
    (case c
      (\a \m) (let [[e j] (parse-type s (inc i))]
                [{:c c :s (sub j) :elem e} j])
      \(      (loop [j (inc i) items []]
                (if (= \) (nth s j))
                  [{:c \( :s (sub (inc j)) :items items} (inc j)]
                  (let [[e k] (parse-type s j)] (recur k (conj items e)))))
      \{      (let [[k j] (parse-type s (inc i))
                    [v j] (parse-type s j)]
                [{:c \{ :s (sub (inc j)) :key k :val v} (inc j)])
      [{:c c :s (str c)} (inc i)])))

(defn- type-node
  "The parsed form of type string `t`, or throws :tapi/bad-variant-type."
  [t]
  (when-not (and (string? t) (seq t) (tapi/gboolean->bool (type-string-valid t)))
    (let [tuple? (and (string? t) (seq t)
                      (tapi/gboolean->bool (type-string-valid (str "(" t ")"))))]
      (throw (ex-info (str "Not a GVariant type string: " (pr-str t)
                           (when tuple? (str " (several types make a tuple: \"(" t ")\")")))
                      {:type :tapi/bad-variant-type :variant-type t}))))
  (first (parse-type t 0)))

(defn check-type!
  "`t` when it is a GVariant type string, else throws :tapi/bad-variant-type."
  [t]
  (type-node t)
  t)

(defn- definite?
  "Whether a type string names one type, not a family (\"*\", \"?\", \"r\")."
  [t]
  (not (some #{\* \? \r} t)))

(defn- with-type
  "Calls (f type) with a GVariantType for valid type string `t`."
  [t f]
  (let [vt (type-new t)]
    (try (f vt) (finally (type-free vt)))))

;; ---------------------------------------------------------------------------
;; Inference

(defn- text? [x] (or (string? x) (keyword? x)))
(defn- text [x] (if (keyword? x) (subs (str x) 1) x))

(defn- infer
  "The type string `x` would get with no type given."
  [x]
  (cond
    (variant? x)  (type-string x)
    (boolean? x)  "b"
    (integer? x)  "x"
    (number? x)   "d"
    (text? x)     "s"
    (map? x)      (cond
                    (empty? x)               (no-type! x "an empty map has none; give a type")
                    (every? text? (keys x))  "a{sv}"
                    (every? integer? (keys x)) "a{xv}"
                    :else (no-type! x "map keys must be all strings or keywords, or all integers"))
    (sequential? x) (if (empty? x)
                      (no-type! x "an empty collection has none; give a type")
                      (let [ts (distinct (map infer x))]
                        (if (= 1 (count ts)) (str "a" (first ts)) "av")))
    :else (no-type! x (if (nil? x)
                        "nil has none; give a type (a maybe type, \"m..\", takes nil)"
                        "it is not a boolean, number, string, keyword, map, sequential collection or GIVariant"))))

;; ---------------------------------------------------------------------------
;; Clojure -> GVariant

(def ^:private int-ranges
  {\y [0 255] \n [-32768 32767] \q [0 65535]
   \i [-2147483648 2147483647] \u [0 4294967295] \h [-2147483648 2147483647]
   \x [-9223372036854775808 9223372036854775807] \t [0 18446744073709551615]})

(def ^:private int-ctors
  {\y new-byte \n new-int16 \q new-uint16 \i new-int32 \u new-uint32
   \x new-int64 \t new-uint64 \h new-handle})

(defn- release!
  "Drops pointers from `build`: a floating one is sunk and freed, a
  borrowed one keeps its owner's reference."
  [ps]
  (doseq [p ps] (v-unref (v-ref-sink p))))

(defn- null-check
  "`p`, or throws when GLib refused to build the value (answered NULL)."
  [p t x what]
  (if (ffi/null? p) (bad-value! t x what) p))

(declare build)

(defn- build-all
  "Pointers from building each of `xs` with its node in `nodes`; if one
  fails, the ones built already are released."
  [nodes xs]
  (loop [nodes nodes xs xs acc []]
    (if (empty? xs)
      acc
      (let [p (try (build (first nodes) (first xs))
                   (catch Exception e (release! acc) (throw e)))]
        (recur (rest nodes) (rest xs) (conj acc p))))))

(defn- with-pointer-array
  "Calls (f arr) with the pointers `ps` as a C array."
  [ps f]
  (let [arr (ffi/alloc (* abi/pointer-size (max 1 (count ps))))]
    (try
      (doseq [[i p] (map-indexed vector ps)] (ffi/write arr :pointer p (* abi/pointer-size i)))
      (f arr)
      (finally (ffi/free arr)))))

(defn- build-array [{:keys [s elem]} x]
  (let [dict? (= \{ (:c elem))
        items (cond
                (and dict? (map? x))                 (seq x)
                (and (sequential? x) (not (map? x))) (seq x)
                :else (bad-value! s x (if dict? "a map" "a sequential collection")))
        _     (when (and (empty? items) (not (definite? (:s elem))))
                (bad-value! s x "a definite element type: an empty array has none to infer"))
        ps    (build-all (repeat elem) items)
        ;; an indefinite element type leaves each element its own; GLib
        ;; would refuse a mix with a warning, and leak the elements
        _     (when (and (not (definite? (:s elem)))
                         (next (distinct (map v-type-string ps))))
                (release! ps)
                (bad-value! s x "elements of a single type"))
        go    (fn [vt]
                (with-pointer-array ps #(new-array vt % (count ps))))]
    (null-check (if (definite? (:s elem)) (with-type (:s elem) go) (go 0))
                s x "elements of a single type")))

(defn- build-entry [{:keys [s key val]} x]
  (when-not (and (sequential? x) (= 2 (count x)))
    (bad-value! s x "a map entry or a [key value] pair"))
  (let [[k v] (build-all [key val] x)]
    (new-dict-entry k v)))

(defn build
  "A GVariant pointer for Clojure value `x` as type node `node`: floating
  when it is new, or the pointer of a handle `x` (still the handle's). Hand
  it to a C function that sinks floating values, or `release!` it.
  Public only for tapi.property; use `new`."
  [{:keys [c s] :as node} x]
  (cond
    ;; a handle fits any type it is of; in a "v" slot, it is the content
    (and (variant? x) (or (not= c \v) (= "v" (type-string x))))
    (if (or (= s (type-string x))
            (and (not (definite? s))
                 (with-type s #(tapi/gboolean->bool (v-is-of-type (ptr x) %)))))
      (ptr x)
      (bad-value! s x (str "a value of type " s ", not " (type-string x))))

    ;; indefinite: the value says
    (#{\* \? \r} c)
    (let [t (infer x)]
      (when (and (= c \?) (not (basic-types (first t)))) (bad-value! s x "a basic value"))
      (when (and (= c \r) (not= \( (first t))) (bad-value! s x "a tuple (a GIVariant of a tuple type)"))
      (build (type-node t) x))

    :else
    (case c
      \b (new-boolean (tapi/->gboolean x))
      (\y \n \q \i \u \x \t \h)
      (let [[lo hi] (int-ranges c)]
        (if (and (integer? x) (<= lo x hi))
          ((int-ctors c) x)
          (bad-value! s x (str "an integer from " lo " to " hi))))
      \d (if (number? x) (new-double (double x)) (bad-value! s x "a number"))
      \s (if (text? x) (new-string (text x)) (bad-value! s x "a string or keyword"))
      \o (if (and (text? x) (tapi/gboolean->bool (object-path? (text x))))
           (new-object-path (text x))
           (bad-value! s x "a D-Bus object path, such as \"/org/example/Thing\""))
      \g (if (and (text? x) (tapi/gboolean->bool (signature? (text x))))
           (new-signature (text x))
           (bad-value! s x "a D-Bus type signature, such as \"a{sv}\""))
      \v (new-variant (build (type-node (infer x)) x))
      \m (let [e (:elem node)]
           (cond
             (some? x)            (let [p (build e x)]
                                    (if (definite? (:s e))
                                      (with-type (:s e) #(new-maybe % p))
                                      (new-maybe 0 p)))
             (definite? (:s e))   (with-type (:s e) #(new-maybe % 0))
             :else (bad-value! s x "a value: nil in an indefinite maybe type has no type")))
      \a (build-array node x)
      \( (let [items (:items node)]
           (if (and (sequential? x) (not (map? x)) (= (count items) (count x)))
             (let [ps (build-all items x)]
               (with-pointer-array ps #(new-tuple % (count ps))))
             (bad-value! s x (str "a sequential collection of " (count items) " values"))))
      \{ (build-entry node x))))

(defn- top
  "The node for optional type string `t` and value `x`."
  [t x]
  (if (some? t) (type-node t) (type-node (infer x))))

(defn new
  "A handle for Clojure value `x`, as type string `t` or with its type
  inferred. A handle passes through when it fits."
  ([x] (tapi.variant/new nil x))
  ([t x]
   (if (and (variant? x) (nil? t))
     x
     (let [p (build (top t x) x)]
       (if (and (variant? x) (= p (ptr x)))
         x
         (take p))))))

(defn call-with
  "Calls (f ptr) with `x` (a handle or a Clojure value, typed by inference)
  as a GVariant pointer we hold a reference to for the call, or NULL for
  nil. For generated code: an argument C borrows (transfer=none)."
  [x f]
  (if (nil? x)
    (f 0)
    (let [p (v-ref-sink (build (top nil x) x))]
      (try (f p) (finally (v-unref p))))))

(defn dup
  "A GVariant pointer for `x` with a reference C may keep: for an argument
  C consumes (transfer=full). nil answers NULL."
  [x]
  (if (nil? x)
    0
    (v-ref-sink (build (top nil x) x))))

(defn floating
  "A GVariant pointer for `x` that C sinks (g_value_set_variant): new and
  floating, or a handle's own. `t` is a type string or nil."
  [t x]
  (build (top t x) x))

;; ---------------------------------------------------------------------------
;; GVariant -> Clojure

(defn- children [p]
  (vec (for [i (range (n-children p))]
         (let [c (child-value p i)]
           (try (->clj c) (finally (v-unref c)))))))

(defn ->clj
  "The Clojure value of GVariant pointer `p`, which stays the caller's. nil
  for NULL."
  [p]
  (when-not (ffi/null? p)
    (case (char (v-classify p))
      \b (tapi/gboolean->bool (get-boolean p))
      \y (get-byte p)
      \n (get-int16 p)
      \q (get-uint16 p)
      \i (get-int32 p)
      \u (get-uint32 p)
      \x (get-int64 p)
      \t (get-uint64 p)
      \h (get-handle p)
      \d (get-double p)
      (\s \o \g) (get-string p 0)
      \v (let [c (get-variant p)] (try (->clj c) (finally (v-unref c))))
      \m (first (children p))
      \a (let [cs (children p)]
           (if (str/starts-with? (v-type-string p) "a{")
             (into {} cs)
             cs))
      (\( \{) (children p))))

(defn value
  "The Clojure value of handle `v`; nil for nil. The same as `@v`."
  [v]
  (when v (->clj (ptr v))))

;; ---------------------------------------------------------------------------
;; Text format

(defn parse
  "A handle for `text` in GVariant text format (\"[1, 2]\", \"{'a': <1>}\",
  \"int32 5\"), read as type string `t` when given. Throws :tapi/gerror with
  GLib's message when the text does not parse."
  ([text] (parse nil text))
  ([t text]
   (let [err (ffi/alloc :pointer)]
     (try
       (let [p (if t
                 (do (type-node t) (with-type t #(v-parse % text 0 0 err)))
                 (v-parse 0 text 0 0 err))]
         (tapi/check-error! err)
         (take p))
       (finally (ffi/free err))))))
