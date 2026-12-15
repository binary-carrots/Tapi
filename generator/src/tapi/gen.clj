(ns tapi.gen
  "Turns parsed GIR into Clojure source: one namespace per GObject type.

  For each callable we emit

      (ffi/defcfn ^:private c-gtk-button-set-label \"gtk_button_set_label\" [:pointer :string] :void)

      (defn set-label! \"doc\" [self label]
        (c-gtk-button-set-label self label)
        self)

  The raw `defcfn` is private; the public `defn` does the marshalling decided
  by tapi.types (booleans, nullable pointers, owned strings, out-params,
  GError, object handles). Callables whose signature needs marshalling we don't have yet
  (callbacks, arrays, GLib containers) are skipped and listed in a comment at
  the end of the file, so nothing disappears silently.

  Conventions:
    * a command (returns nothing) returns its first argument, so `doto`
      and `->` both work (the README recommends `doto` for building widgets)
    * out-parameters become return values: one is returned bare, several as a
      vector, after the function's own return value if it has one
    * GError** becomes an exception: ex-data {:type :tapi/gerror :domain .. :code ..}
    * enums are keywords and flags sets of keywords, through the tables in
      `<lib>.enums` (see `enums-source` and tapi.core/enum-table); parameters
      that name a property take a keyword, and the property names that
      `get_source_property`/`get_target_property` return come back as one
    * GObjects come back as canonical handles (tapi.object): `own/adopt` when
      the return is transfer=full, `own/sink` for a constructor's
      transfer=none result (a floating one is ours), `own/acquire` for any
      other transfer=none result (a plain reference: a floating one is left
      to its owner). Object arguments and
      `self` go through `obj/checked-ptr` with the file's `type-check` for
      their GIR type (`tc-gtk-widget`), bound as `<name>-ptr` before the
      checks: a handle or a raw (borrowed) pointer of that type, a subclass
      or an implementation (interfaces) both work, anything else (nil where
      GIR does not allow NULL, another type, a string) fails the check. A
      transfer=full argument passes `(own/ref! x-ptr)`, a reference of its
      own for C to consume. Classes rooted at another fundamental type
      (marshal :fundamental) stay raw pointers.
    * arguments are checked inline before the call, where Jolt's FFI would
      reject them with an unhelpful message, silently wrap them or pass NULL
      to C: integers against their C type's range, floats and doubles are
      numbers (an integer is converted), strings are strings, objects are
      of their type (above), and non-nullable record arguments are not nil. Only a
      failed test calls `tapi/bad-argument!`, which builds the message, so a
      good call pays for the test alone (a few ns per argument)
    * records with a GType (boxed: GdkRGBA, PangoFontDescription, ...) come
      back as tapi.boxed handles that own their value: `boxed/adopt` when the
      return is transfer=full, `boxed/copy` when it is transfer=none (and for
      signal arguments). Record arguments go through `boxed/ptr`, so a handle
      or a raw pointer both work; a transfer=full argument passes
      `(boxed/dup t x)`, a copy for C to consume. The file declares each
      `*_get_type` function it needs. Records without a GType stay raw
      pointers.
    * a struct with a layout (tapi.layout) that is passed by value, filled
      in by C, or has fields to read is described once per file
      (`rec-gdk-rgba`, a tapi.boxed/record-type), and handles of it read
      their fields: `(:red c)`. C fills a caller-allocated out parameter
      into a handle of our own (`boxed/alloc`), which is the result; a
      struct returned by value is written into one too (`boxed/returning`);
      one passed by value is its bytes for the FFI ([:by-value ...]). A
      plain value struct (every member a field, none private: GdkRGBA,
      GdkRectangle, graphene_rect_t) also takes a map of fields wherever an
      argument or self is one (`boxed/call-with`), and its own namespace
      gets `from-map`. Unions are passed by pointer only: Jolt passes none
      by value."
  (:require [clojure.set]
            [jolt.ffi :as ffi]
            [giran.gir :as gir]
            [tapi.layout :as layout]
            [tapi.names :as names]
            [tapi.optional :as optional]
            [tapi.scope :as scope]
            [tapi.types :as types]
            [clojure.string :as str]))

(def ^:private supported-marshals
  #{:none :boolean :string :string-owned :object :fundamental :record :enum :flags
    :out :gerror :array :callback :variant :container})

(def ^:private callback-arg-marshals
  "What a callback can receive from C: what tapi.signal/arg-converter takes."
  #{:none :boolean :string :object :fundamental :record :enum :flags :user-data :variant})

(def ^:private callback-ret-marshals
  "What a callback or a virtual function can hand back:
  tapi.signal/result-converter. A string only with transfer=full (C frees
  it), an object either way."
  #{:none :boolean :enum :flags :object :string-owned})

(def ^:private callback-only-ret-marshals
  "What a callback can hand back besides: a string C does not free, interned
  (tapi.core/intern-string), which suits a callback's few strings (a
  GTranslateFunc's) but not a virtual function's (a text buffer's text);
  a fundamental-type instance (callback-ret-ok?)."
  #{:string :fundamental})

(def ^:private supported-out-inner
  #{:array :none :boolean :enum :flags :object :fundamental :record :string :variant})

(def ^:private supported-signal-marshals
  #{:none :boolean :string :object :fundamental :record :enum :flags :variant})

;; ---------------------------------------------------------------------------
;; Small helpers

(defn- indent [n lines]
  (let [pad (apply str (repeat n " "))]
    (map #(if (str/blank? %) % (str pad %)) lines)))

(defn- join-lines [lines] (str/join "\n" lines))

(defn- escape-doc [s]
  (-> s (str/replace "\\" "\\\\") (str/replace "\"" "\\\"")))

(def ^:private reserved-locals #{"self" "ret" "err" "f" "_"})

(defn- local-name
  "Clojure local for a GIR parameter name."
  [s]
  (let [k (names/snake->kebab s)]
    (if (reserved-locals k) (str k "*") k)))

(defn- cfn-name [c-name]
  (str "c-" (names/snake->kebab c-name)))

(defn- gtype-call
  "Expression answering the GType of boxed descriptor `d`: a call to its
  `*_get_type` function, which the file declares (see `gtype-fns`)."
  [d]
  (str "(" (cfn-name (:get-type d)) ")"))

(defn- gtype-fns
  "The `*_get_type` C functions a callable's code calls: for boxed values it
  receives (its return and out-parameters) and for transfer=full arguments.
  Borrowed arguments go through `boxed/ptr` and need no GType."
  [ret args]
  (set (keep (fn [d]
               (let [d (if (= :out (:marshal d)) (:inner d) d)
                     d (if (= :container (:marshal d)) (:elem d) d)]   ; a list's elements
                 (when (= :record (:marshal d)) (:get-type d))))
             (concat [ret]
                     (filter #(= :out (:marshal %)) args)
                     (filter #(= :full (:transfer %)) args)))))

(defn- checked-object?
  "An object argument whose GType generated code checks: a GObject class or
  interface with a known type name. It is passed as `<name>-ptr`, the
  pointer tapi.object/checked-ptr answers."
  [a]
  (and (= :object (:marshal a)) (:type-name a)))

(defn- check-sym
  "The namespace-level tapi.object/type-check for an object descriptor's type."
  [a]
  (str "tc-" (names/camel->kebab (:type-name a))))

(defn- nullable-string-arg? [a]
  (and (= :string (:marshal a)) (:nullable? a)))

(defn- strv-arg?
  "A string array argument (argv, GStrv): a collection of strings in Clojure,
  a char** for C."
  [a]
  (and (= :array (:marshal a)) (= :string (get-in a [:elem :marshal]))))

(defn- variant-arg?
  "A GVariant argument C borrows: a handle or a Clojure value, held for the
  call by tapi.variant/call-with."
  [a]
  (and (= :variant (:marshal a)) (not= :full (:transfer a))))

(defn- ffi-type-of [a]
  (if (nullable-string-arg? a) :pointer (:ffi a)))

(def ^:private runs-a-loop
  "C functions that run or wait on a main loop, or just wait."
  #{"g_application_run" "g_main_loop_run" "g_main_context_iteration"
    "g_task_run_in_thread_sync" "g_poll" "g_usleep"
    "gtk_print_operation_run" "gtk_print_run_page_setup_dialog"})

(defn- blocking?
  "Whether a C call must be declared :blocking, so that Jolt can collect
  garbage on other threads while C waits. Without it, a `future` that
  allocates stops at its first collection until the call returns: for
  g_application_run, when the application quits.

  True for `runs-a-loop`, and for synchronous calls: they take a
  GCancellable and no callback. Not for a call with a :string argument
  (`ffi-types`), which Jolt does not allow with :blocking."
  [callable ffi-types]
  (let [types (map (comp :name :type) (:params callable))]
    (and (not-any? #{:string} ffi-types)
         (or (contains? runs-a-loop (:c-name callable))
             (and (some #{"Cancellable" "Gio.Cancellable"} types)
                  (:throws? callable)
                  (not-any? #(str/ends-with? (or % "") "Callback") types))))))

(defn- gtype-label
  "How an argument's expected type is named in an error: its GType name
  (GtkButton), as GLib and the value we got are named; the GIR name
  (Gtk.Button) for a type without one."
  [a]
  (or (:type-name a) (:type a)))

(defn- type-label [t]
  (cond (nil? t) "?"
        (:varargs? t) "..."
        (:array? t) (str (type-label (:elem t)) "[]")
        (seq (:params t)) (str (:name t) "<" (str/join ", " (map type-label (:params t))) ">")
        :else (:name t)))

;; ---------------------------------------------------------------------------
;; Structs with a layout

(defn- rec-sym
  "The var holding struct type `qn`'s description in a generated file:
  \"Gdk.RGBA\" -> rec-gdk-rgba."
  [qn]
  (let [[q t] (str/split qn #"\." 2)]
    (str "rec-" (names/camel->kebab q) "-" (names/camel->kebab t))))

(defn- record-d
  "The record descriptor in `d`: d itself, or an out-parameter's inner one."
  [d]
  (if (= :out (:marshal d)) (:inner d) d))

(defn- struct-layout
  "tapi.layout's description of record descriptor `d`'s type, or nil when it
  has no layout (opaque, or one tapi.layout cannot compute)."
  [reg d]
  (when (= :record (:marshal d))
    (let [l (layout/describe reg (:type d))]
      (when-not (:unsupported l) l))))

(declare field-specs)

(defn- value-struct?
  "Whether struct layout `l` is a plain value, which a map of fields can
  stand for: every member a field handles read and write (no private
  member, pointer, or bitfield). GdkRGBA, GdkRectangle, graphene_rect_t."
  [l specs]
  (and (= (count specs) (count (second (:descriptor l))))
       (every? :writable? (:fields l))
       (not-any? :bits (:fields l))))

(defn- annotate
  "Marks each record descriptor of `sig` whose type has a layout, and that
  needs it (passed by value, filled in by C, or with fields to read), with
  :rec, the var of its description, and :value?, whether a map of fields
  can stand for it (see value-struct?). One passed by value gets its FFI
  type, the struct's bytes."
  [reg sig]
  (let [mark (fn [d filled?]
               (if-let [l (struct-layout reg d)]
                 (let [specs (field-specs reg (:ns (get reg (:type d))) (:fields l) [])]
                   (if (or (:by-value? d) filled? (seq specs))
                     (cond-> (assoc d :rec (rec-sym (:type d)) :value? (value-struct? l specs))
                       (:by-value? d) (assoc :ffi [:by-value (:descriptor l)]))
                     d))
                 d))
        mark* (fn [d] (if (= :out (:marshal d))
                        (update d :inner mark (:caller-allocates? d))
                        (mark d false)))]
    (-> sig
        (update :ret mark false)
        (update :args #(mapv mark* %)))))

(defn- struct-arg?
  "A record argument C borrows whose type can be built from a map of fields:
  passed through tapi.boxed/call-with, which takes a handle, a pointer or a
  map."
  [a]
  (and (= :record (:marshal a)) (:rec a) (:value? a)
       (not (:hidden a))
       (not= :full (:transfer a))))

(defn- caller-allocated? [a]
  (and (= :out (:marshal a)) (:caller-allocates? a)))

(defn- number-ffi
  "The FFI type a numeric field is read as: a gchar as a small integer."
  [e]
  (if (= :char e) :int8 e))

(declare table-sym)

(defn- field-spec
  "Source of the tapi.boxed spec of a field from tapi.layout's :fields, at
  `path` in the struct, or nil for one handles do not read (a pointer to
  something other than a string)."
  [reg ns f path]
  (let [d    (types/describe-type reg ns (:type f))
        e    (:element f)
        spec (fn [kind ffi & more]
               (str "{:kind " kind " :ffi " ffi " :path " (pr-str path)
                    (apply str more) " :writable? " (boolean (:writable? f)) "}"))]
    (cond
      (:bits f)
      (let [{:keys [unit shift width]} (:bits f)]
        (str "{:kind :bits :ffi " e " :path " (pr-str (if (vector? path) (conj (pop path) unit) unit))
             " :shift " shift " :width " width
             (when (= :boolean (:marshal d)) " :boolean? true")
             " :writable? " (boolean (:writable? f)) "}"))
      (= :boolean (:marshal d))        (spec :boolean e)
      (#{:enum :flags} (:marshal d))   (spec (:marshal d) e " :table " (table-sym (:type d)))
      (= :string (:marshal d))         (str "{:kind :string :ffi :pointer :path " (pr-str path) " :writable? false}")
      (and (= :none (:marshal d)) (keyword? e) (not= :pointer e))
      (spec :number (number-ffi e))
      (and (vector? e) (= :array (first e)) (keyword? (second e)) (not= :pointer (second e)))
      (spec :array (number-ffi (second e)) " :n " (nth e 2))
      (and (= :record (:marshal d)) (:by-value? d))
      (when-let [l (struct-layout reg d)]
        (let [inner (field-specs reg (:ns (get reg (:type d))) (:fields l)
                                 (if (vector? path) path [path]))]
          (when (seq inner)
            (str "{:kind :struct :path " (pr-str path)
                 " :writable? " (boolean (:writable? f))
                 " :fields {" (str/join " " (map (fn [[k v]] (str k " " v)) inner)) "}}"))))
      :else nil)))

(defn- field-specs
  "[key spec-source] of the fields handles read, `prefix` the path of the
  struct they are in ([] at the top)."
  [reg ns fields prefix]
  (for [f fields
        :let [path (if (seq prefix) (conj prefix (:key f)) (:key f))
              src  (field-spec reg ns f path)]
        :when src]
    [(:key f) src]))

(defn- rec-def
  "Source of the def of struct type `qn`'s description (tapi.boxed/record-type)."
  [reg qn]
  (let [entry (get reg qn)
        l     (layout/describe reg qn)
        specs (field-specs reg (:ns entry) (:fields l) [])]
    (str "(def ^:private " (rec-sym qn) "
"
         "  (boxed/record-type \"" (:c-type entry) "\" "
         (if (:get-type entry) (str "(" (cfn-name (:get-type entry)) ")") "0") "\n"
         "                     (ffi/layout " (pr-str (:descriptor l)) ")\n"
         "                     {" (str/join "\n                      "
                                           (map (fn [[k v]] (str k " " v)) specs))
         "}))")))

(defn- rec-types
  "The struct types (qualified names) with a layout that annotated
  descriptors `ds` use."
  [ds]
  (set (keep #(when (:rec %) (:type %)) (map record-d ds))))

(def ^:private int-ranges
  "The range of each integer FFI type on x86-64 Linux. Jolt's FFI wraps a
  value just outside it (2147483648 as an :int is -2147483648)."
  (let [s8  [-128 127]                 u8  [0 255]
        s16 [-32768 32767]             u16 [0 65535]
        s32 [-2147483648 2147483647]   u32 [0 4294967295]
        s64 [-9223372036854775808 9223372036854775807]
        u64 [0 18446744073709551615]]
    {:int8 s8 :uint8 u8 :short s16 :int16 s16 :ushort u16 :uint16 u16
     :int s32 :int32 s32 :uint u32 :uint32 u32
     :long s64 :int64 s64 :ssize_t s64 :iptr s64
     :ulong u64 :uint64 u64 :size_t u64 :uptr u64}))

;; ---------------------------------------------------------------------------
;; Skip decisions

(def ^:private withheld
  "Callables that marshal fine but must not be bound as they stand, by C name,
  with the reason that goes into the file's skip list."
  (let [own  "reference counting belongs to tapi.ownership; use handles"
        data "raw gpointer data with no lifetime management"
        prop "takes a raw GValue; use tapi.property (prop/get, prop/set!)"]
    (merge
     {"g_object_ref"            own
      "g_object_ref_sink"       own
      "g_object_unref"          own
      "g_object_force_floating" own
      "g_object_get_data"       data
      "g_object_set_data"       data
      "g_object_steal_data"     data
      "g_object_get_qdata"      data
      "g_object_steal_qdata"    data
      "g_object_get_property"   prop
      "g_object_set_property"   prop
      "g_object_compat_control" "GLib-internal compatibility hook"
      "g_io_module_query"       "implemented by a loadable module, not by Gio"
      "g_main_context_pusher_new" "an inline C function, for a C scope"
      ;; GIR calls these arrays arguments, but C writes into them
      "g_pollable_stream_read"       "C writes into its array; use g_input_stream_read_bytes"
      "g_buffered_input_stream_peek" "C writes into its array; use g_buffered_input_stream_peek_buffer"
      "g_converter_convert"          "C writes into its array; use a GConverterInputStream"
      "g_hmac_get_digest"            "C writes into its array; use g_hmac_get_string"
      "g_unicode_canonical_ordering" "C writes into its array"
      "g_utf8_validate"              "answers a pointer into its argument"
      "g_utf8_validate_len"          "answers a pointer into its argument"
      "gdk_rgba_print"          "GIR says transfer=full, but it returns its own argument"}
    ;; They take raw C memory and the GDestroyNotify that frees it. A
    ;; Clojure program has no C memory of its own to hand over, and memory
    ;; Tapi allocated must not be freed by C.
    (let [raw  "takes raw C memory and its GDestroyNotify"
          instead #(str raw "; use " %)]
      {"g_variant_new_from_data"                (instead "g_variant_new_from_bytes")
       "g_memory_input_stream_new_from_data"    (instead "g_memory_input_stream_new_from_bytes")
       "g_memory_input_stream_add_data"         (instead "g_memory_input_stream_add_bytes")
       "g_task_return_pointer"                  (instead "g_task_return_value")
       "g_task_set_task_data"                   raw
       "g_tls_password_set_value_full"          raw
       "gdk_content_serializer_set_task_data"   raw
       "gdk_content_deserializer_set_task_data" raw
       "gdk_gl_texture_builder_build"           raw
       "gdk_dmabuf_texture_builder_build"       raw
       "g_dbus_connection_register_subtree"     raw
       "pango_attr_shape_new_with_data"         raw
       "g_queue_free_full"                      raw
       "g_queue_clear_full"                     raw
       "g_async_queue_new_full"                 raw
       "g_rc_box_release_full"                  raw
       "g_atomic_rc_box_release_full"           raw
       "g_markup_parse_context_new"             raw
       "g_option_group_new"                     raw
       "g_test_queue_destroy"                   raw})
    ;; A function C calls with no user_data, so Tapi's callback pointer
    ;; cannot find the Clojure function.
    {"g_list_store_find_with_equal_func" "its callback gets no user_data; use g_list_store_find_with_equal_func_full"
     "g_byte_array_sort"                 "its callback gets no user_data"
     "g_hook_insert_sorted"              "its callback gets no user_data"}
    ;; Their callbacks are C functions for C's type system or C data:
    ;; marshallers, copy and free functions for raw pointers.
    (let [c "registers C functions for C data"]
      {"g_boxed_type_register_static"   c
       "g_error_domain_register"        c
       "g_error_domain_register_static" c
       "gtk_cclosure_expression_new"    "takes a C marshaller and a C function"
       "g_tree_new_full"                "takes raw C memory and its GDestroyNotify"
       "g_settings_get_mapped"          "its mapping answers a raw pointer; use g_settings_get_value"})
    ;; The GIR file names a symbol the library does not export
    {"webkit_web_extension_match_pattern_register_custom_URL_scheme"
     "WebKit's GIR misspells it: the library exports ..._custom_url_scheme (2.54)"})))

(def ^:private withheld-prefixes
  "Whole C APIs that only C can use, by the prefix of their callables' names."
  [["g_hash_table_" "GHashTable's own API, for raw C pointers"]])

(defn- withheld-reason
  "Why the callable named `c-name` is withheld, or nil."
  [c-name]
  (or (withheld c-name)
      (some (fn [[prefix why]] (when (str/starts-with? c-name prefix) why)) withheld-prefixes)))

(defn- boxed-release?
  "A boxed record's own free or unref: the handle releases its value, so
  calling one by hand would release it twice."
  [callable sig]
  (let [i (first (filter :instance? (:args sig)))]
    (and (= :record (:marshal i)) (:get-type i)
         (#{"free" "unref"} (:name callable)))))

(defn- return-length
  "The out-parameter that receives the length of the returned array, or nil."
  [sig]
  (first (filter #(and (= :return (:for %)) (= :out (:marshal %))
                       (= :none (get-in % [:inner :marshal])))
                 (:args sig))))

(defn- byte-array-d?
  "An array of one-byte elements: a byte-array in Clojure."
  [a]
  (and (= :array (:marshal a)) (not (:garray a))
       (= :none (get-in a [:elem :marshal]))
       (#{:uint8 :int8 :char} (get-in a [:elem :ffi]))))

(defn- value-array-d?
  "An array of numbers, booleans, enums or flags: a vector in Clojure."
  [a]
  (and (= :array (:marshal a)) (not (:garray a)) (not (byte-array-d? a))
       (let [{:keys [marshal ffi]} (:elem a)]
         (or (#{:boolean :enum :flags} marshal)
             (and (= :none marshal) (or (int-ranges ffi) (#{:float :double} ffi)))))))

(defn- async-callback
  "The GAsyncReadyCallback parameter of signature `sig`, or nil: with one,
  C goes on reading an array argument until it calls it."
  [sig]
  (first (filter #(and (= :callback (:marshal %)) (= "Gio.AsyncReadyCallback" (:type %)))
                 (:args sig))))

(defn- out-length
  "The out-parameter holding the length of the array in out-parameter `a`
  of `sig`, or nil."
  [sig a]
  (when-let [i (get-in a [:inner :length-param])]
    (let [l (nth (remove :instance? (:args sig)) i nil)]
      (when (and (= :out (:marshal l)) (= :none (get-in l [:inner :marshal]))) l))))

(defn- unsupported-array
  "Why array argument or return `a` can't be marshalled yet, or nil. Arrays
  of strings, bytes, numbers, booleans and enums are: as an argument
  borrowed by C (transfer=none), with a zero at the end or a length
  argument of their own; as a return, with either."
  [a ret?]
  (cond
    (:garray a)           (str "marshalling not implemented: array (" (:garray a) ")")
    (not (or (strv-arg? a) (byte-array-d? a) (value-array-d? a)))
    "marshalling not implemented: array"
    (:fixed-size a)       "marshalling not implemented: fixed-size array"
    ret?                  nil   ; with a length: see ret-length-out
    (not= :none (:transfer a)) "marshalling not implemented: array passed with transfer"
    (not (or (:zero-terminated? a) (:length-param a)))
    "marshalling not implemented: array without a length"))

(defn- callback-args
  "The callback parameters of a signature (not hidden)."
  [sig]
  (filter #(and (= :callback (:marshal %)) (not (:hidden %))) (:args sig)))

(defn- ref-func
  "The C function that takes a reference on an instance of fundamental type
  `qn` (glib:ref-func), from it or its nearest ancestor that names one."
  [reg qn]
  (loop [n qn, seen #{}]
    (let [e (get reg n)]
      (cond
        (or (nil? e) (seen n)) nil
        (:ref-func e)          (:ref-func e)
        :else                  (recur (:parent e) (conj seen n))))))

(defn- gvalue? [d] (= "GObject.Value" (:type d)))

(defn- callback-arg-ok?
  "Whether a callback can be given argument `d`: what tapi.signal's
  arg-converter takes, an array C lends (tapi.callback/element-reader) with
  a length or a NULL at the end, or an out argument f answers: a number,
  boolean, enum or flags, or a GValue C allocated."
  [reg d]
  (case (:marshal d)
    :array (let [e (:elem d)]
             (and (not (:garray d)) (not (:fixed-size d)) (= :none (:transfer d))
                  (cond
                    (:by-value? e) (and (:length-param d)
                                        (or (gvalue? e) (some? (struct-layout reg e))))
                    :else          (and (#{:object :string} (:marshal e))
                                        (or (:length-param d) (:zero-terminated? d))))))
    :out   (let [i (:inner d)]
             (if (:caller-allocates? d)
               (gvalue? i)
               (contains? #{:none :boolean :enum :flags} (:marshal i))))
    (and (callback-arg-marshals (:marshal d)) (not (:by-value? d)))))

(defn- callback-ret-ok?
  "Whether a callback can hand back result `r` (callback-ret-marshals); a
  fundamental-type instance C takes needs its type's ref function."
  [reg r]
  (and (or (callback-ret-marshals (:marshal r)) (callback-only-ret-marshals (:marshal r)))
       (not (:by-value? r))
       (or (not= :fundamental (:marshal r))
           (not= :full (:transfer r))
           (some? (ref-func reg (:type r))))))

(defn- callback-reason
  "Why a callback parameter of `sig` can't be marshalled yet, or nil. Each
  callback needs a user_data of its own: that is how its pointer finds the
  Clojure function."
  [reg sig]
  (let [cbs (callback-args sig)
        no  #(str "callback marshalling not implemented: " %)
        one (fn [a]
              (let [csig (types/callback-signature reg (:type a))
                    bad  (fn [d] (not (callback-arg-ok? reg d)))]
                (cond
                  (nil? (:closure a))     (no "no user_data")
                  (nil? csig)             (no (str (:type a) " is not a callback type"))
                  (:unsupported csig)     (no (str (:type a) " has " (:unsupported csig)))
                  (nil? (:user-data csig)) (no (str (:type a) " has no user_data argument"))
                  (some bad (:args csig)) (no (str (:type a) " argument kind "
                                                   (name (:marshal (first (filter bad (:args csig)))))))
                  (not (callback-ret-ok? reg (:ret csig)))
                  (no (str (:type a) " result kind " (name (:marshal (:ret csig))))))))]
    (or (some one cbs)
        (when (not= (count cbs) (count (distinct (map :closure cbs))))
          (no "several callbacks share one user_data")))))

(defn- list-arg?
  "A GList or GSList argument C borrows (transfer=none), of strings or of
  objects whose GType generated code can check."
  [a]
  (and (= :container (:marshal a))
       (#{"GLib.List" "GLib.SList"} (:type a))
       (= :none (:transfer a))
       (let [e (:elem a)]
         (or (= :string (:marshal e))
             (and (= :object (:marshal e)) (:type-name e))))))

(defn- list-kind [d] (if (= "GLib.SList" (:type d)) ":slist" ":list"))

(defn- unsupported-container
  "Why a GLib container in `sig` can't be marshalled yet, or nil. Only a
  returned GList or GSList is: of objects, strings, boxed records (with a
  GType) or variants. The reason keeps the wording SUPPORT.md labels by."
  [sig]
  (let [no "marshalling not implemented: container"
        ok-elem? (fn [e]
                   (case (:marshal e)
                     (:object :string :variant) true
                     :record (some? (:get-type e))
                     false))]
    (or (when (some #(and (= :container (:marshal %)) (not (list-arg? %))) (:args sig)) no)
        (let [r (:ret sig)]
          (when (and (= :container (:marshal r))
                     (or (not (#{"GLib.List" "GLib.SList"} (:type r)))
                         (not (ok-elem? (:elem r)))))
            no)))))

(defn- unsupported-reason
  "Why this signature can't be emitted yet, or nil."
  [reg c-name sig]
  (or (withheld-reason c-name)
      (:unsupported sig)
      (when-let [a (first (filter #(not (supported-marshals (:marshal %)))
                                  (cons (:ret sig) (:args sig))))]
        (str "marshalling not implemented: " (name (:marshal a))))
      (callback-reason reg sig)
      (unsupported-container sig)
      (when (= :array (:marshal (:ret sig))) (unsupported-array (:ret sig) true))
      (some #(when (= :array (:marshal %)) (unsupported-array % false)) (:args sig))
      ;; one length for two arrays: they could differ, and C would read past
      (when-let [l (some (fn [[l n]] (when (> n 1) l))
                         (frequencies (keep #(when (= :array (:marshal %)) (:length-param %)) (:args sig))))]
        (str "marshalling not implemented: array length " (:name (nth (remove :instance? (:args sig)) l))
             " shared"))
      (when-let [a (first (filter #(and (= :out (:marshal %)) (= :array (get-in % [:inner :marshal])))
                                  (:args sig)))]
        (let [d (:inner a)]
          (when (or (caller-allocated? a) (:caller-allocates? a) (= :inout (:direction a))
                    (unsupported-array d true)
                    (not (or (:zero-terminated? d) (out-length sig a))))
            (str "out parameter not supported: " (:name a)))))
      ;; bytes C reads until its callback are kept for it; it copies
      ;; strings (a clipboard's MIME types). Nothing is known of others
      (when (and (async-callback sig)
                 (some value-array-d? (:args sig)))
        "marshalling not implemented: array kept until a callback")
      ;; an argument's length must be a plain in-argument
      (when-let [a (first (filter #(and (= :array-length (:hidden %))
                                        (integer? (:for %))
                                        (not= :none (:marshal %)))
                                  (:args sig)))]
        (str "marshalling not implemented: array length " (:name a)))
      ;; a returned array needs a NULL at the end, or its length in an
      ;; integer out-parameter
      (let [r (:ret sig)]
        (when (and (= :array (:marshal r)) (not (:zero-terminated? r))
                   (not (some? (return-length sig))))
          "marshalling not implemented: array returned with a length"))
      (when-let [a (first (filter #(and (= :out (:marshal %))
                                        (or (= :inout (:direction %))
                                            (not (supported-out-inner
                                                  (get-in % [:inner :marshal])))))
                                  (:args sig)))]
        (str "out parameter not supported: " (:name a)))
      ;; C writes a whole struct into storage we provide: a handle of its
      ;; size, which needs its layout
      (when-let [a (first (filter #(and (caller-allocated? %)
                                        (not (struct-layout reg (:inner %))))
                                  (:args sig)))]
        (str "caller-allocated out parameter not supported: " (:name a)
             (when (= :record (get-in a [:inner :marshal]))
               (let [qn (get-in a [:inner :type])]
                 (str " (" qn ": " (:unsupported (layout/describe reg qn)) ")")))))))

;; ---------------------------------------------------------------------------
;; Expressions

(defn enums-ns
  "Namespace of the enum and flags tables for a GIR namespace: \"Gtk\" ->
  \"gtk.enums\"."
  [gir-namespace]
  (str (names/ns-prefix gir-namespace) ".enums"))

(defn errors-ns
  "Namespace that names the errors of a GIR namespace: \"Gio\" -> \"gio.errors\"."
  [gir-namespace]
  (str (names/ns-prefix gir-namespace) ".errors"))

(defn error-enums
  "The enumerations of `gir-ns` that hold the codes of a GError domain."
  [gir-ns]
  (sort-by :name (filter :error-domain (:enums gir-ns))))

(defn- table-sym
  "Qualified symbol of the table for enum or bitfield `qn` (\"Gtk.Orientation\"
  -> gtk.enums/orientation)."
  [qn]
  (let [[q t] (str/split qn #"\." 2)]
    (str (enums-ns q) "/" (names/camel->kebab t))))

(def ^:private property-name-params
  "String parameters that name a property, so they take a keyword too."
  #{"property_name" "source_property" "target_property" "property"})

(def ^:private property-name-returns
  "Methods whose string return value names a property, so it comes back as a
  keyword: GObject.Binding's and Adw.CssClassBinding's."
  #{"get_source_property" "get_target_property"})

(defn- string-sym
  "`sym`, or `(tapi/->name sym)` when parameter `a` is a property name."
  [a sym]
  (if (and (#{:string} (:marshal a)) (property-name-params (:name a)))
    (str "(tapi/->name " sym ")")
    sym))

(defn- check-expr
  "An inline test of argument `sym` (descriptor `a`, GIR type `label`) for
  function `f`, as two source lines: the test, and the tapi/bad-argument! call
  that runs only when it fails. nil when the argument needs no test (enums,
  flags and handles check themselves, any value is a boolean)."
  [f a sym label]
  (let [call (fn [check label & [extra]]
               (str "  (tapi/bad-argument! \"" f "\" \"" sym "\" " check " \"" label "\" "
                    sym (when extra (str " " extra)) "))"))
        bad  (fn [test & call-args]
               [(str "(when-not " test) (apply call call-args)])]
    (when-not (:hidden a)
      (case (:marshal a)
        :none   (let [t (:ffi a)]
                  (cond
                    (int-ranges t)
                    (let [[lo hi] (int-ranges t)]
                      (bad (str "(and (integer? " sym ") (<= " lo " " sym " " hi "))")
                           :integer label (str lo " " hi)))
                    (#{:float :double} t) (bad (str "(number? " sym ")") :number label)
                    (= :char t)           (bad (str "(char? " sym ")") :char label)))
        :array
        (cond
          (byte-array-d? a)
          (if (:nullable? a)
            (bad (str "(or (nil? " sym ") (tapi/bytes-like? " sym "))") :bytes-or-nil label)
            (bad (str "(tapi/bytes-like? " sym ")") :bytes label))
          (value-array-d? a)
          (let [{:keys [marshal ffi]} (:elem a)
                [lo hi] (int-ranges ffi)
                [test what] (cond
                              (not= :none marshal) ["(coll? %)" (if (= :boolean marshal) "booleans" "keywords")]
                              lo    [(str "(tapi/integers? % " lo " " hi ")") (str "integers from " lo " to " hi)]
                              :else ["(tapi/numbers? %)" "numbers"])
                test (str/replace test "%" sym)]
            (if (:nullable? a)
              (bad (str "(or (nil? " sym ") " test ")") :elements-or-nil what)
              (bad test :elements what)))
          :else (if (:nullable? a)
                  (bad (str "(or (nil? " sym ") (tapi/strings? " sym "))") :strings-or-nil label)
                  (bad (str "(tapi/strings? " sym ")") :strings label)))
        :string (when-not (property-name-params (:name a))   ; tapi/->name checks those
                  (if (:nullable? a)
                    (bad (str "(or (nil? " sym ") (string? " sym "))") :string-or-nil label)
                    (bad (str "(string? " sym ")") :string label)))
;; named as GLib names it at runtime (GtkButton), as the value we
        ;; got is described: "must be a GtkButton, got a GtkWindow handle"
        :object
        (if (checked-object? a)
          (if (:nullable? a)
            [(str "(when (and (some? " sym ") (nil? " sym "-ptr))") (call :type (gtype-label a))]
            [(str "(when (nil? " sym "-ptr)") (call :type (gtype-label a))])
          (when-not (:nullable? a)
            [(str "(when (nil? " sym ")") (call :not-nil (gtype-label a))]))
        (:record :fundamental :variant)
        (when-not (:nullable? a)
          [(str "(when (nil? " sym ")") (call :not-nil (gtype-label a))])
        :callback (if (:nullable? a)
                    (bad (str "(or (nil? " sym ") (fn? " sym "))") :function-or-nil label)
                    (bad (str "(fn? " sym ")") :function label))
        ;; nil is GLib's empty list; object lists are checked as they are built
        :container (when (= :string (get-in a [:elem :marshal]))
                     (bad (str "(or (nil? " sym ") (tapi/strings? " sym "))") :strings-or-nil label))
        nil))))

(defn- arg-expr
  "Expression for passing parameter `sym` to the C function."
  [a sym]
  (case (:marshal a)
    ;; Jolt's :double and :float take only floating-point numbers
    :none    (if (#{:float :double} (:ffi a)) (str "(double " sym ")") sym)
    :boolean (str "(tapi/->gboolean " sym ")")
    :object  (cond
               ;; checked already: pass the pointer the check answered
               (checked-object? a)
               (let [p (str sym "-ptr")]
                 (cond
                   (= :full (:transfer a)) (if (:nullable? a)
                                             (str "(tapi/->ptr (some-> " p " own/ref!))")
                                             (str "(own/ref! " p ")"))
                   (:nullable? a)          (str "(tapi/->ptr " p ")")
                   :else                   p))
               ;; C consumes a reference: give it one of its own
               (= :full (:transfer a))
               (if (:nullable? a)
                 (str "(tapi/->ptr (some-> " sym " own/ref!))")
                 (str "(own/ref! " sym ")"))
               (:nullable? a) (str "(tapi/->ptr (obj/ptr " sym "))")
               :else          (str "(obj/ptr " sym ")"))
    :fundamental (if (:nullable? a) (str "(tapi/->ptr " sym ")") sym)
    :record  (cond
               ;; C consumes the value: give it a copy of its own
               (and (= :full (:transfer a)) (:get-type a))
               (str "(boxed/dup " (or (:rec a) (gtype-call a)) " " sym ")")
               (:nullable? a) (str "(tapi/->ptr (boxed/ptr " sym "))")
               :else          (str "(boxed/ptr " sym ")"))
    ;; C consumes a reference (a borrowed one goes through variant-arg?)
    :variant (str "(variant/dup " sym ")")
    :enum    (str "(tapi/->enum " (table-sym (:type a)) " " sym ")")
    :flags   (str "(tapi/->flags " (table-sym (:type a)) " " sym ")")
    :string  (string-sym a sym)
    sym))

(declare convert-expr)

(defn- elem-fn
  "The function converting one element of value array `d`, to C or from it."
  [d to-c?]
  (let [{:keys [marshal ffi] :as e} (:elem d)]
    (case marshal
      :boolean (if to-c? "tapi/->gboolean" "tapi/gboolean->bool")
      :enum    (str "(partial " (if to-c? "tapi/->enum " "tapi/enum-> ") (table-sym (:type e)) ")")
      :flags   (str "(partial " (if to-c? "tapi/->flags " "tapi/flags-> ") (table-sym (:type e)) ")")
      (if (and to-c? (#{:float :double} ffi)) "double" "identity"))))

(defn- array-expr
  "Expression reading array `d` at pointer `expr`; `n` the expression of its
  length, nil for one that ends in a zero."
  [d expr n]
  (cond
    (byte-array-d? d)  (str "(tapi/take-bytes " expr " " (or n "nil") " " (:transfer d) ")")
    (value-array-d? d) (str "(tapi/take-array " (get-in d [:elem :ffi]) " " (elem-fn d false) " " expr
                            " " (or n "nil") " " (:transfer d) ")")
    n                  (str "(tapi/take-string-array " expr " " n " " (:transfer d) ")")
    :else              (case (:transfer d)
                         :full      (str "(tapi/take-strv " expr ")")
                         :container (str "(tapi/take-strv-container " expr ")")
                         (str "(tapi/read-strv " expr ")"))))

(defn- list-elem-expr
  "Expression converting element pointer `e` of a returned GList or GSList
  `d`: with transfer=full the element is ours, otherwise borrowed."
  [d e]
  (let [elem (:elem d)
        t    (if (= :full (:transfer d)) :full :none)]
    (case (:marshal elem)
      :string (if (= :full t) (str "(tapi/take-string " e ")") (str "(tapi/peek-string " e ")"))
      (convert-expr (assoc elem :transfer t :nullable? false) e))))

(defn- convert-expr
  "Expression converting a raw C value `expr` described by `d`."
  [d expr]
  (case (:marshal d)
    :container    (str "(tapi/take-list " expr " " (list-kind d)
                       " " (:transfer d) " (fn [e] " (list-elem-expr d "e") "))")
    :boolean      (str "(tapi/gboolean->bool " expr ")")
    :string-owned (str "(tapi/take-string " expr ")")
    :object       (cond
                    (= :full (:transfer d)) (str "(own/adopt " expr ")")
                    (:constructor? d)       (str "(own/sink " expr ")")
                    :else                   (str "(own/acquire " expr ")"))
    :fundamental  (if (:nullable? d) (str "(tapi/ptr->obj " expr ")") expr)
    :record       (cond
                    ;; already a handle: see boxed/returning
                    (:by-value? d)          expr
                    (not (:get-type d))     (if (:nullable? d) (str "(tapi/ptr->obj " expr ")") expr)
                    (= :full (:transfer d)) (str "(boxed/adopt " (or (:rec d) (gtype-call d)) " " expr ")")
                    :else                   (str "(boxed/copy " (or (:rec d) (gtype-call d)) " " expr ")"))
    :variant      (if (= :full (:transfer d))
                    (str "(variant/take " expr ")")
                    (str "(variant/borrow " expr ")"))
    :enum         (str "(tapi/enum-> " (table-sym (:type d)) " " expr ")")
    :flags        (str "(tapi/flags-> " (table-sym (:type d)) " " expr ")")
    :array        (array-expr d expr nil)
    expr))

;; ---------------------------------------------------------------------------
;; One callable

(defn- tapi-name
  "Tapi's name for `k` (a GIR path, \"Gtk.Widget.set_visible\", or a C
  name) from the registry's name index (see name-index); a GIR path without
  its library (\"Calendar:date\") is looked up in library `current` too."
  [reg current k]
  (let [index (::names reg)]
    (or (get index k) (get index (str current "." k)))))

(def ^:private doc-sites
  "Where each library's documentation is online: GIR's links between pages
  are relative to it."
  {"GLib"    "https://docs.gtk.org/glib/"
   "GObject" "https://docs.gtk.org/gobject/"
   "Gio"     "https://docs.gtk.org/gio/"
   "Gtk"     "https://docs.gtk.org/gtk4/"
   "Gdk"     "https://docs.gtk.org/gdk4/"
   "Gsk"     "https://docs.gtk.org/gsk4/"
   "Pango"   "https://docs.gtk.org/Pango/"
   "Adw"     "https://gnome.pages.gitlab.gnome.org/libadwaita/doc/1-latest/"
   "Soup"    "https://libsoup.gnome.org/libsoup-3.0/"
   "WebKit"  "https://webkitgtk.org/reference/webkitgtk/stable/"
   "JavaScriptCore" "https://webkitgtk.org/reference/jsc-glib/stable/"})

(defn- doc-url
  "Link `url` of library `current`'s documentation, made absolute; nil when
  relative to a library whose site is not known."
  [current url]
  (if (re-find #"^[a-z]+://" url)
    url
    (when-let [base (doc-sites current)]
      (loop [base base, url url]
        (if (str/starts-with? url "../")
          (recur (str/replace base #"[^/]+/$" "") (subs url 3))
          (str base url))))))

(defn- plain-doc
  "GIR documentation text as plain text, with Tapi's names where it has
  them: gi-docgen links (`[method@Gtk.Widget.set_visible]` ->
  gtk.widget/set-visible!), C functions (`g_idle_add()`, or bare), gtk-doc's
  `#GtkWidget` and bare C types (GtkColumnView); else GIR's or C's name. `[text](url)` becomes `text (url)`,
  with url made absolute (see doc-sites), and white space is collapsed."
  [reg current s]
  (let [named #(or (tapi-name reg current %1) %2)]
    (-> s
        (str/replace #"\[property@([^\]:]+):([^\]]+)\]"
                     (fn [[_ t p]] (str "the :" p " property of " (named t t))))
        (str/replace #"\[[a-z]+@([^\]]+)\]" (fn [[_ path]] (named path path)))
        (str/replace #"\[([^\]]+)\]\(([^)]*)\)"
                     (fn [[_ text url]] (if-let [u (doc-url current url)] (str text " (" u ")") text)))
        (str/replace #"\b([a-z][a-z0-9]*_[a-z0-9_]+)\(\)" (fn [[all c]] (named c all)))
        (str/replace #"(^|[\s(])#([A-Z][A-Za-z0-9]*)" (fn [[_ pre t]] (str pre (named t t))))
        ;; bare C names (GtkColumnView, gtk_widget_show): only exact ones
        (str/replace #"(^|[\s(`])([A-Z][a-z]+[A-Z][A-Za-z0-9]*|[a-z][a-z0-9]*_[a-z0-9_]+)\b"
                     (fn [[all pre c]] (if-let [n (get (::names reg) c)] (str pre n) all)))
        (str/replace #"(^|[\s(])%([A-Za-z_])" "$1$2")
        (str/replace #"\s+" " ")
        str/trim)))

(defn- deprecation-note
  "\"since Gtk 4.10. Use Gtk.Widget.set_visible instead.\", for a docstring
  and the warning: when `x` (a callable, signal or type) is deprecated, the
  library release that deprecated it and what GIR says to use instead."
  [reg current x]
  (let [doc (some->> (:deprecated-doc x) (plain-doc reg current))]
    (str (if-let [v (:deprecated-version x)] (str "since " current " " v) (str "in " current))
         (when doc (str ". " doc))
         (when-not (and doc (re-find #"[.!?]$" doc)) "."))))

(defn- wrap-text
  "Text `s` in lines of at most ~72 characters, those after the first
  indented two spaces (a docstring paragraph)."
  [s]
  (->> (reduce (fn [lines w]
                 (let [cur (peek lines)]
                   (if (and cur (< (+ (count cur) (count w) 1) 72))
                     (conj (pop lines) (str cur " " w))
                     (conj lines w))))
               [] (str/split s #" "))
       (str/join "\n  ")))

(defn- deprecated-meta
  "The attribute map of a deprecated function's defn, which clj-kondo and
  clojure-lsp read: {:deprecated \"4.10\"}."
  [x]
  (str "  {:deprecated " (if-let [v (:deprecated-version x)] (pr-str v) "true") "}"))

(defn- deprecated-call
  "The call that warns, once per process, when deprecated function `fq`
  (C's `c-name`, or nil) is first called."
  [reg current fq c-name x]
  (str "(tapi/deprecated! \"" (escape-doc (str fq (when c-name (str " (" c-name ")"))
                                              " is deprecated " (deprecation-note reg current x)))
       "\")"))

(defn- inherit-deprecation
  "Callable or signal `c` of type `t` (\"Gtk.TreeView\"), deprecated when
  the type is, with the type's note."
  [qn t c]
  (if (and (:deprecated? t) (not (:deprecated? c)))
    (cond-> (assoc c :deprecated? true
                     :deprecated-doc (str "[class@" qn "] is deprecated."
                                          (when-let [d (:deprecated-doc t)] (str " " d))))
      (:deprecated-version t) (assoc :deprecated-version (:deprecated-version t)))
    c))

(defn- doc-string [reg current callable sig]
  (let [params (map (fn [p] (str (:name p) ": " (type-label (:type p)))) (:params callable))
        ret    (type-label (get-in callable [:return :type]))]
    (escape-doc
     (str (:c-name callable) "\n\n  ("
          (str/join ", " (concat (when (:instance callable) ["self"]) params))
          ") -> " ret
          (when (:deprecated? callable)
            (str "\n\n  " (wrap-text (str "Deprecated " (deprecation-note reg current callable)))))))))

(defn- param-spec?
  "Whether signal argument `a` is a GParamSpec, which a handler gets as the
  property's name (a keyword) instead of a raw pointer."
  [a]
  (= "GObject.ParamSpec" (:type a)))

(defn- descr-src
  "Source of the descriptor map of one argument or result C passes to a
  handler (a signal's or a callback's): what tapi.signal's converters need."
  [a]
  (str "{:ffi " (:ffi a) " :marshal " (cond (param-spec? a) :param-name
                                            (= :array-length (:hidden a)) :hidden
                                            :else (:marshal a))
       ;; only a signal's arguments have arrays (signal-array?)
       (when (= :array (:marshal a))
         (str " :elem {:ffi :pointer :marshal " (get-in a [:elem :marshal]) "}"
              (when (:length-param a) (str " :length " (:length-param a)))))
       (when (#{:enum :flags} (:marshal a))
         (str " :table " (table-sym (:type a))))
       (when (and (= :record (:marshal a)) (:get-type a))
         (str " :gtype " (gtype-call a)))
       (when (and (#{:object :string-owned :variant} (:marshal a)) (= :full (:transfer a)))
         " :transfer :full")
       "}"))

(defn- callback-sym
  "The var holding callback type `qn`'s descriptor in a generated file:
  \"Gio.AsyncReadyCallback\" -> cb-gio-async-ready-callback."
  [qn]
  (let [[q t] (str/split qn #"\." 2)]
    (str "cb-" (names/camel->kebab q) "-" (names/camel->kebab t))))

(defn- ref-cfn
  "The private var of a ref function `c-name` in a generated file."
  [c-name]
  (str "c-ref-" (str/replace (names/snake->kebab c-name) #"-ref$" "")))

(defn- cb-ret-src
  "Source of the descriptor of a callback's result `r`: descr-src's, and
  the results only a callback hands back (callback-only-ret-marshals)."
  [reg r]
  (case (:marshal r)
    ;; a string C neither frees nor copies: a pointer to an interned copy
    :string      "{:ffi :pointer :marshal :string}"
    :fundamental (if (= :full (:transfer r))
                   (str "{:ffi :pointer :marshal :fundamental :transfer :full :ref "
                        (ref-cfn (ref-func reg (:type r))) "}")
                   (descr-src r))
    (descr-src r)))

(defn- cb-descr-src
  "Source of the descriptor of one argument `a` of a callback
  (tapi.callback): descr-src's, and arrays' elements and out arguments,
  which descr-src does not describe."
  [a]
  (case (:marshal a)
    :array (let [e (:elem a)]
             (str "{:ffi :pointer :marshal :array :elem "
                  (cond
                    (gvalue? e)    "{:ffi :pointer :marshal :value}"
                    (:by-value? e) (str "{:ffi :pointer :marshal :record :rec " (rec-sym (:type e)) "}")
                    :else          (str "{:ffi :pointer :marshal " (:marshal e) "}"))
                  (when (:length-param a) (str " :length " (:length-param a)))
                  "}"))
    :out   (str "{:ffi :pointer :marshal :out :inner "
                (if (gvalue? (:inner a)) "{:ffi :pointer :marshal :value}" (descr-src (:inner a)))
                "}")
    (descr-src a)))

(defn- callback-recs
  "The struct types (qualified names) whose description callback signature
  `csig` needs: those of arrays of structs it is lent."
  [reg csig]
  (set (for [a (:args csig)
             :let [e (:elem a)]
             :when (and (= :array (:marshal a)) (:by-value? e) (not (gvalue? e))
                        (struct-layout reg e))]
         (:type e))))

(defn- callback-def
  "Source of the def of callback signature `csig`'s descriptor, after that
  of the ref function its result needs, if any."
  [reg csig]
  (let [r (:ret csig)]
    (str (when (and (= :fundamental (:marshal r)) (= :full (:transfer r)))
           (let [f (ref-func reg (:type r))]
             (str "(ffi/defcfn ^:private " (ref-cfn f) " \"" f "\" [:pointer] :pointer)\n\n")))
         "(def ^:private " (callback-sym (:type csig)) "\n"
         "  (callback/cb {:type \"" (:type csig) "\"\n"
         "                :args [" (str/join "\n                       " (map cb-descr-src (:args csig))) "]\n"
         "                :ret " (cb-ret-src reg r) "}))")))

(defn- by-value-reason
  "Why a struct `sig` passes by value can't be: it needs a layout, for the
  FFI and for the memory C returns it into. nil when every one has one."
  [reg sig]
  (when-let [d (first (filter #(and (:by-value? %) (not (struct-layout reg %)))
                              (cons (:ret sig) (:args sig))))]
    (str "struct by value: " (:type d) " (" (:unsupported (layout/describe reg (:type d))) ")")))

(defn- status-of [reg callable sig]
  (let [c-name (:c-name callable)]
    (cond
      (boxed-release? callable sig)
      {:status :withheld :reason "the tapi.boxed handle frees its value when collected"}
      (withheld-reason c-name) {:status :withheld :reason (withheld-reason c-name)}
      (:unsupported sig) {:status :unsupported :reason (:unsupported sig)}
      (by-value-reason reg sig) {:status :unsupported :reason (by-value-reason reg sig)}
      :else (if-let [r (unsupported-reason reg c-name sig)]
              {:status :understood :reason r}
              {:status :implemented}))))

(defn callable-status
  "What the generator does with parsed `callable` of GIR namespace
  `current-ns`: {:status :implemented}, or {:status s :reason r} where s is

      :withheld     marshals fine, deliberately not bound (r says why)
      :understood   its C signature is expressible, but marshalling one of
                    its arguments or its result is not written yet
      :unsupported  a type in it can't be expressed yet (unknown type,
                    struct by value, ...)

  The reason is the one a generated file lists under \"Skipped\"."
  [reg current-ns callable]
  (status-of reg callable (types/signature reg current-ns callable)))

(defn- signal-array?
  "An array argument of a signal that a handler can get as a vector: of
  objects or strings, with its length or a NULL at the end."
  [a]
  (and (= :array (:marshal a)) (not (:garray a)) (= :none (:transfer a))
       (#{:object :string} (get-in a [:elem :marshal]))
       (or (:length-param a) (:zero-terminated? a))))

(defn- signal-status-of [sig]
  (if-let [r (:unsupported sig)]
    {:status :unsupported :reason r}
    (if-let [a (first (filter #(not (or (supported-signal-marshals (:marshal %))
                                        (and (not (identical? % (:ret sig))) (signal-array? %))))
                              (cons (:ret sig) (:args sig))))]
      {:status :understood :reason (str "signal marshalling not implemented: " (name (:marshal a)))}
      (if (some :by-value? (cons (:ret sig) (:args sig)))
        {:status :understood :reason "signal marshalling not implemented: struct by value"}
        {:status :implemented}))))

(defn signal-status
  "What the generator does with parsed `signal`: as `callable-status`, never
  :withheld."
  [reg current-ns signal]
  (signal-status-of (types/signature reg current-ns signal)))

;; Optional parameters: tapi.optional's table, and nothing else. A listed
;; parameter leaves the positional arguments and is given by name in a
;; trailing options map, with the table's default:
;;
;;   (main/timeout-add 500 f)
;;   (main/timeout-add 500 f {:priority 100})

(defn- emit-callable
  "Returns {:cfn string :defn string :name string} or {:skipped reason}.
  `clj-ns` is the generated namespace, for error messages."
  [reg current-ns clj-ns callable clj-name]
  (let [callable (types/fix-callback-types callable)   ; for its labels
        sig    (types/signature reg current-ns callable)
        reason (:reason (status-of reg callable sig))]
    (if reason
      {:skipped reason :name clj-name :c-name (:c-name callable)}
      (let [sig       (annotate reg sig)
            args      (:args sig)
            ;; classify C arguments in order
            instance  (first (filter :instance? args))
            ;; hidden arguments (an array's length) are not Clojure parameters
            ins       (remove #(or (:instance? %) (:hidden %) (= :out (:marshal %))
                                   (= :gerror (:marshal %))) args)
            outs      (filter #(= :out (:marshal %)) args)
            err?      (some #(= :gerror (:marshal %)) args)
            ret       (:ret sig)
            void?     (= :void (:ffi ret))
            ;; Clojure-side parameter symbols
            sym-of    (into {} (map (fn [a] [a (local-name (:name a))]) ins))
            ;; callback parameters, each with a user_data of its own (see
            ;; callback-reason); a hidden user_data or destroy notify names
            ;; its callback by index in the parameters (:for)
            cb-args   (vec (callback-args sig))
            cb-at     (into {} (keep-indexed (fn [i a] (when (= :callback (:marshal a)) [i a]))
                                             (remove :instance? args)))
            ;; any parameter by its index, for an array's length
            cb-at*    (vec (remove :instance? args))
            kept-until (when-let [c (async-callback sig)] (sym-of c))
            cb-sigs   (mapv #(types/callback-signature reg (:type %)) cb-args)
            cb-scope  (fn [a]
                        (or (:scope a)
                            (if (some #(and (= :destroy-notify (:hidden %)) (= a (cb-at (:for %)))) args)
                              :notified :call)))
            params    (vec (concat (when instance ["self"]) (map sym-of ins)))
            out-sym   (fn [a] (str (local-name (:name a)) "-out"))
            ;; inline argument checks
            fq        (str clj-ns "/" clj-name)
            labels    (into {} (map (juxt :name (comp type-label :type)) (:params callable)))
            checks    (concat
                       (when instance
                         [(check-expr fq (assoc instance :nullable? false) "self" (:type instance))])
                       (map #(check-expr fq % (sym-of %) (labels (:name %))) ins))
            checks    (apply concat checks)
            ;; the C call
            c-args    (map (fn [a]
                             (cond
                               (:instance? a) (cond
                                                ;; C consumes the instance: a
                                                ;; reference or copy of its own
                                                (and (= :full (:transfer a)) (= :object (:marshal a)))
                                                (str "(own/ref! " (if (checked-object? a) "self-ptr" "self") ")")
                                                (and (= :full (:transfer a)) (= :record (:marshal a)) (:get-type a))
                                                (str "(boxed/dup " (or (:rec a) (gtype-call a)) " self)")
                                                (struct-arg? a)          "self-p"
                                                (= :record (:marshal a)) "(boxed/ptr self)"
                                                (checked-object? a)      "self-ptr"
                                                :else                    "(obj/ptr self)")
                               (= :gerror (:marshal a)) "err"
                               (= :user-data (:hidden a)) (str (sym-of (cb-at (:for a))) "-id")
                               (= :destroy-notify (:hidden a))
                               (str "(callback/destroy " (sym-of (cb-at (:for a))) ")")
                               (= :callback (:marshal a))
                               (str "(callback/pointer " (callback-sym (:type a)) " " (sym-of a) ")")
                               (caller-allocated? a) (str "(boxed/ptr " (out-sym a) ")")
                               (list-arg? a) (str (sym-of a) "-p")
                               (= :out (:marshal a)) (out-sym a)
                               ;; a map of fields was written for the call
                               (struct-arg? a)
                               (if (and (:nullable? a) (not (:by-value? a)))
                                 (str "(tapi/->ptr " (sym-of a) "-p)")
                                 (str (sym-of a) "-p"))
                               ;; an array's length is the count of the array argument
                               (= :array-length (:hidden a))
                               (let [of (cb-at* (:for a))]
                                 (if (strv-arg? of)
                                   (str "(count " (sym-of of) ")")
                                   (str (sym-of of) "-n")))
                               (or (byte-array-d? a) (value-array-d? a))
                               (str (sym-of a) "-p")
                               (or (nullable-string-arg? a) (strv-arg? a) (variant-arg? a))
                               (str (sym-of a) "-p")
                               :else (arg-expr a (sym-of a))))
                           args)
            cfn       (cfn-name (:c-name callable))
            call      (if (:by-value? ret)
                        ;; Jolt writes a struct returned by value to the
                        ;; pointer given first: a new handle's memory
                        (str "(boxed/returning " (:rec ret) " (fn [ret-p] (" cfn " ret-p"
                             (apply str (map #(str " " %) c-args)) ")))")
                        (str "(" cfn (apply str (map #(str " " %) c-args)) ")"))
            ;; wrap nullable string, string array and GVariant args, innermost last:
            ;; (tapi/call-with-cstring s (fn [s-p] ...)), (tapi/call-with-strv xs (fn [xs-p] ...)),
            ;; (variant/call-with v (fn [v-p] ...))
            sym-of*   (fn [a] (if (:instance? a) "self" (sym-of a)))
            wrap      (fn [expr]
                        (reduce (fn [e a]
                                  (cond
                                    (strv-arg? a)
                                    (str "(tapi/call-with-strv " (sym-of a)
                                         " (fn [" (sym-of a) "-p] " e "))")
                                    (variant-arg? a)
                                    (str "(variant/call-with " (sym-of a)
                                         " (fn [" (sym-of a) "-p] " e "))")
                                    (byte-array-d? a)
                                    (str "(tapi/call-with-bytes " (sym-of a)
                                         " (fn [" (sym-of a) "-p " (sym-of a) "-n] " e "))")
                                    (value-array-d? a)
                                    (str "(tapi/call-with-array " (get-in a [:elem :ffi]) " " (elem-fn a true)
                                         " " (sym-of a) " (fn [" (sym-of a) "-p " (sym-of a) "-n] " e "))")
                                    (list-arg? a)
                                    (let [el (:elem a) x (sym-of a)]
                                      (if (= :string (:marshal el))
                                        (str "(tapi/call-with-string-list " (list-kind a) " " x
                                             " (fn [" x "-p] " e "))")
                                        (str "(tapi/call-with-object-list \"" fq "\" \"" x "\" \""
                                             (:type-name el) "\" " (list-kind a) " " x
                                             " (fn [x] (obj/checked-ptr x " (check-sym el) "))"
                                             " (fn [" x "-p] " e "))")))
                                    (struct-arg? a)
                                    (str "(boxed/call-with " (:rec a) " " (sym-of* a)
                                         " (fn [" (sym-of* a) "-p] " e "))")
                                    :else
                                    (str "(tapi/call-with-cstring " (string-sym a (sym-of a))
                                         " (fn [" (sym-of a) "-p] " e "))")))
                                expr
                                (reverse (concat (when (and instance (struct-arg? instance)) [instance])
                                                 (filter #(or (nullable-string-arg? %) (strv-arg? %)
                                                              (variant-arg? %) (struct-arg? %)
                                                              (list-arg? %) (value-array-d? %)
                                                              (and (byte-array-d? %) (not kept-until)))
                                                         ins)))))
            call*     (wrap call)
            ;; register the callback around the call; a :notified one given
            ;; to a GObject method is owned by that object's handle
            owner     (fn [a] (if (and instance (= :object (:marshal instance)) (= :notified (cb-scope a)))
                                    "self" "nil"))
            ;; one registration per callback, the first outermost
            call*     (reduce (fn [e a]
                                (str "(callback/with-callback " (callback-sym (:type a)) " " (cb-scope a)
                                     " " (sym-of a) " " (owner a) " (fn [" (sym-of a) "-id] " e "))"))
                              call*
                              (rseq cb-args))
            ;; bytes C reads until its callback: around the registration, as
            ;; what is registered also frees them
            call*     (reduce (fn [e a]
                                (str "(tapi/call-keeping-bytes " (sym-of a) " " kept-until
                                     " (fn [" (sym-of a) "-p " (sym-of a) "-n " kept-until "] " e "))"))
                              call*
                              (when kept-until (filter byte-array-d? ins)))
            ;; results
            ;; C writes a char* into the slot: read the pointer, then the
            ;; string, freeing it when it is ours. The slot starts zeroed,
            ;; so a string C did not write (an error, a false result) is nil.
            read-len  (fn [l] (str "(ffi/read " (out-sym l) " " (:ffi (:inner l)) ")"))
            read-out  (fn [a]
                        (cond
                          ;; C filled the handle's own memory in
                          (caller-allocated? a) (out-sym a)
                          (= :array (get-in a [:inner :marshal]))
                          (array-expr (assoc (:inner a) :transfer (:transfer a))
                                      (str "(ffi/read " (out-sym a) " :pointer)")
                                      (when-let [l (out-length sig a)] (read-len l)))
                          (= :string (get-in a [:inner :marshal]))
                          (str (if (= :full (:transfer a)) "(tapi/take-string " "(tapi/peek-string ")
                               "(ffi/read " (out-sym a) " :pointer))")
                          :else
                          (convert-expr (assoc (:inner a)
                                               :nullable? (:nullable? a)
                                               :transfer (:transfer a))
                                        (str "(ffi/read " (out-sym a) " " (:ffi (:inner a)) ")"))))
            ret-len   (return-length sig)
            ;; the length of a returned array is the count of the vector
            out-vals  (map read-out (remove #(= :array-length (:hidden %)) outs))
            ret-val   (when-not void?
                        (cond->> (if ret-len
                                   (array-expr ret "%RET%" (read-len ret-len))
                                   (convert-expr (cond-> ret
                                                   (= :constructor (:kind callable))
                                                   (assoc :constructor? true))
                                                 "%RET%"))
                          (and (= :string (:marshal ret))
                               (property-name-returns (:name callable)))
                          (format "(keyword %s)")))
            vals      (concat (when ret-val [ret-val]) out-vals)
            command?  (and void? (empty? outs))
            result    (cond
                        command?          (if instance "self" "nil")
                        (= 1 (count vals)) (first vals)
                        :else              (str "[" (str/join " " vals) "]"))
            ;; object and record arguments go to C as raw pointers: keep
            ;; their handles reachable until the call returns (see
            ;; obj/keep-alive). Not self in a command, which is used after
            ;; the call already (it is the result), nor in a property
            ;; getter (glib:get-property), which only reads.
            handle?   #(#{:object :record} (:marshal %))
            kept      (concat (when (and instance (handle? instance) (not command?)
                                         (not (:getter-of callable)))
                                ["self"])
                              (for [a ins :when (handle? a)] (sym-of a)))
            call*     (if (seq kept)
                        (str "(obj/keep-alive " call* " " (str/join " " kept) ")")
                        call*)
            ;; [local init freed?]: a caller-allocated struct is the
            ;; result, a handle; the other slots are freed after the call
            slots     (concat (map (fn [a]
                                     (if (caller-allocated? a)
                                       [(out-sym a) (str "(boxed/alloc " (get-in a [:inner :rec]) ")") false]
                                       [(out-sym a) (str "(ffi/alloc "
                                                         (if (= :string (get-in a [:inner :marshal]))
                                                           :pointer
                                                           (:ffi (:inner a)))
                                                         ")")
                                        true]))
                                   outs)
                              (when err? [["err" "(ffi/alloc :pointer)" true]]))
            freed     (filter #(nth % 2) slots)
            body
            (cond
              ;; common case: just call, convert (or return self)
              (and (empty? slots) command?)
              [call* result]

              ;; no slots: inline the call where the raw value is used
              (empty? slots)
              [(str/replace result "%RET%" call*)]

              :else
              (let [slot-lines (map (fn [[s e]] (str s " " e)) slots)
                    free-lines (map (fn [[s _]] (str "(ffi/free " s ")")) freed)
                    bind-lines (concat [(str "(let [" (first slot-lines))]
                                       (map #(str "      " %) (rest slot-lines)))
                    bind-lines (concat (butlast bind-lines)
                                       [(str (last bind-lines) "]")])
                    free-lines (concat [(str "      " (first free-lines))]
                                       (map #(str "      " %) (rest free-lines)))
                    free-lines (concat (butlast free-lines)
                                       [(str (last free-lines) ")))")])]
                (if (empty? freed)
                  ;; only handles: nothing to free
                  (concat
                   bind-lines
                   (if void?
                     [(str "  " call*)
                      (str "  " result ")")]
                     [(str "  (let [ret " call* "]")
                      (str "    " (str/replace result "%RET%" "ret") "))")]))
                  (concat
                   bind-lines
                   ["  (try"
                    (str "    (let [" (if void? "_" "ret") " " call* "]")]
                   (when err? ["      (tapi/check-error! err)"])
                   [(str "      " (str/replace result "%RET%" "ret") ")")
                    "    (finally"]
                   free-lines))))
            ;; checked object arguments, bound to their pointers first
            checked   (concat (when (and instance (checked-object? instance)) [["self" instance]])
                              (for [a ins :when (checked-object? a)] [(sym-of a) a]))
            bindings  (for [[sym a] checked]
                        (str sym "-ptr (obj/checked-ptr " sym " " (check-sym a) ")"))
            inner     (concat checks body)
            inner     (if (seq bindings)
                        (concat [(str "(let [" (str/join (str "\n        ") bindings) "]")]
                                (indent 2 (concat (butlast inner) [(str (last inner) ")")])))
                        inner)
            inner     (if (:deprecated? callable)
                        (cons (deprecated-call reg current-ns fq (get callable :deprecated-c-name (:c-name callable))
                                              callable)
                              inner)
                        inner)
            meta      (when (:deprecated? callable) [(deprecated-meta callable)])
            ;; optional parameters (tapi.optional): by name, in a trailing
            ;; options map, in parameter order
            order     (into {} (map-indexed (fn [i p] [p i]) params))
            opts      (sort-by #(order (:sym %))
                               (for [[p v what] (get optional/params (:c-name callable))]
                                 {:sym (local-name p) :key (str ":" (local-name p)) :val v :what what}))
            osyms     (set (map :sym opts))
            _         (doseq [o opts :when (not (some #{(:sym o)} params))]
                        (throw (ex-info (str "tapi.optional: no parameter " (:sym o) " in " (:c-name callable)) {})))
            _         (when (and (seq opts) (some #{"opts"} params))
                        (throw (ex-info (str "tapi.optional: " (:c-name callable) " has a parameter named opts") {})))
            req       (remove osyms params)
            okeys     (str/join " " (map :key opts))
            doc       (cond-> (doc-string reg current-ns callable sig)
                        (seq opts)
                        (str "\n\n  opts, a map, optional:\n"
                             (str/join "\n" (map #(str "    " (:key %) "  default "
                                                     (if (:what %) (str (:what %) " (" (:val %) ")") (:val %)))
                                                  opts))))
            defn-src
            (if (seq opts)
              (join-lines
               (concat
                [(str "(defn " clj-name)
                 (str "  \"" doc "\"")]
                meta
                [(str "  ([" (str/join " " req) "]")
                 (str "   (" clj-name (apply str (map #(str " " %) req)) " nil))")
                 (str "  ([" (str/join " " (concat req ["opts"])) "]")
                 (str "   (when-not (or (nil? opts) (and (map? opts) (every? #{" okeys "} (keys opts))))")
                 (str "     (tapi/bad-argument! \"" fq "\" \"opts\" :options \"" okeys "\" opts))")
                 (str "   (let [" (str/join "\n         "
                                           (map #(str (:sym %) " (get opts " (:key %) " " (:val %) ")") opts))
                      "]")]
                ;; the body as it is laid out at indent 2, three columns deeper;
                ;; split first, as a line may hold several (let bindings)
                (indent 3 (str/split-lines
                           (join-lines (indent 2 (concat (butlast inner) [(str (last inner) ")))")])))))))
              (str/replace
               (join-lines
                (concat
                 [(str "(defn " clj-name)
                  (str "  \"" doc "\"")]
                 meta
                 [(str "  [" (str/join " " params) "]")]
                 (indent 2 inner)
                 [")"]))
               ;; closing paren goes on the last body line
               #"\n\)$" ")"))
            cfn-src   (str "(ffi/defcfn ^:private " cfn " \"" (:c-name callable) "\" "
                           (pr-str (mapv ffi-type-of args)) " " (:ffi ret)
                           (when (blocking? callable (map ffi-type-of args)) " :blocking")
                           ")")]
        {:name clj-name :cfn cfn-src :defn defn-src :c-name (:c-name callable)
         :recs (into (rec-types (cons ret args)) (mapcat #(callback-recs reg %) cb-sigs))
         :gtypes (-> (gtype-fns ret args)
                     (into (mapcat (fn [cs] (keep #(when (= :record (:marshal %)) (:get-type %)) (:args cs))) cb-sigs))
                     ;; the structs of an array a callback is lent
                     (into (mapcat (fn [cs] (keep #(get-in % [:elem :get-type])
                                                  (filter #(contains? (callback-recs reg cs) (get-in % [:elem :type]))
                                                          (:args cs))))
                                   cb-sigs))
                     (into (keep #(when (:rec %) (:get-type %)) (map record-d (cons ret args)))))
         :callbacks (when (seq cb-sigs)
                      (into {} (map (fn [cs] [(callback-sym (:type cs)) (callback-def reg cs)])) cb-sigs))
         :checks (into {} (concat (for [[_ a] checked] [(check-sym a) a])
                                  ;; the elements of an object list
                                  (for [a ins :when (and (list-arg? a) (checked-object? (:elem a)))]
                                    [(check-sym (:elem a)) (:elem a)])))}))))

;; ---------------------------------------------------------------------------
;; Signals

(defn- emit-signal [reg current-ns clj-ns signal]
  (let [sig    (types/signature reg current-ns signal)
        bad    (:reason (signal-status-of sig))
        nm     (str "connect-" (names/snake->kebab (:name signal)) "!")]
    (if bad
      {:skipped bad :name nm}
      (let [gtypes (set (keep #(when (= :record (:marshal %)) (:get-type %)) (:args sig)))
            descr  descr-src
            shape (str "(signal/sig {:args [" (str/join " " (map descr (:args sig))) "]\n"
                       "                                :ret " (descr (:ret sig)) "})")
            doc   (str "  \"Connects f to the `" (:name signal) "` signal. f is called with the\n"
                       "  instance" (when (seq (:args sig)) " followed by the signal's arguments")
                       (when (some param-spec? (:args sig))
                         " (a ParamSpec\n  arrives as its property's name, a keyword)")
                       ". Returns the handler id."
                       (when (:detailed? signal)
                         (str "\n\n  With `detail`, connects to `" (:name signal) "::detail` only."))
                       (when (:deprecated? signal)
                         (str "\n\n  " (escape-doc (wrap-text (str "Deprecated " (deprecation-note reg current-ns signal))))))
                       "\"")
            dep?  (:deprecated? signal)
            meta  (when dep? [(deprecated-meta signal)])
            warn  (when dep? (deprecated-call reg current-ns (str clj-ns "/" nm)
                                              (str "signal " (:name signal)) signal))]
        {:name nm
         :gtypes gtypes
         :defn
         (join-lines
          (if (:detailed? signal)
            (concat
             [(str "(defn " nm)
              doc]
             meta
             [(str "  ([self f] (" nm " self nil f))")
              "  ([self detail f]"]
             (when warn [(str "   " warn)])
             [(str "   (signal/connect! self (cond-> \"" (:name signal) "\" detail (str \"::\" (tapi/->name detail)))")
             (str "                    " (str/replace shape "\n" "\n "))
             "                    f)))"])
            (concat
             [(str "(defn " nm)
              doc]
             meta
             ["  [self f]"]
             (when warn [(str "  " warn)])
             [(str "  (signal/connect! self \"" (:name signal) "\"")
             (str "                   " shape)
             "                   f))"])))}))))

;; ---------------------------------------------------------------------------
;; Virtual functions (tapi.vfunc): override-x! and parent-x

(defn- skip-callable?
  "Deprecated callables are generated too, marked (see deprecated-call)."
  [c]
  (not (gir/usable? c)))

(defn final-class?
  "True for a class that cannot be derived from: GIR marks it final, or it
  has no public class structure (G_DECLARE_FINAL_TYPE, which GLib does not
  always flag)."
  [t]
  (and (= :class (:kind t))
       (not (:fundamental? t))
       (boolean (or (:final? t) (nil? (:type-struct t))))))

(def ^:private withheld-vfuncs
  "Virtual functions no class may override from Clojure, by GIR type."
  {"GObject.Object" "GObject's own; tapi.class sets what a class needs"})

(def ^:private class-offsets
  "{field key -> offset} of class structure `qn`, or nil without a layout.
  Evaluates the layout, as ffi/layout wants a literal."
  (memoize
   (fn [reg qn]
     (let [d (layout/describe reg qn)]
       (when-not (:unsupported d)
         (let [l (eval (list 'jolt.ffi/layout (:descriptor d)))]
           (into {} (for [[k _] (second (:descriptor d))] [k (ffi/field-offset l k)]))))))))

(defn- vfunc-reason
  "Why virtual function `v` can't be overridden yet, or nil."
  [reg qn offset v sig]
  (let [no    #(str "virtual function not implemented: " %)
        args  (remove :instance? (:args sig))
        outs  (filter #(= :out (:marshal %)) args)
        ins   (remove #(= :out (:marshal %)) args)
        ret   (:ret sig)
        plain #{:none :boolean :enum :flags}]
    (cond
      (withheld-vfuncs qn)      (withheld-vfuncs qn)
      (nil? offset)             (no "not in the class structure")
      (:unsupported sig)        (:unsupported sig)
      (:throws? v)              (no "it reports a GError")
      (some :hidden args)       (no "an argument described by another")
      (some :by-value? (cons ret args)) (no "struct by value")
      (some #(not ((disj callback-arg-marshals :user-data) (:marshal %))) ins)
      (no (str "argument " (name (:marshal (first (remove #((disj callback-arg-marshals :user-data) (:marshal %)) ins))))))
      (some #(= :full (:transfer %)) ins) (no "an argument passed with transfer")
      (some #(or (caller-allocated? %) (not (plain (get-in % [:inner :marshal])))) outs)
      (no "out parameter other than a number, boolean, enum or flags")
      (not (callback-ret-marshals (:marshal ret))) (no (str "result " (name (:marshal ret))))
      :else (:reason (status-of reg v sig)))))

(defn- vfunc-descr [a]
  (if (= :out (:marshal a))
    (str "{:ffi :pointer :marshal :out :inner " (descr-src (:inner a)) "}")
    (descr-src a)))

(defn- emit-vfunc
  "The two functions of virtual function `v` of class `t`, as emitted
  results, or one {:skipped reason}. An interface's has no parent-x: a
  class implementing it reaches its parent's version another way in C
  (g_type_interface_peek_parent), not done yet."
  [reg current-ns clj-ns t v]
  (let [qn      (str current-ns "." (:name t))
        vf      (str qn "." (:name v))
        iface?  (= :interface (:kind t))
        c-class (or (:c-type (get reg (str current-ns "." (:type-struct t))))
                    (str (:c-type t) "Class"))
        kebab   (names/snake->kebab (:name v))
        offset  (get (class-offsets reg (str current-ns "." (:type-struct t)))
                     (layout/field-key (:name v) 0))
        ;; the C name only labels errors and names the private var
        v       (assoc (types/fix-callback-types v)
                       :c-name (str "parent_" (names/camel->kebab (:c-type t)) "_" (:name v))
                       :deprecated-c-name (str c-class "." (:name v)))
        sig     (types/signature reg current-ns v)]
    (if-let [r (vfunc-reason reg qn offset v sig)]
      [{:skipped r :name (str "override-" kebab "!") :c-name (str c-class "." (:name v))}]
      (let [args    (remove :instance? (:args sig))
            ins     (remove #(= :out (:marshal %)) args)
            outs    (filter #(= :out (:marshal %)) args)
            ret     (:ret sig)
            results (concat (when-not (= :void (:ffi ret)) ["C's result"])
                            (map #(local-name (:name %)) outs))
            params  (str/join ", " (cons "self" (map (fn [p] (str (:name p) ": " (type-label (:type p))))
                                                     (filter #(= :in (:direction %)) (:params v)))))
            answer  (cond
                      (seq outs) (str "\n\n  f answers " (if (next results)
                                                         (str "[" (str/join " " results) "]")
                                                         (first results)) ".")
                      (= :void (:ffi ret)) ""
                      :else (str "\n\n  f answers a " (type-label (get-in v [:return :type])) "."))
            parent  (names/base-name (assoc v :kind :method :name (str "parent_" (:name v))))
            e       (emit-callable reg current-ns clj-ns (assoc v :kind :method) parent)
            cfn     (cfn-name (:c-name v))
            [_ types ret-ffi] (re-find #"\" (\[.*?\]) (:\S+?)(?: :blocking)?\)$" (:cfn e))
            gtypes  (cond-> (set (keep #(when (= :record (:marshal %)) (:get-type %)) args))
                      true (conj (:get-type t)))]
        (cond->
         [{:name   (str "override-" kebab "!")
          :gtypes gtypes
          :defn   (join-lines
                   (concat
                   [(str "(defn override-" kebab "!")
                    (str "  \"" c-class "." (:name v)
                         (if iface?
                           ", for :implements (see tapi.class)."
                           ", for :class-init (see tapi.vfunc)."))
                    ""
                    (str "  f: (" params ")" (escape-doc answer)
                         (when (:deprecated? v)
                           (str "\n\n  " (escape-doc (wrap-text (str "Deprecated " (deprecation-note reg current-ns v))))))
                         "\"")]
                   (when (:deprecated? v) [(deprecated-meta v)])
                   [(if iface? "  [iface f]" "  [klass f]")]
                   (when (:deprecated? v)
                     [(str "  " (deprecated-call reg current-ns (str clj-ns "/override-" kebab "!")
                                                 (str c-class "." (:name v)) v))])
                   [(str "  (vfunc/override! " (if iface? "iface" "klass") " (" (cfn-name (:get-type t)) ")")
                    (str "                   (vfunc/descr {:name \"" vf "\" :offset " offset)
                    (str "                                 :args [" (str/join " " (map vfunc-descr args)) "]")
                    (str "                                 :ret " (descr-src ret) "})")
                    "                   f))"]))}
         (-> e
             (assoc :cfn (str "(def ^:private " cfn " (vfunc/parent-fn \"" vf "\" " offset " " types " " ret-ffi "))"))
             (dissoc :c-name)
             (update :defn #(-> %
                                (str/replace (str "(" cfn " ") (str "(" cfn " cls "))
                                (str/replace-first "\n  [self" "\n  [cls self")
                                (str/replace-first (str "  \"" (:c-name v) "\n\n  (self")
                                                   (str "  \"" c-class "." (:name v) " of the parent of class cls, the one\n"
                                                        "  whose function calls this.\n\n  (cls, self")))))]
          iface? (subvec 0 1))))))

(defn- emit-vfuncs
  "Every virtual function class or interface `t` declares, unless it is a
  final class."
  [reg current-ns clj-ns t]
  (when (and (:get-type t)
             (or (= :interface (:kind t))
                 (and (= :class (:kind t)) (not (final-class? t))
                      (types/gobject-class? reg (str current-ns "." (:name t))))))
    (mapcat #(emit-vfunc reg current-ns clj-ns t (inherit-deprecation (str current-ns "." (:name t)) t %))
            ;; no C symbol of its own, which skip-callable? asks for
            (remove #(skip-callable? (assoc % :c-name (:name %)))
                    (:virtual-methods t)))))

;; ---------------------------------------------------------------------------
;; One type -> one namespace

(defn- related-nss
  "Clojure namespaces for GIR type names as they appear in <implements> or
  <prerequisite>: \"Accessible\" (current namespace) or \"Gio.ListModel\"."
  [current type-names]
  (for [n type-names]
    (let [[q t] (if (str/includes? n ".") (str/split n #"\." 2) [current n])]
      (names/type-ns q t))))

(defn- wrap-words
  "Joins `words` with \", \" into lines of at most ~72 characters, each
  indented two spaces (docstring body indentation)."
  [words]
  (->> (reduce (fn [lines w]
                 (let [cur (peek lines)]
                   (if (and cur (< (+ (count cur) (count w) 2) 72))
                     (conj (pop lines) (str cur ", " w))
                     (conj (if cur (conj (pop lines) (str cur ",")) lines) w))))
               [] words)
       (map #(str "  " %))
       (str/join "\n")))

(defn- ancestors-of
  "The qualified names of the classes `t` derives from, nearest first, as
  far up as the registry knows them."
  [reg current t]
  (loop [n (:parent t), seen []]
    (let [qn (when n (if (str/includes? n ".") n (str current "." n)))]
      (if (or (nil? qn) (some #{qn} seen))
        seen
        (recur (:parent (get reg qn)) (conj seen qn))))))

(defn- ns-doc
  "Docstring of a generated namespace: what the type is, and the namespaces
  of its ancestors and interfaces, whose functions also apply to its
  handles."
  [current reg type-name t]
  (str current "." type-name " (" (or (:c-type t) (:type-name t)) ")"
       (if (= :interface (:kind t))
         (str ", an interface."
              (when (seq (:prerequisites t))
                (str "\n\n  Implemented only by types that are also:\n"
                     (wrap-words (related-nss current (:prerequisites t))))))
         (str "."
              (when (:parent t)
                (str "\n\n  Inherits from (their functions also take this type's handles):\n"
                     (wrap-words (related-nss current (ancestors-of reg current t)))))
              (when (seq (:implements t))
                (str "\n\n  Interfaces (their functions also take this type's handles):\n"
                     (wrap-words (related-nss current (:implements t)))))))))

(defn- gtype-fn
  "The public `gtype` of a type's namespace: its GType, from the C function
  GIR names in glib:get-type. Nil for a type without one, or when a
  generated function is already called `gtype`. A final class also records
  itself with obj/final-type!, for tapi.class's :parent."
  [t taken]
  ;; "intern": a type GLib registers itself, without such a function
  (when-let [g (:get-type t)]
    (when-not (or (= "intern" g) (taken "gtype"))
      {:name   "gtype"
       :gtypes #{g}
       :defn   (join-lines
                (concat
                 [(str "(defn gtype")
                  (str "  \"The GType of " (:c-type t) " (" g "),")
                  "  for functions that take one, e.g. gio.list-store/new.\""
                  "  []"
                  (str "  (" (cfn-name g) "))")]
                 (when (and (final-class? t) (:type-name t))
                   [""
                    (str "(obj/final-type! :" (:type-name t) ")")])))})))

;; clojure.core functions the emitted bodies call. A generated function of
;; the same name (glib.variant/double) would be called in their place.
(def ^:private core-calls
  #{"double" "get" "map?" "every?" "keys" "integer?" "nil?" "some?" "fn?" "string?"})

(defn- unshadow
  "The source `body` still calling clojure.core where the namespace defines a
  function of that name. Only `double` ever clashes; another one is an
  error here rather than a wrong call later, since its own shorter arity
  calls it too."
  [ns-name clashes body]
  (let [hit (filter #(and (core-calls %) (str/includes? body (str "(" % " "))) clashes)]
    (when-let [other (seq (remove #{"double"} hit))]
      (throw (ex-info (str ns-name " defines " (str/join ", " other)
                           ", which its own generated code calls from clojure.core")
                      {:ns ns-name :names other})))
    (if (seq hit)
      (str/replace body "(double " "(clojure.core/double ")
      body)))

;; Hand-written namespaces that must have been loaded before any function of
;; a library runs.
(def ^:private setup-ns
  {"Gtk" "tapi.gtk", "Adw" "tapi.gtk"})

(defn- unit-source
  "Source text for one generated namespace: `callables` and `signals` of
  GIR namespace `gir-ns`, as `ns-name` with docstring `doc`. `extra` are
  emitted results added as they are (gtype-fn), `vfuncs` those of its
  virtual functions."
  [gir-ns reg {:keys [ns-name doc deprecated callables signals vfuncs extra]} {:keys [library-version]}]
  (let [current   (:name gir-ns)
        nm        (names/assign-names callables)
        emitted   (map #(emit-callable reg current ns-name % (nm (:c-name %))) callables)
        signals   (map #(emit-signal reg current ns-name %) signals)
        emitted-ok (remove :skipped (concat emitted signals vfuncs))
        _         (when-let [twice (seq (filter (set (map :name (remove :skipped vfuncs)))
                                                (map :name (remove :skipped (concat emitted signals)))))]
                    (throw (ex-info (str ns-name " defines twice: " (str/join ", " twice)) {:ns ns-name})))
        extra     (extra (set (map :name emitted-ok)))
        ok        (concat (if (map? extra) [extra] extra) emitted-ok)
        skipped   (filter :skipped (concat emitted signals vfuncs))
        clashes   (sort (distinct (filter names/core-clash? (map :name ok))))
        ok        (map #(update % :defn (partial unshadow ns-name clashes)) ok)
        bodies    (str/join "\n" (map :defn ok))
        defined   (set (keep :c-name ok))
        gtypes    (apply clojure.set/union #{} (map :gtypes ok))
        ;; cairo's types are known without a GIR (tapi.types); their GTypes
        ;; are libcairo-gobject's
        libs      (cond-> (vec (:shared-libraries gir-ns))
                    (some #(str/starts-with? % "cairo_gobject_") gtypes)
                    (conj "libcairo-gobject.so.2"))
        gtype-cfns (for [g (sort gtypes)
                         :when (not (defined g))]
                     (str "(ffi/defcfn ^:private " (cfn-name g) " \"" g "\" [] :size_t)"))
        checks    (apply merge {} (map :checks ok))
        check-defs (for [[sym a] (sort-by key checks)]
                     (str "(def ^:private " sym " (obj/type-check :" (:type-name a)
                          " \"" (:type a) "\"))"))
        cb-defs   (vals (into (sorted-map) (apply merge {} (map :callbacks ok))))
        rec-defs  (map #(rec-def reg %) (sort-by rec-sym (apply clojure.set/union #{} (map :recs ok))))
        all-src   (str bodies "\n" (str/join "\n" cb-defs) "\n" (str/join "\n" rec-defs))
        nothing?  (and (empty? ok) (empty? skipped))
        requires  (concat (when (seq ok) ["[jolt.ffi :as ffi]"])
                          (when (str/includes? all-src "(tapi/") ["[tapi.core :as tapi]"])
                          (when (str/includes? all-src "(boxed/") ["[tapi.boxed :as boxed]"])
                          (when (str/includes? bodies "(callback/") ["[tapi.callback :as callback]"])
                          (when (or (str/includes? bodies "(obj/") (seq check-defs)) ["[tapi.object :as obj]"])
                          (when (str/includes? bodies "(own/") ["[tapi.ownership :as own]"])
                          (when (str/includes? bodies "(signal/") ["[tapi.signal :as signal]"])
                          (when (str/includes? bodies "(variant/") ["[tapi.variant :as variant]"])
                          (when (str/includes? bodies "(vfunc/") ["[tapi.vfunc :as vfunc]"])
                          (when-let [n (and (seq ok) (setup-ns current))] [(str "[" n "]")])
                          (for [n (sort (distinct (map second (re-seq #"[( ]([a-z0-9-]+\.enums)/" all-src))))]
                            (str "[" n "]"))
                          ;; so that what it throws has its name
                          (when (and (str/includes? bodies "(tapi/check-error! ") (seq (error-enums gir-ns)))
                            [(str "[" (errors-ns current) "]")]))]
    (str/join
     "\n"
     (concat
      [(str ";; GENERATED by tapi.gen from "
            (or (:origin gir-ns) (str current "-" (:version gir-ns) ".gir")) ". Do not edit.")
       (str ";; Generated against " (or (first (:packages gir-ns)) current) " "
            (or library-version "(version unknown)") ".")
       (str ";; Needs " (str/join ", " libs) " declared under :jolt/native in deps.edn.")
       ""
       (str "(ns " (when deprecated
                     (str "^{:deprecated "
                          (if-let [v (:deprecated-version deprecated)] (pr-str v) "true") "} "))
            ns-name)
       (str "  \"" (escape-doc (cond-> doc
                                 deprecated (str "\n\n  " (wrap-text (str "Deprecated " (deprecation-note reg current deprecated))))))
            "\"" (when nothing? ")"))]
      (cond
        nothing?        ["" ";; This type has no functions or signals of its own to bind."]
        (seq requires)  [(str "  (:refer-clojure :exclude [" (str/join " " clashes) "])")
                         (str "  (:require " (str/join "\n            " requires) "))")
                         ""]
        :else           [(str "  (:refer-clojure :exclude [" (str/join " " clashes) "]))")
                         ""])
      gtype-cfns
      (for [e ok :when (:cfn e)] (:cfn e))
      [""]
      check-defs
      (when (seq check-defs) [""])
      (interleave rec-defs (repeat ""))
      (interleave cb-defs (repeat ""))
      (for [e ok] (str (:defn e) "\n"))
      (when (seq skipped)
        (concat [";; Skipped (not generated yet):"]
                (for [s skipped]
                  (str ";;   " (or (:c-name s) (:name s)) " -- " (:skipped s)))))))))

(defn- from-map-fn
  "The public `from-map` of a struct type's namespace, building a value from
  a map of its writable fields. Nil for a type without a layout or writable
  fields, or when a generated function is already called `from-map`."
  [reg qn t taken]
  (let [l (layout/describe reg qn)]
    (when (and (not (:unsupported l)) (some :writable? (:fields l)) (not (taken "from-map")))
      (let [ks (map :key (filter :writable? (:fields l)))]
        {:name   "from-map"
         :recs   #{qn}
         :gtypes (set (keep identity [(:get-type (get reg qn))]))
         :defn   (join-lines
                  [(str "(defn from-map")
                   (str "  \"A new " (:c-type t) " with the fields in map `m` set, the others")
                   (str "  zero. Its fields: " (str/join " " ks) ".")
                   ""
                   "  A map of fields also works wherever a function takes this type,"
                   (str "  and a handle reads them: (:" (name (first ks)) " x), tapi.boxed/fields.\"")
                   "  [m]"
                   (str "  (boxed/from-map " (rec-sym qn) " m))")])}))))

(defn type-source
  "Source text for the namespace of one GIR type. `gir-ns` is the parsed
  namespace map, `reg` the type registry (see tapi.types/registry).

  `:library-version` is the release of the library the GIR file describes
  (e.g. \"4.24.2\"), recorded in the header; the caller looks it up, so
  generation stays a pure function of its inputs."
  [gir-ns reg type-name opts]
  (let [t       (gir/find-type gir-ns type-name)
        _       (when-not t (throw (ex-info (str "No such type " type-name) {})))
        current (:name gir-ns)
        qn      (str current "." type-name)]
    (unit-source gir-ns reg
                 {:ns-name   (names/type-ns current type-name)
                  :doc       (ns-doc current reg type-name t)
                  :deprecated (when (:deprecated? t) t)
                  :callables (map #(inherit-deprecation qn t %)
                                  (remove skip-callable?
                                          (concat (:constructors t) (:methods t) (:functions t))))
                  :signals   (map #(inherit-deprecation qn t %) (:signals t))
                  :vfuncs    (emit-vfuncs reg current (names/type-ns current type-name) t)
                  :extra     #(keep identity [(gtype-fn t %)
                                              (when (#{:record :union} (:kind t))
                                                (from-map-fn reg (str current "." type-name) t %))])}
                 opts)))

;; Free functions (those of no type) are grouped by the C header that
;; declares them, which is how the C documentation groups them too: GLib's
;; gmain.h (timeouts, idles, sources, the main loop) becomes
;; glib.functions.main. One namespace per library would make a program
;; that wants a timeout load all of GLib's ~480 functions.

(defn function-group
  "Group of a free function: its header without directory, extension and
  library prefix (\"../glib/gmain.h\" -> \"main\", \"adw-accent-color.h\" ->
  \"accent-color\"). \"other\" when GIR records no header."
  [gir-ns f]
  (if-let [file (:source-file f)]
    (let [base     (-> file (str/split #"/") last (str/replace #"\.[^.]*$" ""))
          prefixes (sort-by count > (cons (str/lower-case (:name gir-ns))
                                          (:symbol-prefixes gir-ns)))
          stem     (or (some #(when (and (str/starts-with? base %) (> (count base) (count %)))
                                (subs base (count %)))
                             prefixes)
                       base)]
      (names/snake->kebab (str/replace stem #"^[-_]" "")))
    "other"))

(defn function-groups
  "The free function groups of a GIR namespace, sorted."
  [gir-ns]
  (sort (distinct (map #(function-group gir-ns %) (filter gir/usable? (:functions gir-ns))))))

(defn functions-ns
  "Namespace of one group of a GIR namespace's free functions: \"GLib\"
  \"main\" -> \"glib.functions.main\"."
  [gir-namespace group]
  (str (names/ns-prefix gir-namespace) ".functions." group))

(defn functions-source
  "Source text for one group of the free functions of a GIR namespace
  (see function-group): g_timeout_add_full, gtk_show_uri and the like."
  [gir-ns reg group opts]
  (let [current (:name gir-ns)
        fs      (filter #(= group (function-group gir-ns %)) (:functions gir-ns))
        headers (sort (distinct (keep :source-file fs)))]
    (when (empty? fs)
      (throw (ex-info (str "No functions in group " group " of " current) {})))
    (unit-source gir-ns reg
                 {:ns-name   (functions-ns current group)
                  :doc       (str "Functions of " current " that belong to no type, from "
                                  (if (seq headers)
                                    (str/join ", " (map #(last (str/split % #"/")) headers))
                                    "no recorded header")
                                  ".")
                  :callables (remove skip-callable? fs)
                  :signals   []
                  :extra     (constantly nil)}
                 opts)))

;; ---------------------------------------------------------------------------
;; What a whole GIR namespace comes to

(defn bindable-types
  "Names of the types of a GIR namespace Tapi ships bindings for, sorted:
  every class and interface, and the records and unions that have functions
  or a GType, deprecated ones too. Not C class structures, nor what
  tapi.scope leaves out."
  [gir-ns]
  (sort
   (for [t (concat (:classes gir-ns) (:interfaces gir-ns) (:records gir-ns) (:unions gir-ns))
         :when (not (or (:class-struct-for t)
                        (scope/left-out? (:name gir-ns) (:name t))))
         :when (or (#{:class :interface} (:kind t))
                   (:get-type t)
                   (some #(not (skip-callable? %))
                         (concat (:constructors t) (:methods t) (:functions t))))]
     (:name t))))

(defn bindable-groups
  "The free function groups of a GIR namespace Tapi ships, sorted."
  [gir-ns]
  (remove #(scope/left-out? (:name gir-ns) (str "functions." %)) (function-groups gir-ns)))

(defn- generated?
  "Whether the generator emits callable `c` of GIR namespace `current`."
  [reg current c]
  (= :implemented (:status (callable-status reg current (types/fix-callback-types c)))))

(defn name-index
  "Tapi's names for what GIR documentation names, so a deprecation note
  can say gtk.widget/set-visible! where GIR says
  [method@Gtk.Widget.set_visible]: a type's GIR path and C type lead to
  its namespace (\"Gtk.ListView\", \"GtkListView\" -> \"gtk.list-view\"), a
  function's GIR path and C name to its var, a signal's path
  (\"Gtk.Widget::show\") to its connect function. Only what Tapi ships.

  `reg` is the registry of `girs`; keep the result in it under ::names
  (generate does), or notes keep GIR's names."
  [girs reg]
  (into {}
        (concat
         (for [g     girs
               :let  [cur (:name g)]
               tn    (bindable-types g)
               :let  [t   (gir/find-type g tn)
                      tns (names/type-ns cur tn)
                      cs  (remove skip-callable? (concat (:constructors t) (:methods t) (:functions t)))
                      nm  (names/assign-names cs)]
               entry (concat
                      [[(str cur "." tn) tns]]
                      (when (:c-type t) [[(:c-type t) tns]])
                      (for [c   cs
                            :when (generated? reg cur c)
                            k   [(str cur "." tn "." (:name c)) (:c-name c)]]
                        [k (str tns "/" (nm (:c-name c)))])
                      (for [sg (:signals t)
                            :when (= :implemented (:status (signal-status reg cur sg)))]
                        [(str cur "." tn "::" (:name sg))
                         (str tns "/connect-" (names/snake->kebab (:name sg)) "!")]))]
           entry)
         (for [g    girs
               :let [cur (:name g)]
               grp  (bindable-groups g)
               :let [fs (remove skip-callable? (filter #(= grp (function-group g %)) (:functions g)))
                     nm (names/assign-names fs)]
               c    fs
               :when (generated? reg cur c)
               k    [(str cur "." (:name c)) (:c-name c)]]
           [k (str (functions-ns cur grp) "/" (nm (:c-name c)))]))))

(defn binds-something?
  "False for generated source without a single function: everything in it
  was skipped."
  [src]
  (str/includes? src "\n(defn "))

;; ---------------------------------------------------------------------------
;; Enum and flags tables: one namespace per GIR namespace

(defn- member-value [m]
  (Long/parseLong (:value m)))

(defn- table-source [t]
  (let [ctor    (if (= :bitfield (:kind t)) "tapi/flags-table" "tapi/enum-table")
        members (map (fn [m] [(str ":" (names/snake->kebab (:name m))) (member-value m)])
                     (:members t))]
    (join-lines
     [(str "(def " (names/camel->kebab (:name t)))
      (str "  \"" (:c-type t) (if (= :bitfield (:kind t)) " flags" "") ":\n"
           (wrap-words (map first members)) "\"")
      (str "  (" ctor " \"" (:c-type t) "\"")
      (str "    [" (str/join "\n     " (map (fn [[k v]] (str "[" k " " v "]")) members)) "]))")
      ""])))

(defn enums-source
  "Source text for the enum and flags tables of a GIR namespace (see tapi.core:
  enum-table, flags-table). Generated code refers to these tables to turn
  keywords into integers and back."
  [gir-ns {:keys [library-version]}]
  (let [current (:name gir-ns)
        types   (sort-by :name (concat (:enums gir-ns) (:bitfields gir-ns)))
        clashes (sort (filter names/core-clash? (map (comp names/camel->kebab :name) types)))]
    (str/join
     "\n"
     (concat
      [(str ";; GENERATED by tapi.gen from "
            (or (:origin gir-ns) (str current "-" (:version gir-ns) ".gir")) ". Do not edit.")
       (str ";; Generated against " (or (first (:packages gir-ns)) current) " "
            (or library-version "(version unknown)") ".")
       ""
       (str "(ns " (enums-ns current))
       (str "  \"Enum and flags tables of " current ". Generated functions take and"
            "\n  return keywords (an enum) and sets of keywords (flags) through these.\"")
       (str "  (:refer-clojure :exclude [" (str/join " " clashes) "])")
       "  (:require [tapi.core :as tapi]))"
       ""]
      (map table-source types)))))

;; ---------------------------------------------------------------------------
;; Errors: which enum names the codes of which GError domain

(defn- error-prefix
  "The keyword namespace for the errors of enum `t`, from its C constants:
  G_IO_ERROR_NOT_FOUND, named not_found, gives \"g-io-error\"."
  [t]
  (let [prefixes (for [{:keys [name c-identifier]} (:members t)
                       :let [end (str "_" (str/upper-case name))]
                       :when (and c-identifier (str/ends-with? c-identifier end))]
                   (subs c-identifier 0 (- (count c-identifier) (count end))))]
    (when-not (= 1 (count (distinct prefixes)))
      (throw (ex-info (str "No common prefix in the constants of " (:c-type t))
                      {:type :tapi/no-error-prefix :enum (:c-type t) :prefixes (distinct prefixes)})))
    (names/snake->kebab (str/lower-case (first prefixes)))))

(defn errors-source
  "Source text of the namespace that names the errors of `gir-ns` for
  tapi.core/check-error!. It requires the same of the namespaces in
  `others` (GIR names): GTK passes on the errors of Gio."
  [gir-ns others {:keys [library-version]}]
  (let [current (:name gir-ns)
        enums   (error-enums gir-ns)]
    (join-lines
     (concat
      [(str ";; GENERATED by tapi.gen from " current "-" (:version gir-ns) ".gir. Do not edit.")
       (str ";; Generated against " (or (first (:packages gir-ns)) current) " "
            (or library-version "(version unknown)") ".")
       ""
       (str "(ns " (errors-ns current))
       (str "  \"The errors of " current ", as :error in the ex-data of what a generated"
            "\n  function throws. Each is the C constant: G_X_ERROR_FAILED is"
            "\n  :g-x-error/failed.")]
      (for [t enums]
        (str "\n  " (:c-type t) ", domain " (:error-domain t) ":\n"
             (wrap-words (for [[_ m] (into (sorted-map) (map (juxt member-value identity)) (reverse (:members t)))]
                           (str ":" (error-prefix t) "/" (names/snake->kebab (:name m)))))))
      [(str "  \"\n  (:require [tapi.core :as tapi]\n            [" (enums-ns current) " :as enums]"
            (str/join (map #(str "\n            [" (errors-ns %) "]") others)) "))")
       ""]
      (for [t enums]
        (str "(tapi/error-domain! \"" (:error-domain t) "\" \"" (error-prefix t) "\" enums/"
             (names/camel->kebab (:name t)) ")"))))))
