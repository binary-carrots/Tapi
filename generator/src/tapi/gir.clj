(ns tapi.gir
  "Reads a .gir file into plain Clojure data.

  This namespace is the front half of the binding generator. It knows the
  GIR schema, and nothing about Jolt's FFI or Clojure code generation, so its
  output is easy to inspect at the REPL and to test.

  Shape of a parsed namespace:

      {:name \"Gtk\" :version \"4.0\"
       :shared-libraries [\"libgtk-4.so.1\"]
       :identifier-prefixes [\"Gtk\"] :symbol-prefixes [\"gtk\"]
       :includes [{:name \"Gdk\" :version \"4.0\"} ...]
       :classes [...] :interfaces [...] :records [...] :unions [...]
       :enums [...] :bitfields [...]
       :functions [...] :callbacks [...] :constants [...] :aliases [...]}

  A callable (constructor, method, function, virtual method, callback):

      {:kind :method :name \"set_title\" :c-name \"gtk_window_set_title\"
       :throws? false :deprecated? false :introspectable? true
       :getter-of \"title\"        ; a property getter (glib:get-property) only
       :return {:type T :transfer :none :nullable? false}
       :instance {...}            ; methods only
       :params [{:name \"title\" :direction :in :transfer :none
                 :nullable? true :optional? false :caller-allocates? false
                 :closure nil :destroy nil :scope nil :type T} ...]}

  A record or union has :fields, in C order:

      {:name \"red\" :readable? true :writable? true :private? false
       :type T}                                ; or :callback? true, a function pointer
      {:name \"flags\" ... :bits 3 :type T}     ; a C bitfield
      {:name \"u\" :nested {:kind :union :fields [...]}}   ; anonymous, inline

  A type T is one of
      {:name \"utf8\" :c-type \"const gchar*\"}
      {:name \"GLib.List\" :c-type \"GList*\" :params [T]}
      {:array? true :c-type ... :zero-terminated? true :length 2 :fixed-size nil :elem T}
      {:varargs? true}"
  (:require [tapi.xml :as xml]
            [clojure.string :as str]))

(def ^:private skip-tags
  "Tags we never read. Dropping them at parse time saves most of the work."
  #{"doc" "doc-version" "doc-stability" "doc-struct" "annotation"})

;; ---------------------------------------------------------------------------
;; Small helpers

(defn- children [el tag]
  (filterv #(= tag (:tag %)) (:content el)))

(defn- child [el tag]
  (first (children el tag)))

(defn- attrs [el] (:attrs el))

(defn- flag
  "A boolean XML attribute. GIR writes \"1\" / \"0\"."
  ([el k] (= "1" (get (attrs el) k)))
  ([el k default]
   (if-let [v (get (attrs el) k)] (= "1" v) default)))

(defn- int-attr [el k]
  (when-let [v (get (attrs el) k)]
    (Integer/parseInt v)))

(defn- kw-attr [el k default]
  (keyword (get (attrs el) k default)))

(defn- split-list
  "GIR lists prefixes and libraries as comma-separated strings."
  [s]
  (if (str/blank? s) [] (mapv str/trim (str/split s #","))))

;; ---------------------------------------------------------------------------
;; Deprecation

(defn- with-deprecation
  "`m`, the parsed element `el`, with :deprecated-version (\"4.10\") and
  :deprecated-doc (the <doc-deprecated> text, what to use instead) when GIR
  records them."
  [m el]
  (let [v   (:deprecated-version (attrs el))
        doc (some->> (child el :doc-deprecated) :content (filter string?) (apply str)
                     str/trim not-empty)]
    (cond-> m
      v   (assoc :deprecated-version v)
      doc (assoc :deprecated-doc doc))))

;; ---------------------------------------------------------------------------
;; Types

(declare parse-type parse-fields)

(defn- type-element
  "The <type>, <array> or <varargs> child of a parameter, return value,
  property or field."
  [el]
  (or (child el :type)
      (child el :array)
      (child el :varargs)))

(defn- parse-type [el]
  (case (:tag el)
    :varargs
    {:varargs? true}

    :array
    {:array?           true
     :c-type           (:c:type (attrs el))
     :zero-terminated? (flag el :zero-terminated true)
     :length           (int-attr el :length)
     :fixed-size       (int-attr el :fixed-size)
     ;; a GLib.ByteArray, Array or PtrArray: a struct, not a plain C array
     :garray           (:name (attrs el))
     :elem             (some-> (type-element el) parse-type)}

    :type
    (let [inner (children el :type)]
      (cond-> {:name   (:name (attrs el))
               :c-type (:c:type (attrs el))}
        (seq inner) (assoc :params (mapv parse-type inner))))))

(defn- parse-return [el]
  (when-let [rv (child el :return-value)]
    {:type      (some-> (type-element rv) parse-type)
     :transfer  (kw-attr rv :transfer-ownership "none")
     :nullable? (or (flag rv :nullable) (flag rv :allow-none))
     :skip?     (flag rv :skip)}))

;; ---------------------------------------------------------------------------
;; Callables

(defn- parse-param [el]
  {:name              (:name (attrs el))
   :direction         (kw-attr el :direction "in")
   :transfer          (kw-attr el :transfer-ownership "none")
   :nullable?         (or (flag el :nullable) (flag el :allow-none))
   :optional?         (flag el :optional)
   :caller-allocates? (flag el :caller-allocates)
   :closure           (int-attr el :closure)
   :destroy           (int-attr el :destroy)
   :scope             (some-> (:scope (attrs el)) keyword)
   :type              (some-> (type-element el) parse-type)})

(defn- parse-callable
  "`kind` is :constructor :method :function :virtual :callback or :signal."
  [el kind]
  (let [a      (attrs el)
        params (child el :parameters)]
    (cond-> {:kind            kind
             :name            (:name a)
             :c-name          (or (:c:identifier a) (:c:type a))
             :throws?         (flag el :throws)
             :deprecated?     (flag el :deprecated)
             :introspectable? (flag el :introspectable true)
             :return          (parse-return el)
             :params          (mapv parse-param (children params :parameter))}
      (child el :source-position)
      (assoc :source-file (:filename (attrs (child el :source-position))))
      true               (with-deprecation el)
      (:shadowed-by a)   (assoc :shadowed-by (:shadowed-by a))
      (:shadows a)       (assoc :shadows (:shadows a))
      (:moved-to a)      (assoc :moved-to (:moved-to a))
      (:glib:get-property a) (assoc :getter-of (:glib:get-property a))
      (child params :instance-parameter)
      (assoc :instance (parse-param (child params :instance-parameter)))
      (= kind :signal)
      (assoc :when (kw-attr el :when "last")
             :detailed? (flag el :detailed)
             :action? (flag el :action)))))

(defn- parse-callables [el tag kind]
  (mapv #(parse-callable % kind) (children el tag)))

;; ---------------------------------------------------------------------------
;; Properties, fields

(defn- parse-property [el]
  (let [a (attrs el)]
    (with-deprecation
     {:name           (:name a)
      :introspectable? (flag el :introspectable true)
      :readable?      (flag el :readable true)
      :writable?      (flag el :writable false)
      :construct?     (flag el :construct)
      :construct-only? (flag el :construct-only)
      :deprecated?    (flag el :deprecated)
      :transfer       (kw-attr el :transfer-ownership "none")
      :type           (some-> (type-element el) parse-type)}
     el)))

(defn- parse-field
  "A <field>, or an anonymous <union> or <record> nested among a record's
  fields, which GIR writes in C order. A nested one carries :nested, its
  kind and fields; a function pointer carries :callback? instead of :type."
  [el]
  (let [a (attrs el)]
    (case (:tag el)
      (:union :record)
      {:name   (:name a)
       :nested {:kind   (if (= :union (:tag el)) :union :record)
                :fields (parse-fields el)}}

      :field
      (cond-> {:name      (:name a)
               :readable? (flag el :readable true)
               :writable? (flag el :writable false)
               :private?  (flag el :private)}
        (int-attr el :bits)  (assoc :bits (int-attr el :bits))
        (child el :callback) (assoc :callback? true)
        (type-element el)    (assoc :type (parse-type (type-element el)))))))

(defn- parse-fields [el]
  (into [] (comp (filter #(#{:field :union :record} (:tag %)))
                 (map parse-field))
        (:content el)))

(defn- parse-member [el]
  (let [a (attrs el)]
    {:name         (:name a)
     :value        (:value a)
     :c-identifier (:c:identifier a)
     :nick         (:glib:nick a)}))

;; ---------------------------------------------------------------------------
;; Types of types

(defn- parse-object
  "Shared by <class> and <interface>."
  [el kind]
  (let [a (attrs el)]
    (with-deprecation
     {:kind            kind
      :name            (:name a)
      :c-type          (:c:type a)
      :symbol-prefix   (:c:symbol-prefix a)
      :parent          (:parent a)
      :type-name       (:glib:type-name a)
      :get-type        (:glib:get-type a)
      :type-struct     (:glib:type-struct a)
      :abstract?       (flag el :abstract)
      :final?          (flag el :final)
      :fundamental?    (flag el :glib:fundamental)
      :ref-func        (:glib:ref-func a)
      :deprecated?     (flag el :deprecated)
      :implements      (mapv (comp :name attrs) (children el :implements))
      :prerequisites   (mapv (comp :name attrs) (children el :prerequisite))
      :constructors    (parse-callables el :constructor :constructor)
      :methods         (parse-callables el :method :method)
      :functions       (parse-callables el :function :function)
      :virtual-methods (parse-callables el :virtual-method :virtual)
      :signals         (parse-callables el :glib:signal :signal)
      :properties      (mapv parse-property (children el :property))
      :fields          (parse-fields el)}
     el)))

(defn- parse-record [el]
  (let [a (attrs el)]
    (with-deprecation
     {:kind          :record
      :name          (:name a)
      :c-type        (:c:type a)
      :symbol-prefix (:c:symbol-prefix a)
      :get-type      (:glib:get-type a)
      :type-name     (:glib:type-name a)
      :disguised?    (flag el :disguised)
      :opaque?       (flag el :opaque)
      :class-struct-for (:glib:is-gtype-struct-for a)
      :deprecated?   (flag el :deprecated)
      :fields        (parse-fields el)
      :constructors  (parse-callables el :constructor :constructor)
      :methods       (parse-callables el :method :method)
      :functions     (parse-callables el :function :function)}
     el)))

(defn- parse-union [el]
  (let [a (attrs el)]
    (with-deprecation
     {:kind          :union
      :name          (:name a)
      :c-type        (:c:type a)
      :symbol-prefix (:c:symbol-prefix a)
      :get-type      (:glib:get-type a)
      :type-name     (:glib:type-name a)
      :deprecated?   (flag el :deprecated)
      :fields        (parse-fields el)
      :constructors  (parse-callables el :constructor :constructor)
      :methods       (parse-callables el :method :method)
      :functions     (parse-callables el :function :function)}
     el)))

(defn- parse-enum [el kind]
  (let [a (attrs el)]
    (with-deprecation
     {:kind      kind
      :name      (:name a)
      :c-type    (:c:type a)
      :get-type  (:glib:get-type a)
      :type-name (:glib:type-name a)
      :error-domain (:glib:error-domain a)
      :deprecated? (flag el :deprecated)
      :members   (mapv parse-member (children el :member))
      :functions (parse-callables el :function :function)}
     el)))

(defn- parse-constant [el]
  (let [a (attrs el)]
    {:name   (:name a)
     :c-type (:c:type a)
     :value  (:value a)
     :type   (some-> (type-element el) parse-type)}))

(defn- parse-alias [el]
  {:name   (:name (attrs el))
   :c-type (:c:type (attrs el))
   :type   (some-> (type-element el) parse-type)})

;; ---------------------------------------------------------------------------
;; Namespace and file

(defn- parse-namespace [repo]
  (let [ns-el (child repo :namespace)
        a     (attrs ns-el)]
    {:name                (:name a)
     :version             (:version a)
     :shared-libraries    (split-list (:shared-library a))
     :identifier-prefixes (split-list (:c:identifier-prefixes a))
     :symbol-prefixes     (split-list (:c:symbol-prefixes a))
     :includes            (mapv (fn [el] {:name (:name (attrs el))
                                          :version (:version (attrs el))})
                                (children repo :include))
     :packages            (mapv #(:name (attrs %)) (children repo :package))
     :classes     (mapv #(parse-object % :class) (children ns-el :class))
     :interfaces  (mapv #(parse-object % :interface) (children ns-el :interface))
     :records     (mapv parse-record (children ns-el :record))
     :unions      (mapv parse-union (children ns-el :union))
     :enums       (mapv #(parse-enum % :enum) (children ns-el :enumeration))
     :bitfields   (mapv #(parse-enum % :bitfield) (children ns-el :bitfield))
     :functions   (parse-callables ns-el :function :function)
     :callbacks   (parse-callables ns-el :callback :callback)
     :constants   (mapv parse-constant (children ns-el :constant))
     :aliases     (mapv parse-alias (children ns-el :alias))}))

(defn parse-string
  "Parses GIR XML text into a namespace map."
  [s]
  (parse-namespace (xml/parse s {:skip-tags skip-tags})))

(defn parse-file
  "Parses a .gir file into a namespace map."
  [path]
  (parse-string (slurp path)))

;; ---------------------------------------------------------------------------
;; Lookups

(defn all-types
  "Every named type in the namespace: classes, interfaces, records, unions,
  enums, bitfields."
  [gir]
  (concat (:classes gir) (:interfaces gir) (:records gir) (:unions gir)
          (:enums gir) (:bitfields gir)))

(defn find-type
  "Finds a type by its unqualified GIR name, e.g. \"Window\"."
  [gir type-name]
  (first (filter #(= type-name (:name %)) (all-types gir))))

(defn type-index
  "Map of type name -> type, for repeated lookups."
  [gir]
  (into {} (map (juxt :name identity)) (all-types gir)))

(defn parent-chain
  "Names of the parent chain of a class, nearest first. Names from other
  namespaces are qualified (\"GObject.InitiallyUnowned\"), so a lookup across
  namespaces needs the other namespace's index too."
  [index type-name]
  (loop [n type-name
         out []]
    (if-let [parent (:parent (get index n))]
      (recur parent (conj out parent))
      out)))

(defn usable?
  "True for callables a generator should emit: introspectable, with a C symbol,
  and not shadowed by a better version (e.g. a varargs form)."
  [callable]
  (and (:introspectable? callable)
       (some? (:c-name callable))
       (not (:shadowed-by callable))
       (not (some :varargs? (map :type (:params callable))))))
