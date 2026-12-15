(ns tapi.class
  "GObject classes defined in Clojure, whose state is an atom.

      (class/defclass Todo
        {:properties {:text :string
                      :done {:type :boolean :default false}}})

      (def t (class/new Todo {:text \"Buy milk\"}))
      (swap! (class/state t) assoc :done true)   ; GTK sees notify::done
      (prop/get t :done)                         ; => true
      (list-store/new (class/gtype Todo))

  A class derives from GObject, or from `:parent`, any GObject type that is
  not final (a widget: `{:parent (box/gtype)}`) or a class made here. Many
  GTK widgets are final (GtkLabel, GtkPicture: no public class structure);
  their generated namespaces say so when loaded, and `defclass` refuses
  them. Wrap one in a subclass of GtkBox or GtkWidget instead. Its
  instances are instances of the parent too, so the parent's functions
  take them. `:class-init` runs with the class structure, as class_init
  does in C, for whatever is set on a class (tapi.action/install-class!,
  tapi.signal/new!). `:signals` and `:actions` are shortcuts for those two.

  A class can implement interfaces, each with a function run once with
  the interface's structure, as C's G_IMPLEMENT_INTERFACE and its
  iface_init do. The interface's namespace has an `override-x!` for each
  of its functions:

      (class/defclass Notes
        {:implements {(list-model/gtype)
                      (fn [iface]
                        (doto iface
                          (list-model/override-get-item-type! (fn [_] (class/gtype Note)))
                          (list-model/override-get-n-items! (fn [self] (count (:notes @(class/state self)))))
                          (list-model/override-get-item! (fn [self i] (get (:notes @(class/state self)) i)))))}})

  Tell the views what changed with `(list-model/items-changed! notes
  position removed added)`, after the state has changed.

  A widget class unparents the children its instances still have when they
  are disposed, after the parent class has let go of its own, as C code
  does by hand in dispose. So a child given with `widget/set-parent!`
  needs no cleaning up.

  A widget class can have a template, a UI file in a GResource that says
  what is inside each instance:

      (defn- on-greet [_button self]
        (label/set-label! (:greeting self)
                          (str \"Hello \" (editable/text (:name-entry self)))))

      (class/defclass HelloWindow
        {:parent    (adw-app-window/gtype)
         :type-name \"HelloWindow\"                 ; <template class=\"HelloWindow\">
         :template  \"/org/example/Hello/window.ui\" ; see tapi.resource
         :children  {:name-entry (entry/gtype)     ; <object class=\"GtkEntry\" id=\"name-entry\">
                     :greeting   (label/gtype)}
         :callbacks {:on-greet on-greet}})         ; <signal name=\"clicked\" handler=\"on-greet\"/>

  `(:greeting self)` is that instance's child, and so is `greeting` after
  `{:keys [greeting]} self`; a name not in :children throws. The template
  is built before `new` sets anything. A handler gets C's arguments: the
  emitter, the signal's own, then the instance, which comes first with
  `swapped=\"yes\"`. A UI file that does not fit the class (a handler, an id
  or a class it does not have) makes `new` throw.

  Each instance is a real GObject of a type registered with GLib, so GTK
  can hold it in a list store, bind its properties and watch them. Its
  properties are views onto the keys of one atom:

    - GTK reading a property reads that key of the atom.
    - GTK setting one (prop/set!, a binding) does a swap!.
    - Any swap! that changes a property's key emits notify for it, once.
    - A value that does not suit the property's type is refused at the
      swap!, before GTK sees it.

  The atom may hold more keys than the properties: plain Clojure data that
  GTK never sees.

  The atom lives in the object's handle, as signal handlers do, so a state
  that refers back to its own object (or a handler that captures it) is
  collected with it. While C holds the object (a list store, a binding),
  the handle and so the state stay alive whether Clojure keeps it or not.

  Property types: :string, :boolean, :int, :uint, :int64, :double and
  :object (`:of` a GType or a class from here, default any GObject).
  Property names are GObject's: lowercase letters, digits and -, starting
  with a letter (:done, not :done?). Properties are read-write.

  Instances are made from Clojure (`new`) or by GTK. Change the state on
  GTK's thread: notify handlers run where the swap! runs."
  (:refer-clojure :exclude [instance?])
  (:require [clojure.string :as str]
            [jolt.ffi :as ffi]
            [tapi.abi :as abi]
            [tapi.action :as action]
            [tapi.callback :as callback]
            [tapi.core :as tapi]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.property :as prop]
            [tapi.value :as value]
            [tapi.signal :as signal]
            [tapi.template :as template]
            [tapi.vfunc :as vfunc]))

(ffi/defcfn ^:private type-register "g_type_register_static_simple"
  [:size_t :string :uint :pointer :uint :pointer :uint] :size_t)
(ffi/defcfn ^:private type-query "g_type_query" [:size_t :pointer] :void)
(ffi/defcfn ^:private type-from-name "g_type_from_name" [:string] :size_t)
(ffi/defcfn ^:private type-parent "g_type_parent" [:size_t] :size_t)
(ffi/defcfn ^:private type-is-a "g_type_is_a" [:size_t :size_t] :int)
(ffi/defcfn ^:private type-name-of "g_type_name" [:size_t] :string)
(ffi/defcfn ^:private type-test-flags "g_type_test_flags" [:size_t :uint] :int)
(ffi/defcfn ^:private find-property "g_object_class_find_property" [:pointer :string] :pointer)
(ffi/defcfn ^:private object-get-type "g_object_get_type" [] :size_t)
(ffi/defcfn ^:private initially-unowned-get-type "g_initially_unowned_get_type" [] :size_t)
(ffi/defcfn ^:private object-new "g_object_new_with_properties"
  [:size_t :uint :pointer :pointer] :pointer)
(ffi/defcfn ^:private install-property "g_object_class_install_property"
  [:pointer :uint :pointer] :void)
(ffi/defcfn ^:private notify-by-pspec "g_object_notify_by_pspec" [:pointer :pointer] :void)
(ffi/defcfn ^:private type-fundamental "g_type_fundamental" [:size_t] :size_t)
(ffi/defcfn ^:private add-interface "g_type_add_interface_static" [:size_t :size_t :pointer] :void)
(ffi/defcfn ^:private interface-prerequisites "g_type_interface_prerequisites"
  [:size_t :pointer] :pointer)
(ffi/defcfn ^:private g-free "g_free" [:pointer] :void)
(ffi/defcfn ^:private default-interface-ref "g_type_default_interface_ref" [:size_t] :pointer)
(ffi/defcfn ^:private interface-list-properties "g_object_interface_list_properties"
  [:pointer :pointer] :pointer)
(ffi/defcfn ^:private override-property "g_object_class_override_property"
  [:pointer :uint :string] :void)
(ffi/defcfn ^:private param-spec-default "g_param_spec_get_default_value" [:pointer] :pointer)

(ffi/defcfn ^:private spec-string "g_param_spec_string"
  [:string :string :string :pointer :int] :pointer)
(ffi/defcfn ^:private spec-boolean "g_param_spec_boolean"
  [:string :string :string :int :int] :pointer)
(ffi/defcfn ^:private spec-int "g_param_spec_int"
  [:string :string :string :int :int :int :int] :pointer)
(ffi/defcfn ^:private spec-uint "g_param_spec_uint"
  [:string :string :string :uint :uint :uint :int] :pointer)
(ffi/defcfn ^:private spec-int64 "g_param_spec_int64"
  [:string :string :string :int64 :int64 :int64 :int] :pointer)
(ffi/defcfn ^:private spec-double "g_param_spec_double"
  [:string :string :string :double :double :double :int] :pointer)
(ffi/defcfn ^:private spec-object "g_param_spec_object"
  [:string :string :string :size_t :int] :pointer)

;; GParamFlags: readable | writable, and explicit notify, since the state's
;; watch announces changes itself (GObject would announce every set again)
(def ^:private param-flags (bit-or 1 2 (bit-shift-left 1 30)))

;; ---------------------------------------------------------------------------
;; Property declarations

(def ^:private kinds #{:string :boolean :int :uint :int64 :double :object})

(def ^:private ranges
  {:int    [-2147483648 2147483647]
   :uint   [0 4294967295]
   :int64  [-9223372036854775808 9223372036854775807]
   :double [(- Double/MAX_VALUE) Double/MAX_VALUE]})

(def ^:private zero
  {:string nil :boolean false :int 0 :uint 0 :int64 0 :double 0.0 :object nil})

(defn- bad-declaration! [type-name msg & [data]]
  (throw (ex-info (str "defclass " type-name ": " msg)
                  (merge {:type :tapi/bad-class} data))))

(defn- gtype-of
  "A GType from a number or a class made here."
  [x]
  (if (map? x) (:gtype x) x))

(defn- property
  "A property declaration as a map: `k` its key, `v` a type keyword or a
  map with :type and optionally :default, :min, :max, :of, :doc."
  [type-name k v]
  (let [{t :type :as d} (if (keyword? v) {:type v} v)
        n (when (keyword? k) (name k))]
    (when-not (and n (nil? (namespace k)) (re-matches #"[a-z][a-z0-9-]*" n))
      (bad-declaration! type-name
                        (str "property " (pr-str k) " is not a GObject property name"
                             " (lowercase letters, digits and -, starting with a letter"
                             (when (and n (str/ends-with? n "?")) (str "; :" (subs n 0 (dec (count n))) " would do"))
                             ")")
                        {:property k}))
    (when-not (kinds t)
      (bad-declaration! type-name (str "property " k " has type " (pr-str t)
                                       ", expected one of " (str/join " " (sort kinds)))
                        {:property k}))
    (let [[lo hi] (ranges t)
          lo      (:min d lo)
          hi      (:max d hi)
          dflt    (if (contains? d :default) (:default d) (zero t))]
      (cond-> {:key k :name n :kind t :default dflt :doc (or (:doc d) "")}
        lo         (assoc :min lo :max hi)
        (= :object t) (assoc :of (gtype-of (:of d)))))))

;; ---------------------------------------------------------------------------
;; Values: the validator of each instance's atom

(defn- suits?
  "Whether `x` can be the value of property `p`."
  [{:keys [kind min max of]} x]
  (case kind
    :string  (or (nil? x) (string? x))
    :boolean (boolean? x)
    (:int :uint :int64) (and (integer? x) (<= min x max))
    :double  (and (number? x) (<= min x max))
    :object  (or (nil? x)
                 (and (obj/object? x)
                      (or (nil? of) (not (zero? (type-is-a (obj/instance-gtype (obj/ptr x)) of))))))))

(defn- expected [{:keys [kind min max of]}]
  (case kind
    :string  "a string or nil"
    :boolean "true or false"
    (:int :uint :int64) (str "an integer from " min " to " max)
    :double  (str "a number from " min " to " max)
    :object  (str "a " (if of (type-name-of of) "GObject") " handle or nil")))

(defn- check-value! [type-name p x]
  (if (= :interface (:kind p))
    (value/check! (:value-type p) x
                      (fn [expected & _]
                        (throw (ex-info (str "Cannot set " type-name ":" (:name p) ": expected "
                                             expected ", got " (pr-str x))
                                        {:type :tapi/bad-property-value :object type-name
                                         :property (:key p) :value x}))))
    (when-not (suits? p x)
      (throw (ex-info (str "Cannot set " type-name ":" (:name p) ": expected " (expected p)
                           ", got " (pr-str x))
                      {:type :tapi/bad-property-value :object type-name
                       :property (:key p) :value x})))))

;; ---------------------------------------------------------------------------
;; Registry

(defonce ^:private classes (atom {}))   ; GType -> class

(defn- class-of-type
  "The class made here that GType `g` is, or derives from; nil if none."
  [g]
  (loop [g g]
    (when-not (zero? g)
      (or (get @classes g) (recur (type-parent g))))))

(defn- class-chain
  "Classes made here from `c` up: subclasses first."
  [c]
  (take-while some? (iterate #(class-of-type (type-parent (:gtype %))) c)))

(defn- all-properties
  "The properties instances of `c` keep in their state: those of the
  classes made here it derives from, and of the interfaces they implement."
  [c]
  (mapcat #(concat (:properties %) @(:iface-properties %)) (reverse (class-chain c))))

(defn- report! [what e]
  (try (@callback/on-error what e) (catch Exception _ nil)))

;; ---------------------------------------------------------------------------
;; Instances' state

(defn- new-state
  "The atom of a new instance `p` of class `c`: the defaults, checked on
  every change, and a watch that emits notify for each property whose key
  changed."
  [p c]
  (let [props (vec (all-properties c))
        tn    (:type-name c)
        a     (atom (into {} (map (juxt :key :default)) props))]
    (vfunc/mark! p)
    (set-validator! a (fn [m]
                        (doseq [pr props] (check-value! tn pr (get m (:key pr))))
                        true))
    (add-watch a ::notify
               (fn [_ _ old new]
                 (when-not (identical? old new)
                   (doseq [pr props
                           :when (not= (get old (:key pr)) (get new (:key pr)))]
                     (notify-by-pspec p @(:pspec pr))))))
    a))

(defn state
  "The atom holding the state of `h`, an instance of a class made with
  `defclass`. Its property keys are the object's properties."
  [h]
  (let [c (when (obj/object? h) (class-of-type (obj/instance-gtype (obj/ptr h))))]
    (when-not c
      (throw (ex-info (str "Not an instance of a class defined with defclass: " (pr-str h))
                      {:type :tapi/not-a-clojure-object :value h})))
    (obj/state h #(new-state (obj/ptr h) c))))

;; ---------------------------------------------------------------------------
;; GObject's side: class_init, set_property, get_property

;; Property ids are unique across every class made here, not only within
;; one, as set_property gets an interface property's own ParamSpec, whose
;; owner is the interface: the id alone says which property it is.
(defonce ^:private property-ids (atom {}))   ; id -> property declaration
(defonce ^:private last-property-id (atom 0))

(defn- property-id! [p]
  (let [id (swap! last-property-id inc)]
    (swap! property-ids assoc id p)
    id))

(defn- prop-of [_ps id]
  (get @property-ids id))

(defonce ^:private set-property
  (ffi/foreign-callable
   (fn [o id v ps]
     (try
       (let [h (own/acquire o)
             p (prop-of ps id)]
         (swap! (state h) assoc (:key p) (value/read v)))
       (catch Exception e (report! (str (type-name-of (obj/instance-gtype o)) " set_property") e)))
     nil)
   [:pointer :uint :pointer :pointer] :void :collect-safe))

(defonce ^:private get-property
  (ffi/foreign-callable
   (fn [o id v ps]
     (try
       (let [h (own/acquire o)
             p (prop-of ps id)]
         (value/write! v (get @(state h) (:key p))))
       (catch Exception e (report! (str (type-name-of (obj/instance-gtype o)) " get_property") e)))
     nil)
   [:pointer :uint :pointer :pointer] :void :collect-safe))

;; Children of a widget class. C code unparents them in dispose; here that
;; works on raw pointers, and no dispose of the program's own is offered:
;; a widget is usually disposed because its handle was collected, so its
;; state is gone, and a handle made then would keep the object alive, to be
;; disposed again at the next collection.

(declare widget-type)

(def ^:private call-with-object (ffi/pointer-fn [:pointer] :void))
(def ^:private call-get-object (ffi/pointer-fn [:pointer] :pointer))

(defonce ^:private parent-dispose (atom {}))   ; GType -> the dispose its class replaced

(defonce ^:private child-functions
  (delay {:first-child (ffi/find-symbol "gtk_widget_get_first_child")
          :unparent    (ffi/find-symbol "gtk_widget_unparent")}))

(defn- unparent-children! [o]
  (let [{:keys [first-child unparent]} @child-functions]
    (loop []
      (let [child (call-get-object first-child o)]
        (when-not (ffi/null? child)
          (call-with-object unparent child)
          (recur))))))

(defonce ^:private widget-dispose
  (ffi/foreign-callable
   (fn [o]
     (try
       ;; the class whose dispose this is: the topmost one made here, as
       ;; only that one sets it and those below inherit it
       (let [c (last (class-chain (class-of-type (obj/instance-gtype o))))]
         (call-with-object (get @parent-dispose (:gtype c)) o)
         (unparent-children! o))
       (catch Exception e (report! (str (type-name-of (obj/instance-gtype o)) " dispose") e)))
     nil)
   [:pointer] :void :collect-safe))

(defn- install-dispose!
  "Makes the widget class `klass` of `c` unparent its instances' children
  when they are disposed. A class whose parent was made here has it."
  [klass c]
  (let [w (widget-type)]
    (when (and w
               (not (zero? (type-is-a (:gtype c) w)))
               (nil? (class-of-type (:parent c))))
      (swap! parent-dispose assoc (:gtype c)
             (ffi/read klass :pointer abi/object-class-dispose))
      (ffi/write klass :pointer widget-dispose abi/object-class-dispose))))

(defn- param-spec [{:keys [name kind doc default min max of]}]
  (case kind
    :string  (tapi/call-with-cstring default #(spec-string name name doc % param-flags))
    :boolean (spec-boolean name name doc (tapi/->gboolean default) param-flags)
    :int     (spec-int name name doc min max default param-flags)
    :uint    (spec-uint name name doc min max default param-flags)
    :int64   (spec-int64 name name doc min max default param-flags)
    :double  (spec-double name name doc (double min) (double max) (double default) param-flags)
    :object  (spec-object name name doc (or of (object-get-type)) param-flags)))

(defn- interface-properties
  "[name ParamSpec] of each property of interface `it`."
  [it]
  (let [n (ffi/alloc :uint32)]
    (try
      (let [ps (interface-list-properties (default-interface-ref it) n)
            k  (ffi/read n :uint32)]
        (try (vec (for [i (range k)
                        :let [p (ffi/read ps :pointer (* i (ffi/sizeof :pointer)))]]
                    [(ffi/ptr->string (ffi/read p :pointer abi/param-spec-name)) p]))
             (finally (g-free ps))))
      (finally (ffi/free n)))))

(defn- install-interface-properties!
  "Gives class `c` the properties of the interfaces it implements that its
  parent does not have already, as C does with
  g_object_class_override_property: keys of the state, of the interface's
  type and default."
  [klass c]
  (let [added (for [it (:interfaces c)
                    [n ps] (interface-properties it)
                    :when (ffi/null? (find-property klass n))]
                (let [p {:key        (keyword n)
                         :name       n
                         :kind       :interface
                         :value-type (ffi/read ps :size_t abi/param-spec-value-type)
                         :default    (value/read (param-spec-default ps))
                         :pspec      (atom nil)}]
                  (override-property klass (property-id! p) n)
                  (reset! (:pspec p) (find-property klass n))
                  p))]
    (reset! (:iface-properties c) (vec added))))

(defn- init-class!
  "GObject's class_init: our set_property and get_property, a widget's
  dispose, a ParamSpec per property (ids from property-id!), the
  interfaces' properties, then the class's own
  :class-init. The parent's class_init has run already: GLib copied its
  class structure into ours, so what we do not set stays the parent's."
  [klass c]
  (let [tn (:type-name c)]
    (doseq [p (:properties c)]
      (when-not (ffi/null? (find-property klass (:name p)))
        (bad-declaration! tn (str "property " (:key p) " is a property of "
                                  (type-name-of (:parent c)) " already")
                          {:property (:key p)})))
    ;; the value comes before the offset in ffi/write
    (ffi/write klass :pointer set-property abi/object-class-set-property)
    (ffi/write klass :pointer get-property abi/object-class-get-property)
    (install-dispose! klass c)
    (doseq [p (:properties c)]
      (let [ps (param-spec p)]
        (reset! (:pspec p) ps)
        (install-property klass (property-id! p) ps)))
    (install-interface-properties! klass c)
    (when (:template c)
      (template/install! klass c))
    (when-let [f (:class-init c)]
      (f klass))))

;; What went wrong in the templates of the instances `new` is making, the
;; widgets inside included. Nothing can be thrown through C.
(def ^:private ^:dynamic *template-errors* nil)

(defonce ^:private instance-init
  ;; GInstanceInitFunc, for classes with a template. The instance's class is
  ;; the one whose instance_init this is; `klass` the one being made.
  (ffi/foreign-callable
   (fn [o klass]
     (let [c (get @classes (obj/current-gtype o))]
       (when-not @(:init-error c)
         (swap! obj/initializing assoc o (ffi/read klass :size_t abi/class-type))
         (try (template/init! o c)
              (catch Exception e
                (if *template-errors*
                  (swap! *template-errors* conj e)
                  (report! (str (:type-name c) " template") e)))
              (finally (swap! obj/initializing dissoc o)))))
     nil)
   [:pointer :pointer] :void :collect-safe))

;; Interfaces. GLib calls one init function per interface a class
;; implements, after class_init, with the interface's structure, which
;; says which interface it is and for which type.

(def ^:private required-functions
  "Interfaces whose functions C calls without checking they are set, by
  type name: [name offset] of each. Kept by hand."
  {"GListModel" [["get_item_type" (ffi/field-offset abi/list-model-interface :get-item-type)]
                 ["get_n_items" (ffi/field-offset abi/list-model-interface :get-n-items)]
                 ["get_item" (ffi/field-offset abi/list-model-interface :get-item)]]})

(defn- check-required! [iface it]
  (when-let [fs (required-functions (type-name-of it))]
    (when-let [missing (seq (for [[n off] fs :when (ffi/null? (ffi/read iface :pointer off))] n))]
      (throw (ex-info (str "a " (type-name-of it) " must have "
                           (str/join ", " (map first fs)) "; this one has no "
                           (str/join ", " missing)
                           " (override them in the function :implements gives "
                           (type-name-of it) ")")
                      {:type :tapi/bad-class :interface (type-name-of it)
                       :missing (vec missing)})))))

(defonce ^:private iface-init
  ;; GInterfaceInitFunc
  (ffi/foreign-callable
   (fn [iface _]
     (let [it (ffi/read iface :size_t abi/class-type)
           c  (get @classes (ffi/read iface :size_t abi/interface-instance-type))]
       (when-not @(:init-error c)
         (try (when-let [f (get (:implements c) it)] (f iface))
              (check-required! iface it)
              (catch Exception e
                ;; GLib has made the class regardless: every new throws this
                (reset! (:init-error c) e)
                (report! (str (:type-name c) " " (type-name-of it) " init") e)))))
     nil)
   [:pointer :pointer] :void :collect-safe))

(defn- prerequisites
  "The types interface `it` requires of a type implementing it."
  [it]
  (let [n (ffi/alloc :uint32)]
    (try
      (let [p (interface-prerequisites it n)
            k (ffi/read n :uint32)]
        (try (vec (for [i (range k)] (ffi/read p :size_t (* i (ffi/sizeof :size_t)))))
             (finally (g-free p))))
      (finally (ffi/free n)))))

(def ^:private g-type-interface 8)   ; G_TYPE_INTERFACE

(declare interface-properties)

(defn- implements-option
  "The :implements of `opts`, checked: {interface GType -> function or nil}.
  `props` are the class's own property declarations."
  [type-name parent impl props]
  (when-not (or (nil? impl)
                (and (map? impl)
                     (every? (fn [[k v]] (and (pos-int? k) (or (nil? v) (fn? v) (var? v)))) impl)))
    (bad-declaration! type-name (str ":implements must be a map of interface GType -> (fn [iface] ...)"
                                     " or nil, {(list-model/gtype) init}, got " (pr-str impl))))
  (doseq [it (keys impl)]
    (when-not (= g-type-interface (type-fundamental it))
      (bad-declaration! type-name (str ":implements " (type-name-of it) ", which is not an interface"))))
  (doseq [it (keys impl), pre (prerequisites it)
          :when (and (zero? (type-is-a parent pre)) (not (contains? impl pre)))]
    (bad-declaration! type-name (str (type-name-of it) " can only be implemented by a "
                                     (type-name-of pre) "; :parent " (type-name-of parent)
                                     " is not one"
                                     (when (= g-type-interface (type-fundamental pre))
                                       (str " and " (type-name-of pre) " is not in :implements")))))
  (let [own (set (map :name props))]
    (doseq [it (keys impl), [n _] (interface-properties it)
            :when (own n)]
      (bad-declaration! type-name (str "property :" n " is " (type-name-of it) "'s, which the class has"
                                       " through :implements; leave it out of :properties")
                        {:property (keyword n)})))
  (or impl {}))

(defonce ^:private class-init
  (ffi/foreign-callable
   (fn [klass _]
     (let [c (get @classes (ffi/read klass :size_t abi/class-type))]
       (try (init-class! klass c)
            (catch Exception e
              ;; GLib has made the class regardless: every new throws this
              (reset! (:init-error c) e)
              (report! (str (:type-name c) " class_init") e))))
     nil)
   [:pointer :pointer] :void :collect-safe))

;; ---------------------------------------------------------------------------
;; API

(defn- same-shape? [a b]
  (and (= (:parent a) (:parent b))
       (= (:signals a) (:signals b))
       (= (:interfaces a) (:interfaces b))
       (= (map #(dissoc % :pspec) (:properties a)) (map #(dissoc % :pspec) (:properties b)))))

;; GTypeFlags
(def ^:private flag-final (bit-shift-left 1 6))

(defn- parent-type
  "The GType to derive from: `x` a GType or a class made here; GObject when
  nil. Throws for a type that is not a GObject or that cannot be derived."
  [type-name x]
  (let [g (if (nil? x) (object-get-type) (gtype-of x))]
    (when-not (and (integer? g) (pos? g))
      (bad-declaration! type-name (str ":parent must be a GType or a class made with defclass, got "
                                       (pr-str x))))
    (when (zero? (type-is-a g (object-get-type)))
      (bad-declaration! type-name (str ":parent " (type-name-of g) " is not a GObject type")))
    (when (or (not (zero? (type-test-flags g flag-final)))
              (obj/final-type? (keyword (type-name-of g))))
      (bad-declaration! type-name (str ":parent " (type-name-of g)
                                       " is a final type, which cannot be derived from"
                                       " (its library gives it no public class structure)")))
    g))

;; Options only a widget class can take, checked against :parent when the
;; class is defined, not when GLib first runs class_init. GTK is found at
;; run time, so tapi.class works without it.
(def ^:private widget-only #{:actions :template})

(def ^:private call-get-type (ffi/pointer-fn [] :size_t))
(defonce ^:private widget-type-found (atom nil))
(defn- widget-type
  "GtkWidget's GType, or nil while GTK is not loaded (not remembered: it
  may be loaded later)."
  []
  (or @widget-type-found
      (when-let [t (ffi/find-symbol "gtk_widget_get_type")]
        (reset! widget-type-found (call-get-type t)))))

(defn- check-widget-only! [type-name parent opts]
  (when-let [ks (seq (filter #(not-empty (get opts %)) (sort widget-only)))]
    (let [w (widget-type)]
      (when-not (and w (not (zero? (type-is-a parent w))))
        (bad-declaration! type-name
                          (str (str/join " " ks) " needs a widget class: :parent "
                               (type-name-of parent) " is not a GtkWidget"))))))

(defn- class-init-fn
  "The class's :class-init, after making its :signals through
  tapi.signal/new! and installing its :actions through
  tapi.action/install-class!. A plain reference, not a lookup by name at
  run time: `jolt build --closed-world` can only drop unused code when it
  can see every call."
  [{:keys [signals actions class-init]}]
  (if (and (empty? signals) (empty? actions))
    class-init
    (fn [klass]
      (doseq [[nm spec] signals]
        (signal/new! klass nm spec))
      (doseq [[prefix as] actions]
        (action/install-class! klass prefix as))
      (when class-init (class-init klass)))))

(defn- named-map
  "Option `k` of a template class: a map with simple keywords as keys and
  values `ok?` accepts."
  [type-name opts k ok? what]
  (let [m (get opts k)]
    (when-not (and (or (nil? m) (map? m))
                   (every? (fn [[n v]] (and (keyword? n) (nil? (namespace n)) (ok? v))) m))
      (bad-declaration! type-name (str k " must be a map of keyword -> " what ", got " (pr-str m))))
    (when (and (seq m) (nil? (:template opts)))
      (bad-declaration! type-name (str k " needs a :template")))
    (or m {})))

(defn- template-options
  "The :template, :children and :callbacks of `opts`, checked."
  [type-name opts]
  (when-let [t (:template opts)]
    (when-not (and (string? t) (str/starts-with? t "/"))
      (bad-declaration! type-name (str ":template must be the path of a UI file in a GResource, "
                                       "\"/org/example/window.ui\", got " (pr-str t)))))
  (let [children  (named-map type-name opts :children #(pos-int? (gtype-of %))
                             "GType or class ((label/gtype))")
        callbacks (named-map type-name opts :callbacks #(or (fn? %) (var? %)) "function")]
    {:template  (:template opts)
     :children  (update-vals children gtype-of)
     :callbacks callbacks}))

(defn register!
  "Registers the GObject type `type-name` with `opts` (as `defclass` takes
  them), once per process, and answers the class. `defclass` calls this.
  Registering the same name again with the same parent and properties
  (reloading a namespace) answers the class already registered, with its
  :callbacks replaced; its :class-init and template stay the ones GLib has."
  [type-name {:keys [properties parent] :as opts}]
  (when-not (re-matches #"[A-Za-z_][A-Za-z0-9_+-]{2,}" type-name)
    (bad-declaration! type-name "not a GType name (letters, digits, _ + -, at least 3)"))
  (when-let [bad (seq (remove #{:properties :parent :class-init :signals :actions :implements :type-name :doc
                                   :template :children :callbacks} (keys opts)))]
    (bad-declaration! type-name (str "unknown options " (str/join " " bad))))
  (when-let [s (:signals opts)]
    (when-not (and (map? s) (every? map? (vals s)))
      (bad-declaration! type-name (str ":signals must be a map of name -> spec,"
                                       " {:saved {:args [:string]}}, got " (pr-str s)))))
  (when-not (or (nil? (:class-init opts)) (fn? (:class-init opts)))
    (bad-declaration! type-name (str ":class-init must be a function of the class, got "
                                     (pr-str (:class-init opts)))))
  (when-let [a (:actions opts)]
    (when-not (and (map? a) (every? map? (vals a)))
      (bad-declaration! type-name (str ":actions must be a map of prefix -> actions,"
                                       " {:todo {:delete f}}, got " (pr-str a)))))
  (let [props (mapv #(assoc (property type-name (key %) (val %)) :pspec (atom nil))
                    properties)
        want  {:type-name type-name :properties props
               :parent (parent-type type-name parent) :signals (:signals opts)}
        templ (template-options type-name opts)
        impl  (implements-option type-name (:parent want) (:implements opts) props)
        want  (assoc want :interfaces (set (keys impl)))
        g     (type-from-name type-name)]
    (check-widget-only! type-name (:parent want) opts)
    (if-not (zero? g)
      (let [c (get @classes g)]
        (cond
          (nil? c) (bad-declaration! type-name "a GType of that name exists already, not made here")
          (same-shape? c want) (do (reset! (:callbacks c) (:callbacks templ)) c)
          :else (bad-declaration! type-name
                                  "registered already with another parent, other properties, signals or interfaces; GLib cannot change a type, restart to redefine it")))
      (let [parent (:parent want)
            q      (ffi/alloc abi/type-query)
            _      (type-query parent q)
            csize  (ffi/read q :uint32 (ffi/field-offset abi/type-query :class-size))
            isize  (ffi/read q :uint32 (ffi/field-offset abi/type-query :instance-size))
            _      (ffi/free q)
            g      (type-register parent type-name csize class-init isize
                                  (if (:template templ) instance-init 0) 0)
            c      (assoc want :template (:template templ) :children (:children templ)
                               :callbacks (atom (:callbacks templ)) :implements impl
                               :iface-properties (atom [])
                               :gtype g :class-init (class-init-fn opts) :init-error (atom nil))]
        (when (zero? g)
          (bad-declaration! type-name "GLib refused to register the type"))
        (swap! classes assoc g c)
        ;; as G_IMPLEMENT_INTERFACE does, before the class is first used.
        ;; The info is GLib's from here on: never freed.
        (doseq [it (keys impl)]
          (let [info (ffi/alloc abi/interface-info)]
            (ffi/write info :pointer iface-init (ffi/field-offset abi/interface-info :init))
            (add-interface g it info)))
        c))))

(defn- default-type-name
  "my.app/Todo -> MyAppTodo"
  [ns-sym sym]
  (str (str/join (map str/capitalize (str/split (str ns-sym) #"[.\-_]+"))) sym))

(defmacro defclass
  "Defines `name` as a GObject class whose instances keep their state in an
  atom (see the namespace doc). `opts`:

      :properties  {key type-or-map}, as in the namespace doc
      :parent      the type to derive from: a GType ((box/gtype)) or a class
                   made here; GObject by default
      :class-init  (fn [klass] ...), run once with a pointer to the class
                   structure, when GLib first needs the class (C's
                   class_init), after the properties are installed
      :implements  {interface init}: the interfaces the class implements,
                   each with its function (fn [iface] ...), run once with
                   the interface's structure (C's my_iface_init), or nil
                   when there is nothing to set: {(orientable/gtype) nil}
      :signals     {name spec}: signals of the class, made before :actions
                   and :class-init. A shortcut for
                   (tapi.signal/new! klass name spec), which says what a
                   spec may be: {:saved {:args [:string]}}
      :actions     {prefix actions}: class actions of a widget class,
                   installed before :class-init runs; refused here when
                   :parent is not a GtkWidget. A shortcut for
                   (tapi.action/install-class! klass prefix actions), which
                   says what actions may be
      :template    the path of a UI file in a registered GResource, whose
                   <template> is of this class; a widget class only
      :children    {name type}: objects of the template to have as
                   `(:name self)`, the name being the object's id. A type
                   as for :parent; the UI file must agree
      :callbacks   {name function}: the handlers the UI file names
      :type-name   the GType name, by default the namespace and `name` in
                   CamelCase (todo/Todo -> TodoTodo)"
  [name & [doc-or-opts opts]]
  (let [[doc opts] (if (string? doc-or-opts) [doc-or-opts opts] [nil doc-or-opts])
        tn         (or (:type-name opts) (default-type-name (ns-name *ns*) name))]
    `(def ~(vary-meta name assoc :doc (or doc (str "GObject class " tn ".")))
       (register! ~tn ~(dissoc (or opts {}) :type-name)))))

(defn gtype
  "The GType of class `c`, for functions that take one:
  (list-store/new (class/gtype Todo))."
  [c]
  (:gtype c))

(defn new
  "A new instance of class `c`, its properties set from `init` (a map). Keys
  that are the class's own properties go into the state; any other is set
  as a property of the parent (`prop/set!`, in the map's order)."
  ([c] (tapi.class/new c nil))   ; unqualified, new is the special form
  ([c init]
   (let [errors (atom [])
         p     (binding [*template-errors* errors] (object-new (:gtype c) 0 0 0))
         ;; after the first object, which initializes the class and so
         ;; the interfaces' properties
         known (set (map :key (all-properties c)))
         ;; a floating object (a widget) is ours to sink, as a constructor's
         ;; is; a handle made for it while C made it (a vfunc, a property
         ;; set) took a plain reference and left the floating one for this
         ;; (own/sink). Only C code that parented it already sank it, and
         ;; then it is borrowed.
         h     (if (zero? (type-is-a (:gtype c) (initially-unowned-get-type)))
                 (own/adopt p)
                 (own/sink p))
         _     (vfunc/mark! (obj/ptr h))
         _     (when-let [e @(:init-error c)]
                 (throw (ex-info (str (:type-name c) " could not be initialized: " (ex-message e))
                                 {:type :tapi/bad-class :object (:type-name c)} e)))
         _     (when-let [e (first @errors)] (throw e))
         [own other] ((juxt filter remove) (comp known key) init)]
     (when (seq own) (swap! (state h) merge (into {} own)))
     (doseq [[k v] other] (prop/set! h k v))
     h)))

(defn instance?
  "True if `x` is a handle of an instance of class `c` (or a subclass)."
  [c x]
  (and (obj/object? x)
       (not (zero? (type-is-a (obj/instance-gtype (obj/ptr x)) (:gtype c))))))

;; ---------------------------------------------------------------------------
;; Template children: (:greeting self)

(defn- find-child [h k not-found throw?]
  (let [chain (some-> (class-of-type (obj/instance-gtype (obj/ptr h))) class-chain)
        c     (first (filter #(contains? (:children %) k) chain))]
    (cond
      c      (template/child (obj/ptr h) c k)
      throw? (let [ks (mapcat (comp keys :children) chain)]
               (throw (ex-info (str (obj/type-name h) " has no child " (pr-str k)
                                    (if (seq ks)
                                      (str "; its :children are " (str/join ", " (sort ks)))
                                      " (only a class with a :template has children by name)"))
                               {:type :tapi/no-child :object (obj/type-name h) :child k})))
      :else  not-found)))

(reset! obj/find-child find-child)
