(ns tapi.template
  "The template of a widget class: a UI file (XML, in a GResource) that
  describes the widgets inside each instance. `tapi.class/defclass` takes
  it as :template, :children and :callbacks; this is what stands behind
  them, and programs need not call it.

  In C: gtk_widget_class_set_template_from_resource and
  gtk_widget_class_bind_template_child in class_init,
  gtk_widget_init_template in instance_init.

  A handler is found by the name the UI file gives it through a
  GtkBuilderScope, which answers a GClosure. The scope here is GTK's own
  (GtkBuilderCScope: it finds types) with the handlers looked up in the
  class's :callbacks. One marshaller serves every signal, as the GValues a
  closure is called with say what they hold.

  GTK prints a warning when it cannot build a template and leaves the
  instance empty. So the UI file is checked against the class first, and
  what is wrong is thrown."
  (:require [clojure.string :as str]
            [jolt.ffi :as ffi]
            [tapi.abi :as abi]
            [tapi.callback :as callback]
            [tapi.core :as tapi]
            [tapi.ownership :as own]
            [tapi.value :as value]))

(ffi/defcfn ^:private set-template "gtk_widget_class_set_template_from_resource" [:pointer :string] :void)
(ffi/defcfn ^:private set-scope "gtk_widget_class_set_template_scope" [:pointer :pointer] :void)
(ffi/defcfn ^:private bind-child "gtk_widget_class_bind_template_child_full"
  [:pointer :string :int :ssize_t] :void)
(ffi/defcfn ^:private init-template "gtk_widget_init_template" [:pointer] :void)
(ffi/defcfn ^:private template-child "gtk_widget_get_template_child" [:pointer :size_t :string] :pointer)
(ffi/defcfn ^:private current-object "gtk_builder_get_current_object" [:pointer] :pointer)
(ffi/defcfn ^:private builder-error-quark "gtk_builder_error_quark" [] :uint32)
(ffi/defcfn ^:private scope-get-type "gtk_builder_scope_get_type" [] :size_t)
(ffi/defcfn ^:private cscope-get-type "gtk_builder_cscope_get_type" [] :size_t)

(ffi/defcfn ^:private type-register "g_type_register_static_simple"
  [:size_t :string :uint :pointer :uint :pointer :uint] :size_t)
(ffi/defcfn ^:private type-query "g_type_query" [:size_t :pointer] :void)
(ffi/defcfn ^:private type-is-a "g_type_is_a" [:size_t :size_t] :int)
(ffi/defcfn ^:private type-name-of "g_type_name" [:size_t] :string)
(ffi/defcfn ^:private add-interface "g_type_add_interface_static" [:size_t :size_t :pointer] :void)
(ffi/defcfn ^:private interface-peek "g_type_interface_peek" [:pointer :size_t] :pointer)
(ffi/defcfn ^:private object-new "g_object_new_with_properties" [:size_t :uint :pointer :pointer] :pointer)
(ffi/defcfn ^:private object-unref "g_object_unref" [:pointer] :void)
(ffi/defcfn ^:private watch-closure "g_object_watch_closure" [:pointer :pointer] :void)
(ffi/defcfn ^:private closure-new "g_closure_new_simple" [:uint :pointer] :pointer)
(ffi/defcfn ^:private closure-set-marshal "g_closure_set_marshal" [:pointer :pointer] :void)
(ffi/defcfn ^:private closure-add-finalize "g_closure_add_finalize_notifier"
  [:pointer :pointer :pointer] :void)
(ffi/defcfn ^:private set-error "g_set_error_literal" [:pointer :uint32 :int :string] :void)
(ffi/defcfn ^:private resources-lookup "g_resources_lookup_data" [:string :uint :pointer] :pointer)
(ffi/defcfn ^:private bytes-get-data "g_bytes_get_data" [:pointer :pointer] :pointer)
(ffi/defcfn ^:private bytes-get-size "g_bytes_get_size" [:pointer] :size_t)
(ffi/defcfn ^:private bytes-unref "g_bytes_unref" [:pointer] :void)

(defn- report! [what e]
  (try (@callback/on-error what e) (catch Exception _ nil)))

(defn- bad! [c msg & [data]]
  (throw (ex-info (str (:type-name c) " (" (:template c) "): " msg)
                  (merge {:type :tapi/bad-template :object (:type-name c) :template (:template c)}
                         data))))

(defn- names [ks]
  (if (seq ks) (str/join ", " (sort (map str ks))) "none"))

;; ---------------------------------------------------------------------------
;; Handlers: one GClosure per <signal> of each instance

(defonce ^:private closures (atom {}))   ; GClosure* -> {:class c :name k :swapped? b}

(defn closure-count
  "Number of template closures alive, for diagnostics and tests."
  []
  (count @closures))

(def ^:private value-size (ffi/sizeof abi/value))
;; not bit-fields of gtk4's: GTK_BUILDER_CLOSURE_SWAPPED
(def ^:private swapped-flag 1)

(defonce ^:private marshal
  ;; GClosureMarshal
  (ffi/foreign-callable
   (fn [closure ret n params _hint _data]
     (let [{:keys [class name swapped?]} (get @closures closure)]
       (try
         (let [f    (or (get @(:callbacks class) name)
                        (bad! class (str "no function " name " in :callbacks any more")))
               self (own/acquire (ffi/read closure :pointer abi/closure-data))
               args (mapv #(value/read (+ params (* % value-size))) (range n))
               ;; swapped: the object first, the emitter last
               r    (apply f (if swapped?
                               (-> [self] (into (rest args)) (conj (first args)))
                               (conj args self)))]
           ;; a void signal's return value is NULL, or holds no type
           (when-not (or (ffi/null? ret) (zero? (ffi/read ret :size_t abi/value-type)))
             (value/write! ret r)))
         (catch Exception e (report! (str (:type-name class) " " name) e))))
     nil)
   [:pointer :pointer :uint :pointer :pointer :pointer] :void :collect-safe))

(defonce ^:private closure-finalized
  (ffi/foreign-callable (fn [_ closure] (swap! closures dissoc closure) nil)
                        [:pointer :pointer] :void :collect-safe))

;; ---------------------------------------------------------------------------
;; The scope: one per class, so a name means that class's handler

(defonce ^:private scopes (atom {}))     ; GtkBuilderScope* -> class

(defonce ^:private create-closure
  (ffi/foreign-callable
   (fn [scope builder nm flags object err]
     (let [c (get @scopes scope)
           k (keyword (ffi/ptr->string nm))]
       (try
         (if (get @(:callbacks c) k)
           (let [o (if (ffi/null? object) (current-object builder) object)
                 closure (closure-new abi/closure-size o)]
             (swap! closures assoc closure {:class c :name k
                                            :swapped? (= swapped-flag (bit-and flags swapped-flag))})
             (closure-set-marshal closure marshal)
             (closure-add-finalize closure 0 closure-finalized)
             (when-not (ffi/null? o) (watch-closure o closure))   ; not called once o is disposed
             closure)
           (do (set-error err (builder-error-quark) 0 (str "no handler " k " in :callbacks"))
               0))
         (catch Exception e
           (report! (str (:type-name c) " " k) e)
           (set-error err (builder-error-quark) 0 (ex-message e))
           0))))
   [:pointer :pointer :pointer :int :pointer :pointer] :pointer :collect-safe))

(defonce ^:private init-scope-interface
  ;; GInterfaceInitFunc: the vtable starts as a copy of GtkBuilderCScope's
  (ffi/foreign-callable
   (fn [iface _] (ffi/write iface :pointer create-closure abi/builder-scope-create-closure) nil)
   [:pointer :pointer] :void :collect-safe))

(defonce ^:private scope-type
  (delay
    (let [parent (cscope-get-type)
          q      (ffi/alloc abi/type-query)
          size   (fn [k] (ffi/read q :uint32 (ffi/field-offset abi/type-query k)))
          _      (type-query parent q)
          g      (type-register parent "TapiBuilderScope" (size :class-size) 0 (size :instance-size) 0 0)
          info   (ffi/alloc abi/interface-info)]
      (ffi/write info :pointer init-scope-interface 0)
      (add-interface g (scope-get-type) info)      ; GLib copies info
      (ffi/free info)
      (ffi/free q)
      g)))

(def ^:private call-type-from-name (ffi/pointer-fn [:pointer :pointer :pointer] :size_t))

(defn- type-named
  "The GType GTK finds for `n` in a UI file, or nil."
  [scope n]
  (let [vtable (interface-peek (ffi/read scope :pointer abi/instance-class) (scope-get-type))
        g      (tapi/call-with-cstring n
                 #(call-type-from-name (ffi/read vtable :pointer abi/builder-scope-type-from-name)
                                       scope 0 %))]
    ;; G_TYPE_INVALID is 0
    (when-not (zero? g) g)))

;; ---------------------------------------------------------------------------
;; The UI file, as much of it as the checks need

(defn- xml-of [c]
  (let [err (ffi/alloc :pointer)]
    (try
      (let [b (resources-lookup (:template c) 0 err)]
        (try (tapi/check-error! err)
             (catch Exception _
               (bad! c "there is no such file in the registered resources; see tapi.resource/register!")))
        (try (String. ^bytes (ffi/read-array (bytes-get-data b 0) (bytes-get-size b)) "UTF-8")
             (finally (bytes-unref b))))
      (finally (ffi/free err)))))

(defn parse
  "The elements of UI file text `xml`: [{:tag \"object\" :class \"GtkBox\"
  :id \"box\" ...} ...], with attributes as keys. Public for tests."
  [xml]
  (for [[_ tag attrs] (re-seq #"<([A-Za-z][\w-]*)((?:\s+[\w:.-]+\s*=\s*(?:\"[^\"]*\"|'[^']*'))*)\s*/?>"
                              (str/replace xml #"(?s)<!--.*?-->|<!\[CDATA\[.*?\]\]>" ""))]
    (into {:tag tag}
          (map (fn [[_ k a b]] [(keyword k) (or a b)]))
          (re-seq #"([\w:.-]+)\s*=\s*(?:\"([^\"]*)\"|'([^']*)')" (or attrs "")))))

(defn- check-xml!
  "Throws if the UI file does not fit class `c`."
  [c scope]
  (let [elements (parse (xml-of c))
        template (first (filter #(= "template" (:tag %)) elements))
        by-id    (into {} (keep (fn [e] (when (and (:id e) (#{"object" "menu"} (:tag e))) [(:id e) e]))) elements)
        type-of  (fn [e] (if (= "menu" (:tag e)) "GMenu" (:class e)))]
    (when-not template
      (bad! c "the file has no <template>"))
    (when (not= (:type-name c) (:class template))
      (bad! c (str "the file's <template> is for class " (pr-str (:class template))
                   "; the class's :type-name must be the same")))
    (doseq [n (distinct (keep #(when (= "object" (:tag %)) (:class %)) elements))]
      (when-not (type-named scope n)
        (bad! c (str "the file has an object of class " (pr-str n) ", which is not known."
                     " If it is a class made with defclass, require its namespace or name it in :children")
              {:class n})))
    (doseq [{:keys [tag handler function]} elements
            :let [k (some-> (case tag "signal" handler "closure" function nil) keyword)]
            :when k]
      (when-not (get @(:callbacks c) k)
        (bad! c (str "the file names the handler " (pr-str (name k)) ", which is not in :callbacks"
                     " (they are: " (names (keys @(:callbacks c))) ")")
              {:handler k})))
    (doseq [[k want] (:children c)
            :let [e (get by-id (name k))]]
      (when-not e
        (bad! c (str "the file has no object with id " (pr-str (name k)) ", named in :children"
                     " (ids: " (names (keys by-id)) ")")
              {:child k}))
      (when-let [t (some->> (type-of e) (type-named scope))]
        (when (zero? (type-is-a t want))
          (bad! c (str "child " k " is a " (type-name-of t) " in the file, not a " (type-name-of want))
                {:child k}))))))

;; ---------------------------------------------------------------------------
;; For tapi.class

(defn install!
  "Gives class structure `klass` the template of class `c`, in class_init:
  {:type-name, :template a resource path, :children {key GType},
  :callbacks an atom of {key f}}."
  [klass c]
  (let [scope (object-new @scope-type 0 0 0)]
    (swap! scopes assoc scope c)
    (check-xml! c scope)
    (set-template klass (:template c))
    (set-scope klass scope)                  ; takes a reference, for good
    (object-unref scope)
    (doseq [k (keys (:children c))]
      (bind-child klass (name k) 0 0))))

(defn child
  "The handle of child `k` of the instance at `p`, from the template of
  class `c`; nil once the instance has been disposed."
  [p c k]
  (own/acquire (template-child p (:gtype c) (name k))))

(defn init!
  "Builds the template inside the new instance at `p`, in instance_init."
  [p c]
  (init-template p)
  ;; GTK binds the children last, and stops at the first that fails
  (when (some #(ffi/null? (template-child p (:gtype c) (name %))) (keys (:children c)))
    (bad! c "GTK could not build the template; it printed the reason")))
