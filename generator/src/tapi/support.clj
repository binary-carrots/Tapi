(ns tapi.support
  "The support matrix: what Tapi does with every callable, signal and
  property of a GIR namespace, and which GIR constructs keep the rest out.

  Each item gets one status:

      :implemented  the generator emits it (tapi.property reads and writes it)
      :understood   Tapi parses it and can express its C types, but the
                    marshalling it needs is not written yet
      :unsupported  a type in it can't be expressed yet (unknown to the
                    registry, a struct by value, ...)
      :withheld     marshals fine, deliberately not bound

  Callables and signals get theirs from the generator itself
  (`tapi.gen/callable-status`, `signal-status`), so the matrix can't disagree
  with what `generated/` contains. Properties are judged by their GIR type;
  tapi.property decides at run time by GType, so treat their row as a close
  estimate.

  \"Expressible\" (what generator/dev/typestats reports) is everything but
  :unsupported: it counts :understood items that do not work yet.

  Only introspectable items count, deprecated ones included, as the
  generator emits them."
  (:require [clojure.string :as str]
            [tapi.gen :as gen]
            [giran.gir :as gir]
            [tapi.types :as types]))

(def statuses [:implemented :understood :unsupported :withheld])

;; ---------------------------------------------------------------------------
;; Constructs: why an item is not implemented, as a short label

(defn- elem-label [e]
  (case (:marshal e)
    (:string :string-owned) "strings"
    :object                 "objects"
    :record                 "structs"
    (:enum :flags)          "enums or flags"
    :none                   "numbers or pointers"
    (str (some-> (:marshal e) name) " values")))

(defn- container-name [qn] (last (str/split (str qn) #"\.")))

(defn- marshal-label
  "A label for descriptor `d`, the argument or result that is not marshalled."
  [d]
  (case (:marshal d)
    :callback  (str "callback, scope " (name (or (:scope d) :call)))
    :container (str "GLib container (" (container-name (:type d)) ")")
    :array     (str "array of " (elem-label (:elem d)))
    :out       (str "out parameter holding " (marshal-label (:inner d)))
    (:string :string-owned) "string"
    :record    "struct"
    :none      "number or pointer"
    (str (some-> (:marshal d) name))))

(defn- out-label [a]
  (cond
    (= :inout (:direction a)) "inout parameter"
    (:caller-allocates? a)    "caller-allocated out parameter"
    :else                     (str "out parameter holding " (marshal-label (:inner a)))))

(defn- first-with [sig pred]
  (first (filter pred (cons (:ret sig) (:args sig)))))

(defn- understood-label
  "The construct behind generator skip reason `r` for signature `sig`."
  [r sig]
  (let [[_ kind] (re-find #"marshalling not implemented: (\S+)$" r)
        [_ cb]   (re-find #"^callback marshalling not implemented: (.*)$" r)]
    (cond
      cb
      (condp re-find cb
        #"several callbacks share"         "several callbacks sharing one user_data"
        #"^no user_data"                 "callback without user_data"
        #"has no user_data argument"     "callback type without user_data"
        #"has (unknown type|struct by value)" :>> (fn [[_ k]] (str "callback type: " (if (= k "unknown type")
                                                                                       "type unknown to Tapi"
                                                                                       k)))
        #"argument kind (\S+)"           :>> (fn [[_ k]] (str "callback type: argument " k))
        #"result kind (\S+)"             :>> (fn [[_ k]] (str "callback type: result " k))
        cb)
      (str/starts-with? r "caller-allocated out parameter") "caller-allocated out parameter"
      (str/starts-with? r "out parameter not supported: ")
      (if-let [a (first-with sig #(= (subs r (count "out parameter not supported: ")) (:name %)))]
        (out-label a)
        "out parameter")
      (re-find #"array \(" r)                         (str "array held in a " (second (re-find #"array \((.*)\)" r)))
      (str/includes? r "fixed-size array")             "fixed-size array"
      (str/includes? r "array passed with transfer")   "string array passed with transfer"
      (str/includes? r "array without a length")       "array without a length"
      (str/includes? r "array returned with a length") "string array returned with its length"
      (str/includes? r "array length ")                "array whose length is not an argument of its own"
      kind
      (if-let [d (first-with sig #(= kind (some-> (:marshal %) name)))]
        (cond-> (marshal-label d)
          (str/starts-with? r "signal ") (->> (str "signal argument: ")))
        r)
      :else r)))

(defn- unsupported-label [r]
  (cond
    (str/starts-with? r "unknown type ")    "type unknown to Tapi"
    (str/starts-with? r "struct by value:") "struct by value"
    :else r))

(defn- example
  "The type a reason names (cairo.Context), for the matrix's examples."
  [r]
  (second (re-find #"(?:unknown type|struct by value:) (\S+)" r)))

(defn construct
  "The label of the construct that keeps an item out: `status` and `reason`
  as callable-status gives them, `sig` its tapi.types signature."
  [status reason sig]
  (case status
    :understood  (understood-label reason sig)
    :unsupported (unsupported-label reason)
    ;; one row per reason; a C function to use instead is named in the
    ;; generated file's skip list, not here
    :withheld    (str/replace reason #"; use [a-z0-9]+_[a-z0-9_]+$" "")
    nil))

;; ---------------------------------------------------------------------------
;; Properties

(defn property-status
  "{:status s} for a parsed property, with :construct unless implemented
  (and :example, the type, when unsupported)."
  [reg current-ns p]
  (let [d  (types/describe-type reg current-ns (:type p))
        no (fn [s label] {:status s :construct label})]
    (case (:marshal d)
      (:boolean :string :none :enum :flags :object :variant) {:status :implemented}
      :record      (cond
                     (:get-type d)                {:status :implemented}
                     :else                        (no :understood "property: struct without a GType"))
      :fundamental (if (= "GObject.ParamSpec" (:type d))
                     (no :understood "property: ParamSpec")
                     (no :understood (str "property: " (:type d) " (fundamental type)")))
      :array       (if (#{:string :string-owned} (get-in d [:elem :marshal]))
                     {:status :implemented}
                     (no :understood (str "property: " (marshal-label d))))
      :unsupported (assoc (no :unsupported (str "property: " (unsupported-label (:reason d))))
                          :example (example (:reason d)))
      (no :understood (str "property: " (marshal-label d))))))

;; ---------------------------------------------------------------------------
;; One GIR namespace

(defn- typed [gir-ns]
  (concat (gir/all-types gir-ns) [{:name nil :functions (:functions gir-ns)}]))

(defn namespace-items
  "Every counted item of `gir-ns`, as {:kind :callable|:signal|:property
  :status s :construct label-or-nil :example type-or-nil :name n}."
  [reg gir-ns]
  (let [cur (:name gir-ns)]
    (concat
     (for [t (typed gir-ns)
           c (concat (:constructors t) (:methods t) (:functions t))
           :when (gir/usable? c)
           :let [sig (types/signature reg cur c)
                 {:keys [status reason]} (gen/callable-status reg cur c)]]
       {:kind :callable :name (:c-name c) :status status
        :construct (construct status reason sig) :example (some-> reason example)})
     (for [t (typed gir-ns)
           s (:signals t)
           :let [sig (types/signature reg cur s)
                 {:keys [status reason]} (gen/signal-status reg cur s)]]
       {:kind :signal :name (str (:name t) "::" (:name s)) :status status
        :construct (construct status reason sig) :example (some-> reason example)})
     (for [t (typed gir-ns)
           p (:properties t)
           :when (:introspectable? p)
           :let [{:keys [status construct example]} (property-status reg cur p)]]
       {:kind :property :name (str (:name t) ":" (:name p)) :status status
        :construct construct :example example}))))

(defn namespace-report
  "{:name n :version v :items [...] :types n-bindable :generated n-generated}.
  `generated` is the set of type names (\"Button\") that have a namespace
  under generated/ for this GIR namespace."
  [reg gir-ns generated]
  (let [bindable (gen/bindable-types gir-ns)]
    {:name      (:name gir-ns)
     :version   (:version gir-ns)
     :items     (vec (namespace-items reg gir-ns))
     :types     (count bindable)
     :generated (count (filter (set generated) bindable))}))

;; ---------------------------------------------------------------------------
;; Markdown

(def ^:private roadmap
  "Where each construct is on the roadmap, by the start of its label."
  [["callback"                       "Backlog: callbacks"]
   ["several callbacks"              "Backlog: callbacks"]
   ["GLib container"                 "Backlog: GLib containers, the rest"]
   ["out parameter holding GLib container" "Backlog: GLib containers, the rest"]
   ["signal argument: GLib container" "Backlog: GLib containers, the rest"]
   ["caller-allocated"               "Known limitations: Graphene's SIMD types, opaque structs"]
   ["struct by value"                "Known limitations: Graphene's SIMD types, opaque structs"]
   ["property: ParamSpec"            "Backlog: ParamSpec values"]
   ["inout"                          "Backlog: inout parameters"]
   ["array"                          "Backlog: arrays, the rest"]
   ["string array"                   "Backlog: arrays, the rest"]
   ["fixed-size array"               "Backlog: arrays, the rest"]
   ["out parameter holding array"    "Backlog: arrays, the rest"]
   ["signal argument: array"         "Backlog: arrays, the rest"]
   ["property: array"                "Backlog: arrays, the rest"]])

(defn- roadmap-of [label]
  (or (some (fn [[prefix where]] (when (str/starts-with? label prefix) where))
            (sort-by (comp - count first) roadmap))
      ""))

(defn- pct [n d] (if (pos? d) (format "%.1f%%" (* 100.0 (/ n d))) "-"))

(defn- counts [items] (merge (zipmap statuses (repeat 0)) (frequencies (map :status items))))

(defn- cell
  "\"implemented / total (percent)\" for one kind of item."
  [items]
  (let [c (counts items) total (count items)]
    (if (zero? total) "-" (format "%d / %d (%s)" (:implemented c) total (pct (:implemented c) total)))))

(defn- md-row [cells] (str "| " (str/join " | " cells) " |"))

(defn- by-kind [r k] (filter #(= k (:kind %)) (:items r)))

(defn- summary-table [reports]
  (concat
   [(md-row ["Namespace" "Callables implemented" "understood" "unsupported" "withheld"
             "Expressible" "Signals implemented" "Properties implemented" "Types generated"])
    (md-row (repeat 9 "---"))]
   (for [r reports
         :let [cs (by-kind r :callable) c (counts cs) total (count cs)]]
     (md-row [(str (:name r) "-" (:version r))
              (format "%d / %d (%s)" (:implemented c) total (pct (:implemented c) total))
              (str (:understood c)) (str (:unsupported c)) (str (:withheld c))
              (pct (- total (:unsupported c)) total)
              (cell (by-kind r :signal))
              (cell (by-kind r :property))
              (format "%d / %d" (:generated r) (:types r))]))))

(defn- construct-table [reports]
  (let [names (map :name reports)
        rows  (->> (for [r reports i (:items r) :when (:construct i)]
                     (assoc i :ns (:name r)))
                   (group-by (juxt :status :construct))
                   (sort-by (fn [[[s l] is]] [(.indexOf statuses s) (- (count is)) l])))]
    (concat
     [(md-row (concat ["Construct" "Status" "Items"] names ["Examples" "Roadmap"]))
      (md-row (repeat (+ 5 (count names)) "---"))]
     (for [[[status label] items] rows
           :let [per (frequencies (map :ns items))
                 exs (->> (keep :example items) frequencies (sort-by (comp - val)) (take 4) (map key))]]
       (md-row (concat [label (name status) (str (count items))]
                       (map #(str (get per % "")) names)
                       [(str/join ", " exs) (roadmap-of label)]))))))

(defn markdown
  "SUPPORT.md for `reports` (namespace-report results). `header` is a
  vector of lines that goes under the title (how the file was made)."
  [reports header]
  (str/join
   "\n"
   (concat
    ["# Support matrix" ""]
    header
    [""
     "Generated; do not edit. Each callable, signal and property of these GIR"
     "namespaces has one status:"
     ""
     "- **implemented**: the generator emits it; for a property, `tapi.property` reads and writes it."
     "- **understood**: Tapi parses it and can express its C types, but the marshalling it needs is not written yet. The generator skips it and lists it at the end of the generated file."
     "- **unsupported**: a type in it can't be expressed yet."
     "- **withheld**: it marshals fine but is deliberately not bound."
     ""
     "Only introspectable items count, deprecated ones included. *Expressible* is"
     "everything but unsupported: it includes understood items, which do not"
     "work yet, so it is not coverage. Properties are judged by their GIR type"
     "(`tapi.property` decides at run time by GType), so their column is a close"
     "estimate. *Types generated* counts the types Tapi ships a namespace"
     "for, of those not left out on purpose (`tapi.scope`); the rest"
     "have nothing that can be bound yet."
     ""
     "## By namespace"
     ""]
    (summary-table reports)
    [""
     "## What keeps the rest out"
     ""
     "One row per construct: the first one that stops each item, so an item"
     "counts once even if more than one thing in it is missing. The namespace"
     "columns count items (callables, signals and properties together)."
     ""]
    (construct-table reports)
    [""
     "A blank Roadmap cell means the construct is not on the roadmap yet."
     ""])))
