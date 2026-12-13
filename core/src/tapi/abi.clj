(ns tapi.abi
  "The GLib and GObject structures the runtime reads, as Jolt layouts.

  Jolt computes each size and offset from the field types for the machine it
  runs on, as the C compiler would, so nothing here assumes 8-byte pointers
  or a particular padding. core/test/tapi/abi_test.clj checks every layout against
  the sizes and offsets libgirepository reports from GLib's own typelibs.

  Field names follow C, in kebab-case. GType is a gsize (`:size_t`), GQuark
  a guint32, and a C enum (GParamFlags) an int, read unsigned because it
  holds flags.

  `ffi/layout` takes literal descriptors only, so a struct that begins with
  another (a ParamSpec subclass) splices the parent's descriptor in with a
  macro.

  Reads in hot paths use an offset resolved from a layout once, at load
  time, with the field's type: `(ffi/read p :size_t abi/class-type)`. A
  `place` or `read-field` costs about 190 ns a read, against a few for a
  type and an offset, and these reads sit under every property access and
  every type check of a raw pointer."
  (:require [jolt.ffi :as ffi]))

(def pointer-size
  "Bytes in a C pointer, for arrays of pointers (char**, GParamSpec**)."
  (ffi/sizeof :pointer))

;; ---------------------------------------------------------------------------
;; Type system

;; struct GTypeInstance { GTypeClass *g_class; }
(def type-instance (ffi/layout [:struct [[:g-class :pointer]]]))

;; struct GTypeClass { GType g_type; }
(def type-class (ffi/layout [:struct [[:g-type :size_t]]]))

;; struct GValue { GType g_type; union { ... } data[2]; }
(def value
  (ffi/layout [:struct [[:g-type :size_t]
                        [:data [:array [:union [[:v-int :int32] [:v-uint :uint32]
                                                [:v-long :long] [:v-ulong :ulong]
                                                [:v-int64 :int64] [:v-uint64 :uint64]
                                                [:v-float :float] [:v-double :double]
                                                [:v-pointer :pointer]]]
                                2]]]]))

;; struct GTypeQuery { GType type; const gchar *type_name; guint class_size;
;;                     guint instance_size; }
(def type-query
  (ffi/layout [:struct [[:type :size_t] [:type-name :pointer]
                        [:class-size :uint32] [:instance-size :uint32]]]))

;; struct GObjectClass { GTypeClass g_type_class; GSList *construct_properties;
;;   constructor, set_property, get_property, dispose, finalize,
;;   dispatch_properties_changed, notify, constructed (function pointers);
;;   gsize flags; gsize n_construct_properties; gpointer pspecs;
;;   gsize n_pspecs; gpointer pdummy[3]; }
;; A class defined in Clojure (tapi.class) writes set_property and
;; get_property, and dispose when it is a widget.
(def object-class
  (ffi/layout [:struct [[:g-type-class [:struct [[:g-type :size_t]]]]
                        [:construct-properties :pointer]
                        [:constructor :pointer] [:set-property :pointer]
                        [:get-property :pointer] [:dispose :pointer]
                        [:finalize :pointer] [:dispatch-properties-changed :pointer]
                        [:notify :pointer] [:constructed :pointer]
                        [:flags :size_t] [:n-construct-properties :size_t]
                        [:pspecs :pointer] [:n-pspecs :size_t]
                        [:pdummy [:array :pointer 3]]]]))

;; ---------------------------------------------------------------------------
;; GError

;; struct GError { GQuark domain; gint code; gchar *message; }
(def error (ffi/layout [:struct [[:domain :uint32] [:code :int32] [:message :pointer]]]))

;; ---------------------------------------------------------------------------
;; Enum and flags classes

;; struct GEnumValue { gint value; const gchar *value_name; const gchar *value_nick; }
(def enum-value
  (ffi/layout [:struct [[:value :int32] [:value-name :pointer] [:value-nick :pointer]]]))

;; struct GFlagsValue { guint value; const gchar *value_name; const gchar *value_nick; }
(def flags-value
  (ffi/layout [:struct [[:value :uint32] [:value-name :pointer] [:value-nick :pointer]]]))

;; struct GEnumClass { GTypeClass g_type_class; gint minimum; gint maximum;
;;                     guint n_values; GEnumValue *values; }
(def enum-class
  (ffi/layout [:struct [[:g-type-class [:struct [[:g-type :size_t]]]]
                        [:minimum :int32] [:maximum :int32]
                        [:n-values :uint32] [:values :pointer]]]))

;; struct GFlagsClass { GTypeClass g_type_class; guint mask; guint n_values;
;;                      GFlagsValue *values; }
(def flags-class
  (ffi/layout [:struct [[:g-type-class [:struct [[:g-type :size_t]]]]
                        [:mask :uint32] [:n-values :uint32] [:values :pointer]]]))

;; ---------------------------------------------------------------------------
;; ParamSpecs

;; struct GParamSpec { GTypeInstance g_type_instance; const gchar *name;
;;                     GParamFlags flags; GType value_type; GType owner_type;
;;                     gchar *_nick; gchar *_blurb; GData *qdata;
;;                     guint ref_count; guint param_id; }
(def ^:private param-spec-descriptor
  '[:struct [[:g-type-instance [:struct [[:g-class :pointer]]]]
             [:name :pointer] [:flags :uint32]
             [:value-type :size_t] [:owner-type :size_t]
             [:nick :pointer] [:blurb :pointer] [:qdata :pointer]
             [:ref-count :uint32] [:param-id :uint32]]])

(defmacro ^:private param-spec-layout [] `(ffi/layout ~param-spec-descriptor))

(def param-spec (param-spec-layout))

(defmacro ^:private numeric-param-spec
  "The layout of a numeric ParamSpec subclass: the GParamSpec, then
  minimum, maximum and default_value of type `t`, then `more` fields."
  [t & more]
  `(ffi/layout [:struct [[:parent-instance ~param-spec-descriptor]
                         [:minimum ~t] [:maximum ~t] [:default-value ~t]
                         ~@more]]))

(def param-spec-char   (numeric-param-spec :int8))
(def param-spec-uchar  (numeric-param-spec :uint8))
(def param-spec-int    (numeric-param-spec :int32))
(def param-spec-uint   (numeric-param-spec :uint32))
(def param-spec-long   (numeric-param-spec :long))
(def param-spec-ulong  (numeric-param-spec :ulong))
(def param-spec-int64  (numeric-param-spec :int64))
(def param-spec-uint64 (numeric-param-spec :uint64))
(def param-spec-float  (numeric-param-spec :float [:epsilon :float]))
(def param-spec-double (numeric-param-spec :double [:epsilon :double]))

;; struct GParamSpecVariant { GParamSpec parent_instance; GVariantType *type;
;;                            GVariant *default_value; gpointer padding[4]; }
(defmacro ^:private variant-param-spec-layout []
  `(ffi/layout [:struct [[:parent-instance ~param-spec-descriptor]
                         [:type :pointer] [:default-value :pointer]]]))

(def param-spec-variant (variant-param-spec-layout))

(def numeric-param-specs
  "Each of GLib's numeric ParamSpec types, by type name: its layout and the
  type of its minimum and maximum."
  {"GParamChar"   [param-spec-char :int8]     "GParamUChar"  [param-spec-uchar :uint8]
   "GParamInt"    [param-spec-int :int32]     "GParamUInt"   [param-spec-uint :uint32]
   "GParamLong"   [param-spec-long :long]     "GParamULong"  [param-spec-ulong :ulong]
   "GParamInt64"  [param-spec-int64 :int64]   "GParamUInt64" [param-spec-uint64 :uint64]
   "GParamFloat"  [param-spec-float :float]   "GParamDouble" [param-spec-double :double]})

;; ---------------------------------------------------------------------------
;; Offsets, for reads in hot paths (with the type named beside each)

(def instance-class "GTypeInstance.g_class, a :pointer" (ffi/field-offset type-instance :g-class))
(def class-type "GTypeClass.g_type, a :size_t" (ffi/field-offset type-class :g-type))
(def param-spec-flags "GParamSpec.flags, a :uint32" (ffi/field-offset param-spec :flags))
(def param-spec-value-type "GParamSpec.value_type, a :size_t" (ffi/field-offset param-spec :value-type))
(def param-spec-name "GParamSpec.name, a :pointer" (ffi/field-offset param-spec :name))
(def param-spec-owner-type "GParamSpec.owner_type, a :size_t" (ffi/field-offset param-spec :owner-type))
(def param-spec-variant-type "GParamSpecVariant.type, a :pointer (GVariantType*)"
  (ffi/field-offset param-spec-variant :type))
(def value-type "GValue.g_type, a :size_t" (ffi/field-offset value :g-type))
(def object-class-set-property "GObjectClass.set_property, a :pointer"
  (ffi/field-offset object-class :set-property))
(def object-class-get-property "GObjectClass.get_property, a :pointer"
  (ffi/field-offset object-class :get-property))
(def object-class-dispose "GObjectClass.dispose, a :pointer"
  (ffi/field-offset object-class :dispose))

(def param-spec-ranges
  "Where each numeric ParamSpec keeps its minimum and maximum, by type
  name: [type minimum-offset maximum-offset]."
  (into {} (for [[n [layout t]] numeric-param-specs]
             [n [t (ffi/field-offset layout :minimum) (ffi/field-offset layout :maximum)]])))

;; ---------------------------------------------------------------------------
;; Closures, interfaces and GtkBuilderScope (tapi.template)

;; struct GClosure { bit-fields (32 bits); marshal; gpointer data; notifiers; }
(def closure-size "sizeof (GClosure)" 32)
(def closure-data "GClosure.data, a :pointer" 16)

;; struct GSignalQuery { guint signal_id; const gchar *signal_name; GType itype;
;;   GSignalFlags signal_flags; GType return_type; guint n_params;
;;   const GType *param_types; }
(def signal-query
  (ffi/layout [:struct [[:signal-id :uint32] [:signal-name :pointer] [:itype :size_t]
                        [:signal-flags :uint32] [:return-type :size_t] [:n-params :uint32]
                        [:param-types :pointer]]]))

;; struct GTypeInterface { GType g_type; GType g_instance_type; }, at the
;; start of every interface structure: the interface, and the type whose
;; implementation this structure is
(def type-interface (ffi/layout [:struct [[:g-type :size_t] [:g-instance-type :size_t]]]))
(def interface-instance-type "GTypeInterface.g_instance_type, a :size_t"
  (ffi/field-offset type-interface :g-instance-type))

;; struct GListModelInterface { GTypeInterface g_iface; get_item_type;
;;   get_n_items; get_item; }: the functions an implementation must have
(def list-model-interface
  (ffi/layout [:struct [[:g-iface :size_t] [:g-instance-type :size_t] [:get-item-type :pointer]
                        [:get-n-items :pointer] [:get-item :pointer]]]))

;; struct GInterfaceInfo { interface_init; interface_finalize; gpointer interface_data; }
(def interface-info (ffi/layout [:struct [[:init :pointer] [:finalize :pointer] [:data :pointer]]]))

;; struct GtkBuilderScopeInterface { GTypeInterface (two GTypes);
;;   get_type_from_name; get_type_from_function; create_closure; }
(def builder-scope-type-from-name "get_type_from_name, a :pointer" 16)
(def builder-scope-create-closure "create_closure, a :pointer" 32)
