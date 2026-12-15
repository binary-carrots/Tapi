(ns tapi.types
  "Maps GIR types to Jolt FFI types, plus a description of how the generated
  wrapper has to marshal each value.

  Two layers, on purpose:

    :ffi      the keyword handed to jolt.ffi/defcfn (:int :pointer :string ...)
    :marshal  what the wrapper does around the raw call

  so the generator can emit `[:pointer :int]` for the defcfn and separate code
  for turning a gboolean into true/false or wrapping a GObject pointer.

  A *descriptor* looks like

      {:ffi :int, :marshal :boolean}
      {:ffi :pointer, :marshal :object, :type \"Gtk.Widget\"}
      {:ffi :pointer, :marshal :fundamental, :type \"Gdk.Event\"} ; not a GObject
      {:ffi :pointer, :marshal :record, :type \"Gdk.RGBA\",
       :get-type \"gdk_rgba_get_type\"}                       ; boxed: has a GType
      {:ffi :pointer, :marshal :record, :type \"Gdk.RGBA\", :by-value? true ...}
                                                ; passed by value (see tapi.gen)
      {:ffi :pointer, :marshal :string-owned}     ; transfer full: read, then g_free
      {:marshal :unsupported, :reason \"...\"}

  and a *signature* (see `signature`) is the descriptors for every FFI
  argument in order, including the hidden ones (GError**, user_data,
  destroy notify, array lengths).

  Facts about Jolt's FFI that this relies on (from the native-interop docs and
  checked in a REPL): :string returns nil for a NULL char*, :pointer returns
  0 for NULL, and a :string argument is copied for the duration of the call.
  Because :string returns copy, `transfer=full` strings must come back as
  :pointer so the wrapper can free them."
  (:require [clojure.string :as str]))

;; ---------------------------------------------------------------------------
;; Fundamental types

(def basic-ffi
  "GIR fundamental type name -> FFI keyword. Only types that need no
  marshalling; gboolean, strings and friends are handled separately."
  {"gint"      :int      "guint"     :uint
   "gshort"    :short    "gushort"   :ushort
   "glong"     :long     "gulong"    :ulong
   "gint8"     :int8     "guint8"    :uint8
   "gint16"    :int16    "guint16"   :uint16
   "gint32"    :int32    "guint32"   :uint32
   "gint64"    :int64    "guint64"   :uint64
   "gchar"     :char     "guchar"    :uint8
   "gfloat"    :float    "gdouble"   :double
   "gsize"     :size_t   "gssize"    :ssize_t
   "goffset"   :int64
   "gintptr"   :iptr     "guintptr"  :uptr
   "gunichar"  :uint32
   "GType"     :size_t           ; GType is a gsize
   "time_t"    :long     "pid_t"     :int
   "uid_t"     :uint     "gid_t"     :uint
   "int"       :int      "uint"      :uint
   "long"      :long     "ulong"     :ulong
   "short"     :short    "ushort"    :ushort
   "char"      :char     "uchar"     :uint8
   "float"     :float    "double"    :double
   "size_t"    :size_t   "ssize_t"   :ssize_t
   "int8_t"    :int8     "uint8_t"   :uint8
   "int16_t"   :int16    "uint16_t"  :uint16
   "int32_t"   :int32    "uint32_t"  :uint32
   "int64_t"   :int64    "uint64_t"  :uint64})

(def ^:private string-types #{"utf8" "filename"})
(def ^:private pointer-types #{"gpointer" "gconstpointer"})

(def ^:private glib-containers
  "GLib containers: a pointer on the wire, with element handling that depends on
  the element type. The generator treats them opaquely for now."
  #{"GLib.List" "GLib.SList" "GLib.HashTable" "GLib.PtrArray"
    "GLib.Array" "GLib.ByteArray" "GLib.Queue" "GLib.Tree"})

;; ---------------------------------------------------------------------------
;; Registry of known types, across namespaces

(defn qualify
  "GIR names are unqualified inside their own namespace (\"Widget\" in Gtk) and
  qualified across namespaces (\"Gtk.Widget\" from Adw)."
  [current-ns type-name]
  (if (str/includes? type-name ".")
    type-name
    (str current-ns "." type-name)))

(def pointer-gtype-records
  "Records whose GType is a pointer type (G_DEFINE_POINTER_TYPE), not a
  boxed one: g_boxed_copy and g_boxed_free refuse them. GIR describes them
  as it does boxed types, so they are listed by hand (a survey of the
  shipped libraries' get-type functions found these). They are handled as
  plain structs: borrowed as raw pointers, freed with their own `free`."
  #{"Gdk.DragSurfaceSize" "Gdk.ToplevelSize" "Gsk.RenderReplay"})

(defn- boxed-get-type
  "The C function answering record `t`'s boxed GType (`qn` its qualified
  name), or nil for a plain struct. \"intern\" marks a type GLib registers
  itself (GVariant), which is not boxed; nor are pointer-gtype-records."
  [qn t]
  (let [g (:get-type t)]
    (when-not (or (nil? g) (= "intern" g) (pointer-gtype-records qn)) g)))

(defn- register-ns [gir]
  (let [ns-name (:name gir)
        q       #(str ns-name "." %)]
    (concat
     (for [t (:classes gir)]    [(q (:name t)) {:kind :class     :c-type (:c-type t)
                                                :type-name (or (:type-name t) (:c-type t))
                                                :parent (some->> (:parent t) (qualify ns-name))
                                                :fundamental? (:fundamental? t)
                                                :ref-func (:ref-func t)
                                                :fields (:fields t) :ns ns-name}])
     (for [t (:interfaces gir)] [(q (:name t)) {:kind :interface :c-type (:c-type t)
                                                :type-name (or (:type-name t) (:c-type t))}])
     (for [t (:records gir)]    [(q (:name t)) {:kind :record    :c-type (:c-type t)
                                                :disguised? (:disguised? t)
                                                :opaque? (:opaque? t)
                                                :get-type (boxed-get-type (q (:name t)) t)
                                                :fields (:fields t) :ns ns-name}])
     (for [t (:unions gir)]     [(q (:name t)) {:kind :union     :c-type (:c-type t)
                                                :get-type (boxed-get-type (q (:name t)) t)
                                                :fields (:fields t) :ns ns-name}])
     (for [t (:enums gir)]      [(q (:name t)) {:kind :enum      :c-type (:c-type t)}])
     (for [t (:bitfields gir)]  [(q (:name t)) {:kind :bitfield  :c-type (:c-type t)}])
     (for [t (:callbacks gir)]  [(q (:name t)) {:kind :callback  :c-type (:c-name t)
                                                :callable t :ns ns-name}])
     (for [t (:aliases gir)]    [(q (:name t)) {:kind :alias     :type (:type t)
                                                :ns ns-name}]))))

;; cairo's GIR (cairo-1.0.gir) declares only its types, and many systems
;; do not install it. GTK's GIR files name cairo types anyway (a drawing
;; area's draw function gets a cairo.Context), so Tapi knows them without
;; it: each is a boxed type that libcairo-gobject registers, whose copy and
;; free are cairo's own reference counting. Drawing is tapi.cairo's, by
;; hand: cairo's functions are in no GIR. A GIR that is installed takes
;; precedence.
(def ^:private cairo-records
  (into {}
        (for [[n c g] [["Context"     "cairo_t"              "context"]
                       ["Surface"     "cairo_surface_t"      "surface"]
                       ["Pattern"     "cairo_pattern_t"      "pattern"]
                       ["Region"      "cairo_region_t"       "region"]
                       ["Device"      "cairo_device_t"       "device"]
                       ["FontOptions" "cairo_font_options_t" "font_options"]
                       ["FontFace"    "cairo_font_face_t"    "font_face"]
                       ["ScaledFont"  "cairo_scaled_font_t"  "scaled_font"]]]
          [(str "cairo." n) {:kind :record :c-type c :opaque? true :ns "cairo"
                             :get-type (str "cairo_gobject_" g "_get_type")}])))

(def cairo-namespace
  "Stands in for cairo-1.0.gir when it is not installed: the cairo enums
  that other GIR files name (PangoCairo's font maps take a cairo.FontType,
  GDK's similar surfaces a cairo.Content), with the values of cairo.h.
  Shaped like a parsed GIR namespace, so its enum tables are generated into
  cairo.enums like any other. See with-cairo."
  (let [enum (fn [n c members]
               {:kind :enum :name n :c-type c
                :members (mapv (fn [[m v]] {:name m :value (str v)}) members)})]
    {:name "cairo" :version "1.0" :packages ["cairo-gobject"]
     :origin "tapi.types/cairo-namespace (no cairo-1.0.gir)"
     :shared-libraries ["libcairo-gobject.so.2"]
     :enums [(enum "FontType" "cairo_font_type_t"
                   [["toy" 0] ["ft" 1] ["win32" 2] ["quartz" 3] ["user" 4] ["dwrite" 5]])
             (enum "Content" "cairo_content_t"
                   [["color" 0x1000] ["alpha" 0x2000] ["color_alpha" 0x3000]])]}))

(defn with-cairo
  "`girs` with cairo-namespace added when no cairo GIR is among them."
  [girs]
  (if (some #(= "cairo" (:name %)) girs)
    (vec girs)
    (conj (vec girs) cairo-namespace)))

;; GIR types a few callback parameters as GObject.Callback, C's untyped
;; GCallback, so it does not say what C calls them with. For those Tapi
;; names the real signature itself: a callback type of its own, added to
;; the registry, and the parameter it replaces. The names are Tapi's, not
;; GIR's.
(def ^:private extra-callbacks
  {"Gio.CancelledHandler"
   ;; g_cancellable_connect connects to the cancelled signal:
   ;; void (*)(GCancellable *cancellable, gpointer data)
   {:kind :callback :c-type "GCallback" :ns "Gio"
    :callable {:kind :callback :name "CancelledHandler" :c-name "GCallback"
               :introspectable? true
               :return {:type {:name "none" :c-type "void"} :transfer :none}
               :params [{:name "cancellable" :direction :in :transfer :none
                         :type {:name "Cancellable" :c-type "GCancellable*"}}
                        {:name "data" :direction :in :transfer :none
                         :type {:name "gpointer" :c-type "gpointer"}}]}}})

(def ^:private callback-type-fixes
  "[C name of the callable, parameter name] -> the callback type to use."
  {["g_cancellable_connect" "callback"] "Gio.CancelledHandler"})

(defn fix-callback-types
  "`callable` with its GCallback parameters retyped from callback-type-fixes."
  [callable]
  (let [c (:c-name callable)]
    (if (some #(= c (first %)) (keys callback-type-fixes))
      (update callable :params
              (fn [ps]
                (mapv (fn [p]
                        (if-let [t (callback-type-fixes [c (:name p)])]
                          (assoc-in p [:type :name] t)
                          p))
                      ps)))
      callable)))

(defn registry
  "Builds a lookup of every named type in the given parsed GIR namespaces:
  \"Gtk.Button\" -> {:kind :class ...}. Pass every namespace the code you
  generate can refer to (Gtk needs Gdk, Gsk, Gio, GObject, GLib, Pango, ...).
  It also holds the callback types of extra-callbacks, and cairo's types
  (cairo-records, and cairo-namespace's enums) when no cairo GIR is given."
  [girs]
  (into (merge cairo-records extra-callbacks) (mapcat register-ns) (with-cairo girs)))

;; ---------------------------------------------------------------------------
;; Describing one type

(declare describe-type)

(defn gobject-class?
  "True when class `qn` derives from GObject.Object, so the ownership layer can
  manage it. Some classes are rooted at another fundamental type instead
  (GParamSpec, GdkEvent, GskRenderNode, GtkExpression): they have their own
  ref functions, and g_object_ref on them would crash. A parent outside the
  registry is assumed to be a GObject, the common case."
  [reg qn]
  (loop [n qn, seen #{}]
    (let [e (get reg n)]
      (cond
        (= n "GObject.Object") true
        (or (nil? e) (seen n))  true
        (:fundamental? e)       false
        (nil? (:parent e))      true
        :else (recur (:parent e) (conj seen n))))))

(defn- by-value?
  "A struct or union passed by value has a C type without the trailing `*`.
  gpointer and gconstpointer are pointers too (gdk_rgba_equal takes its
  arguments as gconstpointer)."
  [t]
  (let [c (:c-type t)]
    (and c
         (not (str/ends-with? c "*"))
         (not (#{"gpointer" "gconstpointer"} c)))))

(defn- describe-named
  [reg current-ns t depth]
  (let [n (:name t)]
    (cond
      (= n "none")                  {:ffi :void :marshal :none}
      (= n "gboolean")              {:ffi :int :marshal :boolean}
      (contains? string-types n)    {:ffi :string :marshal :string
                                     :encoding (if (= n "filename") :filename :utf8)}
      (contains? pointer-types n)   {:ffi :pointer :marshal :none}
      (contains? basic-ffi n)       {:ffi (basic-ffi n) :marshal :none}

      :else
      (let [qn    (qualify current-ns n)
            entry (get reg qn)]
        (cond
          (nil? entry)
          {:marshal :unsupported :reason (str "unknown type " qn)}

          (> depth 8)
          {:marshal :unsupported :reason (str "alias loop at " qn)}

          ;; a value type with its own reference counting (and floating
          ;; references), not a boxed record: see tapi.variant
          (= qn "GLib.Variant")
          (if (by-value? t)
            {:marshal :unsupported :reason (str "struct by value: " qn)}
            {:ffi :pointer :marshal :variant :type qn})

          :else
          (case (:kind entry)
            ;; the C type written where the alias is used says whether it
            ;; is passed by pointer (const GtkAllocation*), not the alias's
            :alias     (describe-type reg (:ns entry)
                                      (cond-> (:type entry)
                                        (:c-type t) (assoc :c-type (:c-type t)))
                                      (inc depth))
            :enum      {:ffi :int  :marshal :enum  :type qn}
            :bitfield  {:ffi :uint :marshal :flags :type qn}
            :callback  {:ffi :pointer :marshal :callback :type qn}
            :class
            (if (gobject-class? reg qn)
              {:ffi :pointer :marshal :object :type qn :type-name (:type-name entry)}
              {:ffi :pointer :marshal :fundamental :type qn})
            :interface
            {:ffi :pointer :marshal :object :type qn :type-name (:type-name entry)}
            ;; by value, the struct's bytes: tapi.gen gives the FFI its
            ;; layout, when tapi.layout can compute one
            :record
            (cond-> {:ffi :pointer :marshal :record :type qn}
              (by-value? t)     (assoc :by-value? true)
              (:get-type entry) (assoc :get-type (:get-type entry)))
            ;; by pointer, a union is handled as a record is; Jolt passes no
            ;; union by value (which member is live decides the registers)
            :union
            (if (by-value? t)
              {:marshal :unsupported :reason (str "union by value: " qn)}
              (cond-> {:ffi :pointer :marshal :record :type qn}
                (:get-type entry) (assoc :get-type (:get-type entry))))))))))

(defn describe-type
  "Descriptor for a GIR type map (as produced by giran.gir). `current-ns` is the
  namespace the declaration appears in, for resolving unqualified names."
  ([reg current-ns t] (describe-type reg current-ns t 0))
  ([reg current-ns t depth]
   (cond
     (nil? t)
     {:marshal :unsupported :reason "missing type"}

     (:varargs? t)
     {:marshal :unsupported :reason "varargs"}

     (:array? t)
     (let [elem (describe-type reg current-ns (:elem t) depth)]
       (if (= :unsupported (:marshal elem))
         elem
         {:ffi :pointer :marshal :array :elem elem
          :zero-terminated? (:zero-terminated? t)
          :length-param (:length t)
          :fixed-size (:fixed-size t)
          :garray (:garray t)}))

     (contains? glib-containers (:name t))
     {:ffi :pointer :marshal :container :type (:name t)
      :elem (some->> (:params t) first (describe-type reg current-ns))}

     :else
     (describe-named reg current-ns t depth))))

;; ---------------------------------------------------------------------------
;; Signatures

(defn- describe-param
  "Descriptor for one <parameter>, accounting for direction and ownership."
  [reg current-ns p]
  (let [inner (describe-type reg current-ns (:type p))
        base  (assoc inner
                     :name      (:name p)
                     :nullable? (:nullable? p)
                     :transfer  (:transfer p))]
    (cond
      (= :unsupported (:marshal inner))
      base

      (= :in (:direction p))
      (cond-> base
        (= :callback (:marshal inner))
        (assoc :scope (:scope p)
               :closure (:closure p)
               :destroy (:destroy p))
        ;; an array's length is another parameter; mark-hidden needs it here
        (some? (:length-param inner))
        (assoc :length-param (:length-param inner)))

      ;; out and inout: C wants a pointer to storage for the value
      :else
      {:ffi :pointer :marshal :out :name (:name p)
       :direction (:direction p)
       :caller-allocates? (:caller-allocates? p)
       :optional? (:optional? p)
       :nullable? (:nullable? p)
       :transfer (:transfer p)
       :inner inner})))

(defn- describe-return [reg current-ns r]
  (let [inner (describe-type reg current-ns (:type r))]
    (cond
      (= :unsupported (:marshal inner)) inner

      ;; Jolt's :string return copies and forgets the pointer. For
      ;; transfer=full we must keep the pointer to g_free it.
      (and (= :string (:marshal inner)) (= :full (:transfer r)))
      (assoc inner :ffi :pointer :marshal :string-owned :nullable? (:nullable? r))

      :else
      (assoc inner :nullable? (:nullable? r) :transfer (:transfer r)))))

(defn- mark-hidden
  "GIR describes some C parameters only by reference from another one:
  a callback's user_data (`closure`), its GDestroyNotify (`destroy`) and an
  array's length. Those are not parameters of the Clojure function; the
  generated wrapper fills them in. Indices count <parameter>s only, not the
  instance parameter."
  [args]
  (let [marks     (for [[i a] (map-indexed vector args)
                        [k what] [[:closure :user-data]
                                  [:destroy :destroy-notify]
                                  [:length-param :array-length]]
                        :let [idx (get a k)]
                        :when (some? idx)]
                    [idx {:hidden what :for i}])
        ;; a destroy notify names no destroy notify of its own:
        ;; g_signal_add_emission_hook's data_destroy, hook_func's, says
        ;; destroy="3" of hook_func's user_data
        notifies  (set (for [[idx h] marks :when (= :destroy-notify (:hidden h))] idx))
        hidden-by (into {} (remove (fn [[_ h]] (and (= :destroy-notify (:hidden h))
                                                    (notifies (:for h)))))
                        marks)]
    (vec (map-indexed
          (fn [i a]
            (if-let [h (get hidden-by i)]
              (if (#{:user-data :destroy-notify} (:hidden h))
                ;; always a raw pointer, whatever GIR calls its type
                (merge {:name (:name a) :ffi :pointer :marshal :none} h)
                (merge a h))
              a))
          args))))

(defn signature
  "FFI-level signature for a callable:

      {:args [descriptor ...]   ; in C order: instance, params, GError**
       :ret  descriptor
       :unsupported nil | \"reason\"}

  Hidden params carry `:hidden` (:user-data, :destroy-notify, :array-length)
  and `:for`, the index in :params they belong to, or, for a length C
  writes to an out-parameter, :return (of the returned array) or [:out i]
  (of the array in out-parameter i)."
  [reg current-ns callable]
  (let [callable (fix-callback-types callable)
        instance (when-let [i (:instance callable)]
                   (let [qn    (some-> (:type i) :name (->> (qualify current-ns)))
                         entry (get reg qn)]
                     (cond-> {:name (:name i) :ffi :pointer :marshal :object :instance? true
                              :type qn :type-name (:type-name entry)
                              ;; :full for a method that consumes its instance
                              :transfer (:transfer i)}
                       ;; a method of a record or union: the instance is a pointer
                       (#{:record :union} (:kind entry))
                       (assoc :marshal :record :get-type (:get-type entry)))))
        ret      (if-let [r (:return callable)]
                   (describe-return reg current-ns r)
                   {:ffi :void :marshal :none})
        params   (mark-hidden (mapv #(describe-param reg current-ns %) (:params callable)))
        ;; the length of a returned array is an out-parameter the caller
        ;; does not see either
        params   (let [i (when (= :array (:marshal ret)) (:length-param ret))]
                   (if (and i (< -1 i (count params)))
                     (update params i assoc :hidden :array-length :for :return)
                     params))
        ;; nor that of an array in an out-parameter
        params   (reduce (fn [ps [i a]]
                           (let [l (when (= :array (get-in a [:inner :marshal]))
                                     (get-in a [:inner :length-param]))]
                             (if (and l (= :out (:marshal (get ps l))))
                               (update ps l assoc :hidden :array-length :for [:out i])
                               ps)))
                         params
                         (map-indexed vector params))
        err      (when (:throws? callable)
                   {:name "error" :ffi :pointer :marshal :gerror :hidden :error})
        all      (cond-> []
                   instance (conj instance)
                   true     (into params)
                   err      (conj err))
        bad      (first (filter #(= :unsupported (:marshal %))
                                (cons ret all)))]
    {:args        all
     :ret         ret
     :unsupported (:reason bad)}))

(defn ffi-arg-types
  "Vector of FFI keywords for defcfn's argument list."
  [sig]
  (mapv :ffi (:args sig)))

(defn ffi-return-type [sig]
  (get-in sig [:ret :ffi]))

;; ---------------------------------------------------------------------------
;; Callback types

(defn callback-signature
  "The signature of callback type `qn` (\"Gio.AsyncReadyCallback\") as C
  calls it, like `signature`, plus :user-data, the index in :args of the
  argument that carries user_data, or nil when the type has none. nil for a
  name that is not a callback type.

  GIR marks user_data with a `closure` attribute on the argument itself
  (GSourceFunc, GCompareDataFunc), but not always: GAsyncReadyCallback's is
  unmarked, and by GLib's convention it is then the last argument, a
  gpointer. A function that takes a callback passes user_data only if it
  has a user_data parameter of its own, so a type that ends in an unrelated
  gpointer (GCompareFunc) is never asked for one."
  [reg qn]
  (let [{:keys [kind callable ns]} (get reg qn)]
    (when (= :callback kind)
      (let [sig    (signature reg ns callable)
            args   (:args sig)
            params (:params callable)
            marked (first (keep-indexed (fn [i p] (when (= i (:closure p)) i)) params))
            last-i (dec (count params))
            ud     (or marked
                       (when (and (<= 0 last-i)
                                  (= "gpointer" (get-in params [last-i :type :name])))
                         last-i))]
        (assoc sig
               :type qn
               :user-data ud
               :args (if ud
                       (assoc args ud {:name (:name (nth params ud)) :ffi :pointer :marshal :user-data})
                       args))))))

